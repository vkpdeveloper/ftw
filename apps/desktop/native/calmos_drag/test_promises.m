// Drops promised files the way Finder does, off a pasteboard and with no
// pointer: a file and a folder land where the receiver said, one that fails
// comes back as an error, and the page's own mark is there to read.
#import "promises.h"

static int failures = 0;
static void check(BOOL ok, NSString *what) {
  printf("%s %s\n", ok ? "ok  " : "FAIL", what.UTF8String);
  if (!ok) failures++;
}

/** Runs the main loop until [ready], or 20 seconds. */
static BOOL until(BOOL (^ready)(void)) {
  NSDate *limit = [NSDate dateWithTimeIntervalSinceNow:20];
  while (!ready() && limit.timeIntervalSinceNow > 0) [NSRunLoop.currentRunLoop runUntilDate:[NSDate dateWithTimeIntervalSinceNow:0.02]];
  return ready();
}

int main(void) {
  @autoreleasepool {
    [NSApplication sharedApplication];
    NSFileManager *files = NSFileManager.defaultManager;
    NSURL *folder = [NSURL fileURLWithPath:[NSTemporaryDirectory() stringByAppendingPathComponent:NSUUID.UUID.UUIDString] isDirectory:YES];
    [files createDirectoryAtURL:folder withIntermediateDirectories:YES attributes:nil error:nil];

    NSArray *items = @[ @{@"name" : @"Trip.mp4", @"dir" : @NO}, @{@"name" : @"Goa 2026", @"dir" : @YES}, @{@"name" : @"no-extension", @"dir" : @NO}, @{@"name" : @"gone.zip", @"dir" : @NO} ];
    NSData *mark = [@"mark" dataUsingEncoding:NSUTF8StringEncoding];
    NSPasteboard *board = [NSPasteboard pasteboardWithUniqueName];
    @autoreleasepool {
      // Only the pasteboard holds the providers after this, as in a real drag.
      NSArray *providers = CalmOSPromises(items, mark, ^(NSUInteger index, NSString *path, void (^done)(BOOL)) {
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
      });
      [board clearContents];
      check([board writeObjects:providers], @"the promises go on a pasteboard");
    }

    check([[board dataForType:CalmOSWebCustomData] isEqualToData:mark], @"with the page's mark");
    NSArray<NSFilePromiseReceiver *> *receivers = [board readObjectsForClasses:@[ NSFilePromiseReceiver.class ] options:nil];
    check(receivers.count == items.count, @"each is a promise of its own");

    NSOperationQueue *queue = [NSOperationQueue new];
    __block NSUInteger landed = 0, refused = 0;
    for (NSFilePromiseReceiver *receiver in receivers) {
      [receiver receivePromisedFilesAtDestination:folder
                                          options:@{}
                                   operationQueue:queue
                                           reader:^(NSURL *url, NSError *error) {
                                             @synchronized(folder) {
                                               if (error) refused++;
                                               else landed++;
                                             }
                                           }];
    }
    check(until(^BOOL { @synchronized(folder) { return landed + refused == items.count; } }), @"every one is answered");
    check(landed == 3 && refused == 1, @"and only the one that did not come fails");
    NSString *(^text)(NSString *) = ^(NSString *name) { return [NSString stringWithContentsOfURL:[folder URLByAppendingPathComponent:name] encoding:NSUTF8StringEncoding error:nil]; };
    check([text(@"Trip.mp4") isEqualToString:@"0"], @"a file under its own name");
    check([text(@"Goa 2026/1.jpg") isEqualToString:@"1"], @"a folder with what is in it");
    check([text(@"no-extension") isEqualToString:@"2"], @"a file with no extension");
    check(![files fileExistsAtPath:[folder URLByAppendingPathComponent:@"gone.zip"].path], @"nothing of the one that failed");

    [board releaseGlobally];
    [files removeItemAtURL:folder error:nil];
  }
  return failures ? 1 : 0;
}
