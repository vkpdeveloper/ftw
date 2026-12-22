// Drops promised files on a window of its own, with AppKit's real drag and no
// hand on the mouse: a file and a folder land where the receiver said, one
// that fails comes back as an error, and the page's own mark is there to read.
// macOS only asks for promised files at the end of a drag, so reading them off
// a pasteboard would show nothing. Needs a desktop session, as CI's Macs have.
#import "promises.h"

static int failures = 0;
static void check(BOOL ok, NSString *what) {
  printf("%s %s\n", ok ? "ok  " : "FAIL", what.UTF8String);
  if (!ok) failures++;
}

/** Runs the app until [ready], or [seconds]. */
static BOOL until(double seconds, BOOL (^ready)(void)) {
  NSDate *limit = [NSDate dateWithTimeIntervalSinceNow:seconds];
  while (!ready() && limit.timeIntervalSinceNow > 0) {
    NSEvent *event = [NSApp nextEventMatchingMask:NSEventMaskAny untilDate:[NSDate dateWithTimeIntervalSinceNow:0.02] inMode:NSDefaultRunLoopMode dequeue:YES];
    if (event) [NSApp sendEvent:event];
  }
  return ready();
}

@interface Source : NSView <NSDraggingSource>
@end
@implementation Source
- (NSDragOperation)draggingSession:(NSDraggingSession *)session sourceOperationMaskForDraggingContext:(NSDraggingContext)context {
  return NSDragOperationCopy;
}
@end

@interface Target : NSView <NSDraggingDestination>
@property(nonatomic) NSURL *folder;
@property(nonatomic) NSData *mark;
@property(atomic) NSUInteger promised, landed, refused;
@end
@implementation Target
- (NSDragOperation)draggingEntered:(id<NSDraggingInfo>)drag {
  return NSDragOperationCopy;
}
- (BOOL)performDragOperation:(id<NSDraggingInfo>)drag {
  self.mark = [drag.draggingPasteboard dataForType:CalmOSWebCustomData];
  NSArray<NSFilePromiseReceiver *> *receivers = [drag.draggingPasteboard readObjectsForClasses:@[ NSFilePromiseReceiver.class ] options:nil];
  self.promised = receivers.count;
  for (NSFilePromiseReceiver *receiver in receivers) {
    [receiver receivePromisedFilesAtDestination:self.folder
                                        options:@{}
                                 operationQueue:NSOperationQueue.mainQueue
                                         reader:^(NSURL *url, NSError *error) {
                                           if (error) self.refused++;
                                           else self.landed++;
                                         }];
  }
  return YES;
}
@end

static NSWindow *show(NSView *view, NSWindowLevel level) {
  NSWindow *window = [[NSWindow alloc] initWithContentRect:NSMakeRect(400, 300, 200, 200) styleMask:NSWindowStyleMaskBorderless backing:NSBackingStoreBuffered defer:NO];
  window.releasedWhenClosed = NO;
  window.level = level;
  window.contentView = view;
  [window makeKeyAndOrderFront:nil];
  return window;
}

int main(void) {
  @autoreleasepool {
    [NSApplication sharedApplication];
    [NSApp setActivationPolicy:NSApplicationActivationPolicyRegular];
    [NSApp finishLaunching];
    NSFileManager *files = NSFileManager.defaultManager;
    NSURL *folder = [NSURL fileURLWithPath:[NSTemporaryDirectory() stringByAppendingPathComponent:NSUUID.UUID.UUIDString] isDirectory:YES];
    [files createDirectoryAtURL:folder withIntermediateDirectories:YES attributes:nil error:nil];

    // One right over the other: the drag begins in the lower one, already above where it is dropped.
    Source *source = [Source new];
    Target *target = [Target new];
    target.folder = folder;
    [target registerForDraggedTypes:NSFilePromiseReceiver.readableDraggedTypes];
    NSWindow *under = show(source, NSFloatingWindowLevel);
    NSWindow *over = show(target, NSStatusWindowLevel);
    until(0.5, ^BOOL { return NO; });

    NSArray *items = @[ @{@"name" : @"Trip.mp4", @"dir" : @NO}, @{@"name" : @"Goa 2026", @"dir" : @YES}, @{@"name" : @"no-extension", @"dir" : @NO}, @{@"name" : @"gone.zip", @"dir" : @NO} ];
    NSData *mark = [@"mark" dataUsingEncoding:NSUTF8StringEncoding];
    @autoreleasepool {
      // Only the drag holds the promises after this, as in the app.
      NSMutableArray *dragged = [NSMutableArray array];
      for (NSFilePromiseProvider *promise in CalmOSPromises(items, mark, ^(NSUInteger index, NSString *path, void (^done)(BOOL)) {
             // Answered later and from elsewhere, like a file still coming from the phone.
             dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 200 * NSEC_PER_MSEC), dispatch_get_global_queue(QOS_CLASS_UTILITY, 0), ^{
               if (index == 3) return done(NO);
               NSString *file = path;
               if (index == 1) {
                 [files createDirectoryAtPath:path withIntermediateDirectories:NO attributes:nil error:nil];
                 file = [path stringByAppendingPathComponent:@"1.jpg"];
               }
               done([[@(index).stringValue dataUsingEncoding:NSUTF8StringEncoding] writeToFile:file atomically:NO]);
             });
           })) {
        NSDraggingItem *item = [[NSDraggingItem alloc] initWithPasteboardWriter:promise];
        [item setDraggingFrame:NSMakeRect(76, 76, 48, 48) contents:[NSWorkspace.sharedWorkspace iconForContentType:UTTypeData]];
        [dragged addObject:item];
      }
      NSEvent * (^mouse)(NSEventType, NSWindow *) = ^(NSEventType type, NSWindow *window) {
        return [NSEvent mouseEventWithType:type location:NSMakePoint(100, 100) modifierFlags:0 timestamp:NSProcessInfo.processInfo.systemUptime windowNumber:window.windowNumber context:nil eventNumber:1 clickCount:1 pressure:1];
      };
      dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0), ^{
        for (int i = 0; i < 30; i++) {
          usleep(60000);
          [NSApp postEvent:mouse(i < 27 ? NSEventTypeLeftMouseDragged : NSEventTypeLeftMouseUp, over) atStart:NO];
        }
      });
      check([source beginDraggingSessionWithItems:dragged event:mouse(NSEventTypeLeftMouseDragged, under) source:source] != nil, @"the drag begins");
    }

    check(until(15, ^BOOL { return target.promised && target.landed + target.refused == target.promised; }), @"it is dropped, and every promise answered");
    check(target.promised == items.count, @"each is a promise of its own");
    check([target.mark isEqualToData:mark], @"with the page's mark");
    check(target.landed == 3 && target.refused == 1, @"only the one that did not come fails");
    NSString * (^text)(NSString *) = ^(NSString *name) { return [NSString stringWithContentsOfURL:[folder URLByAppendingPathComponent:name] encoding:NSUTF8StringEncoding error:nil]; };
    check([text(@"Trip.mp4") isEqualToString:@"0"], @"a file under its own name");
    check([text(@"Goa 2026/1.jpg") isEqualToString:@"1"], @"a folder with what is in it");
    check([text(@"no-extension") isEqualToString:@"2"], @"a file with no extension");
    check(![files fileExistsAtPath:[folder URLByAppendingPathComponent:@"gone.zip"].path], @"nothing of the one that failed");
    [files removeItemAtURL:folder error:nil];
  }
  return failures ? 1 : 0;
}
