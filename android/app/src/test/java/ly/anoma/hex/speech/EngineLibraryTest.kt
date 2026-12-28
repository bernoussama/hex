package ly.anoma.hex.speech

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineLibraryTest {
    @Test fun theNewerBuildNeedsEveryInstructionSetItWasCompiledFor() {
        val all = "Features\t: fp asimd crc32 atomics fphp asimdhp cpuid asimdrdm asimddp"
        assertTrue(hasV82("processor\t: 0\n$all\nprocessor\t: 1\n$all\n"))
        assertFalse(hasV82("$all\nFeatures\t: fp asimd crc32\n"))
        assertFalse(hasV82("processor\t: 0\n"))
        assertFalse(hasV82(null))
    }
}
