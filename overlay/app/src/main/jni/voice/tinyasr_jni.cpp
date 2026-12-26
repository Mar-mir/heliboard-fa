// SPDX-License-Identifier: GPL-3.0-only
// JNI bridge between HeliBoard FA (Kotlin) and the tinyasr C API (Rust static library).
// The tinyasr header is copied next to this file by the build workflow.
#include <jni.h>
#include <android/log.h>
#include <sched.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>

#include "tinyasr.h"

#define LOG_TAG "TinyAsrJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

// Pin the calling thread to the big CPU cores, as recommended by tinyasr.h.
// Returns the number of big cores (0 = unknown, nothing pinned).
int pinToBigCores() {
    int cap[CPU_SETSIZE];
    int n = 0, max = 0, big = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE* f = fopen(path, "r");
        if (f == nullptr) break;
        if (fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
        fclose(f);
        if (cap[n] > max) max = cap[n];
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++) {
        if (max > 0 && cap[i] * 10 >= max * 9) {
            CPU_SET(i, &set);
            big++;
        }
    }
    if (big > 0) sched_setaffinity(0, sizeof set, &set);
    return big;
}

std::string jstringToStd(JNIEnv* env, jstring s) {
    if (s == nullptr) return {};
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars != nullptr ? chars : "");
    if (chars != nullptr) env->ReleaseStringUTFChars(s, chars);
    return out;
}

jstring stdToJstring(JNIEnv* env, const char* s) {
    return env->NewStringUTF(s != nullptr ? s : "");
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_helium314_keyboard_latin_voice_TinyAsrNative_nativeLoad(JNIEnv* env, jobject /*thiz*/,
                                                              jstring asrPath, jstring vadPath,
                                                              jobjectArray errorOut) {
    std::string asr = jstringToStd(env, asrPath);
    std::string vad = jstringToStd(env, vadPath);
    char err[512] = {0};
    tinyasr_models* models = tinyasr_load_file(asr.c_str(), vad.c_str(), err, sizeof err);
    if (models == nullptr) {
        LOGE("tinyasr_load_file failed: %s", err);
        if (errorOut != nullptr && env->GetArrayLength(errorOut) > 0) {
            env->SetObjectArrayElement(errorOut, 0, stdToJstring(env, err));
        }
        return 0;
    }
    int big = pinToBigCores();
    tinyasr_set_threads(models, big > 0 ? static_cast<uint32_t>(big) : 1);
    LOGI("tinyasr loaded, version %u, languages %u, big cores %d",
         tinyasr_version(), tinyasr_lang_count(models), big);
    return reinterpret_cast<jlong>(models);
}

JNIEXPORT void JNICALL
Java_helium314_keyboard_latin_voice_TinyAsrNative_nativeFreeModels(JNIEnv* /*env*/, jobject /*thiz*/,
                                                                    jlong modelsPtr) {
    tinyasr_free(reinterpret_cast<tinyasr_models*>(modelsPtr));
}

JNIEXPORT jlong JNICALL
Java_helium314_keyboard_latin_voice_TinyAsrNative_nativeSessionNew(JNIEnv* env, jobject /*thiz*/,
                                                                    jlong modelsPtr, jstring lang,
                                                                    jobjectArray errorOut) {
    std::string language = jstringToStd(env, lang);
    pinToBigCores();  // sessions run on this thread; tinyasr's extra threads inherit its affinity
    char err[512] = {0};
    tinyasr_session* session = tinyasr_session_new(
            reinterpret_cast<const tinyasr_models*>(modelsPtr), language.c_str(),
            nullptr /* clock */, 8 /* beam: wider for accuracy */, 0 /* low_cpu */, err, sizeof err);
    if (session == nullptr) {
        LOGE("tinyasr_session_new(%s) failed: %s", language.c_str(), err);
        if (errorOut != nullptr && env->GetArrayLength(errorOut) > 0) {
            env->SetObjectArrayElement(errorOut, 0, stdToJstring(env, err));
        }
        return 0;
    }
    return reinterpret_cast<jlong>(session);
}

JNIEXPORT jstring JNICALL
Java_helium314_keyboard_latin_voice_TinyAsrNative_nativeSessionPush(JNIEnv* env, jobject /*thiz*/,
                                                                     jlong sessionPtr,
                                                                     jfloatArray pcm) {
    jsize len = env->GetArrayLength(pcm);
    jfloat* data = env->GetFloatArrayElements(pcm, nullptr);
    const char* json = tinyasr_session_push(reinterpret_cast<tinyasr_session*>(sessionPtr),
                                            data, static_cast<size_t>(len));
    jstring result = stdToJstring(env, json);
    env->ReleaseFloatArrayElements(pcm, data, JNI_ABORT);
    return result;
}

JNIEXPORT jstring JNICALL
Java_helium314_keyboard_latin_voice_TinyAsrNative_nativeSessionFinish(JNIEnv* env, jobject /*thiz*/,
                                                                       jlong sessionPtr) {
    const char* json = tinyasr_session_finish(reinterpret_cast<tinyasr_session*>(sessionPtr));
    return stdToJstring(env, json);
}

JNIEXPORT void JNICALL
Java_helium314_keyboard_latin_voice_TinyAsrNative_nativeSessionFree(JNIEnv* /*env*/, jobject /*thiz*/,
                                                                     jlong sessionPtr) {
    tinyasr_session_free(reinterpret_cast<tinyasr_session*>(sessionPtr));
}

}  // extern "C"
