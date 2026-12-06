package com.joongwon.strum.audio

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.*
import com.joongwon.strum.data.*
import com.joongwon.strum.dsp.*
import com.joongwon.strum.play.*
import com.joongwon.strum.guitar.GuitarAudio
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.*

enum class InputLayout { STEREO, FRONT_BACK, INDEX_TWO }
enum class CaptureMode { MEASURE, COLLECT, DETECT, DIAGNOSTIC }
data class CaptureConfig(
    val signal: SignalConfig, val outputChannel: Int, val source: Int?,
    val geometry: Geometry?, val mappingVerified: Boolean, val note: String,
    val inputLayout: InputLayout = InputLayout.STEREO,
    val oneDChannel: Int? = null,
    val excludeSpatialization: Boolean = true,
    val mode: CaptureMode = CaptureMode.DIAGNOSTIC,
    val strumModel: StrumModel? = null,
    val guitar: GuitarAudio? = null,
)
data class CaptureState(val tracking: TrackingFrame, val channels: Int, val sourceName: String,
    val durationSeconds: Double, val dspMs: Double, val rms: Double, val correlation: Double,
    val cue: CollectionCue? = null)

class AudioCapture(private val context: Context, private val listener: Listener) {
    interface Listener {
        fun onFrame(state: CaptureState)
        fun onStrum() = Unit
        fun onFinished(directory: File?, error: String?)
    }
    @Volatile private var running = false
    @Volatile private var supervisor: Thread? = null
    @Volatile private var record: AudioRecord? = null
    @Volatile private var track: AudioTrack? = null
    @Volatile private var writer: SessionWriter? = null
    private val capturedFrames = AtomicLong(0)
    private val resetRequested = AtomicBoolean(false)
    private val zeroRequested = AtomicBoolean(false)
    val isActive get() = supervisor != null

    @Synchronized fun start(config: CaptureConfig) {
        check(supervisor == null) { "A recording is already active" }
        running = true
        capturedFrames.set(0)
        resetRequested.set(false)
        zeroRequested.set(false)
        supervisor = Thread({ runSession(config) }, "strum-capture").also { it.start() }
    }

    fun stop() {
        running = false
        // Unblock reads/writes; resource release belongs to the supervisor's finally block.
        runCatching { record?.stop() }
        runCatching { track?.pause() }
    }

    fun recalibrate() { resetRequested.set(true) }
    fun zeroOneD() { zeroRequested.set(true) }

    fun mark(label: String, note: String = "") {
        val store = writer ?: return
        if (!store.offer(CapturePacket.Event(SystemClock.elapsedRealtimeNanos(), capturedFrames.get(), label, note))) stop()
    }

    @SuppressLint("MissingPermission")
    private fun runSession(config: CaptureConfig) {
        var error: Throwable? = null
        var directory: File? = null
        var session: SessionWriter? = null
        var playback: Thread? = null
        var sensorThread: HandlerThread? = null
        var sensorListener: SensorEventListener? = null
        val effects = mutableListOf<AudioEffect>()
        val txFailure = AtomicReference<Throwable?>(null)
        val manager = context.getSystemService(AudioManager::class.java)
        val sensors = context.getSystemService(SensorManager::class.java)
        try {
            val input = openInput(manager, config)
            record = input
            val channels = input.channelCount
            require(config.oneDChannel == null || config.oneDChannel in 0 until channels) {
                "선택한 1D 채널을 녹음하지 못했어. stereo 입력을 확인하거나 ch0로 바꿔줘."
            }
            val output = openOutput(manager, config.signal, config.excludeSpatialization)
            track = output
            check(running) { "Recording cancelled before audio start" }
            for (effect in listOf(
                runCatching { AutomaticGainControl.create(input.audioSessionId) }.getOrNull(),
                runCatching { NoiseSuppressor.create(input.audioSessionId) }.getOrNull(),
                runCatching { AcousticEchoCanceler.create(input.audioSessionId) }.getOrNull(),
            )) effect?.let { runCatching { it.enabled = false }; effects.add(it) }
            val metadata = metadata(config, input, output, manager, effects)
            val collection = if (config.mode == CaptureMode.COLLECT) StrumCollection(kotlin.random.Random.nextInt()) else null
            val detector = if (config.mode == CaptureMode.DETECT) {
                require(config.signal.sampleRate == StrumDetector.SAMPLE_RATE &&
                    config.signal.blockFrames == StrumDetector.BLOCK_FRAMES)
                require(config.strumModel?.matches(metadata) != false) {
                    "모델과 현재 송수신 설정이 달라. 수집할 때의 설정을 사용해줘."
                }
                config.strumModel?.createDetector?.invoke() ?: StrumDetector(StrumThresholds.DEMO)
            } else null
            if (config.guitar == null) {
                directory = File(context.filesDir, "sessions/${Instant.now().toString().replace(':', '-')}-${UUID.randomUUID().toString().take(8)}")
                session = SessionWriter(directory, metadata, config.signal.sampleRate, channels)
                writer = session
                val store = session
                check(store.offer(CapturePacket.Event(SystemClock.elapsedRealtimeNanos(), 0, "session_start", config.note)))
                sensorThread = HandlerThread("strum-imu").also { it.start() }
                sensorListener = object : SensorEventListener {
                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                    override fun onSensorChanged(event: SensorEvent) {
                        if (!running) return
                        if (!store.offer(CapturePacket.Imu(event.timestamp, event.sensor.type,
                                event.values[0], event.values[1], event.values[2]))) stop()
                    }
                }
                for (type in listOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE)) {
                    sensors.getDefaultSensor(type)?.let { sensors.registerListener(sensorListener, it, 20_000, Handler(checkNotNull(sensorThread).looper)) }
                }
            }
            val store = session
            val processor = LlapProcessor(config.signal, channels, config.geometry, config.mappingVerified, config.oneDChannel)
            val wave = config.signal.transmitPeriod(config.outputChannel)
            input.startRecording()
            check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val mixed = config.guitar?.let { ShortArray(wave.size) }
            output.play()
            playback = Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                config.guitar?.resetOutput()
                try {
                    while (running) {
                        if (mixed != null) config.guitar.mix(wave, mixed)
                        val period = mixed ?: wave
                        var offset = 0
                        while (running && offset < wave.size) {
                            val count = output.write(period, offset, period.size - offset, AudioTrack.WRITE_BLOCKING)
                            if (count <= 0) { if (running) kotlin.error("AudioTrack.write failed: $count") else break }
                            offset += count
                        }
                    }
                } catch (e: Throwable) { if (running) { txFailure.set(e); stop() } }
            }, "strum-tone-output").also { it.start() }

            // DSP runs here as well; an audio-priority CPU-bound loop can starve the writer.
            Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
            var lastUi = 0L
            var lastCue: CollectionCue? = null
            var lastDeviceFrame = -config.signal.sampleRate.toLong()
            var initialInputRoute: Int? = null
            var initialOutputRoute: Int? = null
            var lastTracking: TrackingFrame? = null
            while (running) {
                val pcm = ShortArray(config.signal.blockFrames * channels)
                var offset = 0
                while (running && offset < pcm.size) {
                    val count = input.read(pcm, offset, pcm.size - offset, AudioRecord.READ_BLOCKING)
                    if (count <= 0) { if (running) kotlin.error("AudioRecord.read failed: $count") else break }
                    offset += count
                }
                if (offset != pcm.size) {
                    // Save a final short read rather than silently discarding captured samples.
                    if (offset > 0 && store != null) {
                        val completeSamples = offset - offset % channels
                        check(completeSamples == offset) { "Non-frame-aligned partial recording" }
                        val tail = pcm.copyOf(offset)
                        val partial = lastTracking?.copy(firstFrame = capturedFrames.get(), channels = emptyList(),
                            position = null, status = "Final partial block; DSP not applied",
                            oneD = lastTracking.oneD?.copy(deltaM = null, valid = false, status = OneDStatus.PARTIAL_BLOCK))
                            ?: TrackingFrame(capturedFrames.get(), false, emptyList(), null, "Final partial block; DSP not applied")
                        check(store.offer(CapturePacket.Block(tail, partial, SystemClock.elapsedRealtimeNanos(), null, null, 0.0, 0.0, 0.0, 0.0)))
                        capturedFrames.addAndGet((offset / channels).toLong())
                    }
                    break
                }
                val readEnd = SystemClock.elapsedRealtimeNanos()
                val stamp = AudioTimestamp()
                val timestampOk = store != null && input.getTimestamp(stamp, AudioTimestamp.TIMEBASE_BOOTTIME) == AudioRecord.SUCCESS
                if (resetRequested.getAndSet(false)) {
                    detector?.reset()
                    processor.recalibrate()
                    check(store?.offer(CapturePacket.Event(readEnd, capturedFrames.get(), "recalibration", "Keep phone still; remove hand")) != false)
                }
                if (zeroRequested.getAndSet(false)) {
                    processor.zeroOneD()
                    check(store?.offer(CapturePacket.Event(readEnd, capturedFrames.get(), "one_d_zero", "Manual relative displacement zero")) != false)
                }
                val begin = System.nanoTime()
                var result = processor.process(pcm)
                val dspMs = (System.nanoTime() - begin) / 1e6
                var energy = 0.0; var a2 = 0.0; var b2 = 0.0; var ab = 0.0; var identical = 0
                if (store != null) for (value in pcm) energy += (value / 32768.0).pow(2)
                if (store != null && channels == 2) for (n in 0 until config.signal.blockFrames) {
                    val a = pcm[n * 2].toDouble(); val b = pcm[n * 2 + 1].toDouble()
                    a2 += a * a; b2 += b * b; ab += a * b
                    if (a == b) identical++
                }
                val rms = sqrt(energy / pcm.size)
                val correlation = if (a2 * b2 > 0) ab / sqrt(a2 * b2) else 0.0
                val identicalFraction = identical.toDouble() / config.signal.blockFrames
                if (config.oneDChannel == null && result.calibrated && channels == 2 && identicalFraction > 0.999) result = result.copy(position = null, status = "Identical stereo samples: 2D disabled; check microphone mapping")
                lastTracking = result
                capturedFrames.addAndGet(config.signal.blockFrames.toLong())
                check(store?.offer(CapturePacket.Block(pcm, result, readEnd,
                    if (timestampOk) stamp.framePosition else null, if (timestampOk) stamp.nanoTime else null,
                    dspMs, rms, correlation, identicalFraction)) != false) { store?.failure?.get()?.toString() ?: "Recording writer failed" }
                store?.failure?.get()?.let { throw it }
                txFailure.get()?.let { throw it }

                if (capturedFrames.get() - lastDeviceFrame >= config.signal.sampleRate) {
                    lastDeviceFrame = capturedFrames.get()
                    val inputRoute = input.routedDevice?.id
                    val outputRoute = output.routedDevice?.id
                    if (initialInputRoute != null && inputRoute != initialInputRoute) kotlin.error("Input route changed; recalibration is required in a new session")
                    if (initialOutputRoute != null && outputRoute != initialOutputRoute) kotlin.error("Output route changed; recalibration is required in a new session")
                    if (inputRoute != null) initialInputRoute = inputRoute
                    if (outputRoute != null) initialOutputRoute = outputRoute
                    if (store != null) check(store.offer(CapturePacket.Device(readEnd, deviceDetails(input, output))))
                }
                val cue = collection?.advance(result.firstFrame, result.calibrated) { label, note ->
                    check(store?.offer(CapturePacket.Event(readEnd, result.firstFrame, label, note)) != false)
                }
                val deltaMm = result.oneD?.takeIf { it.valid }?.deltaM?.times(1000)
                if (detector?.update(result.firstFrame, deltaMm) == true) {
                    config.guitar?.strum()
                    check(store?.offer(CapturePacket.Event(readEnd, result.firstFrame, "strum_detected", "")) != false)
                    listener.onStrum()
                }
                if (collection?.done == true) running = false
                if (cue != lastCue || readEnd - lastUi >= 100_000_000L) {
                    lastCue = cue
                    lastUi = readEnd
                    listener.onFrame(CaptureState(result, channels, sourceName(input.audioSource),
                        capturedFrames.get().toDouble() / config.signal.sampleRate, dspMs, rms, correlation, cue))
                }
            }
            txFailure.get()?.let { throw it }
            store?.failure?.get()?.let { throw it }
        } catch (e: Throwable) { error = e }
        finally {
            running = false
            writer = null
            sensorListener?.let { sensors.unregisterListener(it) }
            sensorThread?.quitSafely()
            sensorThread?.join()
            runCatching { record?.stop() }
            runCatching { track?.stop() }
            playback?.join(3000)
            if (playback?.isAlive == true) error = error ?: IllegalStateException("Output thread did not stop")
            effects.forEach { runCatching { it.release() }.onFailure { cause -> error = error ?: cause } }
            runCatching { record?.release() }.onFailure { error = error ?: it }
            runCatching { track?.release() }.onFailure { error = error ?: it }
            record = null; track = null
            try {
                session?.offer(CapturePacket.Event(SystemClock.elapsedRealtimeNanos(), capturedFrames.get(), "session_stop", error?.toString() ?: ""))
                session?.finish(error)
                session?.failure?.get()?.let { error = error ?: it }
            } catch (e: Throwable) { error = error ?: e }
            supervisor = null
            listener.onFinished(directory, error?.toString())
        }
    }

    @SuppressLint("MissingPermission")
    private fun openInput(manager: AudioManager, config: CaptureConfig): AudioRecord {
        val sources = config.source?.let { listOf(it) } ?: buildList {
            if (manager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true") add(MediaRecorder.AudioSource.UNPROCESSED)
            add(MediaRecorder.AudioSource.MIC)
            add(MediaRecorder.AudioSource.CAMCORDER)
            add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        }
        val failures = mutableListOf<String>()
        for (channels in listOf(2, 1)) for (source in sources) {
            var candidate: AudioRecord? = null
            try {
                val mask = if (channels == 1) AudioFormat.CHANNEL_IN_MONO else when (config.inputLayout) {
                    InputLayout.FRONT_BACK -> (AudioFormat.CHANNEL_IN_FRONT or AudioFormat.CHANNEL_IN_BACK)
                    else -> AudioFormat.CHANNEL_IN_STEREO
                }
                val minimum = AudioRecord.getMinBufferSize(48_000, mask, AudioFormat.ENCODING_PCM_16BIT)
                check(minimum > 0)
                val format = AudioFormat.Builder().setSampleRate(48_000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).apply {
                    if (channels == 2 && config.inputLayout == InputLayout.INDEX_TWO) setChannelIndexMask(3)
                    else setChannelMask(mask)
                }.build()
                candidate = AudioRecord.Builder().setAudioSource(source)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(max(minimum * 2, 512 * channels * 2 * 8)).build()
                check(candidate.state == AudioRecord.STATE_INITIALIZED && candidate.sampleRate == 48_000 && candidate.channelCount == channels)
                // Let the audio source choose the microphone array. Forcing the first listed
                // input device can defeat a source-specific stereo / back-microphone route.
                return candidate
            } catch (e: Exception) { failures.add("$channels ch ${sourceName(source)}: ${e.message}"); candidate?.release() }
        }
        kotlin.error("Cannot open 48 kHz PCM input: ${failures.joinToString("; ")}")
    }

    private fun openOutput(manager: AudioManager, config: SignalConfig, excludeSpatialization: Boolean): AudioTrack =
        PhoneAudioOutput.open(manager, config.sampleRate, excludeSpatialization)

    private fun metadata(config: CaptureConfig, input: AudioRecord, output: AudioTrack, manager: AudioManager,
        effects: List<AudioEffect>): JSONObject = JSONObject()
        .put("schema_version", 4).put("app_version", "0.6.3")
        .put("capture_mode", config.mode.name)
        .put("collection_protocol", if (config.mode == CaptureMode.COLLECT) StrumCollection.PROTOCOL else JSONObject.NULL)
        .put("strum_classifier", if (config.mode == CaptureMode.DETECT) {
            config.strumModel?.classifier ?: "demo_rules"
        } else JSONObject.NULL)
        .put("one_d_frontend", "llap_phase_half_path_v1")
        .put("spatialization_excluded", config.excludeSpatialization).put("started_utc", Instant.now().toString())
        .put("clock", "CLOCK_BOOTTIME; read_end is receipt time, AudioTimestamp links hardware frames to time")
        .put("device", "${Build.MANUFACTURER} ${Build.MODEL}").put("android_sdk", Build.VERSION.SDK_INT)
        .put("android_build", Build.FINGERPRINT).put("sample_rate", input.sampleRate).put("channels", input.channelCount)
        .put("audio_source", sourceName(input.audioSource)).put("unprocessed_supported", manager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED))
        .put("requested_input_layout", config.inputLayout.name).put("input_channel_mask", input.format.channelMask)
        .put("input_channel_index_mask", input.format.channelIndexMask)
        .put("available_input_devices", JSONArray(manager.getDevices(AudioManager.GET_DEVICES_INPUTS).map {
            JSONObject().put("id", it.id).put("type", it.type).put("name", it.productName.toString())
                .put("channel_counts", JSONArray(it.channelCounts.toList())).put("channel_masks", JSONArray(it.channelMasks.toList()))
                .put("channel_index_masks", JSONArray(it.channelIndexMasks.toList())).put("sample_rates", JSONArray(it.sampleRates.toList()))
        }))
        .put("media_volume", manager.getStreamVolume(AudioManager.STREAM_MUSIC))
        .put("media_volume_max", manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
        .put("output_logical_channel", config.outputChannel)
        .put("output_pcm_silent_channel", 1 - config.outputChannel)
        .put("output_spatialization", PhoneAudioOutput.diagnostics(manager, output, config.excludeSpatialization))
        .put("system_master_mono", android.provider.Settings.System.getInt(context.contentResolver, "master_mono", -1)).put("output_buffer_frames", output.bufferSizeInFrames)
        .put("input_buffer_frames", input.bufferSizeInFrames).put("block_frames", config.signal.blockFrames)
        .put("frequencies_hz", JSONArray(config.signal.frequencies.toList())).put("digital_amplitude", config.signal.amplitude)
        .put("temperature_c", config.signal.temperatureC).put("cic_decimation", 16).put("cic_sum_length", 17).put("cic_sum_stages", 4)
        .put("cic_window", "previous 17 decimated samples, excluding current; pinned Android/iOS alignment")
        .put("tracking_parameters", JSONObject().put("power_threshold", LlapParameters.POWER_THRESHOLD)
            .put("peak_threshold", LlapParameters.PEAK_THRESHOLD).put("idft_bins", LlapParameters.PROFILE_BINS)
            .put("profile_coherence", LlapParameters.PROFILE_COHERENCE).put("coarse_weight", LlapParameters.COARSE_WEIGHT)
            .put("max_coarse_correction_m", LlapParameters.MAX_COARSE_CORRECTION_M)
            .put("min_tracking_tones", LlapParameters.MIN_TRACKING_TONES).put("min_baseline_tones", maxOf(2, config.signal.tones / 2)))
        .put("profile_coherence_definition", "peak IDFT power / square(sum tone magnitudes); amplitude-aware bound")
        .put("baseline_mode", when {
            config.oneDChannel != null && config.geometry != null -> "relative_1d_with_path_diagnostic"
            config.geometry == null -> "relative_only"
            else -> "absolute_2d"
        })
        .put("tracking_mode", if (config.oneDChannel != null) "relative_1d" else "absolute_2d")
        .put("one_d_channel", config.oneDChannel ?: JSONObject.NULL)
        .put("one_d_path_to_displacement_factor", if (config.oneDChannel != null) 0.5 else JSONObject.NULL)
        .put("one_d_geometry_assumption", "path/2 approximates radial motion; not an absolute hand range")
        .put("mapping_verified_by_user", config.mappingVerified).put("geometry_m", config.geometry?.let {
            JSONObject().put("speaker", JSONArray(listOf(0, 0))).put("mic0", JSONArray(listOf(it.mic0.x, it.mic0.y)))
                .put("mic1", JSONArray(listOf(it.mic1.x, it.mic1.y))).put("interaction_half_plane", "x > 0")
        } ?: JSONObject.NULL)
        .put("effects", JSONArray(effects.map { JSONObject().put("name", it.descriptor.name).put("enabled", it.enabled) }))
        .put("imu_requested_period_us", 20_000).put("note", config.note)
        .put("algorithm", if (config.oneDChannel != null) "LLAP phase change / 2"
            else "LLAP-style scalar port + paper delay profile + ellipse solver")
        .put("labels_are_manual_annotations", config.mode != CaptureMode.COLLECT).put("estimated_positions_are_ground_truth", false)

    private fun deviceDetails(input: AudioRecord, output: AudioTrack): JSONObject {
        val microphones = runCatching { input.activeMicrophones }.getOrDefault(emptyList())
        val manager = context.getSystemService(AudioManager::class.java)
        return JSONObject().put("input_device_id", input.routedDevice?.id).put("output_device_id", output.routedDevice?.id)
            .put("input_device_type", input.routedDevice?.type).put("output_device_type", output.routedDevice?.type)
            .put("input_channel_mask", input.format.channelMask).put("input_channel_index_mask", input.format.channelIndexMask)
            .put("media_volume", manager.getStreamVolume(AudioManager.STREAM_MUSIC))
            .put("active_microphones", JSONArray(microphones.map { mic ->
                JSONObject().put("id", mic.id).put("description", mic.description).put("location", mic.location)
                    .put("position", JSONArray(listOf(mic.position.x, mic.position.y, mic.position.z)))
                    .put("channel_mapping", JSONArray(mic.channelMapping.map { JSONArray(listOf(it.first, it.second)) }))
            })).put("output_underruns", output.underrunCount)
    }

    companion object {
        fun sourceName(source: Int) = when (source) {
            MediaRecorder.AudioSource.UNPROCESSED -> "UNPROCESSED"
            MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
            MediaRecorder.AudioSource.MIC -> "MIC"
            MediaRecorder.AudioSource.CAMCORDER -> "CAMCORDER"
            else -> source.toString()
        }
    }
}
