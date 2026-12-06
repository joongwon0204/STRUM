package com.joongwon.strum.dsp

import kotlin.math.PI
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Audible identification only; high-frequency checks use the real collector waveform. */
object SpeakerProbeSignal {
    const val SAMPLE_RATE = 48000
    const val FRAMES = SAMPLE_RATE * 2
    const val AMPLITUDE = 0.03
    fun audible(channel: Int): ShortArray {
        require(channel in 0..1)
        val fade = SAMPLE_RATE / 50 // 20 ms ramps avoid identifying a broadband startup click.
        return ShortArray(FRAMES * 2).also { pcm ->
            for (n in 0 until FRAMES) {
                val envelope = min(1.0, min(n.toDouble() / fade, (FRAMES - 1 - n).toDouble() / fade))
                pcm[n * 2 + channel] = (32767 * AMPLITUDE * envelope * sin(2 * PI * 1000 * n / SAMPLE_RATE)).roundToInt().toShort()
            }
        }
    }
}
