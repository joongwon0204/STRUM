package com.joongwon.strum.debug

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Bundle
import android.os.SystemClock
import android.widget.TextView
import android.view.WindowManager
import com.joongwon.strum.R
import com.joongwon.strum.S24Preset
import com.joongwon.strum.audio.*
import com.joongwon.strum.dsp.SignalConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Debug-only, foreground route comparison. Run only after arranging the physical test. */
class InputProbeInstrumentation : Instrumentation() {
    private var options = Bundle()
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); options = arguments ?: Bundle(); start() }
    override fun onStart() {
        val result = Bundle()
        var activity: InputProbeActivity? = null
        try {
            if (options.getString("inspect_output_policy") == "true") {
                val exclude = options.getString("exclude_spatialization")?.toBooleanStrictOrNull() ?: true
                val manager = targetContext.getSystemService(android.media.AudioManager::class.java)
                val output = PhoneAudioOutput.open(manager, 48000, exclude)
                try { result.putString("output_policy", PhoneAudioOutput.diagnostics(manager, output, exclude).toString()) }
                finally { output.release() }
                finish(Activity.RESULT_OK, result)
                return
            }
            options.getString("apply_geometry_mm")?.let { supplied ->
                val values = supplied.split(',').map { it.trim().toDouble() }
                require(values.size == 4 && values.all { it.isFinite() }) { "Four finite coordinates in mm are required" }
                com.joongwon.strum.dsp.Geometry(
                    com.joongwon.strum.dsp.Point(values[0] / 1000, values[1] / 1000),
                    com.joongwon.strum.dsp.Point(values[2] / 1000, values[3] / 1000))
                val tones = options.getString("apply_tones")?.toInt()
                require(tones == null || tones == 8 || tones == 16)
                val edit = targetContext.getSharedPreferences("collector", android.content.Context.MODE_PRIVATE).edit()
                values.forEachIndexed { i, value -> edit.putString("geometry_$i", value.toString()) }
                tones?.let { edit.putInt("preset", if (it == 16) 0 else 1) }
                check(edit.commit()) { "Could not save geometry" }
                result.putString("geometry_mm", values.joinToString(","))
                result.putBoolean("physical_mapping_verified", false)
                finish(Activity.RESULT_OK, result)
                return
            }
            if (options.getString("apply_profile") == "s24") {
                check(android.os.Build.MODEL == "SM-S926N") { "This profile was not validated on this model" }
                check(S24Preset.apply(targetContext.getSharedPreferences("collector", android.content.Context.MODE_PRIVATE)))
                result.putString("profile", "s24_8tone_camcorder_right")
                finish(Activity.RESULT_OK, result)
                return
            }
            check(targetContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { "Microphone permission is not granted" }
            activity = startActivitySync(Intent(targetContext, InputProbeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as InputProbeActivity
            val deadline = SystemClock.elapsedRealtime() + 3000
            while (!activity.foreground && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(20)
            check(activity.foreground) { "Probe activity is not foreground" }
            val rows = JSONArray()
            val sources = listOf(MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.CAMCORDER,
                MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.VOICE_RECOGNITION)
            val requestedSources = options.getString("sources")?.split(',')?.map { it.trim().uppercase() }
            val selectedSources = if (requestedSources == null) sources else sources.filter { AudioCapture.sourceName(it) in requestedSources }
            require(selectedSources.isNotEmpty())
            val requestedLayouts = options.getString("layouts")?.split(',')?.map { it.trim().uppercase() }
            val layouts = if (requestedLayouts == null) InputLayout.entries else InputLayout.entries.filter { it.name in requestedLayouts }
            require(layouts.isNotEmpty())
            val signal = SignalConfig(options.getString("tones")?.toIntOrNull() ?: 16, options.getString("amplitude")?.toDoubleOrNull() ?: 0.1)
            val outputChannel = options.getString("output_channel")?.toIntOrNull() ?: 0
            require(outputChannel in 0..1)
            val duration = options.getString("duration_ms")?.toLongOrNull()?.coerceIn(2000, 5000) ?: 2800L
            val excludeSpatialization = options.getString("exclude_spatialization")?.toBooleanStrictOrNull()
                ?: targetContext.getSharedPreferences("collector", android.content.Context.MODE_PRIVATE).getBoolean("exclude_spatialization", true)
            for (layout in layouts) for (source in selectedSources) {
                check(activity.foreground) { "Probe cancelled: activity left foreground" }
                rows.put(activity.probe(source, layout, duration, signal, outputChannel, excludeSpatialization))
            }
            val root = File(targetContext.filesDir, "input_probes").apply { mkdirs() }
            val report = File(root, "${Instant.now().toString().replace(':', '-')}.json")
            report.writeText(JSONObject().put("app_version", "0.4.2").put("tones", signal.tones).put("amplitude", signal.amplitude)
                .put("output_channel", outputChannel).put("results", rows).toString(2))
            result.putString("report", report.absolutePath)
            result.putInt("cases", rows.length())
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("error", e.toString()); finish(Activity.RESULT_CANCELED, result)
        } finally { activity?.let { current -> runOnMainSync { current.finish() } } }
    }
}

class InputProbeActivity : Activity() {
    @Volatile var foreground = false
        private set
    private var engine: AudioCapture? = null
    private lateinit var status: TextView
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        status = TextView(this).apply { textSize = 20f; setPadding(40, 120, 40, 40); text = getString(R.string.probe_intro) }
        setContentView(status)
    }
    override fun onResume() { super.onResume(); foreground = true }
    override fun onStop() { foreground = false; engine?.stop(); super.onStop() }
    override fun onDestroy() { engine?.stop(); super.onDestroy() }

    fun probe(source: Int, layout: InputLayout, durationMs: Long, signal: SignalConfig, outputChannel: Int, excludeSpatialization: Boolean): JSONObject {
        check(foreground)
        val done = CountDownLatch(1)
        var last: CaptureState? = null
        var reports = 0; var duplicated = 0; var rmsSum = 0.0
        var directory: File? = null; var error: String? = null
        val name = AudioCapture.sourceName(source)
        engine = AudioCapture(applicationContext, object : AudioCapture.Listener {
            override fun onFrame(state: CaptureState) {
                last = state; reports++; if (state.tracking.duplicatedInput) duplicated++; rmsSum += state.rms
                runOnUiThread { status.text = getString(R.string.probe_progress, name, layout.name, state.channels, state.tracking.calibrationState.name, state.tracking.duplicatedInput.toString()) }
            }
            override fun onFinished(path: File?, failure: String?) { directory = path; error = failure; done.countDown() }
        })
        engine!!.start(CaptureConfig(signal, outputChannel, source, null, false, "input_route_probe", layout, excludeSpatialization = excludeSpatialization))
        try { SystemClock.sleep(durationMs) } finally { engine?.stop() }
        check(done.await(10, TimeUnit.SECONDS)) { "Probe capture did not stop" }
        return JSONObject().put("source", name).put("layout", layout.name).put("channels", last?.channels ?: 0)
            .put("sampled_frame_reports", reports).put("duplicated_sampled_reports", duplicated)
            .put("mean_sampled_rms", if (reports > 0) rmsSum / reports else 0.0)
            .put("calibration_state", last?.tracking?.calibrationState?.name ?: "NO_DATA")
            .put("baseline_tones", JSONArray(last?.tracking?.calibration?.map { it.validTones } ?: emptyList<Int>()))
            .put("coherence", JSONArray(last?.tracking?.calibration?.map { it.coherence } ?: emptyList<Double>()))
            .put("session", directory?.absolutePath ?: JSONObject.NULL).put("error", error ?: JSONObject.NULL)
    }
}
