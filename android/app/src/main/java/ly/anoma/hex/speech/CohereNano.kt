package ly.anoma.hex.speech

/** Labs › Cohere Nano dictation: Cohere Transcribe 2 Nano (cohere_v2, 14 languages including Arabic) through
 * transcribe.cpp, in libhexenglish.so, on the CPU only, from the file ModelStore verified. */
internal object CohereNano {
    init { System.loadLibrary("hexenglish") }
    /** A session, or 0 when it failed ([outOfMemory] says whether memory was why). */
    external fun load(file: String, threads: Int): Long
    external fun outOfMemory(): Boolean
    external fun free(handle: Long)
    /** UTF-8 text, or null when it failed or [abort] stopped it. [language] is a short code such as "en" or "ar", or
     * null to let the model detect the language. */
    external fun decode(handle: Long, pcm: ShortArray, count: Int, language: String?, job: Long): ByteArray?
    external fun abort(job: Long)
}