#include <jni.h>

#include <algorithm>
#include <atomic>
#include <string>
#include <vector>

#include "blood/blood_stt.h"

// Cohere Transcribe 2 Nano with custom vocabulary, through blood-stt (blood/README.md), on the CPU only, from the file
// ModelStore verified. One session at a time, under SpeechModel's lock; only [abandon] comes from another thread.

// The dictation the person discarded, by MicCapture's job number: the decode can't be stopped part way, so its text is
// dropped instead.
static std::atomic<jlong> abandoned{0};

static std::string utf(JNIEnv *env, jbyteArray value) {
    std::string out(value ? env->GetArrayLength(value) : 0, '\0');
    if (!out.empty()) env->GetByteArrayRegion(value, 0, static_cast<jsize>(out.size()), reinterpret_cast<jbyte *>(out.data()));
    return out;
}
static const uint8_t *bytes(const std::string &text) { return reinterpret_cast<const uint8_t *>(text.data()); }

extern "C" JNIEXPORT jlong JNICALL
Java_ly_anoma_hex_speech_CohereWords_load(JNIEnv *env, jobject, jbyteArray file, jint threads) {
    const std::string path = utf(env, file);
    uint8_t why[256] = {};
    return static_cast<jlong>(bs_open(bytes(path), path.size(), std::clamp<int>(threads, 1, 4), why, sizeof why));
}

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_CohereWords_free(JNIEnv *, jobject, jlong handle) { bs_close(static_cast<uint64_t>(handle)); }

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_CohereWords_abort(JNIEnv *, jobject, jlong job) { abandoned.store(job); }

extern "C" JNIEXPORT jbyteArray JNICALL
Java_ly_anoma_hex_speech_CohereWords_decode(JNIEnv *env, jobject, jlong handle, jshortArray samples, jint count,
                                            jbyteArray languages, jbyteArray terms, jlong job) {
    if (!handle || !samples || count < 1 || count > env->GetArrayLength(samples) || abandoned.load() == job) return nullptr;
    std::vector<float> pcm(count);
    jshort page[2048];
    for (int i = 0; i < count; i += 2048) {
        const int n = std::min(2048, count - i);
        env->GetShortArrayRegion(samples, i, n, page);
        if (env->ExceptionCheck()) return nullptr;
        for (int j = 0; j < n; ++j) pcm[i + j] = page[j] / 32768.0f;
    }
    const std::string among = utf(env, languages), words = utf(env, terms);
    // At most 60 s of speech, at under 160 bytes of text a second.
    std::vector<uint8_t> text(count / 100 + 1024);
    const int64_t length = bs_hear(static_cast<uint64_t>(handle), pcm.data(), pcm.size(), bytes(among), among.size(),
                                   bytes(words), words.size(), text.data(), text.size());
    if (length < 1 || length > static_cast<int64_t>(text.size()) || abandoned.load() == job) return nullptr;
    auto result = env->NewByteArray(static_cast<jsize>(length));
    if (result) env->SetByteArrayRegion(result, 0, static_cast<jsize>(length), reinterpret_cast<const jbyte *>(text.data()));
    return result;
}
