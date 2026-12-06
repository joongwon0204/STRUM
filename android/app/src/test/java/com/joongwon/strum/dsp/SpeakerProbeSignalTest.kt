package com.joongwon.strum.dsp

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class SpeakerProbeSignalTest {
    @Test fun audibleProbeIsIsolatedToEachLogicalChannel() {
        for (channel in 0..1) {
            val pcm = SpeakerProbeSignal.audible(channel)
            assertEquals(48000 * 2 * 2, pcm.size)
            assertTrue((0 until SpeakerProbeSignal.FRAMES).all { pcm[it * 2 + 1 - channel] == 0.toShort() })
            assertTrue((0 until SpeakerProbeSignal.FRAMES).any { pcm[it * 2 + channel] != 0.toShort() })
        }
    }
    @Test fun probeHasBoundedLevelAndNoStartupOrStopStep() {
        val pcm = SpeakerProbeSignal.audible(1)
        assertTrue(pcm.maxOf { abs(it.toInt()) } <= 984)
        assertEquals(0, pcm[1].toInt())
        assertEquals(0, pcm[pcm.lastIndex].toInt())
    }
    @Test(expected = IllegalArgumentException::class) fun invalidOutputChannelIsRejected() {
        SpeakerProbeSignal.audible(2)
    }
}
