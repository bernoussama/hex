package ly.anoma.hex.speech

/** Cuts a recording still under way at its pauses, so the pieces can be transcribed while the person speaks and only the
 * last is left after ✓. Fed the recording's blocks in order; a piece is at least [MIN_PIECE_MS] to the end of its speech,
 * as shorter ones give the model too little to tell the language and punctuate from, and ends in the middle of a pause
 * of [PIECE_PAUSE_MS] or more. */
internal class PauseCutter(private val rate: Int = 16_000) {
    private var from = 0
    private var voicedEnd = 0

    /** The sample to cut at, once the [n] samples at [at] complete a pause; else null. */
    fun block(at: Int, n: Int, voiced: Boolean): Int? {
        val end = at + n
        if (voiced) { voicedEnd = end; return null }
        if (voicedEnd - from < rate / 1000 * MIN_PIECE_MS || end - voicedEnd < rate / 1000 * PIECE_PAUSE_MS) return null
        from = voicedEnd + (end - voicedEnd) / 2
        return from
    }
}

internal const val MIN_PIECE_MS = 5000
internal const val PIECE_PAUSE_MS = 600

/** The pieces' texts as one, with no space between Chinese ones. */
internal fun joinPieces(pieces: List<String>, language: DictationLanguage) =
    pieces.filter { it.isNotEmpty() }.joinToString(if (language == DictationLanguage.Chinese) "" else " ")
