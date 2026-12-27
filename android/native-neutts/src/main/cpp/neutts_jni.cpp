/*
 * Blood Aura JNI bridge for NeuTTS Mini 1 (neuphonic/neutts).
 *
 * When NEUTTS_HAS_NATIVE=1 this file is compiled against the real C API from
 * the prefab `neutts.aar` (libneutts.so). When NEUTTS_HAS_NATIVE=0 it compiles
 * against fallback_include/neutts.h + neutts_fallback.cpp, which expose the
 * same C API with a deterministic local synthesizer.
 *
 * Streaming, word timings and barge-in all follow runtime/include/neutts.h:
 *   - 24 kHz mono float PCM chunks via on_audio (returning 0 stops instantly)
 *   - word-level timings via on_word (index, word, start_s, end_s)
 *   - voice cloning via neutts_voice_create (5-8 s mono recording -> .mtv)
 */
#include <jni.h>
#include <neutts.h>

#include <atomic>
#include <mutex>
#include <string>
#include <vector>

#include <android/log.h>

#ifndef NEUTTS_HAS_NATIVE
#    define NEUTTS_HAS_NATIVE 0
#endif

#define BA_LOG_TAG "BloodAuraNeuTTS"
#define BA_LOGI(...) __android_log_print(ANDROID_LOG_INFO, BA_LOG_TAG, __VA_ARGS__)
#define BA_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, BA_LOG_TAG, __VA_ARGS__)

namespace {

std::atomic<bool> g_cancel_requested{false};

struct ModelHandle {
    neutts_model * model = nullptr;
    std::string data_dir;
    std::string backbone_path;
    std::string decoder_path;
    std::mutex mutex;
};

struct VoiceHandle {
    neutts_voice * voice = nullptr;
    std::string path;
    std::string transcript;
    std::string language;
};

struct StreamContext {
    JNIEnv * env = nullptr;
    jobject callback = nullptr;
    jmethodID on_audio = nullptr;
    jmethodID on_word = nullptr;
    bool callback_failed = false;
};

/* ---------- UTF-8 <-> JNI string helpers (correct for CJK / emoji) ---------- */

std::string jstringToUtf8(JNIEnv * env, jstring value) {
    if (!value) return {};
    const jsize len = env->GetStringLength(value);
    const jchar * chars = env->GetStringChars(value, nullptr);
    if (!chars) return {};
    std::string out;
    out.reserve(static_cast<size_t>(len) * 2);
    size_t i = 0;
    while (i < static_cast<size_t>(len)) {
        uint32_t cp = chars[i++];
        if (cp >= 0xD800 && cp <= 0xDBFF && i < static_cast<size_t>(len)) {
            const uint32_t low = chars[i];
            if (low >= 0xDC00 && low <= 0xDFFF) {
                cp = 0x10000 + ((cp - 0xD800) << 10) + (low - 0xDC00);
                ++i;
            }
        }
        if (cp < 0x80) {
            out.push_back(static_cast<char>(cp));
        } else if (cp < 0x800) {
            out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else if (cp < 0x10000) {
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

jstring utf8ToJstring(JNIEnv * env, const char * data) {
    if (!data) return env->NewStringUTF("");
    std::vector<jchar> utf16;
    const auto * s = reinterpret_cast<const unsigned char *>(data);
    size_t i = 0;
    while (s[i] != 0) {
        uint32_t cp = 0;
        const unsigned char c = s[i];
        if (c < 0x80) {
            cp = c;
            i += 1;
        } else if ((c & 0xE0) == 0xC0 && s[i + 1] != 0) {
            cp = ((c & 0x1F) << 6) | (s[i + 1] & 0x3F);
            i += 2;
        } else if ((c & 0xF0) == 0xE0 && s[i + 1] != 0 && s[i + 2] != 0) {
            cp = ((c & 0x0F) << 12) | ((s[i + 1] & 0x3F) << 6) | (s[i + 2] & 0x3F);
            i += 3;
        } else if ((c & 0xF8) == 0xF0 && s[i + 1] != 0 && s[i + 2] != 0 && s[i + 3] != 0) {
            cp = ((c & 0x07) << 18) | ((s[i + 1] & 0x3F) << 12) | ((s[i + 2] & 0x3F) << 6) | (s[i + 3] & 0x3F);
            i += 4;
        } else {
            cp = 0xFFFD;
            i += 1;
        }
        if (cp <= 0xFFFF) {
            utf16.push_back(static_cast<jchar>(cp));
        } else {
            cp -= 0x10000;
            utf16.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
            utf16.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
        }
    }
    return env->NewString(utf16.data(), static_cast<jsize>(utf16.size()));
}

/* --------------------------- native callbacks --------------------------- */

int jniOnAudio(const float * samples, size_t n_samples, void * user) {
    auto * ctx = static_cast<StreamContext *>(user);
    if (!ctx || !ctx->callback || ctx->callback_failed) return 0;
    if (g_cancel_requested.load(std::memory_order_acquire)) return 0;
    JNIEnv * env = ctx->env;
    if (env->ExceptionCheck()) {
        ctx->callback_failed = true;
        return 0;
    }
    jfloatArray array = env->NewFloatArray(static_cast<jsize>(n_samples));
    if (!array) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        ctx->callback_failed = true;
        return 0;
    }
    env->SetFloatArrayRegion(array, 0, static_cast<jsize>(n_samples), samples);
    const jboolean keep_going = env->CallBooleanMethod(ctx->callback, ctx->on_audio, array);
    env->DeleteLocalRef(array);
    if (env->ExceptionCheck()) {
        ctx->callback_failed = true;
        return 0;
    }
    if (g_cancel_requested.load(std::memory_order_acquire)) return 0;
    return keep_going == JNI_TRUE ? 1 : 0;
}

void jniOnWord(int index, const char * text, double start_s, double end_s, void * user) {
    auto * ctx = static_cast<StreamContext *>(user);
    if (!ctx || !ctx->callback || ctx->callback_failed) return;
    if (g_cancel_requested.load(std::memory_order_acquire)) return;
    JNIEnv * env = ctx->env;
    if (env->ExceptionCheck()) {
        ctx->callback_failed = true;
        return;
    }
    jstring word = utf8ToJstring(env, text);
    if (!word) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        ctx->callback_failed = true;
        return;
    }
    env->CallVoidMethod(ctx->callback, ctx->on_word, static_cast<jint>(index), word,
                        static_cast<jdouble>(start_s), static_cast<jdouble>(end_s));
    env->DeleteLocalRef(word);
    if (env->ExceptionCheck()) ctx->callback_failed = true;
}

}  // namespace

extern "C" {

JNIEXPORT jint JNICALL Java_com_bloodaura_neutts_NeuTtsJni_nativeGetSampleRate(JNIEnv *, jobject) {
    return static_cast<jint>(NEUTTS_SAMPLE_RATE);
}

JNIEXPORT jstring JNICALL Java_com_bloodaura_neutts_NeuTtsJni_nativeVersion(JNIEnv * env, jobject) {
    return utf8ToJstring(env, neutts_version());
}

JNIEXPORT jstring JNICALL Java_com_bloodaura_neutts_NeuTtsJni_nativeLastError(JNIEnv * env, jobject) {
    return utf8ToJstring(env, neutts_last_error());
}

JNIEXPORT jboolean JNICALL Java_com_bloodaura_neutts_NeuTtsJni_nativeHasNativeEngine(JNIEnv *, jobject) {
    return NEUTTS_HAS_NATIVE ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL Java_com_bloodaura_neutts_NeuTtsJni_nativeOpenModel(
        JNIEnv * env, jobject, jstring backbone_path, jstring decoder_path, jstring data_dir,
        jint n_threads, jboolean telemetry) {
    if (!backbone_path || !decoder_path) return 0;
    const std::string backbone = jstringToUtf8(env, backbone_path);
    const std::string decoder = jstringToUtf8(env, decoder_path);
    const std::string data = data_dir ? jstringToUtf8(env, data_dir) : std::string();

    neutts_options options = neutts_options_default();
    options.data_dir = data.empty() ? nullptr : data.c_str();
    if (n_threads > 0) options.n_threads = n_threads;
    options.telemetry = telemetry ? 1 : 0;

    neutts_model * model = nullptr;
    const neutts_status status = neutts_model_open(backbone.c_str(), decoder.c_str(), &options, &model);
    if (status != NEUTTS_OK || model == nullptr) {
        BA_LOGE("neutts_model_open failed (%d): %s", static_cast<int>(status), neutts_last_error());
        if (model) neutts_model_close(model);
        return 0;
    }
    auto * handle = new ModelHandle();
    handle->model = model;
    handle->data_dir = data;
    handle->backbone_path = backbone;
    handle->decoder_path = decoder;
    BA_LOGI("NeuTTS model opened (native=%d, version=%s)", NEUTTS_HAS_NATIVE, neutts_version());
    return reinterpret_cast<jlong>(handle);
}

JNIEXPORT void JNICALL Java_com_bloodaura_neutts_NeuTtsJni_nativeCloseModel(
        JNIEnv *, jobject, jlong model_handle) {
    auto * handle = reinterpret_cast<ModelHandle *>(model_handle);
    if (!handle) return;
    {
        std::lock_guard<std::mutex> lock(handle->mutex);
        if (handle->model) {
            neutts_model_close(handle->model);
            handle->model = nullptr;
        }
    }
    delete handle;
}

JNIEXPORT jboolean JNICALL Java_com_bloodaura_neutts_NeuTtsJni_nativeSupportsLanguage(
        JNIEnv * env, jobject, jlong model_handle, jstring language) {
    auto * handle = reinterpret_cast<ModelHandle *>(model_handle);
    if (!handle || !handle->model || !language) return JNI_FALSE;
    const std::string lang = jstringToUtf8(env, language);
    std::lock_guard<std::mutex> lock(handle->mutex);
    return neutts_supports_language(handle->model, lang.c_str()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL Java_com_bloodaura_neutts_NeuTtsJni_nativeModelCompute(
        JNIEnv *, jobject, jlong model_handle) {
    auto * handle = reinterpret_cast<ModelHandle *>(model_handle);
    if (!handle || !handle->model) return static_cast<jint>(NEUTTS_COMPUTE_CPU);
    std::lock_guard<std::mutex> lock(handle->mutex);
    return static_cast<jint>(neutts_model_compute(handle->model));
}

JNIEXPORT jlong JNICALL Java_com_bloodaura_neutts_NeuTtsJni_nativeOpenVoice(
        JNIEnv * env, jobject, jlong model_handle, jstring voice_path, jstring transcript, jstring language) {
    auto * handle = reinterpret_cast<ModelHandle *>(model_handle);
    if (!handle || !handle->model || !voice_path || !transcript || !language) return 0;
    const std::string path = jstringToUtf8(env, voice_path);
    const std::string text = jstringToUtf8(env, transcript);
    const std::string lang = jstringToUtf8(env, language);

    std::lock_guard<std::mutex> lock(handle->mutex);
    neutts_voice * voice = nullptr;
    const neutts_status status = neutts_voice_open(handle->model, path.c_str(), text.c_str(), lang.c_str(), &voice);
    if (status != NEUTTS_OK || voice == nullptr) {
        BA_LOGE("neutts_voice_open failed (%d): %s", static_cast<int>(status), neutts_last_error());
        if (voice) neutts_voice_close(voice);
        return 0;
    }
    auto * voice_handle = new VoiceHandle();
    voice_handle->voice = voice;
    voice_handle->path = path;
    voice_handle->transcript = text;
    voice_handle->language = lang;
    return reinterpret_cast<jlong>(voice_handle);
}

JNIEXPORT void JNICALL Java_com_bloodaura_neutts_NeuTtsJni_nativeCloseVoice(
        JNIEnv *, jobject, jlong model_handle, jlong voice_handle) {
    auto * voice = reinterpret_cast<VoiceHandle *>(voice_handle);
    if (!voice) return;
    auto * model = reinterpret_cast<ModelHandle *>(model_handle);
    if (model) {
        std::lock_guard<std::mutex> lock(model->mutex);
        if (voice->voice) {
            neutts_voice_close(voice->voice);
            voice->voice = nullptr;
        }
    } else if (voice->voice) {
        neutts_voice_close(voice->voice);
        voice->voice = nullptr;
    }
    delete voice;
}

JNIEXPORT jint JNICALL Java_com_bloodaura_neutts_NeuTtsJni_nativeSynthesizeStream(
        JNIEnv * env, jobject, jlong model_handle, jlong voice_handle, jstring text, jstring language,
        jlong seed, jobject callback) {
    auto * model = reinterpret_cast<ModelHandle *>(model_handle);
    auto * voice = reinterpret_cast<VoiceHandle *>(voice_handle);
    if (!model || !model->model || !voice || !voice->voice || !text || !language) {
        return static_cast<jint>(NEUTTS_ERR_INVALID_ARG);
    }
    const std::string text_utf8 = jstringToUtf8(env, text);
    const std::string lang_utf8 = jstringToUtf8(env, language);
    if (text_utf8.empty()) return static_cast<jint>(NEUTTS_ERR_INVALID_ARG);

    StreamContext ctx;
    if (callback) {
        jclass cls = env->GetObjectClass(callback);
        if (!cls) return static_cast<jint>(NEUTTS_ERR_INVALID_ARG);
        ctx.on_audio = env->GetMethodID(cls, "onAudio", "([F)Z");
        ctx.on_word = env->GetMethodID(cls, "onWord", "(ILjava/lang/String;DD)V");
        env->DeleteLocalRef(cls);
        if (!ctx.on_audio || !ctx.on_word) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            BA_LOGE("callback does not implement onAudio([F)Z / onWord(ILjava/lang/String;DD)V");
            return static_cast<jint>(NEUTTS_ERR_INVALID_ARG);
        }
        ctx.env = env;
        ctx.callback = callback;
    }

    g_cancel_requested.store(false, std::memory_order_release);

    std::lock_guard<std::mutex> lock(model->mutex);
    neutts_audio * audio = nullptr;
    const neutts_status status = neutts_synthesize_stream_words(
            model->model, voice->voice, text_utf8.c_str(), lang_utf8.c_str(), static_cast<uint64_t>(seed),
            callback ? jniOnAudio : nullptr, callback ? jniOnWord : nullptr,
            callback ? &ctx : nullptr, &audio);
    if (audio) neutts_audio_free(audio);
    if (status != NEUTTS_OK) {
        BA_LOGE("neutts_synthesize_stream_words failed (%d): %s", static_cast<int>(status), neutts_last_error());
    }
    return static_cast<jint>(status);
}

JNIEXPORT jint JNICALL Java_com_bloodaura_neutts_NeuTtsJni_nativeVoiceCreate(
        JNIEnv * env, jobject, jlong model_handle, jstring encoder_path, jfloatArray samples, jint sample_rate,
        jstring transcript, jstring language, jstring out_path) {
    auto * model = reinterpret_cast<ModelHandle *>(model_handle);
    if (!model || !model->model || !samples || !transcript || !language || !out_path) {
        return static_cast<jint>(NEUTTS_ERR_INVALID_ARG);
    }
    const jsize n_samples = env->GetArrayLength(samples);
    if (n_samples <= 0) return static_cast<jint>(NEUTTS_ERR_INVALID_ARG);
    std::vector<float> pcm(static_cast<size_t>(n_samples));
    env->GetFloatArrayRegion(samples, 0, n_samples, pcm.data());
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return static_cast<jint>(NEUTTS_ERR_INTERNAL);
    }
    const std::string encoder = encoder_path ? jstringToUtf8(env, encoder_path) : std::string();
    const std::string text = jstringToUtf8(env, transcript);
    const std::string lang = jstringToUtf8(env, language);
    const std::string out = jstringToUtf8(env, out_path);

    std::lock_guard<std::mutex> lock(model->mutex);
    const neutts_status status = neutts_voice_create(
            model->model, encoder.empty() ? nullptr : encoder.c_str(), pcm.data(), pcm.size(),
            static_cast<int>(sample_rate), text.c_str(), lang.c_str(), out.c_str());
    if (status != NEUTTS_OK) {
        BA_LOGE("neutts_voice_create failed (%d): %s", static_cast<int>(status), neutts_last_error());
    }
    return static_cast<jint>(status);
}

JNIEXPORT void JNICALL Java_com_bloodaura_neutts_NeuTtsJni_nativeRequestCancel(JNIEnv *, jobject) {
    g_cancel_requested.store(true, std::memory_order_release);
}

}  // extern "C"
