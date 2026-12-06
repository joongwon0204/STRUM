package com.joongwon.strum.dsp

import java.io.File
import java.io.RandomAccessFile

/** Offline utility: run the actual production DSP on an exported WAV, without Android I/O. */
object ReplaySession {
    @JvmStatic fun main(args: Array<String>) {
        require(args.size in 6..7) { "sessionDir outputCsv tones temperature geometry-or-none mappingVerified [oneDChannel-or-none]" }
        val oneDChannel = args.getOrNull(6)?.takeIf { it != "none" }?.toInt()
        val directory = File(args[0])
        val output = File(args[1])
        val signal = SignalConfig(args[2].toInt(), temperatureC = args[3].toDouble())
        val geometry = if (args[4] == "none") null else args[4].split(',').map { it.toDouble() }.let {
            require(it.size == 4)
            Geometry(Point(it[0], it[1]), Point(it[2], it[3]))
        }
        val resetFrames = File(directory, "events.csv").readLines().drop(1).mapNotNull { line ->
            val parts = line.split(',')
            if (parts.size >= 3 && parts[2].trim('"') == "recalibration") parts[1].toLong() else null
        }.toSet()
        val zeroFrames = File(directory, "events.csv").readLines().drop(1).mapNotNull { line ->
            val parts = line.split(',')
            if (parts.size >= 3 && parts[2].trim('"') == "one_d_zero") parts[1].toLong() else null
        }.toSet()
        var blocks = 0; var duplicates = 0; var positions = 0; var oneDValid = 0
        var previous: CalibrationState? = null
        output.parentFile?.mkdirs()
        RandomAccessFile(File(directory, "audio.wav"), "r").use { input ->
            fun u16() = input.readUnsignedByte() or (input.readUnsignedByte() shl 8)
            fun u32(): Long { var x = 0L; repeat(4) { x = x or (input.readUnsignedByte().toLong() shl (8 * it)) }; return x }
            fun tag() = ByteArray(4).also { input.readFully(it) }.toString(Charsets.US_ASCII)
            require(tag() == "RIFF"); u32(); require(tag() == "WAVE")
            var channels = 0; var rate = 0L; var bits = 0; var dataSize = 0L
            while (input.filePointer + 8 <= input.length()) {
                val name = tag(); val size = u32(); val start = input.filePointer
                if (name == "fmt ") { require(u16() == 1); channels = u16(); rate = u32(); u32(); u16(); bits = u16() }
                if (name == "data") { dataSize = size; break }
                input.seek(start + size + size % 2)
            }
            require(channels in 1..2 && rate == 48000L && bits == 16 && dataSize > 0)
            val processor = LlapProcessor(signal, channels, geometry, args[5].toBoolean(), oneDChannel)
            val blockBytes = 512 * channels * 2
            val block = ByteArray(blockBytes)
            val pcm = ShortArray(512 * channels)
            output.bufferedWriter().use { csv ->
                csv.appendLine("first_frame,calibration_state,duplicated_input,absolute_calibrated,has_position,channel,accepted,valid_tones,coherence,legacy_amplitude_bound,x_m,y_m,delta_path_m,path_m,coarse_path_m,used_tones,mapping_argument,one_d_channel,one_d_displacement_m,one_d_delta_m,one_d_valid,one_d_continuous,one_d_status")
                var consumed = 0L
                while (consumed + blockBytes <= dataSize) {
                    val frameIndex = consumed / (channels * 2)
                    if (frameIndex in resetFrames) processor.recalibrate()
                    if (frameIndex in zeroFrames) processor.zeroOneD()
                    input.readFully(block)
                    for (i in pcm.indices) pcm[i] = ((block[i * 2].toInt() and 255) or (block[i * 2 + 1].toInt() shl 8)).toShort()
                    val frame = processor.process(pcm)
                    blocks++; if (frame.duplicatedInput) duplicates++; if (frame.position != null) positions++; if (frame.oneD?.valid == true) oneDValid++
                    if (previous != frame.calibrationState) {
                        println("frame=${frame.firstFrame} state=${frame.calibrationState} duplicated=${frame.duplicatedInput} absolute=${frame.absoluteCalibrated}")
                        frame.calibration.forEachIndexed { ch, c -> println("  ch=$ch tones=${c.validTones} coherence=${c.coherence} oldBound=${c.amplitudeBound} accepted=${c.valid}") }
                        previous = frame.calibrationState
                    }
                    frame.calibration.forEachIndexed { ch, c ->
                        val estimate = frame.channels.getOrNull(ch)
                        csv.appendLine(listOf(frame.firstFrame, frame.calibrationState, frame.duplicatedInput,
                            frame.absoluteCalibrated, frame.position != null, ch, c.valid, c.validTones,
                            c.coherence, c.amplitudeBound, frame.position?.x ?: "", frame.position?.y ?: "",
                            estimate?.deltaPathM ?: "", estimate?.pathM ?: "", estimate?.coarseM ?: "",
                            estimate?.usedTones ?: "", args[5].toBoolean(), frame.oneD?.channel ?: "",
                            frame.oneD?.displacementM ?: "", frame.oneD?.deltaM ?: "", frame.oneD?.valid ?: "",
                            frame.oneD?.continuous ?: "", frame.oneD?.status ?: "").joinToString(","))
                    }
                    consumed += blockBytes
                }
                println("Replayed $blocks complete blocks; duplicated=$duplicates; 2D positions=$positions; 1D valid blocks=$oneDValid; final partial frames not processed=${(dataSize - consumed) / (channels * 2)}")
            }
        }
        println("Replay output: ${output.absolutePath}")
    }
}
