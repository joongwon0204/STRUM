package com.joongwon.strum.dsp

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class Synthetic2DTest {
    @Test fun recoversMovingReflectorAfterLosDelayCalibration() {
        for (offset in listOf(0.237, 0.84, 1.18)) assertSyntheticTrace(offset)
    }

    private fun assertSyntheticTrace(hardwareOffsetM: Double) {
        val config = SignalConfig(16)
        val geometry = Geometry(Point(0.0, 0.14), Point(0.0, -0.015))
        val processor = LlapProcessor(config, 2, geometry, true)
        val errors = mutableListOf<Double>()
        repeat(430) { block ->
            val pcm = ShortArray(1024)
            for (n in 0 until 512) {
                val t = (block * 512 + n).toDouble() / config.sampleRate
                val hand = Point(0.18 + 0.018 * sin((t - 1.8) * 2.2), 0.045 + 0.025 * sin((t - 1.8) * 1.5))
                for (ch in 0..1) {
                    val los = if (ch == 0) geometry.mic0.norm else geometry.mic1.norm
                    val reflected = geometry.path(hand, ch)
                    var sample = 0.0
                    for (f in config.frequencies) {
                        val carrier = 2 * PI * f * t
                        sample += 0.08 / config.tones * cos(carrier - 2 * PI * f * (los + hardwareOffsetM) / config.soundSpeed)
                        if (t > 1.8) sample += 0.035 / config.tones * cos(carrier - 2 * PI * f * (reflected + hardwareOffsetM) / config.soundSpeed)
                    }
                    pcm[n * 2 + ch] = (sample * 32767).roundToInt().toShort()
                }
            }
            val frame = processor.process(pcm)
            if (block > 240) frame.position?.let { p ->
                val t = (block * 512 + 511).toDouble() / config.sampleRate
                val truth = Point(0.18 + 0.018 * sin((t - 1.8) * 2.2), 0.045 + 0.025 * sin((t - 1.8) * 1.5))
                errors.add(p.distance(truth))
            }
        }
        assertTrue("The complete stereo pipeline must acquire valid intersections, got ${errors.size}", errors.size > 50)
        println("Synthetic 2D: delay-equivalent offset=$hardwareOffsetM m, valid=${errors.size}, mean error=${errors.average()} m")
        assertTrue("Synthetic mean position error ${errors.average()} m", errors.average() < 0.02)
    }
}
