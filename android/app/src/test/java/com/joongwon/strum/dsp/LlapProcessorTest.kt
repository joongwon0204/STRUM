package com.joongwon.strum.dsp

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class LlapProcessorTest {
    @Test fun idftRecoversPhysicalPathAndSign() {
        val config = SignalConfig()
        val processor = LlapProcessor(config, 2, null, false)
        for (path in listOf(0.11, 0.37, 0.73)) {
            val real = config.frequencies.map { cos(-2 * PI * it * path / config.soundSpeed) }.toDoubleArray()
            val imag = config.frequencies.map { sin(-2 * PI * it * path / config.soundSpeed) }.toDoubleArray()
            val (estimate, coherence) = processor.profile(real, imag)
            assertEquals(path, estimate, 0.004)
            assertTrue(coherence > 0.98)
        }
    }

    @Test fun silenceNeverProducesAPosition() {
        val processor = LlapProcessor(SignalConfig(), 2, Geometry(Point(0.0, 0.14), Point(0.0, -0.015)), true)
        repeat(170) {
            val frame = processor.process(ShortArray(1024))
            assertNull(frame.position)
            assertTrue(frame.channels.all { it.usedTones == 0 && it.pathM == null })
        }
    }

    @Test fun monoCannotBecomeTwoDimensionalEvenWhenMappingIsChecked() {
        val processor = LlapProcessor(SignalConfig(8), 1, Geometry(Point(0.0, 0.14), Point(0.0, -0.015)), true)
        repeat(145) { assertNull(processor.process(ShortArray(512)).position) }
    }

    @Test fun syntheticMovingReflectorTracksBistaticPathWithoutFactorOfTwo() {
        assertBistaticPathSpeed(0.05)
        assertBistaticPathSpeed(-0.05)
    }

    private fun assertBistaticPathSpeed(speed: Double) {
        val config = SignalConfig(8)
        val processor = LlapProcessor(config, 1, null, false)
        val all = mutableListOf<ChannelEstimate>()
        repeat(360) { block ->
            val pcm = ShortArray(512) { n ->
                val t = (block * 512 + n).toDouble() / config.sampleRate
                var value = 0.0
                for (f in config.frequencies) {
                    val carrier = 2 * PI * f * t
                    value += 0.06 / config.tones * cos(carrier - 2 * PI * f * 0.12 / config.soundSpeed)
                    if (t > 1.8) value += 0.03 / config.tones * cos(carrier - 2 * PI * f * (0.35 + speed * (t - 1.8)) / config.soundSpeed)
                }
                (value * 32767).roundToInt().toShort()
            }
            val result = processor.process(pcm)
            if (block > 230) result.channels.firstOrNull()?.let { if (it.usedTones >= 2) all.add(it) }
        }
        assertTrue("Moving reflected tones must be detected", all.size > 60)
        val expected = speed * config.blockFrames / config.sampleRate
        assertEquals("Return signed total path change, not half-range", expected, all.map { it.deltaPathM }.average(), abs(expected) * 0.2)
    }

    @Test fun transmitTableHasCorrectLogicalChannelAndNoClipping() {
        val config = SignalConfig(16)
        val pcm = config.transmitPeriod(1)
        assertTrue(pcm.indices.filter { it % 2 == 0 }.all { pcm[it] == 0.toShort() })
        assertTrue(pcm.maxOf { abs(it.toInt()) } <= (32767 * config.amplitude).roundToInt())
        assertEquals(config.cosTable[0][0], cos(2 * PI * config.frequencies[0] * config.periodFrames / config.sampleRate), 1e-9)
    }

    @Test(expected = IllegalArgumentException::class) fun rejectMalformedAudioBlock() {
        LlapProcessor(SignalConfig(), 2, null, false).process(ShortArray(513))
    }
}
