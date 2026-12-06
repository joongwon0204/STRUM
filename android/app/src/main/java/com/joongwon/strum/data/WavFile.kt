package com.joongwon.strum.data

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

/** PCM16 little-endian WAV, finalised even when a recording fails. */
class WavFile(file: File, private val sampleRate: Int, private val channels: Int) : Closeable {
    private val out = RandomAccessFile(file, "rw")
    var samplesWritten = 0L
        private set
    private var closed = false

    init { require(sampleRate > 0 && channels in 1..2); out.setLength(0); writeHeader(0) }

    fun write(pcm: ShortArray) {
        check(!closed)
        require(pcm.size % channels == 0)
        // Classic RIFF has a 32-bit length; end explicitly rather than corrupting large files.
        check((samplesWritten + pcm.size) * 2 < 0xfffffff0L) { "WAV size limit reached" }
        val bytes = ByteArray(pcm.size * 2)
        for (i in pcm.indices) {
            bytes[i * 2] = pcm[i].toByte()
            bytes[i * 2 + 1] = (pcm[i].toInt() shr 8).toByte()
        }
        out.write(bytes)
        samplesWritten += pcm.size
    }

    private fun le16(value: Int) { out.writeByte(value); out.writeByte(value shr 8) }
    private fun le32(value: Long) { repeat(4) { out.writeByte((value shr (it * 8)).toInt()) } }
    private fun writeHeader(bytes: Long) {
        out.seek(0)
        out.writeBytes("RIFF"); le32(bytes + 36); out.writeBytes("WAVEfmt ")
        le32(16); le16(1); le16(channels); le32(sampleRate.toLong())
        le32((sampleRate * channels * 2).toLong()); le16(channels * 2); le16(16)
        out.writeBytes("data"); le32(bytes)
    }
    override fun close() {
        if (!closed) {
            try { writeHeader(samplesWritten * 2) } finally { closed = true; out.close() }
        }
    }
}
