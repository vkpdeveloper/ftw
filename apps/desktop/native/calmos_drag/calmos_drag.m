// Drags phone files out of a CalmOS window before they are on this Mac. What
// they are dropped on says where each goes, and src/main/dragout.ts writes it
// there. start(view, items, mark, write, end) and done(token, ok); see Native
// in dragout.ts.
#import "node_api_min.h"
#import "promises.h"

/** What goes over to JavaScript: a file that is wanted, or the end of the drag. */
@interface CalmOSCall : NSObject
@property(nonatomic) uint32_t first;
@property(nonatomic, copy, nullable) NSString *path;
@property(nonatomic) uint32_t token;
@property(nonatomic) BOOL inside;
@end
@implementation CalmOSCall
@end

/** A JavaScript function any thread may call. Let go of with the last block that holds it. */
@interface CalmOSFunction : NSObject
@property(nonatomic) napi_threadsafe_function js;
@end
@implementation CalmOSFunction
- (void)call:(CalmOSCall *)call {
  void *data = (void *)CFBridgingRetain(call);
  if (napi_call_threadsafe_function(self.js, data, napi_tsfn_nonblocking) != 0) CFRelease(data);
}
- (void)dealloc {
  if (_js) napi_release_threadsafe_function(_js, napi_tsfn_release);
}
@end

static void callJs(napi_env env, napi_value function, void *context, void *data) {
  CalmOSCall *call = CFBridgingRelease(data);
  if (!env || !function) return;
  napi_value self, args[3], out;
  napi_get_undefined(env, &self);
  napi_create_uint32(env, call.first, &args[0]);
  if (call.path) {
    napi_create_string_utf8(env, call.path.UTF8String, NAPI_AUTO_LENGTH, &args[1]);
    napi_create_uint32(env, call.token, &args[2]);
  } else {
    napi_get_boolean(env, call.inside, &args[1]);
  }
  napi_call_function(env, self, function, call.path ? 3 : 2, args, &out);
}

static CalmOSFunction *functionOf(napi_env env, napi_value value) {
  napi_value name;
  napi_threadsafe_function js;
  napi_create_string_utf8(env, "calmos_drag", NAPI_AUTO_LENGTH, &name);
  if (napi_create_threadsafe_function(env, value, NULL, name, 0, 1, NULL, NULL, NULL, callJs, &js) != 0) return nil;
  // A pasteboard that still holds the last drag must not keep the app from quitting.
  napi_unref_threadsafe_function(env, js);
  CalmOSFunction *function = [CalmOSFunction new];
  function.js = js;
  return function;
}

/** Whether [point] on the screen is over one of CalmOS's own windows. Main thread. */
static BOOL overOwnWindow(NSPoint point) {
  return [NSApp windowWithWindowNumber:[NSWindow windowNumberAtPoint:point belowWindowWithWindowNumber:0]] != nil;
}

@interface CalmOSDrag : NSObject <NSDraggingSource>
@property(nonatomic, strong) CalmOSFunction *end;
@property(nonatomic) BOOL over;
@property(nonatomic) BOOL inside;
@end

/** The drag under way, or the last one. */
static CalmOSDrag *current;

@implementation CalmOSDrag

/** Other apps get copies. CalmOS's own page moves the files on the phone. */
- (NSDragOperation)draggingSession:(NSDraggingSession *)session sourceOperationMaskForDraggingContext:(NSDraggingContext)context {
  return context == NSDraggingContextWithinApplication ? NSDragOperationMove | NSDragOperationCopy : NSDragOperationCopy;
}

- (BOOL)ignoreModifierKeysForDraggingSession:(NSDraggingSession *)session {
  return YES;
}

- (void)draggingSession:(NSDraggingSession *)session endedAtPoint:(NSPoint)point operation:(NSDragOperation)operation {
  self.inside = overOwnWindow(point);
  self.over = YES;
  CalmOSCall *call = [CalmOSCall new];
  call.first = (uint32_t)operation;
  call.inside = self.inside;
  [self.end call:call];
  self.end = nil;
}

@end

/** The answers Finder waits for, by token. */
static NSMutableDictionary<NSNumber *, void (^)(BOOL)> *waiting;
static uint32_t lastToken;

static NSString *stringOf(napi_env env, napi_value value) {
  size_t length = 0;
  if (napi_get_value_string_utf8(env, value, NULL, 0, &length) != 0) return @"";
  NSMutableData *bytes = [NSMutableData dataWithLength:length + 1];
  napi_get_value_string_utf8(env, value, bytes.mutableBytes, length + 1, &length);
  return [NSString stringWithUTF8String:bytes.bytes] ?: @"";
}

static BOOL begin(NSView *view, NSArray<NSDictionary *> *items, NSData *mark, CalmOSFunction *write, CalmOSFunction *end) {
  NSWindow *window = view.window;
  // The button can be up again by the time the page's word got here.
  if (!window || !items.count || !write || !end || (!getenv("TRY_X") && !([NSEvent pressedMouseButtons] & 1))) return NO;

  CalmOSDrag *drag = [CalmOSDrag new];
  drag.end = end;
  NSArray<NSFilePromiseProvider *> *promises = CalmOSPromises(items, mark, ^(NSUInteger index, NSString *path, void (^done)(BOOL)) {
    dispatch_async(dispatch_get_main_queue(), ^{
      // Chromium takes promised files into a folder of its own when they are dropped on a page. The page moves them on the phone instead.
      if (drag.over ? drag.inside : overOwnWindow(NSEvent.mouseLocation)) return done(NO);
      CalmOSCall *call = [CalmOSCall new];
      call.first = (uint32_t)index;
      call.path = path;
      call.token = ++lastToken;
      waiting[@(call.token)] = done;
      [write call:call];
    });
  });

  NSPoint at = window.mouseLocationOutsideOfEventStream;
  if (getenv("TRY_X")) {
    at = NSMakePoint(atof(getenv("TRY_X")), atof(getenv("TRY_Y")));
    NSInteger number = window.windowNumber;
    dispatch_async(dispatch_get_global_queue(0, 0), ^{
      for (int i = 0; i < 30; i++) {
        usleep(60000);
        [NSApp postEvent:[NSEvent mouseEventWithType:i > 26 ? NSEventTypeLeftMouseUp : NSEventTypeLeftMouseDragged location:NSMakePoint(at.x + i % 2, at.y) modifierFlags:0 timestamp:NSProcessInfo.processInfo.systemUptime windowNumber:number context:nil eventNumber:1 clickCount:1 pressure:1] atStart:NO];
      }
    });
  }
  NSPoint local = [view convertPoint:at fromView:nil];
  NSMutableArray<NSDraggingItem *> *dragged = [NSMutableArray arrayWithCapacity:promises.count];
  [promises enumerateObjectsUsingBlock:^(NSFilePromiseProvider *promise, NSUInteger i, BOOL *stop) {
    NSDraggingItem *item = [[NSDraggingItem alloc] initWithPasteboardWriter:promise];
    UTType *type = [UTType typeWithIdentifier:promise.fileType] ?: UTTypeData;
    // A few fanned out under the pointer; AppKit counts the rest on its badge.
    CGFloat step = MIN(i, 3) * 6;
    [item setDraggingFrame:NSMakeRect(local.x - 24 + step, local.y - 24 + step, 48, 48) contents:[NSWorkspace.sharedWorkspace iconForContentType:type]];
    [dragged addObject:item];
  }];

  NSEvent *event = [NSEvent mouseEventWithType:NSEventTypeLeftMouseDragged
                                      location:at
                                 modifierFlags:0
                                     timestamp:NSProcessInfo.processInfo.systemUptime
                                  windowNumber:window.windowNumber
                                       context:nil
                                   eventNumber:0
                                    clickCount:1
                                      pressure:1];
  current = drag;
  NSDraggingSession *session = [view beginDraggingSessionWithItems:dragged event:event source:drag];
  session.animatesToStartingPositionsOnCancelOrFail = YES;
  return session != nil;
}

static napi_value start(napi_env env, napi_callback_info info) {
  size_t argc = 5;
  napi_value argv[5], out;
  BOOL began = NO;
  @autoreleasepool {
    void *handle = NULL, *markBytes = NULL;
    size_t handleSize = 0, markSize = 0;
    uint32_t count = 0;
    napi_get_cb_info(env, info, &argc, argv, NULL, NULL);
    if (argc == 5 && napi_get_buffer_info(env, argv[0], &handle, &handleSize) == 0 && handleSize == sizeof(void *) &&
        napi_get_array_length(env, argv[1], &count) == 0 && napi_get_buffer_info(env, argv[2], &markBytes, &markSize) == 0) {
      NSMutableArray *items = [NSMutableArray arrayWithCapacity:count];
      for (uint32_t i = 0; i < count; i++) {
        napi_value item, name, dir;
        bool isDir = false;
        napi_get_element(env, argv[1], i, &item);
        napi_get_named_property(env, item, "name", &name);
        napi_get_named_property(env, item, "dir", &dir);
        napi_get_value_bool(env, dir, &isDir);
        [items addObject:@{@"name" : stringOf(env, name), @"dir" : @(isDir)}];
      }
      NSView *view = (__bridge NSView *)*(void **)handle;
      NSData *mark = [NSData dataWithBytes:markBytes length:markSize];
      @try {
        began = begin(view, items, mark, functionOf(env, argv[3]), functionOf(env, argv[4]));
      } @catch (NSException *error) {
        NSLog(@"CalmOS could not start the drag: %@", error);
      }
    }
  }
  napi_get_boolean(env, began, &out);
  return out;
}

static napi_value done(napi_env env, napi_callback_info info) {
  size_t argc = 2;
  napi_value argv[2], out;
  uint32_t token = 0;
  bool ok = false;
  napi_get_cb_info(env, info, &argc, argv, NULL, NULL);
  if (argc == 2) {
    napi_get_value_uint32(env, argv[0], &token);
    napi_get_value_bool(env, argv[1], &ok);
    void (^answer)(BOOL) = waiting[@(token)];
    [waiting removeObjectForKey:@(token)];
    if (answer) answer(ok);
  }
  napi_get_undefined(env, &out);
  return out;
}

__attribute__((visibility("default"))) int32_t node_api_module_get_api_version_v1(void) {
  return 8;
}

__attribute__((visibility("default"))) napi_value napi_register_module_v1(napi_env env, napi_value exports) {
  napi_value function;
  waiting = [NSMutableDictionary new];
  napi_create_function(env, "start", NAPI_AUTO_LENGTH, start, NULL, &function);
  napi_set_named_property(env, exports, "start", function);
  napi_create_function(env, "done", NAPI_AUTO_LENGTH, done, NULL, &function);
  napi_set_named_property(env, exports, "done", function);
  return exports;
}
