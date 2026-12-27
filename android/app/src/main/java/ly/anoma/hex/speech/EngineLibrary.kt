package ly.anoma.hex.speech

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Loads transcribe.cpp's library for [Parakeet] and [CohereNano]: libhexenglish_v82, the same code built with ARMv8.2's
 * dot-product and half-precision instructions, where the processor reports them (a processor without them would stop on
 * it), else libhexenglish, which runs on any arm64 processor. Loading a library again does nothing. */
internal fun loadEngineLibrary() {
    if (System.getProperty("os.arch") == "aarch64" && hasV82(hwcap())) {
        try {
            System.loadLibrary("hexenglish_v82")
            return
        } catch (_: UnsatisfiedLinkError) {
        }
    }
    System.loadLibrary("hexenglish")
}

/** asm/hwcap.h: FPHP, ASIMDHP, CRC32, ATOMICS, ASIMDRDM and ASIMDDP, every user instruction set
 * `-march=armv8.2-a+dotprod+fp16` lets the compiler use beyond ARMv8.0. */
private const val V82 = (1L shl 9) or (1L shl 10) or (1L shl 7) or (1L shl 8) or (1L shl 12) or (1L shl 20)

internal fun hasV82(hwcap: Long?) = hwcap != null && hwcap and V82 == V82

/** AT_HWCAP from /proc/self/auxv: arm64 Linux reports a feature only when every core has it. */
private fun hwcap(): Long? = runCatching {
    val auxv = ByteBuffer.wrap(File("/proc/self/auxv").readBytes()).order(ByteOrder.nativeOrder())
    generateSequence { if (auxv.remaining() >= 16) auxv.long to auxv.long else null }.firstOrNull { it.first == 16L }?.second
}.getOrNull()
