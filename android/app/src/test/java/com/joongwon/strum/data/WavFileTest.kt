package com.joongwon.strum.data

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class WavFileTest {
    @Test fun finalisesFrameCountAndPreservesStereoPcm() {
        val file = Files.createTempFile("strum-test-", ".wav").toFile()
        try {
            WavFile(file, 48000, 2).use {
                it.write(shortArrayOf(32767, -32768, 1, -1))
                it.write(shortArrayOf(123, -456))
            }
            val raw = file.readBytes()
            val buffer = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("RIFF", String(raw, 0, 4, Charsets.US_ASCII))
            assertEquals(raw.size - 8, buffer.getInt(4))
            assertEquals(2, buffer.getShort(22).toInt())
            assertEquals(48000, buffer.getInt(24))
            assertEquals(12, buffer.getInt(40))
            assertEquals(32767, buffer.getShort(44).toInt())
            assertEquals(-32768, buffer.getShort(46).toInt())
            assertEquals(-456, buffer.getShort(54).toInt())
        } finally { file.delete() }
    }
}
