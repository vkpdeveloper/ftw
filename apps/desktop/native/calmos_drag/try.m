#import "promises.h"
static NSDate *t0;
#define LOG(...) printf("  %.2f %s\n", -t0.timeIntervalSinceNow, [NSString stringWithFormat:__VA_ARGS__].UTF8String), fflush(stdout)
@interface Plain : NSObject <NSFilePromiseProviderDelegate> @end
@implementation Plain
- (NSString *)filePromiseProvider:(NSFilePromiseProvider *)p fileNameForType:(NSString *)t { LOG(@"name asked main=%d", NSThread.isMainThread); return @"plain.txt"; }
- (void)filePromiseProvider:(NSFilePromiseProvider *)p writePromiseToURL:(NSURL *)u completionHandler:(void (^)(NSError *))c { LOG(@"write %@ main=%d", u.lastPathComponent, NSThread.isMainThread); c([@"x" writeToURL:u atomically:NO encoding:NSUTF8StringEncoding error:nil] ? nil : [NSError errorWithDomain:@"x" code:1 userInfo:nil]); }
- (void)dealloc { LOG(@"delegate gone"); }
@end
static int receive(NSPasteboard *board, NSURL *folder, int want) {
  LOG(@"types %@", [board.types componentsJoinedByString:@","]);
  NSArray<NSFilePromiseReceiver *> *rs = [board readObjectsForClasses:@[ NSFilePromiseReceiver.class ] options:nil];
  LOG(@"receivers %lu", rs.count);
  NSOperationQueue *q = [NSOperationQueue new]; __block int n = 0;
  for (NSFilePromiseReceiver *r in rs) {
    LOG(@"receive %@", r.fileTypes);
    [r receivePromisedFilesAtDestination:folder options:@{} operationQueue:q reader:^(NSURL *u, NSError *e) { LOG(@"read %@ %@", u.lastPathComponent, e); n++; }];
    LOG(@"names %@", r.fileNames);
  }
  NSDate *end = [NSDate dateWithTimeIntervalSinceNow:4];
  while (n < want && end.timeIntervalSinceNow > 0) [NSRunLoop.currentRunLoop runMode:NSDefaultRunLoopMode beforeDate:[NSDate dateWithTimeIntervalSinceNow:0.05]];
  LOG(@"GOT %d of %d", n, want);
  return n == want ? 0 : 1;
}
int main(int argc, char **argv) {
  @autoreleasepool {
    t0 = [NSDate date];
    [NSApplication sharedApplication];
    if (!strcmp(argv[1], "receiver")) return receive([NSPasteboard pasteboardWithName:@(argv[2])], [NSURL fileURLWithPath:@(argv[3]) isDirectory:YES], atoi(argv[4]));
    BOOL other = !strcmp(argv[1], "other"), kept = !strcmp(argv[2], "kept"), ours = !strcmp(argv[3], "ours");
    NSString *folder = [NSTemporaryDirectory() stringByAppendingPathComponent:NSUUID.UUID.UUIDString];
    [NSFileManager.defaultManager createDirectoryAtPath:folder withIntermediateDirectories:YES attributes:nil error:nil];
    NSPasteboard *board = [NSPasteboard pasteboardWithUniqueName];
    static id keep, keep2; int want = 1;
    @autoreleasepool {
      NSArray *ps;
      if (ours) { ps = CalmOSPromises(@[ @{@"name" : @"a.mp4", @"dir" : @NO}, @{@"name" : @"b", @"dir" : @NO} ], [NSData dataWithBytes:"m" length:1], ^(NSUInteger i, NSString *path, void (^done)(BOOL)) {
        LOG(@"wanted %lu %@", i, path.lastPathComponent);
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 200 * NSEC_PER_MSEC), dispatch_get_global_queue(0, 0), ^{ done([@"y" writeToFile:path atomically:NO encoding:NSUTF8StringEncoding error:nil]); }); }); want = 2; }
      else { Plain *d = [Plain new]; keep2 = d; ps = @[ [[NSFilePromiseProvider alloc] initWithFileType:@"public.plain-text" delegate:d] ]; }
      if (kept) keep = ps;
      [board clearContents];
      LOG(@"written %d", [board writeObjects:ps]);
    }
    if (!other) return receive(board, [NSURL fileURLWithPath:folder isDirectory:YES], want);
    NSTask *task = [NSTask new]; task.executableURL = [NSURL fileURLWithPath:@(argv[0])]; task.arguments = @[ @"receiver", board.name, folder, @(want).stringValue ];
    [task launchAndReturnError:nil];
    while (task.running) [NSRunLoop.currentRunLoop runMode:NSDefaultRunLoopMode beforeDate:[NSDate dateWithTimeIntervalSinceNow:0.05]];
    return task.terminationStatus;
  }
}
