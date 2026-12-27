/*
 * Deterministic fallback synthesizer implementing the subset of the NeuTTS C API
 * used by neutts_jni.cpp. Compiled only when the prefab `neutts` AAR is absent.
 *
 * It emits 24 kHz mono float PCM (a soft formant-ish voice shaped by the text)
 * and real word-timing callbacks with the same contract as the real engine,
 * so the entire Blood Aura voice-to-voice pipeline can be developed and tested
 * without the gated model files. It is NOT the real neural voice.
 */
#include "neutts.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <string>
#include <vector>

namespace {

constexpr double kPi = 3.14159265358979323846;

thread_local std::string g_last_error;

void setError(const std::string & message) {
    g_last_error = message;
}

struct WordTiming {
    std::string text;
    double start = 0.0;
    double end = 0.0;
};

}  // namespace

// Opaque C types from neutts.h must be defined in the global namespace.
struct neutts_model {
    std::string backbone_path;
    std::string decoder_path;
    std::string data_dir;
    int n_threads = 0;
};

struct neutts_voice {
    std::string path;
    std::string transcript;
    std::string language;
};

struct neutts_audio {
    std::vector<float> samples;
    std::vector<WordTiming> words;
    bool cut_short = false;
};

namespace {

bool isSupportedLanguage(const std::string & lang) {
    static const char * kSupported[] = {"en", "en-GB", "de", "es", "fr", "it", "ja", "ko", "pt", "zh"};
    for (const char * code : kSupported) {
        if (lang == code) return true;
    }
    return false;
}

bool isSpaceByte(unsigned char c) {
    return c == ' ' || c == '\t' || c == '\n' || c == '\r';
}

std::vector<std::string> splitWords(const std::string & text) {
    std::vector<std::string> out;
    size_t i = 0;
    const size_t n = text.size();
    while (i < n) {
        while (i < n && isSpaceByte(static_cast<unsigned char>(text[i]))) ++i;
        size_t start = i;
        while (i < n && !isSpaceByte(static_cast<unsigned char>(text[i]))) ++i;
        if (i > start) out.emplace_back(text.substr(start, i - start));
    }
    return out;
}

int countCodepoints(const std::string & s) {
    int count = 0;
    for (unsigned char c : s) {
        if ((c & 0xC0) != 0x80) ++count;
    }
    return count;
}

bool endsWithOneOf(const std::string & word, const char * const * suffixes, size_t count) {
    for (size_t i = 0; i < count; ++i) {
        const size_t len = std::strlen(suffixes[i]);
        if (word.size() >= len && word.compare(word.size() - len, len, suffixes[i]) == 0) return true;
    }
    return false;
}

double pauseAfterWord(const std::string & word) {
    static const char * kSentence[] = {".", "!", "?", "\xE3\x80\x82", "\xEF\xBC\x81", "\xEF\xBC\x9F"};
    static const char * kClause[] = {",", ";", ":", "\xEF\xBC\x8C", "\xE3\x80\x81", "\xEF\xBC\x9B"};
    if (endsWithOneOf(word, kSentence, sizeof(kSentence) / sizeof(kSentence[0]))) return 0.24;
    if (endsWithOneOf(word, kClause, sizeof(kClause) / sizeof(kClause[0]))) return 0.11;
    return 0.035;
}

uint32_t simpleHash(const std::string & s) {
    uint32_t h = 2166136261u;
    for (unsigned char c : s) {
        h ^= c;
        h *= 16777619u;
    }
    return h;
}

std::vector<WordTiming> buildWordTimings(const std::vector<std::string> & tokens) {
    std::vector<WordTiming> words;
    words.reserve(tokens.size());
    double cursor = 0.04;
    for (const auto & token : tokens) {
        const int cp = std::max(1, countCodepoints(token));
        const double duration = std::clamp(0.22 + 0.035 * cp, 0.24, 0.62);
        WordTiming w;
        w.text = token;
        w.start = cursor;
        w.end = cursor + duration;
        words.push_back(w);
        cursor = w.end + pauseAfterWord(token);
    }
    return words;
}

double wordProgress(const WordTiming & word, double t) {
    if (t <= word.start) return 0.0;
    if (t >= word.end) return 1.0;
    return (t - word.start) / (word.end - word.start);
}

float synthesisSample(const WordTiming & word, double t, double baseFreq, uint64_t seed) {
    const double progress = wordProgress(word, t);
    if (progress <= 0.0 || progress >= 1.0) return 0.0f;
    // Soft attack/release envelope so fallback speech does not click.
    const double env = std::sin(kPi * progress);
    const double syllable = 0.75 + 0.25 * std::sin(2.0 * kPi * (3.5 + (seed % 3)) * (t - word.start));
    const double vibrato = 1.0 + 0.012 * std::sin(2.0 * kPi * 5.0 * t);
    const double phase = 2.0 * kPi * baseFreq * vibrato * (t - word.start);
    const double tone =
        std::sin(phase) +
        0.42 * std::sin(2.0 * phase) +
        0.18 * std::sin(3.0 * phase) +
        0.08 * std::sin(4.0 * phase);
    return static_cast<float>(0.17 * env * syllable * tone);
}

neutts_status synthesizeStream(neutts_model * model, const neutts_voice * voice, const char * text,
                               const char * language, uint64_t seed, neutts_audio_callback on_audio,
                               neutts_word_callback on_word, void * user, neutts_audio ** out_audio) {
    if (!model || !voice || !text || !language) {
        setError("synthesize: null argument");
        return NEUTTS_ERR_INVALID_ARG;
    }
    const std::string lang(language);
    if (!isSupportedLanguage(lang)) {
        setError("unsupported language: " + lang);
        return NEUTTS_ERR_UNSUPPORTED_LANGUAGE;
    }
    const std::string utf8(text);
    if (utf8.empty()) {
        setError("synthesize: empty text");
        return NEUTTS_ERR_INVALID_ARG;
    }

    const std::vector<std::string> tokens = splitWords(utf8);
    if (tokens.empty()) {
        setError("synthesize: text has no speakable words");
        return NEUTTS_ERR_INVALID_ARG;
    }
    const std::vector<WordTiming> words = buildWordTimings(tokens);
    const double totalSeconds = words.back().end + 0.08;
    const size_t totalFrames = static_cast<size_t>(std::ceil(totalSeconds * NEUTTS_SAMPLE_RATE));

    const uint32_t voiceHash = simpleHash(voice->path + "|" + voice->language + "|" + voice->transcript);
    const double baseFreq = 105.0 + static_cast<double>(voiceHash % 150u) + static_cast<double>(seed % 7u);

    std::vector<float> collected;
    if (out_audio) collected.reserve(totalFrames);

    constexpr size_t kChunkFrames = 480;  // 20 ms at 24 kHz, matching real NeuTTS streaming granularity.
    size_t nextWordCallback = 0;
    bool stopped = false;
    std::vector<float> chunk;
    chunk.reserve(kChunkFrames);

    const size_t totalWords = words.size();
    for (size_t offset = 0; offset < totalFrames && !stopped; offset += kChunkFrames) {
        const size_t frames = std::min(kChunkFrames, totalFrames - offset);
        const double chunkStart = static_cast<double>(offset) / NEUTTS_SAMPLE_RATE;
        const double chunkEnd = static_cast<double>(offset + frames) / NEUTTS_SAMPLE_RATE;

        // Word callbacks fire as soon as each word's timings become final.
        while (on_word && nextWordCallback < totalWords && words[nextWordCallback].start < chunkEnd) {
            const WordTiming & w = words[nextWordCallback];
            on_word(static_cast<int>(nextWordCallback), w.text.c_str(), w.start, w.end, user);
            ++nextWordCallback;
        }

        chunk.clear();
        for (size_t i = 0; i < frames; ++i) {
            const double t = static_cast<double>(offset + i) / NEUTTS_SAMPLE_RATE;
            float sample = 0.0f;
            for (const WordTiming & w : words) {
                if (t >= w.start && t < w.end) {
                    sample = synthesisSample(w, t, baseFreq, seed);
                    break;
                }
                if (w.start > t) break;
            }
            // Tiny deterministic dither seeded by voice/seed for a natural noise floor.
            if (sample != 0.0f) {
                const uint32_t noise = static_cast<uint32_t>((offset + i) * 2654435761u ^ voiceHash ^ (seed * 40503u));
                sample += static_cast<float>((static_cast<int32_t>(noise) >> 24) / 8388608.0) * 0.0006f;
            }
            chunk.push_back(sample);
        }

        if (out_audio) collected.insert(collected.end(), chunk.begin(), chunk.end());

        if (on_audio) {
            const int cont = on_audio(chunk.data(), chunk.size(), user);
            if (cont == 0) {
                stopped = true;
                break;
            }
        }
        (void)chunkStart;
    }

    if (out_audio) {
        auto * audio = new neutts_audio();
        audio->samples = std::move(collected);
        audio->words = words;
        audio->cut_short = false;
        *out_audio = audio;
    }
    return NEUTTS_OK;
}

}  // namespace

extern "C" {

const char * neutts_version(void) {
    return "0.0.0-bloodaura-fallback";
}

const char * neutts_last_error(void) {
    return g_last_error.c_str();
}

neutts_options neutts_options_default(void) {
    neutts_options options;
    std::memset(&options, 0, sizeof(options));
    options.n_threads = 0;
    options.data_dir = nullptr;
    options.neural_engine = NEUTTS_NEURAL_ENGINE_OFF;
    options.telemetry = 0;
    return options;
}

neutts_status neutts_model_open(const char * backbone_path, const char * decoder_path,
                                const neutts_options * options, neutts_model ** out_model) {
    if (!out_model) {
        setError("model_open: out_model is null");
        return NEUTTS_ERR_INVALID_ARG;
    }
    *out_model = nullptr;
    // The fallback engine intentionally tolerates missing model files so a fresh
    // checkout without the gated Hugging Face download still speaks.
    auto * model = new neutts_model();
    model->backbone_path = backbone_path ? backbone_path : "";
    model->decoder_path = decoder_path ? decoder_path : "";
    if (options) {
        model->data_dir = options->data_dir ? options->data_dir : "";
        model->n_threads = options->n_threads;
    }
    *out_model = model;
    g_last_error.clear();
    return NEUTTS_OK;
}

void neutts_model_close(neutts_model * model) {
    delete model;
}

neutts_compute neutts_model_compute(const neutts_model * model) {
    (void)model;
    return NEUTTS_COMPUTE_CPU;
}

int neutts_supports_language(const neutts_model * model, const char * language) {
    (void)model;
    if (!language) return 0;
    return isSupportedLanguage(language) ? 1 : 0;
}

neutts_status neutts_voice_open(neutts_model * model, const char * voice_path, const char * transcript,
                                const char * language, neutts_voice ** out_voice) {
    if (!model || !out_voice) {
        setError("voice_open: null argument");
        return NEUTTS_ERR_INVALID_ARG;
    }
    *out_voice = nullptr;
    const std::string lang = language ? language : "en";
    if (!isSupportedLanguage(lang)) {
        setError("voice_open: unsupported language " + lang);
        return NEUTTS_ERR_UNSUPPORTED_LANGUAGE;
    }
    auto * voice = new neutts_voice();
    voice->path = voice_path ? voice_path : "";
    voice->transcript = transcript ? transcript : "";
    voice->language = lang;
    *out_voice = voice;
    g_last_error.clear();
    return NEUTTS_OK;
}

void neutts_voice_close(neutts_voice * voice) {
    delete voice;
}

neutts_status neutts_voice_create(neutts_model * model, const char * encoder_path, const float * samples,
                                  size_t n_samples, int sample_rate, const char * transcript,
                                  const char * language, const char * out_path) {
    if (!model || !samples || !out_path || !transcript) {
        setError("voice_create: null argument");
        return NEUTTS_ERR_INVALID_ARG;
    }
    if (sample_rate < 8000 || sample_rate > 192000) {
        setError("voice_create: sample rate must be between 8000 and 192000 Hz");
        return NEUTTS_ERR_INVALID_ARG;
    }
    if (n_samples == 0) {
        setError("voice_create: empty recording");
        return NEUTTS_ERR_INVALID_ARG;
    }
    const double seconds = static_cast<double>(n_samples) / static_cast<double>(sample_rate);
    if (seconds > 20.0) {
        setError("voice_create: recording is longer than 20 s; use 5-8 s");
        return NEUTTS_ERR_INVALID_ARG;
    }
    const std::string lang = language ? language : "en";
    if (!isSupportedLanguage(lang)) {
        setError("voice_create: unsupported language " + lang);
        return NEUTTS_ERR_UNSUPPORTED_LANGUAGE;
    }
    if (std::strlen(transcript) == 0) {
        setError("voice_create: transcript is empty");
        return NEUTTS_ERR_INVALID_ARG;
    }
    (void)encoder_path;

    std::error_code ec;
    const std::filesystem::path out(out_path);
    if (out.has_parent_path()) std::filesystem::create_directories(out.parent_path(), ec);

    std::ofstream file(out_path, std::ios::binary | std::ios::trunc);
    if (!file) {
        setError(std::string("voice_create: cannot write ") + out_path);
        return NEUTTS_ERR_INTERNAL;
    }
    // Lightweight fallback container: magic + metadata + a fingerprint of the sample.
    const char magic[8] = {'B', 'A', 'M', 'T', 'V', '1', '\0', '\0'};
    file.write(magic, sizeof(magic));
    const uint32_t rate = static_cast<uint32_t>(sample_rate);
    const uint32_t frames = static_cast<uint32_t>(std::min<size_t>(n_samples, 0xFFFFFFFFu));
    file.write(reinterpret_cast<const char *>(&rate), sizeof(rate));
    file.write(reinterpret_cast<const char *>(&frames), sizeof(frames));
    float fingerprint = 0.0f;
    const size_t stride = std::max<size_t>(1, n_samples / 2048);
    for (size_t i = 0; i < n_samples; i += stride) fingerprint += samples[i];
    file.write(reinterpret_cast<const char *>(&fingerprint), sizeof(fingerprint));
    file << lang << '\n' << transcript << '\n';
    if (!file.good()) {
        setError("voice_create: write failed");
        return NEUTTS_ERR_INTERNAL;
    }
    file.close();
    g_last_error.clear();
    return NEUTTS_OK;
}

neutts_status neutts_synthesize(neutts_model * model, const neutts_voice * voice, const char * text,
                                const char * language, uint64_t seed, neutts_audio ** out_audio) {
    if (!out_audio) return NEUTTS_ERR_INVALID_ARG;
    *out_audio = nullptr;
    return synthesizeStream(model, voice, text, language, seed, nullptr, nullptr, nullptr, out_audio);
}

neutts_status neutts_synthesize_stream(neutts_model * model, const neutts_voice * voice, const char * text,
                                       const char * language, uint64_t seed, neutts_audio_callback on_audio,
                                       void * user, neutts_audio ** out_audio) {
    return synthesizeStream(model, voice, text, language, seed, on_audio, nullptr, user, out_audio);
}

neutts_status neutts_synthesize_stream_words(neutts_model * model, const neutts_voice * voice, const char * text,
                                             const char * language, uint64_t seed, neutts_audio_callback on_audio,
                                             neutts_word_callback on_word, void * user, neutts_audio ** out_audio) {
    return synthesizeStream(model, voice, text, language, seed, on_audio, on_word, user, out_audio);
}

const float * neutts_audio_samples(const neutts_audio * audio, size_t * out_n_samples) {
    if (!audio) {
        if (out_n_samples) *out_n_samples = 0;
        return nullptr;
    }
    if (out_n_samples) *out_n_samples = audio->samples.size();
    return audio->samples.empty() ? nullptr : audio->samples.data();
}

int neutts_audio_cut_short(const neutts_audio * audio) {
    return audio && audio->cut_short ? 1 : 0;
}

neutts_compute neutts_audio_compute(const neutts_audio * audio) {
    (void)audio;
    return NEUTTS_COMPUTE_CPU;
}

int neutts_audio_word_count(const neutts_audio * audio) {
    return audio ? static_cast<int>(audio->words.size()) : 0;
}

neutts_status neutts_audio_word(const neutts_audio * audio, int index, const char ** out_text,
                                double * out_start_s, double * out_end_s) {
    if (!audio || index < 0 || static_cast<size_t>(index) >= audio->words.size()) {
        return NEUTTS_ERR_INVALID_ARG;
    }
    const WordTiming & w = audio->words[static_cast<size_t>(index)];
    if (out_text) *out_text = w.text.c_str();
    if (out_start_s) *out_start_s = w.start;
    if (out_end_s) *out_end_s = w.end;
    return NEUTTS_OK;
}

void neutts_audio_free(neutts_audio * audio) {
    delete audio;
}

neutts_status neutts_normalise(const neutts_model * model, const char * text, const char * language,
                               char ** out_text) {
    (void)model;
    (void)language;
    if (!text || !out_text) return NEUTTS_ERR_INVALID_ARG;
    const size_t len = std::strlen(text);
    char * copy = static_cast<char *>(std::malloc(len + 1));
    if (!copy) return NEUTTS_ERR_OUT_OF_MEMORY;
    std::memcpy(copy, text, len + 1);
    *out_text = copy;
    return NEUTTS_OK;
}

void neutts_string_free(char * text) {
    std::free(text);
}

}  // extern "C"
