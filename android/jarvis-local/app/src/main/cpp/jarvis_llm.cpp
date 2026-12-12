// JNI bridge between the Jarvis app and llama.cpp.
//
// One conversation lives in one llama_context (sequence 0). The history is
// append-only: Kotlin appends formatted chat text, then asks for a reply that
// is decoded into the same context. Resetting the conversation restores a
// snapshot taken right after the system prompt, so the long fixed prefix is
// processed only once (this also works for hybrid/recurrent models such as
// Qwen3.5, which cannot drop part of their memory).

#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

#include "ggml-backend.h"
#include "llama.h"

#ifdef __ANDROID__
#include <android/log.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "JarvisLLM", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "JarvisLLM", __VA_ARGS__)
#else
#include <cstdio>
#define LOGI(...) ((void) 0)
#define LOGE(...) (fprintf(stderr, __VA_ARGS__), fputc('\n', stderr))
#endif

namespace {

struct Engine {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    const llama_vocab *vocab = nullptr;
    llama_batch_ext *batch = nullptr;
    std::vector<uint8_t> snapshot;
    bool has_snapshot = false;
    std::atomic<bool> abort{false};
};

bool abort_cb(void *data) {
    return static_cast<Engine *>(data)->abort.load();
}

llama_pos used(Engine *e) {
    return llama_memory_seq_pos_max(llama_get_memory(e->ctx), 0) + 1;
}

// Decode tokens at the end of the conversation, in chunks of n_batch.
// Returns 0 on success, otherwise the llama_process error code.
int decode(Engine *e, const llama_token *tokens, int n) {
    const int n_batch = (int) llama_n_batch(e->ctx);
    for (int start = 0; start < n; start += n_batch) {
        const int count = std::min(n_batch, n - start);
        const llama_pos pos0 = used(e);
        llama_batch_ext_clear(e->batch);
        for (int i = 0; i < count; ++i) {
            const int32_t idx = llama_batch_ext_add_token(e->batch, 0, tokens[start + i]);
            if (idx < 0) return -100 + idx;
            const llama_pos pos = pos0 + i;
            llama_batch_ext_set_pos(e->batch, idx, &pos);
        }
        // Logits only for the very last token of the whole append.
        if (start + count == n) llama_batch_ext_set_output_logits(e->batch, count - 1, true);
        const int ret = llama_process(e->ctx, LLAMA_PROCESS_TYPE_DECODE, e->batch);
        if (ret != 0) return ret;
    }
    return 0;
}

std::vector<llama_token> tokenize(Engine *e, const std::string &text, bool add_special) {
    int n = -llama_tokenize(e->vocab, text.data(), (int32_t) text.size(), nullptr, 0, add_special, true);
    if (n <= 0) return {};
    std::vector<llama_token> out(n);
    n = llama_tokenize(e->vocab, text.data(), (int32_t) text.size(), out.data(), n, add_special, true);
    if (n < 0) return {};
    out.resize(n);
    return out;
}

std::string piece(Engine *e, llama_token t) {
    char buf[256];
    int n = llama_token_to_piece(e->vocab, t, buf, sizeof(buf), 0, false);
    if (n < 0) {
        std::string big(-n, '\0');
        n = llama_token_to_piece(e->vocab, t, big.data(), (int32_t) big.size(), 0, false);
        return n > 0 ? big.substr(0, n) : std::string();
    }
    return std::string(buf, n);
}

std::string jstr(JNIEnv *env, jstring s) {
    if (s == nullptr) return {};
    // Real UTF-8 (GetStringUTFChars gives "modified UTF-8", wrong for emoji).
    jclass string_class = env->FindClass("java/lang/String");
    jmethodID get_bytes = env->GetMethodID(string_class, "getBytes", "(Ljava/lang/String;)[B");
    jstring utf8 = env->NewStringUTF("UTF-8");
    auto bytes = (jbyteArray) env->CallObjectMethod(s, get_bytes, utf8);
    const jsize n = env->GetArrayLength(bytes);
    std::string out(n, '\0');
    env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte *>(out.data()));
    env->DeleteLocalRef(bytes);
    env->DeleteLocalRef(utf8);
    env->DeleteLocalRef(string_class);
    return out;
}

jbyteArray jbytes(JNIEnv *env, const std::string &s) {
    jbyteArray out = env->NewByteArray((jsize) s.size());
    env->SetByteArrayRegion(out, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    return out;
}

Engine *engine(jlong handle) { return reinterpret_cast<Engine *>(handle); }

}  // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_com_openjarvis_jarvis_llm_LlamaNative_init(JNIEnv *env, jobject, jstring native_lib_dir, jboolean safe) {
    llama_log_set([](enum ggml_log_level level, const char *text, void *) {
        if (level >= GGML_LOG_LEVEL_ERROR) LOGE("%s", text);
    }, nullptr);
    const std::string dir = jstr(env, native_lib_dir);
    if (dir.empty()) {
        ggml_backend_load_all();
    } else if (safe && ggml_backend_load((dir + "/libggml-cpu-android_armv8.0_1.so").c_str()) != nullptr) {
        // Safe mode (after a crash): the most basic ARM code, which every 64-bit phone runs.
    } else {
        ggml_backend_load_all_from_path(dir.c_str());
    }
    llama_backend_init();
}

JNIEXPORT jlong JNICALL
Java_com_openjarvis_jarvis_llm_LlamaNative_load(JNIEnv *env, jobject, jstring jpath, jint n_ctx, jint n_threads) {
    const std::string path = jstr(env, jpath);
    auto *e = new Engine();
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    // No progress dots on stderr while loading.
    mp.progress_callback = [](float, void *) { return true; };
    mp.progress_callback_user_data = nullptr;
    e->model = llama_model_load_from_file(path.c_str(), mp);
    if (e->model == nullptr) {
        LOGE("could not load model %s", path.c_str());
        delete e;
        return 0;
    }
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) n_ctx;
    // 64 tokens per step: the work buffer is ~60 MB instead of ~250 MB (Qwen3.5 has a big vocabulary),
    // which matters on 4 GB phones; reading the prompt gets only slightly slower.
    cp.n_batch = 64;
    cp.n_ubatch = 64;
    cp.n_threads = n_threads;
    cp.n_threads_batch = n_threads;
    cp.abort_callback = abort_cb;
    cp.abort_callback_data = e;
    cp.no_perf = true;
    e->ctx = llama_init_from_model(e->model, cp);
    if (e->ctx == nullptr) {
        LOGE("could not create context");
        llama_model_free(e->model);
        delete e;
        return 0;
    }
    e->vocab = llama_model_get_vocab(e->model);
    e->batch = llama_batch_ext_init(e->ctx);
    return reinterpret_cast<jlong>(e);
}

JNIEXPORT void JNICALL
Java_com_openjarvis_jarvis_llm_LlamaNative_free(JNIEnv *, jobject, jlong handle) {
    Engine *e = engine(handle);
    if (e == nullptr) return;
    if (e->batch) llama_batch_ext_free(e->batch);
    if (e->ctx) llama_free(e->ctx);
    if (e->model) llama_model_free(e->model);
    delete e;
}

// Appends chat text (special tokens such as <|im_start|> are parsed).
// Returns the number of tokens now in the context, or a negative error:
// -1 tokenize failed, -2 context full, -3 decode failed/aborted.
JNIEXPORT jint JNICALL
Java_com_openjarvis_jarvis_llm_LlamaNative_append(JNIEnv *env, jobject, jlong handle, jstring jtext) {
    Engine *e = engine(handle);
    e->abort = false;
    const bool first = used(e) == 0;
    const std::vector<llama_token> tokens = tokenize(e, jstr(env, jtext), first);
    if (tokens.empty()) return -1;
    if (used(e) + (int) tokens.size() + 8 > (int) llama_n_ctx(e->ctx)) return -2;
    if (decode(e, tokens.data(), (int) tokens.size()) != 0) return -3;
    return used(e);
}

// Generates a reply after the text appended so far. The reply tokens stay in
// the context (the caller appends the end-of-turn marker afterwards).
// grammar: GBNF with root "root", or empty for free text.
// Returns the UTF-8 bytes of the reply (empty on error).
JNIEXPORT jbyteArray JNICALL
Java_com_openjarvis_jarvis_llm_LlamaNative_generate(JNIEnv *env, jobject, jlong handle, jstring jgrammar,
                                                   jint max_tokens, jfloat temperature, jint seed) {
    Engine *e = engine(handle);
    e->abort = false;
    const std::string grammar_text = jstr(env, jgrammar);

    llama_sampler *grammar = nullptr;
    if (!grammar_text.empty()) {
        grammar = llama_sampler_init_grammar(e->vocab, grammar_text.c_str(), "root");
        if (grammar == nullptr) {
            LOGE("invalid grammar");
            return jbytes(env, "");
        }
    }
    llama_sampler *chain = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(chain, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(chain, llama_sampler_init_top_p(0.9f, 1));
    llama_sampler_chain_add(chain, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(chain, llama_sampler_init_dist((uint32_t) seed));

    const int n_vocab = llama_vocab_n_tokens(e->vocab);
    std::vector<llama_token_data> cur(n_vocab);
    std::string out;

    for (int i = 0; i < max_tokens && !e->abort; ++i) {
        if (used(e) + 2 > (int) llama_n_ctx(e->ctx)) break;
        const float *logits = llama_get_logits_ith(e->ctx, -1);
        if (logits == nullptr) break;

        auto fill = [&]() {
            for (llama_token t = 0; t < n_vocab; ++t) cur[t] = llama_token_data{t, logits[t], 0.0f};
            return llama_token_data_array{cur.data(), cur.size(), -1, false};
        };

        // Fast path: sample freely, then check the token against the grammar.
        llama_token_data_array arr = fill();
        llama_sampler_apply(chain, &arr);
        llama_token tok = arr.data[arr.selected].id;
        if (grammar != nullptr) {
            llama_token_data one{tok, 1.0f, 0.0f};
            llama_token_data_array check{&one, 1, -1, false};
            llama_sampler_apply(grammar, &check);
            if (std::isinf(check.data[0].logit)) {
                // Rejected: constrain the full distribution, then sample again.
                arr = fill();
                llama_sampler_apply(grammar, &arr);
                llama_sampler_apply(chain, &arr);
                tok = arr.data[arr.selected].id;
            }
        }
        if (llama_vocab_is_eog(e->vocab, tok)) break;
        if (grammar != nullptr) llama_sampler_accept(grammar, tok);
        llama_sampler_accept(chain, tok);
        out += piece(e, tok);
        if (decode(e, &tok, 1) != 0) break;
    }
    if (grammar != nullptr) llama_sampler_free(grammar);
    llama_sampler_free(chain);
    return jbytes(env, out);
}

JNIEXPORT void JNICALL
Java_com_openjarvis_jarvis_llm_LlamaNative_stop(JNIEnv *, jobject, jlong handle) {
    if (handle != 0) engine(handle)->abort = true;
}

JNIEXPORT jint JNICALL
Java_com_openjarvis_jarvis_llm_LlamaNative_used(JNIEnv *, jobject, jlong handle) {
    return used(engine(handle));
}

JNIEXPORT jint JNICALL
Java_com_openjarvis_jarvis_llm_LlamaNative_size(JNIEnv *, jobject, jlong handle) {
    return (jint) llama_n_ctx(engine(handle)->ctx);
}

// Remembers the current state (call after the system prompt).
JNIEXPORT jboolean JNICALL
Java_com_openjarvis_jarvis_llm_LlamaNative_saveSnapshot(JNIEnv *, jobject, jlong handle) {
    Engine *e = engine(handle);
    const size_t size = llama_state_seq_get_size(e->ctx, 0);
    e->snapshot.resize(size);
    const size_t written = llama_state_seq_get_data(e->ctx, e->snapshot.data(), size, 0);
    e->has_snapshot = written > 0;
    return e->has_snapshot ? JNI_TRUE : JNI_FALSE;
}

// Goes back to the snapshot (or to an empty context when there is none).
JNIEXPORT jboolean JNICALL
Java_com_openjarvis_jarvis_llm_LlamaNative_restoreSnapshot(JNIEnv *, jobject, jlong handle) {
    Engine *e = engine(handle);
    llama_memory_clear(llama_get_memory(e->ctx), true);
    if (!e->has_snapshot) return JNI_TRUE;
    const size_t read = llama_state_seq_set_data(e->ctx, e->snapshot.data(), e->snapshot.size(), 0);
    return read > 0 ? JNI_TRUE : JNI_FALSE;
}

// The snapshot as bytes, to keep it in a file between app starts.
JNIEXPORT jbyteArray JNICALL
Java_com_openjarvis_jarvis_llm_LlamaNative_snapshotBytes(JNIEnv *env, jobject, jlong handle) {
    Engine *e = engine(handle);
    if (!e->has_snapshot) return env->NewByteArray(0);
    jbyteArray out = env->NewByteArray((jsize) e->snapshot.size());
    env->SetByteArrayRegion(out, 0, (jsize) e->snapshot.size(), reinterpret_cast<const jbyte *>(e->snapshot.data()));
    return out;
}

// Loads a snapshot saved by snapshotBytes and goes to it.
JNIEXPORT jboolean JNICALL
Java_com_openjarvis_jarvis_llm_LlamaNative_loadSnapshot(JNIEnv *env, jobject, jlong handle, jbyteArray data) {
    Engine *e = engine(handle);
    const jsize n = env->GetArrayLength(data);
    if (n <= 0) return JNI_FALSE;
    e->snapshot.resize((size_t) n);
    env->GetByteArrayRegion(data, 0, n, reinterpret_cast<jbyte *>(e->snapshot.data()));
    llama_memory_clear(llama_get_memory(e->ctx), true);
    const size_t read = llama_state_seq_set_data(e->ctx, e->snapshot.data(), e->snapshot.size(), 0);
    e->has_snapshot = read > 0;
    if (!e->has_snapshot) llama_memory_clear(llama_get_memory(e->ctx), true);
    return e->has_snapshot ? JNI_TRUE : JNI_FALSE;
}

}  // extern "C"
