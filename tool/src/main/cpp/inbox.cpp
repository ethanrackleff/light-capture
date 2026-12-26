#include <jni.h>
#include "whisper.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace {
constexpr int rate = WHISPER_SAMPLE_RATE;
constexpr int max_samples = rate * 180;
constexpr int frame = rate / 50;

// Normalize a floating-point copy of the in-memory PCM samples.
std::vector<float> prepare(JNIEnv *env, jbyteArray pcm) {
    const int count = env->GetArrayLength(pcm) / 2;
    if (count < 5 * frame || count > max_samples) return {};
    std::vector<float> audio(count);
    jbyte bytes[8192];
    float peak = 0.f;
    for (int start = 0; start < count; ) {
        const int n = std::min(count - start, int(sizeof(bytes) / 2));
        env->GetByteArrayRegion(pcm, 2 * start, 2 * n, bytes);
        if (env->ExceptionCheck()) return {};
        for (int i = 0; i < n; ++i) {
            const int sample = 256 * int(bytes[2*i+1]) + uint8_t(bytes[2*i]);
            audio[start+i] = sample / 32768.f;
            peak = std::max(peak, std::abs(audio[start+i]));
        }
        start += n;
    }
    // Avoid feeding digital silence or a lone tap to the decoder. Keep pauses
    // inside a note and leave a generous margin around the first and last word.
    int first = count, last = 0, active = 0;
    for (int start = 0; start < count; start += frame) {
        const int end = std::min(start + frame, count);
        float sum = 0.f, power = 0.f;
        for (int i = start; i < end; ++i) {
            sum += audio[i];
            power += audio[i] * audio[i];
        }
        const float mean = sum / (end - start);
        if (power / (end - start) - mean * mean > 0.000001f) {
            first = std::min(first, start);
            last = end;
            ++active;
        }
    }
    if (active < 4) return {};
    audio.resize(std::min(count, last + rate / 2));
    audio.erase(audio.begin(), audio.begin() + std::max(0, first - rate / 3));
    const float gain = std::clamp(0.65f / peak, 1.f, 8.f);
    for (float &x : audio) x *= gain;
    // A little trailing silence lets Whisper finish a word right before Stop.
    audio.resize(std::max(size_t(rate), audio.size() + rate / 4), 0.f);
    return audio;
}

jbyteArray fail(JNIEnv *env) {
    if (!env->ExceptionCheck()) {
        auto type = env->FindClass("java/io/IOException");
        if (type) env->ThrowNew(type, "Offline transcription failed");
    }
    return nullptr;
}
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_dev_rackleff_inbox_NativeSpeech_decode(JNIEnv *env, jobject, jstring path, jbyteArray pcm) {
    try {
        auto audio = prepare(env, pcm);
        if (env->ExceptionCheck()) return nullptr;
        if (audio.empty()) return env->NewByteArray(0);

        // Keep voice notes out of logcat. Do not reuse text across recordings.
        whisper_log_set([](enum ggml_log_level, const char *, void *) {}, nullptr);
        auto options = whisper_context_default_params();
        options.use_gpu = false;
        const char *name = env->GetStringUTFChars(path, nullptr);
        if (!name) return nullptr;
        auto release = [env, path](const char *p) { env->ReleaseStringUTFChars(path, p); };
        std::unique_ptr<const char, decltype(release)> file(name, release);
        std::unique_ptr<whisper_context, decltype(&whisper_free)> ctx(
            whisper_init_from_file_with_params(file.get(), options), whisper_free);
        if (!ctx) return fail(env);

        // Decode the whole note. Whisper handles the boundaries between
        // windows, so a pause does not cut a sentence into isolated words.
        auto params = whisper_full_default_params(WHISPER_SAMPLING_BEAM_SEARCH);
        params.language = "en";
        params.translate = false;
        params.n_threads = 4;
        params.print_progress = params.print_realtime = params.print_timestamps = params.print_special = false;
        params.suppress_blank = params.suppress_nst = true;
        params.no_context = true;
        params.temperature = 0.f;
        params.temperature_inc = 0.f;
        params.beam_search.beam_size = 5;
        if (whisper_full(ctx.get(), params, audio.data(), int(audio.size())) != 0) return fail(env);
        std::string text;
        for (int i = 0; i < whisper_full_n_segments(ctx.get()); ++i) {
            const char *segment = whisper_full_get_segment_text(ctx.get(), i);
            if (segment) text += segment;
        }
        // JNI's NewStringUTF accepts modified UTF-8. Preserve normal UTF-8
        // punctuation and non-BMP characters by decoding in Kotlin instead.
        auto result = env->NewByteArray(jsize(text.size()));
        if (result && !text.empty())
            env->SetByteArrayRegion(result, 0, jsize(text.size()), reinterpret_cast<const jbyte *>(text.data()));
        return result;
    } catch (...) {
        return fail(env);
    }
}
