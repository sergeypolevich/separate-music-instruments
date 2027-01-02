// JNI entry points of audiostems.audio.NativeAudio (a Kotlin object: each call gets the object as `self`).
#include <jni.h>

#include <string>
#include <vector>

#include "einspila_audio.h"

namespace {
ea_player *player(jlong handle) { return reinterpret_cast<ea_player *>(handle); }

// A Java string as real UTF-8 (GetStringUTFChars gives «modified UTF-8», which writes an emoji as two 3-byte halves).
std::string utf8(JNIEnv *env, jstring text) {
    const jchar *units = env->GetStringChars(text, nullptr);
    jsize count = env->GetStringLength(text);
    std::string out;
    for (jsize i = 0; i < count; i++) {
        unsigned code = units[i];
        if (code >= 0xD800 && code < 0xDC00 && i + 1 < count && units[i + 1] >= 0xDC00 && units[i + 1] < 0xE000)
            code = 0x10000 + ((code - 0xD800) << 10) + (units[++i] - 0xDC00);
        if (code < 0x80) out += (char)code;
        else if (code < 0x800) { out += (char)(0xC0 | code >> 6); out += (char)(0x80 | (code & 0x3F)); }
        else if (code < 0x10000) { out += (char)(0xE0 | code >> 12); out += (char)(0x80 | (code >> 6 & 0x3F)); out += (char)(0x80 | (code & 0x3F)); }
        else { out += (char)(0xF0 | code >> 18); out += (char)(0x80 | (code >> 12 & 0x3F)); out += (char)(0x80 | (code >> 6 & 0x3F)); out += (char)(0x80 | (code & 0x3F)); }
    }
    env->ReleaseStringChars(text, units);
    return out;
}
}

extern "C" {

JNIEXPORT jlong JNICALL Java_audiostems_audio_NativeAudio_open(JNIEnv *env, jobject, jobjectArray paths) {
    jsize count = env->GetArrayLength(paths);
    std::vector<std::string> names(count);
    for (jsize i = 0; i < count; i++) {
        auto text = (jstring)env->GetObjectArrayElement(paths, i);
        names[i] = utf8(env, text);
        env->DeleteLocalRef(text);
    }
    std::vector<const char *> pointers;
    for (auto &name : names) pointers.push_back(name.c_str());
    char error[512] = {0};
    ea_player *opened = ea_open(pointers.data(), (int)count, error, sizeof error);
    if (!opened) {
        env->ThrowNew(env->FindClass("java/io/IOException"), error);
        return 0;
    }
    return reinterpret_cast<jlong>(opened);
}

JNIEXPORT void JNICALL Java_audiostems_audio_NativeAudio_close(JNIEnv *, jobject, jlong h) { ea_close(player(h)); }
JNIEXPORT void JNICALL Java_audiostems_audio_NativeAudio_play(JNIEnv *, jobject, jlong h) { ea_play(player(h)); }
JNIEXPORT void JNICALL Java_audiostems_audio_NativeAudio_pause(JNIEnv *, jobject, jlong h) { ea_pause(player(h)); }
JNIEXPORT void JNICALL Java_audiostems_audio_NativeAudio_seek(JNIEnv *, jobject, jlong h, jdouble s) { ea_seek(player(h), s); }
JNIEXPORT void JNICALL Java_audiostems_audio_NativeAudio_setRate(JNIEnv *, jobject, jlong h, jdouble r) { ea_set_rate(player(h), r); }
JNIEXPORT void JNICALL Java_audiostems_audio_NativeAudio_setGain(JNIEnv *, jobject, jlong h, jint i, jfloat g) { ea_set_gain(player(h), i, g); }
JNIEXPORT jdouble JNICALL Java_audiostems_audio_NativeAudio_position(JNIEnv *, jobject, jlong h) { return ea_position(player(h)); }
JNIEXPORT jdouble JNICALL Java_audiostems_audio_NativeAudio_duration(JNIEnv *, jobject, jlong h) { return ea_duration(player(h)); }
JNIEXPORT jdouble JNICALL Java_audiostems_audio_NativeAudio_outputLatency(JNIEnv *, jobject, jlong h) { return ea_output_latency(player(h)); }

JNIEXPORT void JNICALL Java_audiostems_audio_NativeAudio_setLoop(JNIEnv *, jobject, jlong h, jdouble a, jdouble b) { ea_set_loop(player(h), a, b); }
JNIEXPORT void JNICALL Java_audiostems_audio_NativeAudio_setClickGain(JNIEnv *, jobject, jlong h, jfloat g) { ea_set_click_gain(player(h), g); }

JNIEXPORT void JNICALL Java_audiostems_audio_NativeAudio_setBeats(JNIEnv *env, jobject, jlong h, jdoubleArray beats) {
    jsize count = env->GetArrayLength(beats);
    std::vector<double> values((size_t)count);
    env->GetDoubleArrayRegion(beats, 0, count, values.data());
    ea_set_beats(player(h), values.data(), (int)count);
}

JNIEXPORT void JNICALL Java_audiostems_audio_NativeAudio_countIn(JNIEnv *env, jobject, jlong h, jdoubleArray clicks, jdouble start) {
    jsize count = env->GetArrayLength(clicks);
    std::vector<double> values((size_t)count);
    env->GetDoubleArrayRegion(clicks, 0, count, values.data());
    ea_count_in(player(h), values.data(), (int)count, start);
}

JNIEXPORT void JNICALL Java_audiostems_audio_NativeAudio_setEq(JNIEnv *env, jobject, jlong h, jint stem, jfloatArray bands) {
    jsize count = env->GetArrayLength(bands);
    std::vector<float> values((size_t)count);
    env->GetFloatArrayRegion(bands, 0, count, values.data());
    ea_set_eq(player(h), stem, values.data(), (int)(count / 4));
}

JNIEXPORT jfloatArray JNICALL Java_audiostems_audio_NativeAudio_peaks(JNIEnv *env, jobject, jstring path, jint points) {
    std::vector<float> peaks((size_t)points);
    int count = ea_peaks(utf8(env, path).c_str(), points, peaks.data());
    if (count < 0) return nullptr;
    jfloatArray result = env->NewFloatArray(count);
    env->SetFloatArrayRegion(result, 0, count, peaks.data());
    return result;
}
}
