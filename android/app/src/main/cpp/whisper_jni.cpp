// JNI bridge between WhisperNative (Kotlin) and whisper.cpp.
//
// One Engine per loaded model. Not thread-safe: WhisperEngine calls every
// function from its single worker thread (nativeAbort is the exception, it
// only sets an atomic flag).

#include <jni.h>
#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <android/log.h>

#include <atomic>
#include <cstdint>
#include <ctime>
#include <string>
#include <vector>

#include "whisper.h"

#define TAG "RudariFlowWhisper"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

struct Engine {
    whisper_context *ctx = nullptr;
    std::atomic<bool> abort{false};
    std::string last_language;

    // Time budget of the running transcription (CLOCK_MONOTONIC ms, 0 = none).
    int64_t deadline_ms = 0;
    bool timed_out = false;

    // Statistics of the last transcription (see nativeLastStats).
    int passes = 0;        // decoder passes: 1 + temperature fallbacks
    int steps = 0;         // tokens sampled over all passes
    int last_pass_tokens = 0;
};

int64_t now_ms() {
    timespec ts{};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<int64_t>(ts.tv_sec) * 1000 + ts.tv_nsec / 1000000;
}

// ggml checks this between graph nodes: the user's cancel or the time budget.
bool should_abort(void *data) {
    auto *engine = static_cast<Engine *>(data);
    if (engine->abort.load()) return true;
    if (engine->deadline_ms > 0 && now_ms() > engine->deadline_ms) {
        engine->timed_out = true;
        return true;
    }
    return false;
}

// Called once per sampled token: counts decoder passes (a temperature
// fallback starts over with no tokens) and tokens, without changing logits.
void count_tokens(whisper_context *, whisper_state *, const whisper_token_data *, int n_tokens, float *,
                  void *data) {
    auto *engine = static_cast<Engine *>(data);
    if (n_tokens == 0) engine->passes++;
    engine->steps++;
    engine->last_pass_tokens = n_tokens + 1;
}

// whisper.cpp and ggml log through here into logcat (debug chatter dropped).
void log_to_logcat(ggml_log_level level, const char *text, void *) {
    int prio;
    switch (level) {
        case GGML_LOG_LEVEL_ERROR: prio = ANDROID_LOG_ERROR; break;
        case GGML_LOG_LEVEL_WARN:  prio = ANDROID_LOG_WARN; break;
        case GGML_LOG_LEVEL_DEBUG: return;
        default:                   prio = ANDROID_LOG_INFO; break;
    }
    // Pieces without a newline (GGML_LOG_LEVEL_CONT) are logged as they come.
    std::string line(text);
    while (!line.empty() && (line.back() == '\n' || line.back() == '\r')) line.pop_back();
    if (!line.empty()) __android_log_write(prio, TAG, line.c_str());
}

// Model loader reading straight from the (uncompressed) APK asset: no copy
// of the model in the app's files, no Java InputStream round trips.
size_t asset_read(void *ctx, void *output, size_t size) {
    auto *asset = static_cast<AAsset *>(ctx);
    auto *out = static_cast<char *>(output);
    size_t done = 0;
    while (done < size) {
        int n = AAsset_read(asset, out + done, size - done);
        if (n <= 0) break;
        done += static_cast<size_t>(n);
    }
    return done;
}

bool asset_eof(void *ctx) {
    return AAsset_getRemainingLength64(static_cast<AAsset *>(ctx)) <= 0;
}

void asset_close(void *ctx) {
    AAsset_close(static_cast<AAsset *>(ctx));
}

std::string jstring_to_std(JNIEnv *env, jstring s) {
    if (s == nullptr) return {};
    const char *chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return out;
}

// NewStringUTF wants modified UTF-8 and aborts on invalid sequences (whisper
// can cut a multi-byte character between tokens): go through a byte array.
jstring std_to_jstring(JNIEnv *env, const std::string &s) {
    jbyteArray bytes = env->NewByteArray(static_cast<jsize>(s.size()));
    env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(s.size()),
                            reinterpret_cast<const jbyte *>(s.data()));
    jclass string_class = env->FindClass("java/lang/String");
    jmethodID ctor = env->GetMethodID(string_class, "<init>", "([BLjava/lang/String;)V");
    jstring charset = env->NewStringUTF("UTF-8");
    auto out = static_cast<jstring>(env->NewObject(string_class, ctor, bytes, charset));
    env->DeleteLocalRef(bytes);
    env->DeleteLocalRef(charset);
    env->DeleteLocalRef(string_class);
    return out;
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_rudariflow_voice_whisper_WhisperNative_nativeSystemInfo(JNIEnv *env, jclass) {
    return env->NewStringUTF(whisper_print_system_info());
}

JNIEXPORT jlong JNICALL
Java_com_rudariflow_voice_whisper_WhisperNative_nativeLoad(JNIEnv *env, jclass, jobject asset_manager,
                                                         jstring asset_path) {
    whisper_log_set(log_to_logcat, nullptr);

    AAssetManager *mgr = AAssetManager_fromJava(env, asset_manager);
    std::string path = jstring_to_std(env, asset_path);
    AAsset *asset = mgr ? AAssetManager_open(mgr, path.c_str(), AASSET_MODE_STREAMING) : nullptr;
    if (asset == nullptr) {
        LOGE("model asset not found: %s", path.c_str());
        return 0;
    }
    LOGI("loading %s (%lld bytes)", path.c_str(), static_cast<long long>(AAsset_getLength64(asset)));

    whisper_model_loader loader = {};
    loader.context = asset;
    loader.read = asset_read;
    loader.eof = asset_eof;
    loader.close = asset_close;

    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    cparams.flash_attn = true;

    // whisper_init_with_params closes the loader (and so the asset) itself.
    whisper_context *ctx = whisper_init_with_params(&loader, cparams);
    if (ctx == nullptr) {
        LOGE("whisper_init_with_params failed for %s", path.c_str());
        return 0;
    }
    auto *engine = new Engine();
    engine->ctx = ctx;
    return reinterpret_cast<jlong>(engine);
}

JNIEXPORT jstring JNICALL
Java_com_rudariflow_voice_whisper_WhisperNative_nativeTranscribe(JNIEnv *env, jclass, jlong handle,
                                                               jfloatArray pcm16k, jstring jlang,
                                                               jstring jprompt, jint threads,
                                                               jint audio_ctx, jint max_tokens,
                                                               jfloat temperature_inc, jint budget_ms) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr || engine->ctx == nullptr) return nullptr;
    whisper_context *ctx = engine->ctx;
    engine->abort = false;
    engine->last_language.clear();
    engine->timed_out = false;
    engine->passes = 0;
    engine->steps = 0;
    engine->last_pass_tokens = 0;
    engine->deadline_ms = budget_ms > 0 ? now_ms() + budget_ms : 0;

    const jsize n = env->GetArrayLength(pcm16k);
    std::vector<float> pcm(static_cast<size_t>(n));
    env->GetFloatArrayRegion(pcm16k, 0, n, pcm.data());

    std::string lang = jstring_to_std(env, jlang);
    // Auto detection limited to German and English (patches/android-whisper/0001):
    // the more likely of the two, from the same encoder pass as the transcription.
    if (lang.empty() || lang == "auto") lang = "de,en";
    const std::string prompt = jstring_to_std(env, jprompt);

    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.n_threads = threads > 0 ? threads : 4;
    params.language = lang.c_str();
    params.detect_language = false;
    params.translate = false;
    params.no_context = true;
    params.no_timestamps = true;
    params.single_segment = false;
    params.suppress_nst = true;
    params.temperature = 0.0f;
    // Whisper reruns the decoder at temperature +inc (up to 1.0) when a pass
    // fails its thresholds; 0 = a single greedy pass.
    params.temperature_inc = temperature_inc > 0.0f ? temperature_inc : 0.0f;
    // Tokens per 30 s window (0 = whisper's own limit, about 220).
    params.max_tokens = max_tokens > 0 ? max_tokens : 0;
    params.greedy.best_of = 1;
    // 0 = the full 30 s window; less encodes only the start of it (faster).
    params.audio_ctx = audio_ctx > 0 ? audio_ctx : 0;
    params.print_special = false;
    params.print_progress = false;
    params.print_realtime = false;
    params.print_timestamps = false;
    params.initial_prompt = prompt.empty() ? nullptr : prompt.c_str();
    params.abort_callback = should_abort;
    params.abort_callback_user_data = engine;
    params.logits_filter_callback = count_tokens;
    params.logits_filter_callback_user_data = engine;

    whisper_reset_timings(ctx);
    const int rc = whisper_full(ctx, params, pcm.data(), n);
    engine->deadline_ms = 0;
    if (rc != 0) {
        if (engine->timed_out) LOGI("whisper_full stopped: time budget of %d ms used up", budget_ms);
        else if (engine->abort.load()) LOGI("whisper_full aborted");
        else LOGE("whisper_full failed (%d)", rc);
        return nullptr;
    }
    engine->last_language = whisper_lang_str(whisper_full_lang_id(ctx));

    std::string text;
    const int segments = whisper_full_n_segments(ctx);
    for (int i = 0; i < segments; i++) {
        text += whisper_full_get_segment_text(ctx, i);
    }
    return std_to_jstring(env, text);
}

JNIEXPORT jstring JNICALL
Java_com_rudariflow_voice_whisper_WhisperNative_nativeLastLanguage(JNIEnv *env, jclass, jlong handle) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    return env->NewStringUTF(engine ? engine->last_language.c_str() : "");
}

// [passes, tokens over all passes, tokens of the last pass, timed out (0/1)]
JNIEXPORT jintArray JNICALL
Java_com_rudariflow_voice_whisper_WhisperNative_nativeLastStats(JNIEnv *env, jclass, jlong handle) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    jint values[4] = {0, 0, 0, 0};
    if (engine) {
        values[0] = engine->passes;
        values[1] = engine->steps;
        values[2] = engine->last_pass_tokens;
        values[3] = engine->timed_out ? 1 : 0;
    }
    jintArray out = env->NewIntArray(4);
    env->SetIntArrayRegion(out, 0, 4, values);
    return out;
}

JNIEXPORT void JNICALL
Java_com_rudariflow_voice_whisper_WhisperNative_nativePrintTimings(JNIEnv *, jclass, jlong handle) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (engine && engine->ctx) whisper_print_timings(engine->ctx);
}

JNIEXPORT void JNICALL
Java_com_rudariflow_voice_whisper_WhisperNative_nativeAbort(JNIEnv *, jclass, jlong handle) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (engine) engine->abort = true;
}

JNIEXPORT void JNICALL
Java_com_rudariflow_voice_whisper_WhisperNative_nativeFree(JNIEnv *, jclass, jlong handle) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr) return;
    if (engine->ctx) whisper_free(engine->ctx);
    delete engine;
}

}  // extern "C"
