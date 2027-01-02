#include <jni.h>

#include <algorithm>
#include <atomic>
#include <string>
#include <vector>

#include "tstt.h"

// The optional speech model: Cohere Transcribe 2 Nano through tstt (vendored in tstt/), on the CPU only, from the file
// ModelStore verified. One session at a time, under SpeechModel's lock; only [abandon] comes from another thread.

// The dictation the person discarded (✕, or Home's Cancel), by MicCapture's job number. tstt can't be stopped part
// way, so its text is dropped instead.
static std::atomic<jlong> abandoned{0};

static std::string utf(JNIEnv *env, jstring value) {
    if (!value) return {};
    const char *chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(value, chars);
    return out;
}

extern "C" JNIEXPORT jlong JNICALL
Java_ly_anoma_hex_speech_CohereNano_load(JNIEnv *env, jobject, jstring file, jint threads) {
    tstt_model *model = tstt_load(utf(env, file).c_str());
    if (!model) return 0;
    tstt_set_threads(model, std::clamp<int>(threads, 1, 4));
    // Cleanup of fillers and repetitions is what dictation wants.
    tstt_set_mode(model, "clean");
    return reinterpret_cast<jlong>(model);
}

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_CohereNano_free(JNIEnv *, jobject, jlong handle) {
    tstt_free(reinterpret_cast<tstt_model *>(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_CohereNano_abort(JNIEnv *, jobject, jlong job) { abandoned.store(job); }

extern "C" JNIEXPORT jbyteArray JNICALL
Java_ly_anoma_hex_speech_CohereNano_decode(JNIEnv *env, jobject, jlong handle, jshortArray samples, jint count,
                                           jstring language, jstring allowed, jlong job) {
    auto model = reinterpret_cast<tstt_model *>(handle);
    if (!model || !samples || count < 1 || count > env->GetArrayLength(samples) || abandoned.load() == job) return nullptr;
    std::vector<float> pcm(count);
    jshort page[2048];
    for (int i = 0; i < count; i += 2048) {
        const int n = std::min(2048, count - i);
        env->GetShortArrayRegion(samples, i, n, page);
        if (env->ExceptionCheck()) return nullptr;
        for (int j = 0; j < n; ++j) pcm[i + j] = page[j] / 32768.0f;
    }
    // A short code such as "en" or "ar"; or "" to detect it among [allowed], comma-separated, the first kept when unsure.
    if (tstt_set_language(model, utf(env, language).c_str()) != 0) return nullptr;
    tstt_set_allowed(model, utf(env, allowed).c_str());
    // At most 60 s of speech, at under 160 bytes of text a second.
    std::vector<char> text(count / 100 + 1024);
    if (tstt_transcribe(model, pcm.data(), count, text.data(), text.size()) < 0 || abandoned.load() == job) return nullptr;
    // The language it detected (empty with a hint) on the first line, then the text.
    std::string body(text.data());
    for (char &ch : body) if (ch == '\n') ch = ' ';
    const std::string bytes = std::string(tstt_detected_language(model)) + '\n' + body;
    auto result = env->NewByteArray(static_cast<jsize>(bytes.size()));
    if (result) env->SetByteArrayRegion(result, 0, static_cast<jsize>(bytes.size()), reinterpret_cast<const jbyte *>(bytes.data()));
    return result;
}
