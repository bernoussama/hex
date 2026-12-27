package ly.anoma.hex.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager

/** Labs › Dictation › While dictating: what Hex asks Android to do with other audio while it listens. [DoNothing] is
 * the default and requests no audio focus. */
internal enum class WhileDictating(val key: String, val gain: Int?) {
    DoNothing("do-nothing", null),
    LowerAudio("lower-audio", AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK),
    PauseMedia("pause-media", AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);

    companion object {
        /** The choice [key] names; none, or one this version doesn't know, is [DoNothing] without writing a default. */
        fun matching(key: String?): WhileDictating = entries.firstOrNull { it.key == key } ?: DoNothing
    }
}

/** One capture's audio focus under Labs › Dictation › While dictating: requested when capture starts, abandoned once
 * whichever end path runs first (finish, cancel, error, the 1-minute stop, the keyboard leaving, or the recorder's
 * finally). Request and abandon are injected so tests need no Android audio service. */
internal class DictationFocus(
    private val gain: Int?,
    private val request: (Int) -> Boolean,
    private val abandon: () -> Unit,
) {
    private var started = false
    private var ended = false
    private var held = false

    /** Capture starts: asks for [gain] once; Do nothing asks for none. */
    @Synchronized fun start() {
        if (started) return
        started = true
        if (ended) return
        val focusGain = gain ?: return
        held = runCatching { request(focusGain) }.getOrDefault(false)
    }

    /** ✓, hold released, or the keyboard hiding with its field still there. */
    fun finished() = release()
    /** ✕, Cancel, Next keyboard, a mode change or Hex closing. */
    fun cancelled() = release()
    /** The microphone failed or the phone muted it. */
    fun failed() = release()
    /** Recording reached its 1-minute limit. */
    fun stoppedAtMinute() = release()
    /** The keyboard's field went away. */
    fun hidden() = release()

    /** Abandons the focus if it was granted, once; safe from any end path and from the recorder's finally. */
    @Synchronized fun release() {
        ended = true
        if (!held) return
        held = false
        runCatching { abandon() }
    }

    companion object {
        /** Audio focus for [choice] with Android's assistant speech attributes. */
        fun forContext(context: Context, choice: WhileDictating): DictationFocus {
            val audio = context.getSystemService(AudioManager::class.java)
            var focus: AudioFocusRequest? = null
            return DictationFocus(choice.gain, request = { gain ->
                val forward = AudioFocusRequest.Builder(gain)
                    .setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build())
                    .setOnAudioFocusChangeListener {}
                    .build()
                focus = forward
                audio?.requestAudioFocus(forward) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }, abandon = {
                focus?.let { audio?.abandonAudioFocusRequest(it) }
            })
        }
    }
}
