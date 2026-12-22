#import "promises.h"
static NSDate *t0;
#define LOG(...) printf("  %.2f %s\n", -t0.timeIntervalSinceNow, [NSString stringWithFormat:__VA_ARGS__].UTF8String), fflush(stdout)
static NSString *folder; static int got, bad;
@interface Source : NSView <NSDraggingSource> @end
@implementation Source
- (NSDragOperation)draggingSession:(NSDraggingSession *)s sourceOperationMaskForDraggingContext:(NSDraggingContext)c { return NSDragOperationCopy; }
- (void)draggingSession:(NSDraggingSession *)s endedAtPoint:(NSPoint)p operation:(NSDragOperation)o { LOG(@"ended at %@ op %lu", NSStringFromPoint(p), o); }
- (void)mouseDown:(NSEvent *)e { LOG(@"mouse down"); }
- (void)mouseDragged:(NSEvent *)e { static BOOL once; if (once) return; once = YES; LOG(@"mouse dragged, buttons %lu", NSEvent.pressedMouseButtons); [self go:e]; }
- (void)go:(NSEvent *)e {
  NSArray *ps = CalmOSPromises(@[ @{@"name" : @"a.mp4", @"dir" : @NO}, @{@"name" : @"b", @"dir" : @YES} ], [NSData dataWithBytes:"m" length:1], ^(NSUInteger i, NSString *path, void (^done)(BOOL)) {
    LOG(@"wanted %lu %@", i, path.lastPathComponent);
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 200 * NSEC_PER_MSEC), dispatch_get_global_queue(0, 0), ^{ done(i ? [NSFileManager.defaultManager createDirectoryAtPath:path withIntermediateDirectories:NO attributes:nil error:nil] : [@"y" writeToFile:path atomically:NO encoding:NSUTF8StringEncoding error:nil]); }); });
  NSMutableArray *items = [NSMutableArray new];
  for (id p in ps) { NSDraggingItem *it = [[NSDraggingItem alloc] initWithPasteboardWriter:p]; [it setDraggingFrame:NSMakeRect(10, 10, 48, 48) contents:[NSImage imageNamed:NSImageNameFolder]]; [items addObject:it]; }
  LOG(@"session %@", [self beginDraggingSessionWithItems:items event:e source:self]);
}
@end
@interface Dest : NSView <NSDraggingDestination> @end
@implementation Dest
- (NSDragOperation)draggingEntered:(id<NSDraggingInfo>)i { LOG(@"entered"); return NSDragOperationCopy; }
- (NSDragOperation)draggingUpdated:(id<NSDraggingInfo>)i { return NSDragOperationCopy; }
- (BOOL)performDragOperation:(id<NSDraggingInfo>)i {
  NSArray *rs = [i.draggingPasteboard readObjectsForClasses:@[ NSFilePromiseReceiver.class ] options:nil];
  LOG(@"dropped %lu", rs.count);
  for (NSFilePromiseReceiver *r in rs) [r receivePromisedFilesAtDestination:[NSURL fileURLWithPath:folder isDirectory:YES] options:@{} operationQueue:[NSOperationQueue new] reader:^(NSURL *u, NSError *e) { LOG(@"read %@ %@", u.lastPathComponent, e); if (e) bad++; else got++; }];
  return YES;
}
@end
static void spin(double s) { NSDate *end = [NSDate dateWithTimeIntervalSinceNow:s]; while (end.timeIntervalSinceNow > 0) { NSEvent *e = [NSApp nextEventMatchingMask:NSEventMaskAny untilDate:[NSDate dateWithTimeIntervalSinceNow:0.02] inMode:NSDefaultRunLoopMode dequeue:YES]; if (e) [NSApp sendEvent:e]; } }
static void mouse(CGEventType t, CGPoint p) { CGEventRef e = CGEventCreateMouseEvent(NULL, t, p, kCGMouseButtonLeft); CGEventPost(kCGHIDEventTap, e); CFRelease(e); }
int main(int argc, char **argv) {
  @autoreleasepool {
    t0 = [NSDate date];
    [NSApplication sharedApplication]; [NSApp setActivationPolicy:NSApplicationActivationPolicyRegular]; [NSApp finishLaunching];
    folder = [NSTemporaryDirectory() stringByAppendingPathComponent:NSUUID.UUID.UUIDString];
    [NSFileManager.defaultManager createDirectoryAtPath:folder withIntermediateDirectories:YES attributes:nil error:nil];
    LOG(@"post access %d, screen %@, mouse %@", CGPreflightPostEventAccess(), NSStringFromRect(NSScreen.mainScreen.frame), NSStringFromPoint(NSEvent.mouseLocation));
    BOOL real = !strcmp(argv[1], "real"); double H = NSScreen.mainScreen.frame.size.height;
    NSWindow *(^window)(NSRect, NSView *) = ^(NSRect r, NSView *v) { NSWindow *w = [[NSWindow alloc] initWithContentRect:r styleMask:NSWindowStyleMaskBorderless backing:NSBackingStoreBuffered defer:NO]; w.releasedWhenClosed = NO; w.level = NSFloatingWindowLevel; w.contentView = v; [w makeKeyAndOrderFront:nil]; return w; };
    Source *source = [Source new]; Dest *dest = [Dest new];
    [dest registerForDraggedTypes:NSFilePromiseReceiver.readableDraggedTypes];
    NSPoint m = NSEvent.mouseLocation;
    __unused NSWindow *a = window(real ? NSMakeRect(200, 300, 200, 200) : NSMakeRect(m.x + 200, m.y, 100, 100), source);
    __unused NSWindow *b = window(real ? NSMakeRect(600, 300, 200, 200) : NSMakeRect(m.x - 100, m.y - 100, 200, 200), dest);
    [NSApp activateIgnoringOtherApps:YES]; spin(0.8);
    if (real) {
      mouse(kCGEventMouseMoved, CGPointMake(300, H - 400)); spin(0.2);
      mouse(kCGEventLeftMouseDown, CGPointMake(300, H - 400)); spin(0.2);
      for (int i = 1; i <= 40; i++) { mouse(kCGEventLeftMouseDragged, CGPointMake(300 + i * 10, H - 400)); spin(0.03); }
      spin(0.4); mouse(kCGEventLeftMouseUp, CGPointMake(700, H - 400));
    } else {
      BOOL pid = !strcmp(argv[1], "pid"); NSInteger wa = a.windowNumber, wb = b.windowNumber;
      dispatch_async(dispatch_get_global_queue(0, 0), ^{
        for (int i = 0; i < 24; i++) {
          usleep(100000); BOOL up = i > 20; double f = MIN(1, i / 15.0); CGPoint q = CGPointMake(m.x + 200 - 200 * f, m.y);
          if (pid) { CGEventRef e = CGEventCreateMouseEvent(NULL, up ? kCGEventLeftMouseUp : kCGEventLeftMouseDragged, CGPointMake(q.x, H - q.y), kCGMouseButtonLeft); CGEventPostToPid(getpid(), e); CFRelease(e); }
          else [NSApp postEvent:[NSEvent mouseEventWithType:up ? NSEventTypeLeftMouseUp : NSEventTypeLeftMouseDragged location:i > 10 ? NSMakePoint(q.x - m.x + 100, 100) : NSMakePoint(q.x - m.x - 200, 0) modifierFlags:0 timestamp:NSProcessInfo.processInfo.systemUptime windowNumber:i > 10 ? wb : wa context:nil eventNumber:0 clickCount:1 pressure:up ? 0 : 1] atStart:NO];
        }
        LOG(@"posted");
      });
      [source go:[NSEvent mouseEventWithType:NSEventTypeLeftMouseDragged location:a.mouseLocationOutsideOfEventStream modifierFlags:0 timestamp:NSProcessInfo.processInfo.systemUptime windowNumber:a.windowNumber context:nil eventNumber:0 clickCount:1 pressure:1]];
    }
    spin(6);
    LOG(@"GOT %d, failed %d, in folder %@", got, bad, [[NSFileManager.defaultManager contentsOfDirectoryAtPath:folder error:nil] componentsJoinedByString:@","]);
  }
}
