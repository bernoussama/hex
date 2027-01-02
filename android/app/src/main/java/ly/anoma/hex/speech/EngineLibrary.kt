package ly.anoma.hex.speech

import java.io.File

/** Loads transcribe.cpp's library for [Parakeet] and [CohereNano] and says which: libhexenglish_v82, the same code
 * built with ARMv8.2's dot-product and half-precision instructions, where the processor reports them (a processor without
 * them would stop on it), else libhexenglish, which runs on any arm64 processor. Loading a library again does nothing. */
internal fun loadEngineLibrary(): String {
    if (System.getProperty("os.arch") == "aarch64" && hasV82(cpuInfo())) {
        try {
            System.loadLibrary("hexenglish_v82")
            return "libhexenglish_v82"
        } catch (_: UnsatisfiedLinkError) {
        }
    }
    System.loadLibrary("hexenglish")
    return "libhexenglish"
}

/** The kernel's names for every user instruction set `-march=armv8.2-a+dotprod+fp16` lets the compiler use beyond
 * ARMv8.0. */
private val V82 = listOf("fphp", "asimdhp", "crc32", "atomics", "asimdrdm", "asimddp")

/** Whether every core /proc/cpuinfo lists has them. */
internal fun hasV82(cpuInfo: String?) = everyCoreHas(V82, cpuInfo)

/** Whether the processor runs libhexears.so, built for a Cortex-A76: [V82] and its newer load instructions. */
internal fun runsBlood(cpuInfo: String?) = everyCoreHas(V82 + "lrcpc", cpuInfo)

private fun everyCoreHas(features: List<String>, cpuInfo: String?): Boolean {
    val cores = cpuInfo.orEmpty().lineSequence().filter { it.startsWith("Features") }
        .map { it.substringAfter(':').trim().split(' ').toSet() }.toList()
    return cores.isNotEmpty() && cores.all { it.containsAll(features) }
}

/** /proc/cpuinfo, which an app can read. /proc/self/auxv, with the same facts, is closed to one that isn't
 * debuggable. */
internal fun cpuInfo(): String? = runCatching { File("/proc/cpuinfo").readText() }.getOrNull()
