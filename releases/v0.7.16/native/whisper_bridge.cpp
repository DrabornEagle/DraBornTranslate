// SPDX-License-Identifier: AGPL-3.0-only
#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <jni.h>
#include <atomic>
#include <cstring>
#include <memory>
#include <string>
#include <vector>
#include "whisper.h"

namespace {
struct Session {
    whisper_context *context;
    std::atomic_bool stopped{false};
    ~Session() { whisper_free(context); }
};

size_t read_asset(void *opaque, void *target, size_t count) {
    auto *asset = static_cast<AAsset *>(opaque);
    size_t read = 0;
    while (read < count) {
        int part = AAsset_read(asset, static_cast<char *>(target) + read, count - read);
        if (part <= 0) break;
        read += static_cast<size_t>(part);
    }
    return read;
}

bool asset_eof(void *opaque) {
    return AAsset_getRemainingLength64(static_cast<AAsset *>(opaque)) == 0;
}

bool stopped(void *opaque) {
    return static_cast<Session *>(opaque)->stopped.load(std::memory_order_relaxed);
}

jbyteArray encoded(JNIEnv *env, const std::string &text) {
    auto output = env->NewByteArray(static_cast<jsize>(text.size()));
    if (output != nullptr && !text.empty()) {
        env->SetByteArrayRegion(output, 0, static_cast<jsize>(text.size()),
                                reinterpret_cast<const jbyte *>(text.data()));
    }
    return output;
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_draborneagle_draborntranslate_WhisperClipNative_open(JNIEnv *env, jobject, jobject assets) {
    auto *manager = AAssetManager_fromJava(env, assets);
    if (manager == nullptr) return 0;
    auto *asset = AAssetManager_open(manager, "capture-asr/ggml-base.en-q5_1.bin", AASSET_MODE_STREAMING);
    if (asset == nullptr) return 0;
    std::unique_ptr<AAsset, decltype(&AAsset_close)> input(asset, AAsset_close);
    whisper_model_loader source{asset, read_asset, asset_eof, [](void *) {}};
    auto params = whisper_context_default_params();
    params.use_gpu = false;
    auto *context = whisper_init_with_params(&source, params);
    if (context == nullptr) return 0;
    return reinterpret_cast<jlong>(new Session{context});
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_draborneagle_draborntranslate_WhisperClipNative_read(JNIEnv *env, jobject, jlong handle,
                                                           jfloatArray input, jint threads) {
    auto *session = reinterpret_cast<Session *>(handle);
    const jsize count = env->GetArrayLength(input);
    if (count == 0 || count > 30 * WHISPER_SAMPLE_RATE) return nullptr;
    std::vector<float> audio(count);
    env->GetFloatArrayRegion(input, 0, count, audio.data());
    if (env->ExceptionCheck()) return nullptr;
    auto params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.language = "en";
    params.n_threads = threads;
    params.no_context = true;
    params.print_progress = false;
    params.print_realtime = false;
    params.print_timestamps = false;
    params.suppress_nst = true;
    params.abort_callback = stopped;
    params.abort_callback_user_data = session;
    if (whisper_full(session->context, params, audio.data(), count) != 0 || stopped(session)) return nullptr;

    std::string result;
    for (int i = 0; i < whisper_full_n_segments(session->context); ++i) {
        const float no_speech = whisper_full_get_segment_no_speech_prob(session->context, i);
        float probability = 0;
        int text_tokens = 0;
        for (int j = 0; j < whisper_full_n_tokens(session->context, i); ++j) {
            if (whisper_full_get_token_id(session->context, i, j) < whisper_token_eot(session->context)) {
                probability += whisper_full_get_token_p(session->context, i, j);
                ++text_tokens;
            }
        }
        if (text_tokens == 0 || no_speech > 0.64f || probability / text_tokens < 0.42f) continue;
        result += std::to_string(whisper_full_get_segment_t0(session->context, i) * 10);
        result += '\t';
        result += std::to_string(whisper_full_get_segment_t1(session->context, i) * 10);
        result += '\t';
        std::string text = whisper_full_get_segment_text(session->context, i);
        for (auto &character : text) if (character == '\t' || character == '\n' || character == '\r') character = ' ';
        result += text;
        result += '\n';
    }
    return encoded(env, result);
}

extern "C" JNIEXPORT void JNICALL
Java_com_draborneagle_draborntranslate_WhisperClipNative_stop(JNIEnv *, jobject, jlong handle) {
    reinterpret_cast<Session *>(handle)->stopped.store(true, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_com_draborneagle_draborntranslate_WhisperClipNative_close(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Session *>(handle);
}
