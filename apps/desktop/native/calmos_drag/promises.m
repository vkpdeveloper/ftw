#import "promises.h"

NSPasteboardType const CalmOSWebCustomData = @"org.chromium.web-custom-data";

@interface CalmOSPromise : NSObject <NSFilePromiseProviderDelegate>
@property(nonatomic) NSUInteger index;
@property(nonatomic, copy) NSString *name;
@property(nonatomic, copy) CalmOSWrite write;
@end

@implementation CalmOSPromise

- (NSString *)filePromiseProvider:(NSFilePromiseProvider *)provider fileNameForType:(NSString *)type {
  return self.name;
}

- (void)filePromiseProvider:(NSFilePromiseProvider *)provider writePromiseToURL:(NSURL *)url completionHandler:(void (^)(NSError *_Nullable))completed {
  self.write(self.index, url.path, ^(BOOL ok) {
    // As cancelled: CalmOS says itself what went wrong, so Finder has nothing to add.
    completed(ok ? nil : [NSError errorWithDomain:NSCocoaErrorDomain code:NSUserCancelledError userInfo:nil]);
  });
}

/** Off the main thread, which draws the app while Finder waits. */
- (NSOperationQueue *)operationQueueForFilePromiseProvider:(NSFilePromiseProvider *)provider {
  static NSOperationQueue *queue;
  static dispatch_once_t once;
  dispatch_once(&once, ^{
    queue = [NSOperationQueue new];
    queue.qualityOfService = NSQualityOfServiceUserInitiated;
  });
  return queue;
}

@end

@interface CalmOSProvider : NSFilePromiseProvider
@property(nonatomic, copy, nullable) NSData *mark;
@end

@implementation CalmOSProvider

- (NSArray<NSPasteboardType> *)writableTypesForPasteboard:(NSPasteboard *)pasteboard {
  NSArray *types = [super writableTypesForPasteboard:pasteboard];
  return self.mark ? [types arrayByAddingObject:CalmOSWebCustomData] : types;
}

- (NSPasteboardWritingOptions)writingOptionsForType:(NSPasteboardType)type pasteboard:(NSPasteboard *)pasteboard {
  return [type isEqualToString:CalmOSWebCustomData] ? 0 : [super writingOptionsForType:type pasteboard:pasteboard];
}

- (id)pasteboardPropertyListForType:(NSPasteboardType)type {
  return [type isEqualToString:CalmOSWebCustomData] ? self.mark : [super pasteboardPropertyListForType:type];
}

@end

/** A promise has to say file or folder; anything macOS has no type for is plain data. */
static NSString *typeOf(NSString *name, BOOL dir) {
  if (dir) return UTTypeFolder.identifier;
  UTType *type = name.pathExtension.length ? [UTType typeWithFilenameExtension:name.pathExtension conformingToType:UTTypeData] : nil;
  return (type ?: UTTypeData).identifier;
}

NSArray<NSFilePromiseProvider *> *CalmOSPromises(NSArray<NSDictionary *> *items, NSData *mark, CalmOSWrite write) {
  NSMutableArray *providers = [NSMutableArray arrayWithCapacity:items.count];
  [items enumerateObjectsUsingBlock:^(NSDictionary *item, NSUInteger i, BOOL *stop) {
    CalmOSPromise *promise = [CalmOSPromise new];
    promise.index = i;
    promise.name = item[@"name"];
    promise.write = write;
    CalmOSProvider *provider = [[CalmOSProvider alloc] initWithFileType:typeOf(promise.name, [item[@"dir"] boolValue]) delegate:promise];
    // The provider holds its delegate weakly.
    provider.userInfo = promise;
    if (i == 0) provider.mark = mark;
    [providers addObject:provider];
  }];
  return providers;
}
