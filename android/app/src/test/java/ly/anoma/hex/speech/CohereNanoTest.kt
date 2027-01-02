package ly.anoma.hex.speech

import ly.anoma.hex.speech.DictationLanguage.Arabic
import ly.anoma.hex.speech.DictationLanguage.English
import ly.anoma.hex.speech.DictationLanguage.French
import ly.anoma.hex.speech.DictationLanguage.Russian
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URL

class CohereNanoTest {
    private fun options(spoken: DictationLanguage = English, cohere: Boolean = true, fastEnglish: Boolean = true,
                        translate: Boolean = false, candidates: List<DictationLanguage> = emptyList()) =
        SpeechOptions(Style.Polished, spoken, clean = false, translate = translate, fastEnglish = fastEnglish,
            candidates = candidates, cohereNano = cohere)

    @Test fun englishAloneKeepsTheFasterModel() {
        assertEquals(Engine.English, engineFor(options()))
        assertEquals(Engine.Cohere, engineFor(options(fastEnglish = false)))
    }
    @Test fun severalLanguagesOrAnotherOneRunOnCohere() {
        assertEquals(Engine.Cohere, engineFor(options(candidates = listOf(English, Arabic))))
        assertEquals(Engine.Cohere, engineFor(options(spoken = Arabic)))
    }
    @Test fun whisperKeepsWhatCohereCannotDo() {
        assertEquals(Engine.Standard, engineFor(options(spoken = Russian)))
        assertEquals(Engine.Standard, engineFor(options(spoken = French, candidates = listOf(French, Russian))))
        assertEquals(Engine.Standard, engineFor(options(spoken = French, translate = true)))
        assertEquals(Engine.Standard, engineFor(options(spoken = French, cohere = false)))
    }
    @Test fun aMissingModelFallsBackToWhisperAndSaysSo() {
        val decoded = transcribe(Engine.Cohere, ShortArray(16), 16, { false }, { _, _ -> EnglishResult.Failed },
            { _, _ -> EnglishResult.Unavailable(Unready.NoFile) }, { _, _ -> "whisper" })
        assertEquals(Decoded("whisper", RanOn.CohereNoFile), decoded)
    }
    @Test fun theDetectedLanguageComesBackWithTheText() {
        val decoded = transcribe(Engine.Cohere, ShortArray(16), 16, { false }, { _, _ -> EnglishResult.Failed },
            { _, _ -> EnglishResult.Text("مرحبا", Arabic) }, { _, _ -> null })
        assertEquals(Arabic, decoded.heard)
    }
    @Test fun yourLanguagesLimitAutomaticWithTheKeyboardsFirst() {
        val unused = { error("not asked") }
        assertEquals(listOf(French, Arabic), automaticCandidates(French, listOf(Arabic, French), emptyList(), unused))
        assertEquals(listOf(Arabic, French), automaticCandidates(English, listOf(Arabic, French), emptyList(), unused))
        assertEquals(listOf(French, English, Arabic), automaticCandidates(French, emptyList(), listOf(English, French, Arabic), unused))
        assertEquals(listOf(English), automaticCandidates(English, emptyList(), emptyList()) { listOf(English) })
    }
    @Test fun theNewerBuildNeedsEveryInstructionSetItWasCompiledFor() {
        val all = "Features\t: fp asimd crc32 atomics fphp asimdhp cpuid asimdrdm asimddp"
        assertTrue(hasV82("processor\t: 0\n$all\nprocessor\t: 1\n$all\n"))
        assertFalse(hasV82("$all\nFeatures\t: fp asimd crc32\n"))
        assertFalse(hasV82("processor\t: 0\n"))
        assertFalse(hasV82(null))
        assertFalse(runsBlood(all))
        assertTrue(runsBlood("$all lrcpc"))
    }
    @Test fun everyModelAddressIsOneTheDownloaderOpens() {
        for (model in listOf(ModelStore.small, ModelStore.english, ModelStore.cohere, ModelStore.cohereWords))
            assertTrue(model.url, modelSource(URL(model.url)))
        assertTrue(modelSource(URL("https://release-assets.githubusercontent.com/asset")))
        assertFalse(modelSource(URL("http://github.com/model")))
        assertFalse(modelSource(URL("https://example.com/model")))
    }
}
