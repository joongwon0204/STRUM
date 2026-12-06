package com.joongwon.strum.data

import com.joongwon.strum.dsp.TrackingFrame
import com.joongwon.strum.dsp.CalibrationState
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicInteger

sealed interface CapturePacket {
    data class Block(
        val pcm: ShortArray, val tracking: TrackingFrame, val readEndNs: Long,
        val audioFrame: Long?, val audioNs: Long?, val dspMs: Double,
        val rms: Double, val correlation: Double, val identicalFraction: Double,
    ) : CapturePacket
    data class Event(val timeNs: Long, val frame: Long, val label: String, val note: String) : CapturePacket
    data class Imu(val timeNs: Long, val type: Int, val x: Float, val y: Float, val z: Float) : CapturePacket
    data class Device(val timeNs: Long, val details: JSONObject) : CapturePacket
    data object End : CapturePacket
}

/** A bounded single-writer queue keeps file I/O out of the audio capture thread. */
class SessionWriter(val directory: File, private val metadata: JSONObject, sampleRate: Int, channels: Int) {
    private val queue = ArrayBlockingQueue<CapturePacket>(2048)
    private val maximumPending = AtomicInteger(0)
    val failure = AtomicReference<Throwable?>(null)
    private val wav: WavFile
    private val frames: java.io.BufferedWriter
    private val bands: java.io.BufferedWriter
    private val events: java.io.BufferedWriter
    private val imu: java.io.BufferedWriter
    private val devices: java.io.BufferedWriter
    private val calibration: java.io.BufferedWriter
    private var lastCalibrationState: CalibrationState? = null
    private val worker: Thread

    init {
        check(directory.mkdirs()) { "Cannot create recording directory" }
        metadata.put("complete", false).put("hardware_continuity_verified", false)
        File(directory, "metadata.json").writeText(metadata.toString(2))
        val opened = mutableListOf<java.io.Closeable>()
        try {
            wav = WavFile(File(directory, "audio.wav"), sampleRate, channels).also { opened.add(it) }
            frames = File(directory, "frames.csv").bufferedWriter().also { opened.add(it) }
            bands = File(directory, "baseband.csv").bufferedWriter().also { opened.add(it) }
            events = File(directory, "events.csv").bufferedWriter().also { opened.add(it) }
            imu = File(directory, "imu.csv").bufferedWriter().also { opened.add(it) }
            devices = File(directory, "devices.jsonl").bufferedWriter().also { opened.add(it) }
            calibration = File(directory, "calibration.csv").bufferedWriter().also { opened.add(it) }
        } catch (e: Throwable) {
            opened.forEach { runCatching { it.close() } }
            throw e
        }
        frames.appendLine("first_frame,frame_count,read_end_boottime_ns,audio_timestamp_frame,audio_timestamp_boottime_ns,dsp_ms,rms,stereo_correlation,identical_fraction,calibrated,x_m,y_m,status,calibration_state,duplicated_input,absolute_calibrated,one_d_channel,one_d_displacement_m,one_d_delta_m,one_d_valid,one_d_continuous,one_d_status")
        bands.appendLine("first_frame,channel,tone,hz,raw_i,raw_q,static_i,static_q,dynamic_i,dynamic_q,power,used,delta_path_m,path_m,coarse_path_m,coherence,used_tones")
        events.appendLine("boottime_ns,observed_capture_frame,label,note")
        imu.appendLine("boottime_ns,sensor_type,x,y,z")
        calibration.appendLine("first_frame,state,channel,accepted,raw_peak_m,delay_offset_m,signal_power,coherence,valid_tones,reason,legacy_amplitude_bound")
        worker = Thread({ consume() }, "strum-session-writer").also { it.start() }
    }

    fun offer(packet: CapturePacket): Boolean {
        if (failure.get() != null) return false
        if (queue.offer(packet)) {
            maximumPending.accumulateAndGet(queue.size, ::maxOf)
            return true
        }
        failure.compareAndSet(null, IllegalStateException("Recording queue overflow; session is incomplete"))
        return false
    }

    fun finish(error: Throwable?) {
        if (error != null) failure.compareAndSet(null, error)
        // Never wait forever for a writer that exited on disk failure.
        while (worker.isAlive && !queue.offer(CapturePacket.End, 100, TimeUnit.MILLISECONDS)) { /* drain */ }
        worker.join()
        metadata.put("complete", failure.get() == null)
            .put("error", failure.get()?.toString() ?: JSONObject.NULL)
            .put("writer_max_pending_packets", maximumPending.get()).put("writer_packet_capacity", 2048)
            .put("recorded_frames", wav.samplesWritten / metadata.getInt("channels"))
        File(directory, "metadata.json").writeText(metadata.toString(2))
    }

    private fun consume() {
        try {
            while (true) when (val packet = queue.take()) {
                is CapturePacket.Block -> writeBlock(packet)
                is CapturePacket.Event -> events.appendLine("${packet.timeNs},${packet.frame},${csv(packet.label)},${csv(packet.note)}")
                is CapturePacket.Imu -> imu.appendLine("${packet.timeNs},${packet.type},${packet.x},${packet.y},${packet.z}")
                is CapturePacket.Device -> devices.appendLine(JSONObject().put("boottime_ns", packet.timeNs).put("audio", packet.details).toString())
                CapturePacket.End -> break
            }
        } catch (e: Throwable) { failure.compareAndSet(null, e) }
        finally {
            for (resource in listOf(wav, frames, bands, events, imu, devices, calibration)) {
                try { resource.close() } catch (e: Throwable) { failure.compareAndSet(null, e) }
            }
        }
    }

    private fun writeBlock(block: CapturePacket.Block) {
        wav.write(block.pcm)
        val t = block.tracking
        val count = block.pcm.size / metadata.getInt("channels")
        frames.appendLine(listOf(t.firstFrame, count, block.readEndNs, block.audioFrame ?: "", block.audioNs ?: "",
            block.dspMs, block.rms, block.correlation, block.identicalFraction, t.calibrated,
            t.position?.x ?: "", t.position?.y ?: "", csv(t.status), t.calibrationState, t.duplicatedInput, t.absoluteCalibrated,
            t.oneD?.channel ?: "", t.oneD?.displacementM ?: "", t.oneD?.deltaM ?: "", t.oneD?.valid ?: "",
            t.oneD?.continuous ?: "", t.oneD?.status ?: "").joinToString(","))
        if (lastCalibrationState != t.calibrationState) {
            if (t.calibration.isEmpty()) calibration.appendLine("${t.firstFrame},${t.calibrationState},,,,,,,,,")
            t.calibration.forEachIndexed { ch, c ->
                calibration.appendLine(listOf(t.firstFrame, t.calibrationState, ch, c.valid, c.rawPeakM,
                    c.offsetM ?: "", c.signalPower, c.coherence, c.validTones, csv(c.reason), c.amplitudeBound).joinToString(","))
            }
            lastCalibrationState = t.calibrationState
        }
        t.channels.forEachIndexed { channel, estimate ->
            estimate.tones.forEachIndexed { tone, band ->
                bands.appendLine(listOf(t.firstFrame, channel, tone, 17500 + tone * 350,
                    band.rawI, band.rawQ, band.staticI, band.staticQ, band.dynamicI, band.dynamicQ,
                    band.power, band.used, estimate.deltaPathM, estimate.pathM ?: "", estimate.coarseM ?: "",
                    estimate.coherence, estimate.usedTones).joinToString(","))
            }
        }
    }

    private fun csv(value: String) = "\"${value.replace("\"", "\"\"").replace('\n', ' ')}\""
}
