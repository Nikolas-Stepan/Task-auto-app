// JNI bridge for whisper.cpp: load a ggml Whisper model, transcribe 16 kHz mono float PCM, cancel, free.
#include "jni_util.h"
#include "whisper.h"

#include <atomic>
#include <chrono>
#include <mutex>
#include <string>

namespace {

struct Session {
    whisper_context *ctx = nullptr;
    std::atomic<bool> cancel{false};
    std::mutex busy;
    int64_t loadMs = 0;
    std::string lastLang;
};

int64_t nowMs() {
    using namespace std::chrono;
    return duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count();
}

void quietLog(ggml_log_level, const char *, void *) {}

bool abortCb(void *data) { return static_cast<Session *>(data)->cancel.load(); }

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_app_spillway_core_inference_jni_WhisperNative_nativeLoad(JNIEnv *env, jclass, jstring jpath) {
    whisper_log_set(quietLog, nullptr);
    const std::string path = spw::utf8(env, jpath);
    const int64_t t0 = nowMs();
    whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    cp.flash_attn = false;
    whisper_context *ctx = whisper_init_from_file_with_params(path.c_str(), cp);
    if (!ctx) {
        spw::throwJava(env, "java/io/IOException", "Could not load speech model (corrupt, unsupported or not enough memory): " + path);
        return 0;
    }
    auto *s = new Session();
    s->ctx = ctx;
    s->loadMs = nowMs() - t0;
    return reinterpret_cast<jlong>(s);
}

/** stats out: [audioMs, transcribeMs, loadMs, segments] */
JNIEXPORT jbyteArray JNICALL
Java_app_spillway_core_inference_jni_WhisperNative_nativeTranscribe(JNIEnv *env, jclass, jlong h, jfloatArray jpcm, jstring jlang,
                                                                  jint nThreads, jstring jprompt, jlongArray statsOut) {
    auto *s = reinterpret_cast<Session *>(h);
    std::lock_guard<std::mutex> lock(s->busy);
    s->cancel = false;
    const jsize n = env->GetArrayLength(jpcm);
    std::vector<float> pcm((size_t) n);
    env->GetFloatArrayRegion(jpcm, 0, n, pcm.data());
    const std::string lang = spw::utf8(env, jlang);
    const std::string prompt = spw::utf8(env, jprompt);

    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = nThreads;
    p.language = lang.empty() ? "auto" : lang.c_str();
    p.detect_language = false;
    p.translate = false;
    p.print_progress = false;
    p.print_realtime = false;
    p.print_timestamps = false;
    p.print_special = false;
    p.no_timestamps = true;
    p.single_segment = false;
    p.suppress_blank = true;
    p.initial_prompt = prompt.empty() ? nullptr : prompt.c_str();
    p.abort_callback = abortCb;
    p.abort_callback_user_data = s;

    const int64_t t0 = nowMs();
    const int rc = whisper_full(s->ctx, p, pcm.data(), (int) pcm.size());
    const int64_t t1 = nowMs();
    if (s->cancel) {
        spw::throwJava(env, "java/util/concurrent/CancellationException", "Cancelled");
        return nullptr;
    }
    if (rc != 0) {
        spw::throwJava(env, "java/lang/IllegalStateException", "Transcription failed (" + std::to_string(rc) + ")");
        return nullptr;
    }
    std::string text;
    const int segs = whisper_full_n_segments(s->ctx);
    for (int i = 0; i < segs; i++) text += whisper_full_get_segment_text(s->ctx, i);
    const int langId = whisper_full_lang_id(s->ctx);
    s->lastLang = langId >= 0 ? whisper_lang_str(langId) : "";
    spw::putStats(env, statsOut, {(jlong) (pcm.size() / 16), t1 - t0, s->loadMs, segs});
    return spw::bytes(env, text);
}

JNIEXPORT jstring JNICALL
Java_app_spillway_core_inference_jni_WhisperNative_nativeLastLanguage(JNIEnv *env, jclass, jlong h) {
    return env->NewStringUTF(reinterpret_cast<Session *>(h)->lastLang.c_str());
}

JNIEXPORT void JNICALL
Java_app_spillway_core_inference_jni_WhisperNative_nativeCancel(JNIEnv *, jclass, jlong h) {
    if (h) reinterpret_cast<Session *>(h)->cancel = true;
}

JNIEXPORT void JNICALL
Java_app_spillway_core_inference_jni_WhisperNative_nativeFree(JNIEnv *, jclass, jlong h) {
    auto *s = reinterpret_cast<Session *>(h);
    if (!s) return;
    s->cancel = true;
    {
        std::lock_guard<std::mutex> lock(s->busy);
        whisper_free(s->ctx);
    }
    delete s;
}

} // extern "C"
