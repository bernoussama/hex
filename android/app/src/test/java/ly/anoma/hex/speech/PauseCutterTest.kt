package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class PauseCutterTest {
    private val block = 640 // 40 ms at 16 kHz

    /** Feeds stretches of (milliseconds, voiced) and returns where it cut, in milliseconds. */
    private fun cuts(vararg stretches: Pair<Int, Boolean>): List<Int> {
        val cutter = PauseCutter()
        var at = 0
        return stretches.flatMap { (ms, voiced) ->
            List(ms / 40) { cutter.block(at, block, voiced).also { at += block } }.filterNotNull()
        }.map { it / 16 }
    }

    @Test fun aPauseAfterEnoughSpeechCutsInItsMiddleOnce() {
        assertEquals(listOf(6300), cuts(6000 to true, 2000 to false, 1000 to true))
    }
    @Test fun aShortPauseOrAShortStretchDoesNotCut() {
        assertEquals(emptyList<Int>(), cuts(6000 to true, 400 to false, 2000 to true))
        assertEquals(emptyList<Int>(), cuts(2000 to true, 1500 to false))
    }
    @Test fun eachPieceIsMeasuredFromTheLastCut() {
        assertEquals(listOf(6300, 12300), cuts(6000 to true, 800 to false, 5200 to true, 800 to false))
    }
    @Test fun piecesJoinWithASpaceExceptInChinese() {
        assertEquals("one two", joinPieces(listOf("one", "", "two"), DictationLanguage.English))
        assertEquals("你好世界", joinPieces(listOf("你好", "世界"), DictationLanguage.Chinese))
    }
}
