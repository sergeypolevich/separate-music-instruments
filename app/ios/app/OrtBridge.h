#import <Foundation/Foundation.h>
#import <Shared/Shared.h>

@interface OrtBridge : NSObject <SharedNativeRuntime>
@property(atomic, copy) NSString *lastError;
@end
