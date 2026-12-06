package com.joongwon.strum.dsp

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class OneDTrackerTest {
    private fun frame(index: Long, delta: Double, used: Int = 4, coarse: Double = 0.9) =
        TrackingFrame(index, true, listOf(
            ChannelEstimate(9.0, 9.0, 9.0, 1.0, 8, emptyList()),
            ChannelEstimate(delta, coarse, coarse, 1.0, used, emptyList())), null, "test")

    @Test fun selectedChannelUsesSignedHalfPathAndIgnoresCoarseResets() {
        val tracker = OneDTracker(1)
        assertEquals(0.01, tracker.update(frame(0, 0.02)).displacementM!!, 1e-12)
        val result = tracker.update(frame(512, -0.04, coarse = 0.1))
        assertEquals(-0.01, result.displacementM!!, 1e-12)
        assertEquals(-0.02, result.deltaM!!, 1e-12)
        assertTrue(result.valid && result.continuous)
    }

    @Test fun missingSignalIsNeverIntegratedAndContinuityLossLatchesUntilZero() {
        val tracker = OneDTracker(1)
        tracker.update(frame(0, 0.02))
        val weak = tracker.update(frame(512, 100.0, used = 0))
        assertFalse(weak.valid); assertFalse(weak.continuous)
        assertEquals(0.01, weak.displacementM!!, 1e-12)
        val resumed = tracker.update(frame(1024, 0.01))
        assertEquals(0.015, resumed.displacementM!!, 1e-12)
        assertFalse(resumed.continuous)
        tracker.reset()
        val zeroed = tracker.update(frame(1536, 0.0))
        assertEquals(0.0, zeroed.displacementM!!, 0.0)
        assertTrue(zeroed.valid && zeroed.continuous)
    }

    @Test fun repeatedFramesCannotDoubleCountAndFrameGapsInvalidateContinuity() {
        val tracker = OneDTracker(1)
        tracker.update(frame(0, 0.02))
        val repeated = tracker.update(frame(0, 5.0))
        assertFalse(repeated.valid)
        assertEquals(0.01, repeated.displacementM!!, 1e-12)
        val gap = tracker.update(frame(1536, 0.01))
        assertFalse(gap.continuous)
        assertEquals(0.015, gap.displacementM!!, 1e-12)
    }

    @Test fun recalibrationClearsTheRelativeReference() {
        val tracker = OneDTracker(1)
        tracker.update(frame(0, 0.02))
        val acquiring = tracker.update(TrackingFrame(512, false, emptyList(), null, "acquiring"))
        assertNull(acquiring.displacementM); assertFalse(acquiring.valid)
        assertEquals(0.0, tracker.update(frame(1024, 0.0)).displacementM!!, 0.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun selectedChannelOneCannotSilentlyFallBackToMonoChannelZero() {
        LlapProcessor(SignalConfig(8), 1, null, false, 1)
    }

    @Test fun poorAbsoluteProfileCannotBlockRelativeOneD() {
        val config = SignalConfig(16)
        val processor = LlapProcessor(config, 2, Geometry(Point(0.0, 0.14), Point(0.0, -0.015)), false, 1)
        var last: TrackingFrame? = null
        repeat(170) { block ->
            val pcm = ShortArray(1024)
            for (n in 0 until 512) {
                val t = (block * 512 + n).toDouble() / 48000
                val value = config.frequencies.mapIndexed { k, f -> 0.08 / 16 * cos(2 * PI * f * t + k * k * 1.123) }.sum()
                pcm[n * 2 + 1] = (value * 32767).roundToInt().toShort()
            }
            last = processor.process(pcm)
        }
        assertTrue(last!!.calibrated)
        assertTrue(last!!.calibration[1].valid)
        assertTrue(last!!.calibration[1].coherence < LlapParameters.PROFILE_COHERENCE)
        assertNull(last!!.calibration[1].offsetM)
        assertFalse(last!!.absoluteCalibrated)
        assertNull(last!!.channels[1].pathM)
    }

    @Test fun productionPhaseTracksChannelOneEvenWithADeadChannelZero() {
        for (speed in listOf(0.05, -0.05)) {
            val config = SignalConfig(8)
            val processor = LlapProcessor(config, 2, null, false, 1)
            val diagnostic = LlapProcessor(config, 2, Geometry(Point(0.0, 0.14), Point(0.0, -0.015)), false, 1)
            val deltas = mutableListOf<Double>()
            var ready = false
            repeat(360) { block ->
                val pcm = ShortArray(1024)
                for (n in 0 until 512) {
                    val t = (block * 512 + n).toDouble() / config.sampleRate
                    val value = config.frequencies.sumOf { f ->
                        0.06 / 8 * cos(2 * PI * f * (t - 0.12 / config.soundSpeed)) +
                            if (t > 1.8) 0.03 / 8 * cos(2 * PI * f * (t - (0.35 + speed * (t - 1.8)) / config.soundSpeed)) else 0.0
                    }
                    pcm[n * 2 + 1] = (value * 32767).roundToInt().toShort()
                }
                val result = processor.process(pcm)
                val withDiagnostic = diagnostic.process(pcm)
                assertNull(withDiagnostic.position)
                assertEquals(result.oneD?.deltaM, withDiagnostic.oneD?.deltaM)
                assertEquals(result.oneD?.displacementM, withDiagnostic.oneD?.displacementM)
                if (result.calibrated) {
                    ready = true
                    assertFalse(result.calibration[0].valid)
                    assertTrue(result.calibration[1].valid)
                }
                assertNull(result.position)
                assertFalse(result.absoluteCalibrated)
                if (block > 230) result.oneD?.takeIf { it.valid }?.deltaM?.let { deltas.add(it) }
            }
            assertTrue(ready); assertTrue("Detected phase blocks: ${deltas.size}", deltas.size > 60)
            val expected = speed * 512 / 48000 / 2
            assertEquals(expected, deltas.average(), abs(expected) * 0.2)
        }
    }
}
