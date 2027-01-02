package ly.anoma.hex.speech

/** Cohere Transcribe 2 Nano with custom vocabulary, through blood-stt, in libhexblood.so, on the CPU only, from the file
 * ModelStore verified. Text crosses as UTF-8: JNI's own strings encode characters past U+FFFF differently. */
internal object CohereWords {
    init {
        if (!runsBlood(cpuInfo())) throw UnsatisfiedLinkError("libhexblood needs ARMv8.2's dot-product instructions")
        System.loadLibrary("hexblood")
    }
    /** A model, or 0 when it failed. */
    external fun load(file: ByteArray, threads: Int): Long
    external fun free(handle: Long)
    /** The language heard among [languages] (comma-separated codes, the first kept when unsure) on the first line, then the
     * text; null when it failed or [abort] discarded it. [terms] are spellings to listen for, one a line. */
    external fun decode(handle: Long, pcm: ShortArray, count: Int, languages: ByteArray, terms: ByteArray, job: Long): ByteArray?
    external fun abort(job: Long)
}
