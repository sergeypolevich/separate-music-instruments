// ONNX Runtime's C API behind the Kotlin side's NativeRuntime (src/iosMain/kotlin/ai/OnnxRuntime.kt).
#import "OrtBridge.h"
#import <onnxruntime/onnxruntime_c_api.h>

static const OrtApi *ort;
static OrtEnv *environment;
static OrtMemoryInfo *memory;

/// A failed status as text (and freed), or nil.
static NSString *failure(OrtStatus *status) {
    if (!status) return nil;
    NSString *text = [NSString stringWithUTF8String:ort->GetErrorMessage(status)] ?: @"unknown error";
    ort->ReleaseStatus(status);
    return text;
}

static NSString *tensor(SharedNativeTensor *from, OrtValue **value) {
    size_t rank = from.shape.count;
    int64_t shape[rank + 1];
    for (size_t i = 0; i < rank; i++) shape[i] = from.shape[i].longLongValue;
    return failure(ort->CreateTensorWithDataAsOrtValue(memory, (void *)(intptr_t)from.address, (size_t)from.count * sizeof(float),
                                                       shape, rank, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, value));
}

@interface OrtRunResult : NSObject <SharedNativeResult>
@end

@implementation OrtRunResult {
@public
    OrtValue **_values;
    size_t _count;
}

- (int64_t)addressIndex:(int32_t)index {
    void *data = NULL;
    failure(ort->GetTensorMutableData(_values[index], &data));
    return (int64_t)(intptr_t)data;
}

- (int64_t)countIndex:(int32_t)index {
    OrtTensorTypeAndShapeInfo *info = NULL;
    size_t count = 0;
    if (failure(ort->GetTensorTypeAndShape(_values[index], &info))) return 0;
    failure(ort->GetTensorShapeElementCount(info, &count));
    ort->ReleaseTensorTypeAndShapeInfo(info);
    return (int64_t)count;
}

- (void)close {
    for (size_t i = 0; i < _count; i++) ort->ReleaseValue(_values[i]);
    free(_values);
    _values = NULL;
    _count = 0;
}

- (void)dealloc { [self close]; }
@end

@interface OrtNetwork : NSObject <SharedNativeSession>
@end

@implementation OrtNetwork {
@public
    OrtSession *_session;
    OrtValue **_weights; // read in place by the session
    size_t _weightCount;
    OrtBridge *_bridge;
}

- (id<SharedNativeResult>)runInputs:(NSArray<SharedNativeTensor *> *)inputs {
    size_t inputCount = inputs.count, outputCount = 0;
    NSString *error = failure(ort->SessionGetOutputCount(_session, &outputCount));
    OrtAllocator *allocator = NULL;
    if (!error) error = failure(ort->GetAllocatorWithDefaultOptions(&allocator));
    const char *inputNames[inputCount + 1];
    OrtValue *values[inputCount + 1];
    char *outputNames[outputCount + 1];
    memset(values, 0, sizeof(values));
    memset(outputNames, 0, sizeof(outputNames));
    for (size_t i = 0; i < inputCount && !error; i++) {
        inputNames[i] = inputs[i].name.UTF8String;
        error = tensor(inputs[i], &values[i]);
    }
    for (size_t i = 0; i < outputCount && !error; i++) error = failure(ort->SessionGetOutputName(_session, i, allocator, &outputNames[i]));
    OrtRunResult *result = [OrtRunResult new];
    result->_values = calloc(outputCount + 1, sizeof(OrtValue *));
    result->_count = outputCount;
    if (!error) error = failure(ort->Run(_session, NULL, inputNames, (const OrtValue *const *)values, inputCount,
                                         (const char *const *)outputNames, outputCount, result->_values));
    for (size_t i = 0; i < inputCount; i++) if (values[i]) ort->ReleaseValue(values[i]);
    for (size_t i = 0; i < outputCount; i++) if (outputNames[i]) failure(ort->AllocatorFree(allocator, outputNames[i]));
    if (!error) return result;
    _bridge.lastError = error;
    return nil;
}

- (void)close {
    if (_session) ort->ReleaseSession(_session);
    _session = NULL;
    for (size_t i = 0; i < _weightCount; i++) if (_weights[i]) ort->ReleaseValue(_weights[i]);
    free(_weights);
    _weights = NULL;
    _weightCount = 0;
}

- (void)dealloc { [self close]; }
@end

@implementation OrtBridge

- (instancetype)init {
    self = [super init];
    static dispatch_once_t once;
    dispatch_once(&once, ^{
        setenv("ORT_DISABLE_TELEMETRY", "1", 1); // its builds send usage events to Microsoft unless told not to
        ort = OrtGetApiBase()->GetApi(ORT_API_VERSION);
        NSString *error = failure(ort->CreateEnv(ORT_LOGGING_LEVEL_WARNING, "AudioStems", &environment));
        if (!error) error = failure(ort->CreateCpuMemoryInfo(OrtDeviceAllocator, OrtMemTypeDefault, &memory));
        if (error) NSLog(@"ONNX Runtime did not start: %@", error);
    });
    _lastError = @"";
    return self;
}

- (NSString *)error { return self.lastError; }

- (id<SharedNativeSession>)openPath:(NSString *)path model:(int64_t)model size:(int64_t)size arena:(BOOL)arena patterns:(BOOL)patterns
                             config:(NSDictionary<NSString *, NSString *> *)config weights:(NSArray<SharedNativeTensor *> *)weights {
    OrtNetwork *network = [OrtNetwork new];
    network->_bridge = self;
    network->_weights = calloc(weights.count + 1, sizeof(OrtValue *));
    network->_weightCount = weights.count;
    OrtSessionOptions *options = NULL;
    NSString *error = failure(ort->CreateSessionOptions(&options));
    if (!error && !arena) error = failure(ort->DisableCpuMemArena(options));
    if (!error && !patterns) error = failure(ort->DisableMemPattern(options));
    for (NSString *key in config) if (!error) error = failure(ort->AddSessionConfigEntry(options, key.UTF8String, config[key].UTF8String));
    const char **names = calloc(weights.count + 1, sizeof(char *));
    for (size_t i = 0; i < weights.count && !error; i++) {
        names[i] = weights[i].name.UTF8String;
        error = tensor(weights[i], &network->_weights[i]);
    }
    if (!error && weights.count) error = failure(ort->AddExternalInitializers(options, names, (const OrtValue *const *)network->_weights, weights.count));
    if (!error) error = path ? failure(ort->CreateSession(environment, path.fileSystemRepresentation, options, &network->_session))
                             : failure(ort->CreateSessionFromArray(environment, (void *)(intptr_t)model, (size_t)size, options, &network->_session));
    free(names);
    if (options) ort->ReleaseSessionOptions(options);
    if (!error) return network;
    self.lastError = error;
    return nil;
}

@end
