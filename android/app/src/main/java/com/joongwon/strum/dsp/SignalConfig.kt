package com.joongwon.strum.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/** Frequencies follow the paper (16 tones) or the released iOS demo (8 tones). */
data class SignalConfig(
    val tones: Int = 16,
    val amplitude: Double = 0.2,
    val temperatureC: Double = 20.0,
) {
    val sampleRate = 48_000
    val blockFrames = 512
    val startHz = 17_500.0
    val spacingHz = 350.0
    val decimation = 16
    val soundSpeed = 331.3 + 0.606 * temperatureC
    val frequencies = DoubleArray(tones) { startHz + it * spacingHz }

    init {
        require(tones == 8 || tones == 16) { "Choose 8 or 16 tones" }
        require(amplitude.isFinite() && amplitude in 0.01..0.2)
        require(temperatureC.isFinite() && temperatureC in -10.0..45.0)
    }

    // gcd(17500, 350, 48000) = 50: a 960-frame table repeats without phase jumps.
    val periodFrames = 960
    val cosTable = Array(tones) { f ->
        DoubleArray(periodFrames) { n -> cos(2 * PI * frequencies[f] * n / sampleRate) }
    }
    val sinTable = Array(tones) { f ->
        DoubleArray(periodFrames) { n -> -kotlin.math.sin(2 * PI * frequencies[f] * n / sampleRate) }
    }

    fun transmitPeriod(outputChannel: Int): ShortArray {
        require(outputChannel == 0 || outputChannel == 1)
        return ShortArray(periodFrames * 2).also { pcm ->
            for (n in 0 until periodFrames) {
                val sample = cosTable.sumOf { it[n] } * amplitude / tones
                pcm[n * 2 + outputChannel] = (sample * 32767).roundToInt().toShort()
            }
        }
    }
}
