package ly.anoma.hex.speech

/** The optional speech model: Cohere Transcribe 2 Nano (14 languages including Arabic) through tstt, in libhexnano.so,
 * on the CPU only, from the file ModelStore verified. */
internal object CohereNano {
    init { System.loadLibrary("hexnano") }
    /** A model, or 0 when it failed. */
    external fun load(file: String, threads: Int): Long
    external fun free(handle: Long)
    /** UTF-8: the detected language's code (empty with a hint) on the first line, then the text; null when it failed or
     * [abort] discarded it. [language] is a short code such as "en" or "ar"; "" detects it among [allowed]
     * (comma-separated), whose first is kept for a clip too short or unclear to tell. */
    external fun decode(handle: Long, pcm: ShortArray, count: Int, language: String, allowed: String, job: Long): ByteArray?
    external fun abort(job: Long)
}
