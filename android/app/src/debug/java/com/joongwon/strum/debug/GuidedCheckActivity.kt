package com.joongwon.strum.debug

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.joongwon.strum.R
import com.joongwon.strum.audio.*
import com.joongwon.strum.dsp.SignalConfig
import com.joongwon.strum.dsp.Geometry
import com.joongwon.strum.dsp.Point
import java.io.File
import kotlin.math.ceil

/** User-started protocol: instruction times are annotations, never measured hand motion. */
class GuidedCheckActivity : Activity(), AudioCapture.Listener {
    private data class Phase(val id: String, val seconds: Int, val instruction: Int)
    private val fullPhases = listOf(
        Phase("quiet_before", 6, R.string.guided_quiet),
        Phase("top_cover_1", 5, R.string.guided_top),
        Phase("release_top_1", 4, R.string.guided_quiet),
        Phase("bottom_cover_1", 5, R.string.guided_bottom),
        Phase("release_bottom_1", 4, R.string.guided_quiet),
        Phase("top_cover_2", 5, R.string.guided_top),
        Phase("release_top_2", 4, R.string.guided_quiet),
        Phase("bottom_cover_2", 5, R.string.guided_bottom),
        Phase("quiet_motion_before", 5, R.string.guided_quiet),
        Phase("hand_motion", 12, R.string.guided_motion),
        Phase("quiet_after", 5, R.string.guided_quiet),
    )
    private val motionPhases = listOf(
        Phase("quiet_motion_before", 5, R.string.guided_quiet),
        Phase("hand_motion", 10, R.string.guided_motion),
        Phase("quiet_after", 5, R.string.guided_quiet),
    )
    private var phases = fullPhases
    private var motionOnly = false
    private var tones = 8
    private lateinit var scroll: ScrollView
    private lateinit var engine: AudioCapture
    private lateinit var instruction: TextView
    private lateinit var countdown: TextView
    private lateinit var next: TextView
    private lateinit var metrics: TextView
    private lateinit var start: Button
    private lateinit var stop: Button
    private var activePhase = -1
    @Volatile private var stopping = false
    @Volatile private var lastProgressNs = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val watchdog = object : Runnable {
        override fun run() {
            if (engine.isActive && !stopping && System.nanoTime() - lastProgressNs > 8_000_000_000L) {
                stopCapture("capture_timeout")
            }
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        motionOnly = intent.getBooleanExtra("motion_only", false)
        phases = if (motionOnly) motionPhases else fullPhases
        tones = intent.getIntExtra("tones", 8).takeIf { it == 8 || it == 16 } ?: 8
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        engine = AudioCapture(applicationContext, this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(22), dp(22), dp(22))
            setBackgroundColor(Color.rgb(244, 247, 251))
        }
        scroll = ScrollView(this).apply { addView(root) }
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom); insets
        }
        setContentView(scroll)
        root.addView(label(R.string.guided_title, 26f))
        root.addView(label(if (motionOnly) R.string.guided_motion_setup else R.string.guided_setup, 16f))
        instruction = label(R.string.guided_ready, 26f).also { root.addView(it) }
        countdown = label(if (motionOnly) R.string.guided_motion_duration else R.string.guided_duration, 34f).also { root.addView(it) }
        next = label(if (motionOnly) R.string.guided_motion_order else R.string.guided_order, 17f).also { root.addView(it) }
        metrics = label(R.string.guided_settings_dynamic, 14f).also { it.text = getString(R.string.guided_settings_dynamic, tones); root.addView(it) }
        start = Button(this).apply {
            setText(R.string.guided_start)
            setOnClickListener { begin() }
        }.also { root.addView(it) }
        stop = Button(this).apply {
            setText(R.string.guided_stop); isEnabled = false
            setOnClickListener { stopCapture("user_stopped") }
        }.also { root.addView(it) }
        root.addView(label(if (motionOnly) R.string.guided_motion_limit else R.string.guided_limit, 13f))
        handler.postDelayed(watchdog, 1000)
    }

    private fun begin() {
        if (engine.isActive) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            instruction.setText(R.string.guided_permission); return
        }
        scroll.smoothScrollTo(0, 0)
        activePhase = -1; stopping = false; lastProgressNs = System.nanoTime()
        start.isEnabled = false; stop.isEnabled = true
        instruction.setText(R.string.guided_quiet)
        try {
            val prefs = getSharedPreferences("collector", MODE_PRIVATE)
            val values = (0..3).map { prefs.getString("geometry_$it", "")!!.trim() }
            val geometry = if (!motionOnly || values.all { it.isBlank() }) null else {
                require(values.none { it.isBlank() }) { "마이크 위치 네 칸을 모두 입력해야 해." }
                val g = values.map { it.toDouble() / 1000 }
                Geometry(Point(g[0], g[1]), Point(g[2], g[3]))
            }
            val protocol = if (motionOnly) "guided_motion_v1" else "guided_check_v1"
            engine.start(CaptureConfig(SignalConfig(tones, 0.2), 1, MediaRecorder.AudioSource.CAMCORDER,
                geometry, false, "$protocol; instruction times are not physical ground truth", InputLayout.STEREO, excludeSpatialization = prefs.getBoolean("exclude_spatialization", true)))
        } catch (e: Exception) {
            instruction.text = getString(R.string.guided_error, e.message ?: "unknown")
            start.isEnabled = true; stop.isEnabled = false
        }
    }

    override fun onFrame(state: CaptureState) {
        lastProgressNs = System.nanoTime()
        if (stopping) return
        var boundary = 0
        val index = phases.indexOfFirst { phase -> boundary += phase.seconds; state.durationSeconds < boundary }
        if (index == -1) {
            if (activePhase >= 0) engine.mark("guided_phase_end", phases[activePhase].id)
            engine.mark("guided_protocol_complete", "instructions_delivered; user adherence unverified")
            stopping = true; engine.stop(); return
        }
        if (index != activePhase) {
            if (activePhase >= 0) engine.mark("guided_phase_end", phases[activePhase].id)
            activePhase = index
            engine.mark("guided_phase_begin", phases[index].id)
        }
        val remaining = ceil(boundary - state.durationSeconds).toInt()
        runOnUiThread {
            if (isDestroyed || stopping) return@runOnUiThread
            instruction.setText(phases[index].instruction)
            countdown.text = getString(R.string.guided_remaining, remaining)
            next.text = if (index + 1 < phases.size) getString(R.string.guided_next, getString(phases[index + 1].instruction)) else getString(R.string.guided_last)
            metrics.text = getString(R.string.guided_metrics_dynamic, index + 1, phases.size, state.tracking.calibrationState.name,
                state.tracking.calibration.getOrNull(0)?.validTones ?: 0, state.tracking.calibration.getOrNull(1)?.validTones ?: 0, tones)
        }
    }

    private fun stopCapture(reason: String) {
        if (!engine.isActive || stopping) return
        stopping = true
        engine.mark("guided_protocol_cancelled", reason)
        engine.stop()
    }

    override fun onFinished(directory: File?, error: String?) = runOnUiThread {
        if (isDestroyed) return@runOnUiThread
        val completed = runCatching { directory?.let { File(it, "events.csv").readText().contains("guided_protocol_complete") } == true }.getOrDefault(false)
        instruction.text = when {
            error != null -> getString(R.string.guided_error, error)
            completed -> getString(R.string.guided_finished)
            else -> getString(R.string.guided_interrupted)
        }
        countdown.text = ""
        next.setText(R.string.guided_saved)
        metrics.text = directory?.name ?: ""
        stop.isEnabled = false; start.isEnabled = true
    }

    override fun onStop() { stopCapture("activity_backgrounded"); super.onStop() }
    override fun onDestroy() { handler.removeCallbacks(watchdog); engine.stop(); super.onDestroy() }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun label(res: Int, size: Float) = TextView(this).apply {
        setText(res); textSize = size; setTextColor(Color.rgb(20, 40, 60)); setPadding(0, dp(10), 0, dp(10))
    }
}
