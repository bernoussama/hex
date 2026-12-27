package ly.anoma.hex.speech

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Labs › Dictation › While dictating: each choice's gain and absent/unknown keys, and the focus abandoned once on
 * every way a capture can end. */
class WhileDictatingTest {
    private class FakeAudio {
        val gains = mutableListOf<Int>()
        var abandons = 0
        var granted = true
        fun focus(choice: WhileDictating) =
            DictationFocus(choice.gain, request = { gains += it; granted }, abandon = { abandons++ })
    }

    @Test fun choicesKeepIosKeysAndMapToFocusGains() {
        assertEquals("do-nothing", WhileDictating.DoNothing.key)
        assertEquals("lower-audio", WhileDictating.LowerAudio.key)
        assertEquals("pause-media", WhileDictating.PauseMedia.key)
        assertEquals(WhileDictating.DoNothing, WhileDictating.matching("do-nothing"))
        assertEquals(WhileDictating.LowerAudio, WhileDictating.matching("lower-audio"))
        assertEquals(WhileDictating.PauseMedia, WhileDictating.matching("pause-media"))
        assertEquals(WhileDictating.DoNothing, WhileDictating.matching(null))
        assertEquals(WhileDictating.DoNothing, WhileDictating.matching("exclusive"))
        assertNull(WhileDictating.DoNothing.gain)
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, WhileDictating.LowerAudio.gain)
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT, WhileDictating.PauseMedia.gain)
    }

    @Test fun doNothingAsksAndroidForNoFocus() {
        val audio = FakeAudio()
        val focus = audio.focus(WhileDictating.DoNothing)
        focus.start()
        focus.finished()
        assertTrue(audio.gains.isEmpty())
        assertEquals(0, audio.abandons)
    }

    @Test fun lowerAudioAndPauseMediaAskOnceWithTheirGainAndAbandonOnce() {
        for ((choice, gain) in listOf(WhileDictating.LowerAudio to AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
                                      WhileDictating.PauseMedia to AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)) {
            val audio = FakeAudio()
            val focus = audio.focus(choice)
            focus.start()
            focus.start()
            assertEquals(listOf(gain), audio.gains)
            focus.release()
            focus.release()
            assertEquals(1, audio.abandons)
        }
    }

    @Test fun everyEndPathAbandonsFocusOnce() {
        val ends: List<Pair<String, (DictationFocus) -> Unit>> = listOf(
            "finish" to { focus -> focus.finished() },
            "cancel" to { focus -> focus.cancelled() },
            "error" to { focus -> focus.failed() },
            "1-minute stop" to { focus -> focus.stoppedAtMinute() },
            "keyboard hidden" to { focus -> focus.hidden() },
            "recorder finally" to { focus -> focus.release() },
        )
        for ((path, end) in ends) for (choice in listOf(WhileDictating.LowerAudio, WhileDictating.PauseMedia)) {
            val audio = FakeAudio()
            val focus = audio.focus(choice)
            focus.start()
            end(focus)
            // A later end path (the recorder's finally after finish) never abandons again.
            focus.finished(); focus.cancelled(); focus.failed(); focus.stoppedAtMinute(); focus.hidden(); focus.release()
            assertEquals("$path in ${choice.key}", 1, audio.abandons)
            assertEquals(1, audio.gains.size)
        }
    }

    @Test fun endingBeforeStartOrWithoutGrantNeverAbandons() {
        val ended = FakeAudio()
        val early = ended.focus(WhileDictating.PauseMedia)
        early.cancelled()
        early.start()
        assertTrue(ended.gains.isEmpty())
        assertEquals(0, ended.abandons)

        val denied = FakeAudio().apply { granted = false }
        val refused = denied.focus(WhileDictating.LowerAudio)
        refused.start()
        refused.finished()
        assertEquals(listOf(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK), denied.gains)
        assertEquals(0, denied.abandons)
    }
}
