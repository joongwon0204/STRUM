package com.joongwon.strum.dsp

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LegacyFrontendTest {
    @Test fun rawIqMatchesPinnedAndroidCppForTheSamePcmInput() {
        val bytes = javaClass.getResourceAsStream("/legacy_input.pcm16le")!!.use { it.readBytes() }
        val pcm = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val expected = javaClass.getResourceAsStream("/legacy_baseband.csv")!!.bufferedReader().use { it.readLines().drop(1) }
        val processor = LlapProcessor(SignalConfig(8), 1, null, false)
        var maxError = 0.0
        for (block in 0 until 16) {
            val input = ShortArray(512)
            pcm.get(input)
            val result = processor.process(input)
            for (tone in 0 until 8) {
                val row = expected[block * 8 + tone].split(',')
                val actual = result.channels[0].tones[tone]
                maxError = maxOf(maxError, kotlin.math.abs(actual.rawI - row[2].toDouble()),
                    kotlin.math.abs(actual.rawQ - row[3].toDouble()))
                assertEquals("block=$block tone=$tone I", row[2].toDouble(), actual.rawI, 0.01)
                assertEquals("block=$block tone=$tone Q", row[3].toDouble(), actual.rawQ, 0.01)
            }
        }
        println("Pinned Android C++ frontend max absolute raw I/Q difference: $maxError")
    }
}
