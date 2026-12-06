package com.joongwon.strum.debug

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.joongwon.strum.R
import com.joongwon.strum.audio.*
import com.joongwon.strum.dsp.SignalConfig
import com.joongwon.strum.dsp.SpeakerProbeSignal
import org.json.JSONObject
import java.io.File
import java.time.Instant

/** User-started L/R comparisons. Operator listening is not automatic physical-source proof. */
class SpeakerCheckActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var stop: Button
    private lateinit var excludeSpatialization: CheckBox
    private val buttons = mutableListOf<Button>()
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var cancelled = false
    @Volatile private var busy = false
    @Volatile private var output: AudioTrack? = null
    private var capture: AudioCapture? = null
    private var endCapture: Runnable? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(18), dp(22), dp(22)) }
        val scroll = ScrollView(this).apply { addView(root) }
        scroll.setOnApplyWindowInsetsListener { v, insets -> v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom); insets }
        setContentView(scroll)
        root.addView(label(R.string.speaker_title, 26f))
        root.addView(label(R.string.speaker_intro, 16f))
        val prefs = getSharedPreferences("collector", MODE_PRIVATE)
        excludeSpatialization = CheckBox(this).apply {
            setText(R.string.speaker_exclude_spatialization)
            isChecked = prefs.getBoolean("exclude_spatialization", true)
            setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean("exclude_spatialization", checked).apply() }
        }.also { root.addView(it) }
        root.addView(label(R.string.speaker_exclusion_limit, 13f))
        status = label(R.string.speaker_ready, 17f).also { root.addView(it) }
        addButton(root, R.string.speaker_left_audible) { playAudible(0) }
        addButton(root, R.string.speaker_right_audible) { playAudible(1) }
        root.addView(label(R.string.speaker_actual_intro, 14f))
        addButton(root, R.string.speaker_left_actual) { playActual(0) }
        addButton(root, R.string.speaker_right_actual) { playActual(1) }
        stop = Button(this).apply { setText(R.string.speaker_stop); isEnabled = false; setOnClickListener { cancel() } }.also { root.addView(it) }
        root.addView(label(R.string.speaker_limit, 13f))
    }

    private fun setBusy(value: Boolean) {
        busy = value; buttons.forEach { it.isEnabled = !value }; stop.isEnabled = value
        excludeSpatialization.isEnabled = !value && android.os.Build.VERSION.SDK_INT >= 32
    }
    private fun channelName(channel: Int) = getString(if (channel == 0) R.string.speaker_left else R.string.speaker_right)
    private fun audit(kind: String, channel: Int, failure: String?, session: File? = null, policy: JSONObject? = null) {
        runCatching {
            val root = File(filesDir, "speaker_checks").apply { mkdirs() }
            File(root, Instant.now().toString().replace(':', '-') + ".json").writeText(JSONObject()
                .put("kind", kind).put("logical_channel", channel).put("silent_pcm_channel", 1 - channel)
                .put("output_spatialization", policy ?: JSONObject.NULL)
                .put("master_mono", Settings.System.getInt(contentResolver, "master_mono", -1))
                .put("media_volume", getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_MUSIC))
                .put("operator_physical_source_assessment", JSONObject.NULL)
                .put("cancelled", cancelled).put("error", failure ?: JSONObject.NULL)
                .put("session", session?.name ?: JSONObject.NULL).toString(2))
        }
    }

    private fun playAudible(channel: Int) {
        if (busy) return
        val exclude = excludeSpatialization.isChecked
        cancelled = false; setBusy(true)
        status.text = getString(R.string.speaker_playing_audible, channelName(channel))
        Thread({
            var track: AudioTrack? = null
            var failure: String? = null
            var policy: JSONObject? = null
            try {
                val pcm = SpeakerProbeSignal.audible(channel)
                val manager = getSystemService(AudioManager::class.java)
                track = PhoneAudioOutput.open(manager, SpeakerProbeSignal.SAMPLE_RATE, exclude)
                policy = PhoneAudioOutput.diagnostics(manager, track, exclude)
                output = track
                if (!cancelled) {
                    track.play()
                    var offset = 0
                    while (!cancelled && offset < pcm.size) {
                        val n = track.write(pcm, offset, minOf(2048, pcm.size - offset), AudioTrack.WRITE_BLOCKING)
                        if (n <= 0) { check(cancelled) { "Audio write failed: $n" }; break }
                        offset += n
                    }
                    val deadline = SystemClock.elapsedRealtime() + 1000
                    while (!cancelled && track.playbackHeadPosition < SpeakerProbeSignal.FRAMES && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(10)
                    check(cancelled || track.playbackHeadPosition >= SpeakerProbeSignal.FRAMES) { "Playback did not drain before deadline" }
                }
            } catch (e: Exception) { if (!cancelled) failure = e.toString() }
            finally {
                runCatching { track?.stop() }; runCatching { track?.release() }; output = null
                audit("audible_1khz_playback_only", channel, failure, policy = policy)
                val error = failure
                runOnUiThread { if (!isDestroyed) { setBusy(false); status.text = error?.let { getString(R.string.speaker_error, it) } ?: getString(R.string.speaker_finished, channelName(channel)) } }
            }
        }, "strum-speaker-check").start()
    }

    private fun playActual(channel: Int) {
        if (busy) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status.setText(R.string.guided_permission); return
        }
        val prefs = getSharedPreferences("collector", MODE_PRIVATE)
        val tones = if (prefs.getInt("preset", 0) == 0) 16 else 8
        val source = when (prefs.getInt("source", 4)) {
            1 -> MediaRecorder.AudioSource.UNPROCESSED
            2 -> MediaRecorder.AudioSource.VOICE_RECOGNITION
            3 -> MediaRecorder.AudioSource.MIC
            4 -> MediaRecorder.AudioSource.CAMCORDER
            else -> null
        }
        val layout = InputLayout.entries.getOrElse(prefs.getInt("input_layout", 0)) { InputLayout.STEREO }
        cancelled = false; setBusy(true)
        capture = AudioCapture(applicationContext, object : AudioCapture.Listener {
            override fun onFrame(state: CaptureState) = runOnUiThread {
                if (!isDestroyed) status.text = getString(R.string.speaker_playing_actual, channelName(channel), tones, state.sourceName)
            }
            override fun onFinished(directory: File?, error: String?) {
                endCapture?.let { handler.removeCallbacks(it) }; endCapture = null
                val policy = runCatching { directory?.let { JSONObject(File(it, "metadata.json").readText()).optJSONObject("output_spatialization") } }.getOrNull()
                audit("actual_full_duplex", channel, error, directory, policy)
                runOnUiThread { if (!isDestroyed) { setBusy(false); status.text = error?.let { getString(R.string.speaker_error, it) } ?: getString(R.string.speaker_finished, channelName(channel)) } }
            }
        })
        try {
            val signal = SignalConfig(tones, prefs.getString("amplitude", "0.2")!!.toDouble(), prefs.getString("temperature", "20")!!.toDouble())
            capture!!.start(CaptureConfig(signal, channel, source, null, false, "speaker_output_probe; no physical source verified", layout, excludeSpatialization = excludeSpatialization.isChecked))
            endCapture = Runnable { capture?.stop() }.also { handler.postDelayed(it, 2400) }
        } catch (e: Exception) {
            capture?.stop(); setBusy(false); status.text = getString(R.string.speaker_error, e.message ?: "unknown")
        }
    }

    private fun cancel() {
        cancelled = true
        runCatching { output?.pause() }; runCatching { output?.flush() }
        capture?.stop()
    }
    override fun onStop() { cancel(); super.onStop() }
    override fun onDestroy() { endCapture?.let { handler.removeCallbacks(it) }; cancel(); super.onDestroy() }
    private fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()
    private fun label(id: Int, size: Float) = TextView(this).apply { setText(id); textSize = size; setPadding(0, dp(9), 0, dp(9)) }
    private fun addButton(root: LinearLayout, id: Int, action: () -> Unit) {
        Button(this).apply { setText(id); setOnClickListener { action() }; buttons.add(this); root.addView(this) }
    }
}
