/*
 * Blood Aura fallback mirror of the NeuTTS Mini 1 C API
 * (github.com/neuphonic/neutts runtime/include/neutts.h).
 *
 * Used ONLY when libs/neutts.aar is absent so a clean checkout still builds and
 * the full JNI + Kotlin pipeline can be exercised on CI/emulator with a
 * deterministic local formant synthesizer. As soon as neutts.aar is present,
 * the build uses the real header from the prefab package instead of this file.
 */
#ifndef NEUTTS_H
#define NEUTTS_H

#include <stddef.h>
#include <stdint.h>

#if defined(_WIN32) && defined(NEUTTS_EXPORTS)
#    define NEUTTS_API __declspec(dllexport)
#elif defined(_WIN32)
#    define NEUTTS_API
#else
#    define NEUTTS_API __attribute__((visibility("default")))
#endif

#ifdef __cplusplus
extern "C" {
#endif

#define NEUTTS_SAMPLE_RATE 24000

typedef enum {
    NEUTTS_OK = 0,
    NEUTTS_ERR_INVALID_ARG,
    NEUTTS_ERR_NOT_FOUND,
    NEUTTS_ERR_INVALID_MODEL,
    NEUTTS_ERR_INVALID_VOICE,
    NEUTTS_ERR_UNSUPPORTED_LANGUAGE,
    NEUTTS_ERR_OUT_OF_MEMORY,
    NEUTTS_ERR_INTERNAL,
} neutts_status;

typedef struct neutts_model neutts_model;
typedef struct neutts_voice neutts_voice;
typedef struct neutts_audio neutts_audio;

typedef enum {
    NEUTTS_NEURAL_ENGINE_BACKGROUND = 0,
    NEUTTS_NEURAL_ENGINE_AT_OPEN,
    NEUTTS_NEURAL_ENGINE_OFF,
} neutts_neural_engine;

typedef struct {
    int          n_threads;
    const char * data_dir;
    int          neural_engine;
    int          telemetry;
    int          reserved[4];
} neutts_options;

typedef enum {
    NEUTTS_COMPUTE_CPU = 0,
    NEUTTS_COMPUTE_CPU_LOADING,
    NEUTTS_COMPUTE_NEURAL_ENGINE,
} neutts_compute;

typedef int (*neutts_audio_callback)(const float * samples, size_t n_samples, void * user);
typedef void (*neutts_word_callback)(int index, const char * text, double start_s, double end_s, void * user);

NEUTTS_API const char *    neutts_version(void);
NEUTTS_API const char *    neutts_last_error(void);
NEUTTS_API neutts_options  neutts_options_default(void);

NEUTTS_API neutts_status   neutts_model_open(const char * backbone_path, const char * decoder_path,
                                             const neutts_options * options, neutts_model ** out_model);
NEUTTS_API void            neutts_model_close(neutts_model * model);
NEUTTS_API neutts_compute  neutts_model_compute(const neutts_model * model);
NEUTTS_API int             neutts_supports_language(const neutts_model * model, const char * language);

NEUTTS_API neutts_status   neutts_voice_open(neutts_model * model, const char * voice_path, const char * transcript,
                                             const char * language, neutts_voice ** out_voice);
NEUTTS_API void            neutts_voice_close(neutts_voice * voice);

NEUTTS_API neutts_status   neutts_voice_create(neutts_model * model, const char * encoder_path, const float * samples,
                                               size_t n_samples, int sample_rate, const char * transcript,
                                               const char * language, const char * out_path);

NEUTTS_API neutts_status   neutts_synthesize(neutts_model * model, const neutts_voice * voice, const char * text,
                                             const char * language, uint64_t seed, neutts_audio ** out_audio);

NEUTTS_API neutts_status   neutts_synthesize_stream(neutts_model * model, const neutts_voice * voice,
                                                    const char * text, const char * language, uint64_t seed,
                                                    neutts_audio_callback on_audio, void * user,
                                                    neutts_audio ** out_audio);

NEUTTS_API neutts_status   neutts_synthesize_stream_words(neutts_model * model, const neutts_voice * voice,
                                                          const char * text, const char * language, uint64_t seed,
                                                          neutts_audio_callback on_audio, neutts_word_callback on_word,
                                                          void * user, neutts_audio ** out_audio);

NEUTTS_API const float *   neutts_audio_samples(const neutts_audio * audio, size_t * out_n_samples);
NEUTTS_API int             neutts_audio_cut_short(const neutts_audio * audio);
NEUTTS_API neutts_compute  neutts_audio_compute(const neutts_audio * audio);
NEUTTS_API int             neutts_audio_word_count(const neutts_audio * audio);
NEUTTS_API neutts_status   neutts_audio_word(const neutts_audio * audio, int index, const char ** out_text,
                                             double * out_start_s, double * out_end_s);
NEUTTS_API void            neutts_audio_free(neutts_audio * audio);

NEUTTS_API neutts_status   neutts_normalise(const neutts_model * model, const char * text, const char * language,
                                            char ** out_text);
NEUTTS_API void            neutts_string_free(char * text);

#ifdef __cplusplus
}
#endif

#endif /* NEUTTS_H */
