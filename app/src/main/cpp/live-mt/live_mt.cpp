// SPDX-License-Identifier: AGPL-3.0-only
#include <jni.h>
#include <llama.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace {
using Clock = std::chrono::steady_clock;

struct Translator {
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model{nullptr, llama_model_free};
    std::unique_ptr<llama_context, decltype(&llama_free)> context{nullptr, llama_free};
    std::atomic<bool> cancelled{false};
    Clock::time_point deadline{Clock::time_point::max()};

    bool abort() const {
        return cancelled.load(std::memory_order_relaxed) || Clock::now() >= deadline;
    }

    std::string read(std::string prompt, int limit, int budget, bool raw) {
        if (cancelled.load(std::memory_order_relaxed)) return {};
        deadline = Clock::now() + std::chrono::milliseconds(budget);
        if (!raw) {
            const char *format = llama_model_chat_template(model.get(), nullptr);
            if (!format) return {};
            const llama_chat_message message{"user", prompt.c_str()};
            std::vector<char> formatted(prompt.size() + 1024);
            const auto count = llama_chat_apply_template(format, &message, 1, true,
                formatted.data(), static_cast<int32_t>(formatted.size()));
            if (count < 1 || static_cast<size_t>(count) >= formatted.size()) return {};
            prompt.assign(formatted.data(), count);
        }

        auto *vocab = llama_model_get_vocab(model.get());
        std::vector<llama_token> tokens(llama_n_ctx(context.get()));
        const auto count = llama_tokenize(vocab, prompt.data(), static_cast<int32_t>(prompt.size()),
            tokens.data(), static_cast<int32_t>(tokens.size()), false, true);
        if (count < 1 || count > 512 || static_cast<size_t>(count + limit) > tokens.size()) return {};
        llama_memory_clear(llama_get_memory(context.get()), true);

        for (int offset = 0; offset < count; offset += 128) {
            const auto n = std::min(128, count - offset);
            if (abort() || llama_decode(context.get(), llama_batch_get_one(tokens.data() + offset, n)) != 0) return {};
        }

        std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(llama_sampler_init_greedy(), llama_sampler_free);
        std::string output;
        for (int i = 0; i < limit && !abort(); ++i) {
            auto token = llama_sampler_sample(sampler.get(), context.get(), -1);
            if (llama_vocab_is_eog(vocab, token)) return output;
            char piece[512];
            auto size = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
            if (size <= 0) return {};
            output.append(piece, size);
            if (llama_decode(context.get(), llama_batch_get_one(&token, 1)) != 0) return {};
        }
        // A budget expiration or a token cap can leave an incomplete sentence.
        return {};
    }
};

std::once_flag initialized;

Translator *translator(jlong handle) { return reinterpret_cast<Translator *>(handle); }
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_draborneagle_draborntranslate_liveaudio_LiveMtNative_open(
    JNIEnv *env, jobject, jstring file, jint threads) {
    try {
        std::call_once(initialized, [] {
            llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
            llama_backend_init();
        });
        const auto *filename = env->GetStringUTFChars(file, nullptr);
        if (!filename) return 0;
        auto freePath = [&](const char *value) { env->ReleaseStringUTFChars(file, value); };
        std::unique_ptr<const char, decltype(freePath)> path(filename, freePath);
        auto session = std::make_unique<Translator>();
        auto model = llama_model_default_params();
        model.n_gpu_layers = 0;
        session->model.reset(llama_model_load_from_file(path.get(), model));
        if (!session->model) return 0;
        auto context = llama_context_default_params();
        context.n_ctx = 768;
        context.n_batch = context.n_ubatch = 128;
        context.n_threads = context.n_threads_batch = std::clamp(threads, 1, 4);
        context.no_perf = true;
        session->context.reset(llama_init_from_model(session->model.get(), context));
        if (!session->context) return 0;
        llama_set_abort_callback(session->context.get(), [](void *data) {
            return static_cast<Translator *>(data)->abort();
        }, session.get());
        return reinterpret_cast<jlong>(session.release());
    } catch (...) {
        return 0;
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_draborneagle_draborntranslate_liveaudio_LiveMtNative_read(
    JNIEnv *env, jobject, jlong handle, jbyteArray input, jint limit, jint budget, jboolean raw) {
    try {
        const auto size = env->GetArrayLength(input);
        if (!handle || size < 1 || size > 8192) return nullptr;
        std::string prompt(size, '\0');
        env->GetByteArrayRegion(input, 0, size, reinterpret_cast<jbyte *>(prompt.data()));
        if (env->ExceptionCheck()) return nullptr;
        const auto output = translator(handle)->read(std::move(prompt), std::clamp(limit, 8, 96),
            std::clamp(budget, 180, 8500), raw);
        if (output.empty()) return nullptr;
        auto result = env->NewByteArray(static_cast<jsize>(output.size()));
        if (result) env->SetByteArrayRegion(result, 0, static_cast<jsize>(output.size()),
            reinterpret_cast<const jbyte *>(output.data()));
        return result;
    } catch (...) {
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_draborneagle_draborntranslate_liveaudio_LiveMtNative_stop(
    JNIEnv *, jobject, jlong handle) {
    if (handle) translator(handle)->cancelled.store(true, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_com_draborneagle_draborntranslate_liveaudio_LiveMtNative_close(
    JNIEnv *, jobject, jlong handle) {
    delete translator(handle);
}
