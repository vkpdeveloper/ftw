// Files a drag promises: AppKit says where each goes once it is dropped, and
// the owner writes it there. Kept apart from the drag and from Node so that
// test_promises.m can drop them without a pointer.
#import <AppKit/AppKit.h>
#import <UniformTypeIdentifiers/UniformTypeIdentifiers.h>

NS_ASSUME_NONNULL_BEGIN

/** Item [index] is wanted at [path]. [done] may be called from any thread, once. */
typedef void (^CalmOSWrite)(NSUInteger index, NSString *path, void (^done)(BOOL ok));

/** Chromium's type for what a page puts on its own drags. */
extern NSPasteboardType const CalmOSWebCustomData;

/**
 * One provider for each of [items], {"name": NSString, "dir": NSNumber}. The
 * first one also carries [mark], as a page's own drag data, for CalmOS's page
 * to know the drag by. Each keeps what it needs alive for as long as the
 * pasteboard keeps the provider.
 */
NSArray<NSFilePromiseProvider *> *CalmOSPromises(NSArray<NSDictionary *> *items, NSData *mark, CalmOSWrite write);

NS_ASSUME_NONNULL_END
