package ly.anoma.hex.speech

/** The model a dictation runs on: today's ([Standard]), Labs › Faster English dictation's ([English]) or Labs ›
 * Cohere Nano dictation's ([Cohere]). */
internal enum class Engine { Standard, English, Cohere }

/** The languages Cohere Transcribe 2 Nano takes (the DictationLanguage codes of its 14 languages, less the ones
 * Hex has no dictation language for yet); anything else stays with today's model. */
private val COHERE_LANGUAGES = setOf("en", "es", "de", "fr", "it", "nl", "pt", "pl", "zh", "ar")

/** The language hint for Cohere Nano, or null when a dictation stays with today's model: the lab off, a translation
 * (only Whisper translates), or a language the model doesn't take. */
internal fun cohereLanguage(options: SpeechOptions): String? =
    if (options.cohereNano && !options.translate) options.spoken.code.takeIf { it in COHERE_LANGUAGES } else null

/** The model a dictation runs on, decided from the options captured when the dictation started, so changing the
 * language before it finishes doesn't move it. Cohere Nano takes every language it supports when its lab is on and its
 * model is downloaded (a missing or failed model falls back to today's). Faster English dictation takes English, and
 * only English, and stays with today's model for a translation or while Automatic chooses among several languages. */
internal fun engineFor(options: SpeechOptions): Engine = when {
    cohereLanguage(options) != null -> Engine.Cohere
    options.fastEnglish && options.spoken == DictationLanguage.English && !options.translate && options.candidates.size <= 1 -> Engine.English
    else -> Engine.Standard
}

/** Why the faster model couldn't run: no verified file (missing, or failing its SHA-256), Android short of memory for
 * it (before loading it, or its load ran out), or a load that failed otherwise. */
internal enum class Unready { NoFile, LowMemory, LoadFailed }

/** What the faster model did with a dictation. */
internal sealed interface EnglishResult {
    data class Text(val text: String) : EnglishResult
    data class Unavailable(val why: Unready) : EnglishResult
    /** It ran and failed, or the person discarded the dictation while it ran. */
    data object Failed : EnglishResult
}

/** The model that wrote a dictation, for Labs › Diagnostics' last dictation: today's, the faster one, Cohere Nano, or
 * today's after the fast one couldn't run ([Unready] says why) or failed. */
internal enum class RanOn { Standard, Faster, NoFile, LowMemory, LoadFailed, FasterFailed, Cohere, CohereNoFile, CohereLowMemory, CohereLoadFailed, CohereFailed }

/** What Labs › Automatic listens for the language chose for a dictation among [candidates] (the keyboard's language first):
 * the one it was written in ([chosen], an index), each candidate's probability among them and the choice's microseconds.
 * [probabilities] is null when there was one candidate, so nothing was chosen. */
internal class LanguageChoice(val candidates: List<DictationLanguage>, val chosen: Int, val probabilities: List<Double>?,
                              val micros: Long = 0) {
    val language get() = candidates[chosen]
}

/** A dictation's text (null when it failed), the model that wrote it and, with Labs › Automatic listens for the language,
 * what it chose. */
internal data class Decoded(val text: String?, val ran: RanOn = RanOn.Standard, val choice: LanguageChoice? = null) {
    /** A shortage of memory sent it to today's model. */
    val lowMemory get() = ran == RanOn.LowMemory || ran == RanOn.CohereLowMemory
}

/** Runs the faster model on [pcm] when [engine] says so. When it can't, or it fails, the same audio goes to today's
 * model, so nothing said is lost; only a dictation the person discarded ([abandoned]) is not tried again. */
internal fun transcribe(engine: Engine, pcm: ShortArray, count: Int, abandoned: () -> Boolean,
                        english: (ShortArray, Int) -> EnglishResult, cohere: (ShortArray, Int) -> EnglishResult,
                        standard: (ShortArray, Int) -> String?): Decoded {
    if (engine == Engine.Standard) return Decoded(standard(pcm, count))
    val fast = if (engine == Engine.Cohere) cohere else english
    val wrote = if (engine == Engine.Cohere) RanOn.Cohere else RanOn.Faster
    return when (val result = fast(pcm, count)) {
        is EnglishResult.Text -> Decoded(result.text, wrote)
        is EnglishResult.Unavailable -> Decoded(standard(pcm, count), when (result.why) {
            Unready.NoFile -> if (engine == Engine.Cohere) RanOn.CohereNoFile else RanOn.NoFile
            Unready.LowMemory -> if (engine == Engine.Cohere) RanOn.CohereLowMemory else RanOn.LowMemory
            Unready.LoadFailed -> if (engine == Engine.Cohere) RanOn.CohereLoadFailed else RanOn.LoadFailed
        })
        EnglishResult.Failed -> if (abandoned()) Decoded(null, wrote)
            else Decoded(standard(pcm, count), if (engine == Engine.Cohere) RanOn.CohereFailed else RanOn.FasterFailed)
    }
}

/** Custom vocabulary for today's model: Whisper's initial prompt, as it has always been. The faster model takes the
 * terms themselves. */
internal fun whisperPrompt(vocabulary: List<String>) = vocabulary.takeIf { it.isNotEmpty() }?.joinToString(", ")

/** A dictation shows one note. The 1-minute stop ([recording]) explains words that are missing, so it wins. */
internal fun dictationNote(recording: String?, engine: String?) = recording ?: engine
