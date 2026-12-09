// JNI bridge for llama.cpp: load a GGUF model, generate grammar-constrained text, cancel, free.
// Generation runs on the caller's thread (Kotlin calls it from Dispatchers.Default / a worker).
#include "jni_util.h"
#include "llama.h"

#include <atomic>
#include <chrono>
#include <cmath>
#include <mutex>
#include <string>
#include <vector>

#ifdef __ANDROID__
#include <android/log.h>
#endif

namespace {

struct Session {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    std::atomic<bool> cancel{false};
    std::mutex busy;
    int64_t loadMs = 0;
};

int64_t nowMs() {
    using namespace std::chrono;
    return duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count();
}

std::once_flag backendOnce;

void quietLog(ggml_log_level level, const char *text, void *) {
#ifdef __ANDROID__
    if (level >= GGML_LOG_LEVEL_WARN) __android_log_print(ANDROID_LOG_WARN, "spillway-llama", "%s", text);
#else
    (void) level; (void) text;
#endif
}

bool abortCb(void *data) { return static_cast<Session *>(data)->cancel.load(); }

std::string piece(const llama_vocab *vocab, llama_token t) {
    char buf[256];
    int n = llama_token_to_piece(vocab, t, buf, sizeof(buf), 0, false);
    if (n < 0) {
        std::string big((size_t) -n, '\0');
        n = llama_token_to_piece(vocab, t, &big[0], (int32_t) big.size(), 0, false);
        return n > 0 ? big.substr(0, (size_t) n) : std::string();
    }
    return std::string(buf, (size_t) n);
}

/**
 * Sampler with an optional grammar kept OUTSIDE the chain. Checking ~150k vocabulary entries against the
 * grammar on every token is slow, so we sample normally first and only run the full grammar pass when the
 * chosen token is rejected (the strategy llama.cpp's common sampler uses). Output is still fully constrained.
 */
struct Sampler {
    llama_sampler *chain = nullptr;
    llama_sampler *grammar = nullptr;
    std::vector<llama_token_data> cand;

    ~Sampler() {
        if (chain) llama_sampler_free(chain);
        if (grammar) llama_sampler_free(grammar);
    }

    llama_token_data_array fill(llama_context *ctx) {
        const float *logits = llama_get_logits_ith(ctx, -1);
        for (size_t i = 0; i < cand.size(); i++) cand[i] = llama_token_data{(llama_token) i, logits[i], 0.0f};
        return llama_token_data_array{cand.data(), cand.size(), -1, false};
    }

    llama_token sample(llama_context *ctx) {
        llama_token_data_array cur = fill(ctx);
        llama_sampler_apply(chain, &cur);
        llama_token id = cur.data[cur.selected].id;
        if (grammar) {
            llama_token_data single{id, 1.0f, 0.0f};
            llama_token_data_array one{&single, 1, -1, false};
            llama_sampler_apply(grammar, &one);
            if (std::isinf(one.data[0].logit) && one.data[0].logit < 0) {
                cur = fill(ctx);
                llama_sampler_apply(grammar, &cur);
                llama_sampler_apply(chain, &cur);
                id = cur.data[cur.selected].id;
            }
            llama_sampler_accept(grammar, id);
        }
        llama_sampler_accept(chain, id);
        return id;
    }
};

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_app_spillway_core_inference_jni_LlamaNative_nativeLoad(JNIEnv *env, jclass, jstring jpath, jint nCtx, jint nThreads) {
    std::call_once(backendOnce, [] { llama_log_set(quietLog, nullptr); llama_backend_init(); });
    const std::string path = spw::utf8(env, jpath);
    const int64_t t0 = nowMs();

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;                  // CPU only: predictable on every phone, no driver-specific crashes
    mp.load_mode = LLAMA_LOAD_MODE_MMAP;  // weights are paged from storage instead of copied into RAM
    llama_model *model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) {
        spw::throwJava(env, "java/io/IOException", "Could not load model (corrupt, unsupported or not enough memory): " + path);
        return 0;
    }
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) nCtx;
    cp.n_batch = 512;
    cp.n_ubatch = 512;
    cp.n_threads = nThreads;
    cp.n_threads_batch = nThreads;
    cp.no_perf = true;
    llama_context *ctx = llama_init_from_model(model, cp);
    if (!ctx) {
        llama_model_free(model);
        spw::throwJava(env, "java/io/IOException", "Model loaded but the context could not be created (not enough memory?)");
        return 0;
    }
    auto *s = new Session();
    s->model = model;
    s->ctx = ctx;
    s->loadMs = nowMs() - t0;
    llama_set_abort_callback(ctx, abortCb, s);
    return reinterpret_cast<jlong>(s);
}

JNIEXPORT jstring JNICALL
Java_app_spillway_core_inference_jni_LlamaNative_nativeDescribe(JNIEnv *env, jclass, jlong h) {
    auto *s = reinterpret_cast<Session *>(h);
    char buf[256] = {0};
    llama_model_desc(s->model, buf, sizeof(buf));
    std::string d = std::string(buf) + " | " + std::to_string(llama_model_size(s->model) / (1024 * 1024)) + " MiB | ctx " +
                    std::to_string(llama_n_ctx(s->ctx)) + " | load " + std::to_string(s->loadMs) + " ms";
    return env->NewStringUTF(d.c_str());
}

/**
 * stats out: [promptTokens, generatedTokens, promptMs, generateMs, stoppedBy(0=eog,1=maxTokens,2=stopString,3=cancelled)]
 */
JNIEXPORT jbyteArray JNICALL
Java_app_spillway_core_inference_jni_LlamaNative_nativeGenerate(JNIEnv *env, jclass, jlong h, jstring jprompt, jint maxTokens,
                                                              jfloat temperature, jstring jgrammar, jint seed,
                                                              jobjectArray jstops, jlongArray statsOut) {
    auto *s = reinterpret_cast<Session *>(h);
    std::lock_guard<std::mutex> lock(s->busy);
    s->cancel = false;
    const llama_vocab *vocab = llama_model_get_vocab(s->model);
    const std::string prompt = spw::utf8(env, jprompt);
    const std::string grammar = spw::utf8(env, jgrammar);
    std::vector<std::string> stops;
    if (jstops) {
        for (jsize i = 0; i < env->GetArrayLength(jstops); i++) {
            auto js = (jstring) env->GetObjectArrayElement(jstops, i);
            stops.push_back(spw::utf8(env, js));
            env->DeleteLocalRef(js);
        }
    }

    // Fresh conversation for every call (one extraction per capture).
    llama_memory_clear(llama_get_memory(s->ctx), true);

    // The prompt already contains the chat template's special tokens → parse_special = true.
    int n = -llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), nullptr, 0, true, true);
    std::vector<llama_token> tokens((size_t) std::max(n, 0));
    if (n <= 0 || llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), tokens.data(), n, true, true) < 0) {
        spw::throwJava(env, "java/lang/IllegalArgumentException", "Prompt could not be tokenised");
        return nullptr;
    }
    const int ctxSize = (int) llama_n_ctx(s->ctx);
    if ((int) tokens.size() + maxTokens > ctxSize) {
        spw::throwJava(env, "java/lang/IllegalArgumentException",
                       "Prompt (" + std::to_string(tokens.size()) + " tokens) + output does not fit the " + std::to_string(ctxSize) + "-token context");
        return nullptr;
    }

    Sampler smp;
    smp.cand.resize((size_t) llama_vocab_n_tokens(vocab));
    if (!grammar.empty()) {
        smp.grammar = llama_sampler_init_grammar(vocab, grammar.c_str(), "root");
        if (!smp.grammar) {
            spw::throwJava(env, "java/lang/IllegalArgumentException", "Grammar could not be parsed");
            return nullptr;
        }
    }
    smp.chain = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(smp.chain, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smp.chain, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(smp.chain, llama_sampler_init_top_p(0.95f, 1));
        llama_sampler_chain_add(smp.chain, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smp.chain, llama_sampler_init_dist((uint32_t) seed));
    }

    const int64_t t0 = nowMs();
    const int chunk = 512;
    for (size_t i = 0; i < tokens.size(); i += chunk) {
        int len = (int) std::min<size_t>(chunk, tokens.size() - i);
        int rc = llama_decode(s->ctx, llama_batch_get_one(tokens.data() + i, len));
        if (rc != 0) {
            if (s->cancel) { spw::throwJava(env, "java/util/concurrent/CancellationException", "Cancelled"); return nullptr; }
            spw::throwJava(env, "java/lang/IllegalStateException", "Prompt evaluation failed (" + std::to_string(rc) + ")");
            return nullptr;
        }
    }
    const int64_t t1 = nowMs();

    std::string out;
    int generated = 0;
    jlong stoppedBy = 1;
    while (generated < maxTokens) {
        if (s->cancel) { stoppedBy = 3; break; }
        llama_token t = smp.sample(s->ctx);
        if (llama_vocab_is_eog(vocab, t)) { stoppedBy = 0; break; }
        out += piece(vocab, t);
        generated++;
        bool hit = false;
        for (const auto &st : stops) {
            if (!st.empty() && out.size() >= st.size() && out.compare(out.size() - st.size(), st.size(), st) == 0) {
                out.erase(out.size() - st.size());
                hit = true;
                break;
            }
        }
        if (hit) { stoppedBy = 2; break; }
        if (llama_decode(s->ctx, llama_batch_get_one(&t, 1)) != 0) { stoppedBy = s->cancel ? 3 : 1; break; }
    }
    const int64_t t2 = nowMs();
    spw::putStats(env, statsOut, {(jlong) tokens.size(), (jlong) generated, t1 - t0, t2 - t1, stoppedBy});
    if (stoppedBy == 3) {
        spw::throwJava(env, "java/util/concurrent/CancellationException", "Cancelled");
        return nullptr;
    }
    return spw::bytes(env, out);
}

JNIEXPORT void JNICALL
Java_app_spillway_core_inference_jni_LlamaNative_nativeCancel(JNIEnv *, jclass, jlong h) {
    if (h) reinterpret_cast<Session *>(h)->cancel = true;
}

JNIEXPORT void JNICALL
Java_app_spillway_core_inference_jni_LlamaNative_nativeFree(JNIEnv *, jclass, jlong h) {
    auto *s = reinterpret_cast<Session *>(h);
    if (!s) return;
    s->cancel = true;
    {
        std::lock_guard<std::mutex> lock(s->busy);
        llama_free(s->ctx);
        llama_model_free(s->model);
    }
    delete s;
}

} // extern "C"
