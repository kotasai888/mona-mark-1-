// JNI bridge to whisper.cpp: turns 16 kHz speech into Telugu / English / Tenglish text, on the phone.
#include <jni.h>
#include <android/log.h>

#include <mutex>
#include <string>

#include "whisper.h"

#define TAG "VaaniWhisper"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

static whisper_context *g_ctx = nullptr;
static std::mutex g_mu;

static jbyteArray to_bytes(JNIEnv *env, const std::string &s) {
    jbyteArray out = env->NewByteArray(static_cast<jsize>(s.size()));
    if (!s.empty()) env->SetByteArrayRegion(out, 0, static_cast<jsize>(s.size()), reinterpret_cast<const jbyte *>(s.data()));
    return out;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_vaani_whisper_Whisper_nativeLoad(JNIEnv *env, jobject, jstring jpath) {
    std::lock_guard<std::mutex> lock(g_mu);
    if (g_ctx) { whisper_free(g_ctx); g_ctx = nullptr; }
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    g_ctx = whisper_init_from_file_with_params(path, cp);
    LOGI("load %s -> %s", path, g_ctx ? "ok" : "FAILED");
    env->ReleaseStringUTFChars(jpath, path);
    return g_ctx != nullptr;
}

extern "C" JNIEXPORT void JNICALL
Java_com_vaani_whisper_Whisper_nativeUnload(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_mu);
    if (g_ctx) { whisper_free(g_ctx); g_ctx = nullptr; }
}

/** Returns UTF-8 bytes of "<lang>\n<text>". lang is "auto", "te" or "en". */
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_vaani_whisper_Whisper_nativeTranscribe(JNIEnv *env, jobject, jfloatArray jpcm, jstring jlang,
                                                jint n_threads, jbyteArray jprompt) {
    std::lock_guard<std::mutex> lock(g_mu);
    if (!g_ctx) return to_bytes(env, "");

    const char *lang = env->GetStringUTFChars(jlang, nullptr);
    std::string lang_s(lang);
    env->ReleaseStringUTFChars(jlang, lang);

    std::string prompt;
    if (jprompt) {
        jsize n = env->GetArrayLength(jprompt);
        prompt.resize(n);
        if (n > 0) env->GetByteArrayRegion(jprompt, 0, n, reinterpret_cast<jbyte *>(&prompt[0]));
    }

    jsize n = env->GetArrayLength(jpcm);
    jfloat *pcm = env->GetFloatArrayElements(jpcm, nullptr);

    whisper_full_params wp = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    wp.n_threads = n_threads;
    wp.print_progress = false;
    wp.print_realtime = false;
    wp.print_timestamps = false;
    wp.print_special = false;
    wp.translate = false;
    wp.no_context = true;
    wp.single_segment = false;
    wp.suppress_blank = true;
    wp.suppress_nst = true;
    wp.language = lang_s.c_str();
    wp.detect_language = false;
    if (!prompt.empty()) wp.initial_prompt = prompt.c_str();

    int rc = whisper_full(g_ctx, wp, pcm, n);
    env->ReleaseFloatArrayElements(jpcm, pcm, JNI_ABORT);
    if (rc != 0) return to_bytes(env, "");

    std::string text;
    int segs = whisper_full_n_segments(g_ctx);
    for (int i = 0; i < segs; i++) text += whisper_full_get_segment_text(g_ctx, i);
    int id = whisper_full_lang_id(g_ctx);
    const char *ls = id >= 0 ? whisper_lang_str(id) : nullptr;
    std::string res = std::string(ls ? ls : lang_s.c_str()) + "\n" + text;
    return to_bytes(env, res);
}
