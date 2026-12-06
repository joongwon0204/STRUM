package com.joongwon.strum.dsp

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class PhoneResponseTest {
    @Test fun nonFlatToneGainsCannotMakeTheAcceptanceThresholdUnreachable() {
        val config = SignalConfig()
        val processor = LlapProcessor(config, 2, null, false)
        val gains = doubleArrayOf(1.0, 2.0, 3.0, 2.0, 1.0, 0.3, 0.4, 0.4, 0.3, 0.1, 0.4, 0.3, 0.2, 0.1, 0.03, 0.01)
        val path = 0.31
        val real = DoubleArray(16) { gains[it] * cos(-2 * PI * config.frequencies[it] * path / config.soundSpeed) }
        val imag = DoubleArray(16) { gains[it] * sin(-2 * PI * config.frequencies[it] * path / config.soundSpeed) }
        val oldMaximum = gains.sum().pow(2) / (16 * gains.sumOf { it * it })
        assertTrue("Old score cannot reach 0.55 for this hardware response", oldMaximum < 0.55)
        val (estimate, coherence) = processor.profile(real, imag)
        assertEquals(path, estimate, 0.004)
        assertTrue("Aligned phases must remain coherent under unequal gains", coherence > 0.98)
    }

    @Test fun duplicatedPcmNeverProducesTwoDimensionalCoordinatesEvenIfUserChecksMapping() {
        val config = SignalConfig()
        val geometry = Geometry(Point(0.0, 0.14), Point(0.0, -0.015))
        val processor = LlapProcessor(config, 2, geometry, true)
        repeat(260) { block ->
            val data = ShortArray(1024)
            for (n in 0 until 512) {
                val t = (block * 512 + n).toDouble() / 48000
                val sample = config.frequencies.sumOf { f ->
                    0.06 / 16 * cos(2 * PI * f * (t - 0.35 / config.soundSpeed)) +
                        if (t > 1.8) 0.03 / 16 * cos(2 * PI * f * (t - (0.4 + 0.04 * (t - 1.8)) / config.soundSpeed)) else 0.0
                }
                val value = (sample * 32767).roundToInt().toShort()
                data[n * 2] = value; data[n * 2 + 1] = value
            }
            val frame = processor.process(data)
            assertTrue(frame.duplicatedInput)
            assertFalse(frame.absoluteCalibrated)
            assertNull(frame.position)
        }
    }

    @Test fun relativeBaselineDoesNotRequireAnAbsoluteDistanceCalibration() {
        val config = SignalConfig()
        val processor = LlapProcessor(config, 1, null, false)
        var last: TrackingFrame? = null
        repeat(170) { block ->
            val data = ShortArray(512) { n ->
                val t = (block * 512 + n).toDouble() / 48000
                (config.frequencies.mapIndexed { k, f -> 0.08 / 16 * cos(2 * PI * f * t + k * k * 1.123) }.sum() * 32767).roundToInt().toShort()
            }
            last = processor.process(data)
        }
        assertTrue(last!!.calibrated)
        assertFalse(last!!.absoluteCalibrated)
        assertNull(last!!.calibration[0].offsetM)
        assertNull(last!!.position)
    }
}
