package ly.anoma.hex.speech

/** The optional speech model: Cohere Transcribe 2 Nano (cohere_v2, 14 languages including Arabic) through
 * transcribe.cpp, in libhexenglish.so, on the CPU only, from the file ModelStore verified. */
internal object CohereNano {
    init { loadEngineLibrary() }
    /** A session, or 0 when it failed ([outOfMemory] says whether memory was why). */
    /** [repack] lays the weights out for this processor's faster kernels; false, for the speed test, leaves them as
     * the file has them. */
    external fun load(file: String, threads: Int, repack: Boolean): Long
    external fun outOfMemory(): Boolean
    external fun free(handle: Long)
    /** UTF-8: the detected language's code (empty with a hint) on the first line, then the text; null when it failed or
     * [abort] stopped it. [language] is a short code such as "en" or "ar"; null detects it among [allowed], whose first
     * is kept for a clip too short to tell. */
    external fun decode(handle: Long, pcm: ShortArray, count: Int, language: String?, allowed: Array<String>?, job: Long): ByteArray?
    external fun abort(job: Long)
}