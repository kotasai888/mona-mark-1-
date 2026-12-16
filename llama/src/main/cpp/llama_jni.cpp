// JNI bridge between Kotlin and llama.cpp: loads a GGUF model and generates chat replies on the phone.
#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"

#define TAG "VaaniLlama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

static llama_model *g_model = nullptr;
static std::mutex g_mu;
static std::atomic<bool> g_abort(false);
static bool g_backend_ready = false;

static std::string bytes_to_string(JNIEnv *env, jbyteArray arr) {
    if (!arr) return "";
    jsize n = env->GetArrayLength(arr);
    std::string s(static_cast<size_t>(n), '\0');
    if (n > 0) env->GetByteArrayRegion(arr, 0, n, reinterpret_cast<jbyte *>(&s[0]));
    return s;
}

static jbyteArray string_to_bytes(JNIEnv *env, const std::string &s) {
    jbyteArray out = env->NewByteArray(static_cast<jsize>(s.size()));
    if (!s.empty()) env->SetByteArrayRegion(out, 0, static_cast<jsize>(s.size()), reinterpret_cast<const jbyte *>(s.data()));
    return out;
}

// Fallback formatting if the model has no known chat template.
static std::string chatml(const std::vector<std::string> &roles, const std::vector<std::string> &contents) {
    std::string p;
    for (size_t i = 0; i < roles.size(); i++) {
        p += "<|im_start|>" + roles[i] + "\n" + contents[i] + "<|im_end|>\n";
    }
    p += "<|im_start|>assistant\n";
    return p;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_vaani_llama_Llama_nativeLoad(JNIEnv *env, jobject, jstring jpath) {
    std::lock_guard<std::mutex> lock(g_mu);
    if (!g_backend_ready) { llama_backend_init(); g_backend_ready = true; }
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.use_mmap = true;
    g_model = llama_model_load_from_file(path, mp);
    LOGI("load %s -> %s", path, g_model ? "ok" : "FAILED");
    env->ReleaseStringUTFChars(jpath, path);
    return g_model != nullptr;
}

extern "C" JNIEXPORT void JNICALL
Java_com_vaani_llama_Llama_nativeUnload(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_mu);
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
}

extern "C" JNIEXPORT void JNICALL
Java_com_vaani_llama_Llama_nativeAbort(JNIEnv *, jobject) {
    g_abort = true;
}

/**
 * roles/contents: the chat (system, user, assistant...) as UTF-8 byte arrays.
 * callback.onToken(byte[]) receives each new piece of text; return false to stop.
 * Returns the full reply as UTF-8 bytes.
 */
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_vaani_llama_Llama_nativeGenerate(JNIEnv *env, jobject, jobjectArray jroles, jobjectArray jcontents,
                                          jint n_ctx, jint n_threads, jint max_tokens, jfloat temperature,
                                          jobject callback) {
    std::lock_guard<std::mutex> lock(g_mu);
    g_abort = false;
    if (!g_model) return string_to_bytes(env, "");

    // ---- collect the messages
    jsize n_msg = env->GetArrayLength(jroles);
    std::vector<std::string> roles, contents;
    roles.reserve(n_msg);
    contents.reserve(n_msg);
    for (jsize i = 0; i < n_msg; i++) {
        auto r = (jbyteArray) env->GetObjectArrayElement(jroles, i);
        auto c = (jbyteArray) env->GetObjectArrayElement(jcontents, i);
        roles.push_back(bytes_to_string(env, r));
        contents.push_back(bytes_to_string(env, c));
        env->DeleteLocalRef(r);
        env->DeleteLocalRef(c);
    }
    std::vector<llama_chat_message> msgs;
    for (size_t i = 0; i < roles.size(); i++) msgs.push_back({roles[i].c_str(), contents[i].c_str()});

    // ---- apply the model's own chat template
    const char *tmpl = llama_model_chat_template(g_model, nullptr);
    std::string prompt;
    if (tmpl) {
        std::vector<char> buf(16384);
        int len = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), (int32_t) buf.size());
        if (len > (int) buf.size()) {
            buf.resize(len + 1);
            len = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), (int32_t) buf.size());
        }
        if (len > 0) prompt.assign(buf.data(), len);
    }
    if (prompt.empty()) prompt = chatml(roles, contents);

    // ---- context
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) n_ctx;
    cp.n_batch = 512;
    cp.n_ubatch = 512;
    cp.n_threads = n_threads;
    cp.n_threads_batch = n_threads;
    llama_context *ctx = llama_init_from_model(g_model, cp);
    if (!ctx) { LOGE("context failed"); return string_to_bytes(env, ""); }
    const llama_vocab *vocab = llama_model_get_vocab(g_model);

    // ---- tokenize
    int n_tok = -llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), nullptr, 0, true, true);
    std::vector<llama_token> toks(std::max(n_tok, 1));
    n_tok = llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), toks.data(), (int32_t) toks.size(), true, true);
    if (n_tok < 0) { llama_free(ctx); return string_to_bytes(env, ""); }
    toks.resize(n_tok);
    int room = n_ctx - max_tokens - 8;
    if ((int) toks.size() > room && room > 64) {
        // too long: keep the first token (BOS) and the most recent part
        std::vector<llama_token> cut;
        cut.push_back(toks[0]);
        cut.insert(cut.end(), toks.end() - (room - 1), toks.end());
        toks.swap(cut);
    }

    // ---- read the prompt
    for (size_t i = 0; i < toks.size(); i += 512) {
        int cnt = (int) std::min<size_t>(512, toks.size() - i);
        llama_batch b = llama_batch_get_one(toks.data() + i, cnt);
        if (llama_decode(ctx, b) != 0) { LOGE("prompt decode failed"); llama_free(ctx); return string_to_bytes(env, ""); }
        if (g_abort) { llama_free(ctx); return string_to_bytes(env, ""); }
    }

    // ---- sampler
    llama_sampler *smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(64, 1.1f, 0.0f, 0.0f));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.95f, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    jmethodID on_token = nullptr;
    if (callback) {
        jclass cls = env->GetObjectClass(callback);
        on_token = env->GetMethodID(cls, "onToken", "([B)Z");
        env->DeleteLocalRef(cls);
    }

    // ---- generate
    std::string out;
    for (int i = 0; i < max_tokens && !g_abort; i++) {
        llama_token tok = llama_sampler_sample(smpl, ctx, -1);
        if (llama_vocab_is_eog(vocab, tok)) break;
        char piece[256];
        int len = llama_token_to_piece(vocab, tok, piece, sizeof(piece), 0, false);
        if (len > 0) {
            std::string p(piece, len);
            out += p;
            if (on_token) {
                jbyteArray jb = string_to_bytes(env, p);
                jboolean go = env->CallBooleanMethod(callback, on_token, jb);
                env->DeleteLocalRef(jb);
                if (env->ExceptionCheck()) { env->ExceptionClear(); break; }
                if (!go) break;
            }
        }
        llama_batch b = llama_batch_get_one(&tok, 1);
        if (llama_decode(ctx, b) != 0) break;
    }

    llama_sampler_free(smpl);
    llama_free(ctx);
    return string_to_bytes(env, out);
}
