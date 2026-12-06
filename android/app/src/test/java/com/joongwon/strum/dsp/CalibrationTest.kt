package com.joongwon.strum.dsp

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class CalibrationTest {
    private val config = SignalConfig(16)
    private val geometry = Geometry(Point(0.0, 0.14), Point(0.0, -0.015))

    private fun staticBlock(block: Int, deadChannel: Int? = null, scrambled: Boolean = false): ShortArray {
        val data = ShortArray(1024)
        for (n in 0 until 512) for (ch in 0..1) {
            if (ch == deadChannel) continue
            val t = (block * 512 + n).toDouble() / config.sampleRate
            val los = if (ch == 0) geometry.mic0.norm else geometry.mic1.norm
            val sample = config.frequencies.mapIndexed { k, f ->
                val distortion = if (scrambled) k * k * 1.123 else 0.0
                0.08 / config.tones * cos(2 * PI * f * (t - (los + 0.237) / config.soundSpeed) + distortion)
            }.sum()
            data[n * 2 + ch] = (sample * 32767).roundToInt().toShort()
        }
        return data
    }

    @Test fun zeroInputCannotBeAcceptedAsALosCalibration() {
        val processor = LlapProcessor(config, 2, geometry, true)
        var last: TrackingFrame? = null
        repeat(170) { last = processor.process(ShortArray(1024)) }
        assertFalse(last!!.calibrated)
        assertEquals(CalibrationState.REJECTED, last!!.calibrationState)
        assertTrue(last!!.calibration.all { !it.valid && it.offsetM == null && it.validTones == 0 })
        assertNull(last!!.position)
    }

    @Test fun bothMicrophonesNeedAUsableBaseline() {
        val processor = LlapProcessor(config, 2, geometry, true)
        var last: TrackingFrame? = null
        repeat(170) { last = processor.process(staticBlock(it, deadChannel = 1)) }
        assertEquals(CalibrationState.REJECTED, last!!.calibrationState)
        assertTrue(last!!.calibration[0].valid)
        assertFalse(last!!.calibration[1].valid)
        assertNull(last!!.position)
    }

    @Test fun rejectionIsRecoverableWithoutResettingCaptureFrameIndices() {
        val processor = LlapProcessor(config, 2, geometry, true)
        repeat(170) { processor.process(ShortArray(1024)) }
        processor.recalibrate()
        var last: TrackingFrame? = null
        repeat(170) { last = processor.process(staticBlock(it + 170)) }
        assertTrue(last!!.calibrated)
        assertEquals(339L * 512, last!!.firstFrame)
        assertTrue(last!!.calibration.all { it.valid })
        assertNull("A static scene must not create a hand trace", last!!.position)
    }

    @Test fun highPowerWithoutACoherentStaticPeakIsRejected() {
        val processor = LlapProcessor(config, 2, geometry, true)
        var last: TrackingFrame? = null
        repeat(170) { last = processor.process(staticBlock(it, scrambled = true)) }
        assertEquals(CalibrationState.REJECTED, last!!.calibrationState)
        assertTrue(last!!.calibration.all { it.validTones == 16 && it.coherence < LlapParameters.PROFILE_COHERENCE })
    }
}
