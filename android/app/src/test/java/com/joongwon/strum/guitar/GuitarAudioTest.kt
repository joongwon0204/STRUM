package com.joongwon.strum.guitar

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuitarAudioTest {
    @Test fun guitarGainAndMuteKeepTheCarrierUnchanged() {
        val guitar = GuitarAudio()
        val carrier = ShortArray(1920) { i -> if (i % 2 == 0) 0 else (i % 123).toShort() }
        val output = ShortArray(carrier.size)
        guitar.setFingering(intArrayOf(2, -1, -1, -1, -1, -1))
        guitar.volume = 1f
        guitar.strum()
        guitar.mix(carrier, output)
        assertNotEquals(carrier.toList(), output.toList())
        assertArrayEquals(ShortArray(960), ShortArray(960) { output[it * 2] })

        repeat(70) { guitar.mix(carrier, output) }
        assertNotEquals(carrier.toList(), output.toList()) // 1.4 seconds after the pluck.
        assertTrue(output.indices.all { output[it].toInt() in -24123..24123 })

        guitar.volume = 0f
        guitar.mix(carrier, output)
        assertArrayEquals(carrier, output)

        guitar.resetOutput()
        guitar.volume = 1f
        guitar.setFingering(IntArray(6) { -1 })
        guitar.strum()
        guitar.mix(carrier, output)
        assertArrayEquals(carrier, output)
    }
}
