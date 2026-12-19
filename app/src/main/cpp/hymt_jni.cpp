#include <jni.h>
#include <atomic>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>

#include "hymt/engine.h"

namespace {
std::mutex g_mutex;
std::unordered_map<jlong, std::shared_ptr<hymt::Engine>> g_engines;
std::atomic<jlong> g_next_handle{1};

std::string toUtf8(JNIEnv* env, jstring value) {
    if (!value) return {};
    const jsize length = env->GetStringLength(value);
    const jchar* chars = env->GetStringChars(value, nullptr);
    if (!chars) return {};
    std::string out;
    out.reserve(static_cast<size_t>(length) * 3);
    for (jsize i = 0; i < length; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < length) {
            const uint32_t low = chars[i + 1];
            if (low >= 0xDC00 && low <= 0xDFFF) {
                cp = 0x10000 + ((cp - 0xD800) << 10) + (low - 0xDC00);
                ++i;
            }
        }
        if (cp <= 0x7F) out.push_back(static_cast<char>(cp));
        else if (cp <= 0x7FF) {
            out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else if (cp <= 0xFFFF) {
            out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else {
            out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        }
    }
    env->ReleaseStringChars(value, chars);
    return out;
}

jstring fromUtf8(JNIEnv* env, const std::string& input) {
    std::u16string out;
    for (size_t i = 0; i < input.size();) {
        const uint8_t first = static_cast<uint8_t>(input[i++]);
        uint32_t cp = first;
        if ((first & 0xE0) == 0xC0 && i < input.size()) {
            cp = ((first & 0x1F) << 6) | (static_cast<uint8_t>(input[i++]) & 0x3F);
        } else if ((first & 0xF0) == 0xE0 && i + 1 < input.size()) {
            cp = ((first & 0x0F) << 12) |
                 ((static_cast<uint8_t>(input[i++]) & 0x3F) << 6) |
                 (static_cast<uint8_t>(input[i++]) & 0x3F);
        } else if ((first & 0xF8) == 0xF0 && i + 2 < input.size()) {
            cp = ((first & 0x07) << 18) |
                 ((static_cast<uint8_t>(input[i++]) & 0x3F) << 12) |
                 ((static_cast<uint8_t>(input[i++]) & 0x3F) << 6) |
                 (static_cast<uint8_t>(input[i++]) & 0x3F);
        }
        if (cp <= 0xFFFF) out.push_back(static_cast<char16_t>(cp));
        else {
            cp -= 0x10000;
            out.push_back(static_cast<char16_t>(0xD800 + (cp >> 10)));
            out.push_back(static_cast<char16_t>(0xDC00 + (cp & 0x3FF)));
        }
    }
    return env->NewString(reinterpret_cast<const jchar*>(out.data()),
                          static_cast<jsize>(out.size()));
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_moesaivoice_HyMtNative_nativeLoad(
        JNIEnv* env, jobject, jstring model_path, jint threads) {
    std::string error;
    hymt::EngineOptions options;
    options.num_threads = threads > 0 ? threads : 0;
    // Keep the Android footprint bounded on 8 GB-class phones.
    // Translation requests are sequential in the app, so one batch is sufficient.
    options.max_context = 4096;
    options.max_batch = 1;
    auto engine = hymt::Engine::Load(toUtf8(env, model_path), options, &error);
    if (!engine) {
        jclass exception = env->FindClass("java/lang/IllegalStateException");
        env->ThrowNew(exception, error.empty() ? "HY-MT model load failed" : error.c_str());
        return 0;
    }
    const jlong handle = g_next_handle.fetch_add(1);
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        g_engines.emplace(handle, std::shared_ptr<hymt::Engine>(std::move(engine)));
    }
    return handle;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_moesaivoice_HyMtNative_nativeTranslate(
        JNIEnv* env, jobject, jlong handle, jstring source, jstring target_lang) {
    std::shared_ptr<hymt::Engine> engine;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        const auto it = g_engines.find(handle);
        if (it != g_engines.end()) engine = it->second;
    }
    if (!engine) {
        jclass exception = env->FindClass("java/lang/IllegalStateException");
        env->ThrowNew(exception, "HY-MT engine is not loaded");
        return nullptr;
    }
    try {
        const std::string translated = engine->Translate(
                toUtf8(env, source), toUtf8(env, target_lang));
        return fromUtf8(env, translated);
    } catch (const std::exception& e) {
        jclass exception = env->FindClass("java/lang/RuntimeException");
        env->ThrowNew(exception, e.what());
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_moesaivoice_HyMtNative_nativeRelease(
        JNIEnv*, jobject, jlong handle) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_engines.erase(handle);
}
