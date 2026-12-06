package com.joongwon.strum.guitar

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import com.joongwon.strum.audio.AudioCapture
import com.joongwon.strum.audio.CaptureConfig
import com.joongwon.strum.audio.CaptureMode
import com.joongwon.strum.audio.CaptureState
import com.joongwon.strum.dsp.CalibrationState
import com.joongwon.strum.dsp.SignalConfig
import com.joongwon.strum.play.StrumModel
import java.io.File
import java.util.concurrent.Executors

/** Full-screen instrument. The prototype collector remains available in the debug build. */
class GuitarActivity : Activity(), AudioCapture.Listener {
    private val prefs by lazy { getSharedPreferences("guitar", MODE_PRIVATE) }
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var capture: AudioCapture
    private lateinit var fretboard: FretboardView
    private var model: StrumModel? = null
    private var guitar: GuitarAudio? = null
    private var foreground = false
    private var microphoneRequested = false
    private var startAgain = false
    private var lastCalibration: CalibrationState? = null
    private var volume = 0.24f
    private var boardWidth = 1f
    private var boardHeight = 1f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        volumeControlStream = AudioManager.STREAM_MUSIC
        capture = AudioCapture(applicationContext, this)
        volume = prefs.getFloat("volume", 0.24f)
        boardWidth = prefs.getFloat("board_width", 1f)
        boardHeight = prefs.getFloat("board_height", 1f)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30)
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        fretboard = FretboardView(this, volume, boardWidth, boardHeight, { value ->
            volume = value
            guitar?.volume = value
        }, { width, height ->
            boardWidth = width
            boardHeight = height
        }, ::resetSensor, { frets -> guitar?.setFingering(frets) })
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(0xff17100d.toInt())
            addView(fretboard, FrameLayout.LayoutParams(-1, -1))
            setOnApplyWindowInsetsListener { _, insets ->
                val cutout = insets.displayCutout
                fretboard.setCutoutInsets(cutout?.safeInsetLeft ?: 0, cutout?.safeInsetRight ?: 0)
                insets
            }
        })
        immersive()
        worker.execute {
            val prepared = runCatching {
                val bundled = assets.open(StrumModel.FILE).bufferedReader().use { StrumModel.parse(it.readText()) }
                GuitarAudio() to bundled
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                prepared.onSuccess { (audio, bundled) ->
                    guitar = audio.apply { this.volume = this@GuitarActivity.volume }
                    model = bundled
                    fretboard.publish()
                    begin()
                }.onFailure { notifyUser("기타 소리를 준비할 수 없어.") }
            }
        }
    }

    private fun begin() {
        if (!foreground || capture.isActive) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (!microphoneRequested) {
                microphoneRequested = true
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 10)
            }
            return
        }
        val sound = guitar ?: return
        val trained = model ?: return
        if (Build.MODEL != "SM-S926N") {
            notifyUser("현재 손동작 감지는 Galaxy S24+ 실험 설정을 사용해.")
            return
        }
        val manager = getSystemService(AudioManager::class.java)
        if (manager.getStreamVolume(AudioManager.STREAM_MUSIC) != 15) {
            notifyUser("초음파 감지에 필요한 미디어 음량을 15로 맞춰줘.")
            return
        }
        main.removeCallbacks(recalibrate)
        lastCalibration = null
        capture.start(CaptureConfig(
            signal = SignalConfig(), outputChannel = 1, source = MediaRecorder.AudioSource.CAMCORDER,
            geometry = null, mappingVerified = false, note = "", oneDChannel = 1,
            mode = CaptureMode.DETECT, strumModel = trained, guitar = sound,
        ))
    }

    override fun onFrame(state: CaptureState) = runOnUiThread {
        if (!foreground || isDestroyed) return@runOnUiThread
        val calibration = state.tracking.calibrationState
        if (calibration == lastCalibration) return@runOnUiThread
        lastCalibration = calibration
        fretboard.sensingReady(calibration == CalibrationState.READY)
        if (calibration == CalibrationState.REJECTED) {
            notifyUser("폰 오른쪽 끝을 가리지 말고 오른손을 잠시 치워줘.")
            main.removeCallbacks(recalibrate)
            main.postDelayed(recalibrate, 1600)
        }
    }

    private fun resetSensor() {
        main.removeCallbacks(recalibrate)
        fretboard.sensingReady(false)
        lastCalibration = null
        if (capture.isActive) {
            notifyUser("기준 신호 재측정 중 · 오른손을 잠시 치워줘.")
            capture.recalibrate()
        } else begin()
    }

    private val recalibrate = Runnable { if (foreground && capture.isActive) capture.recalibrate() }

    override fun onStrum() = runOnUiThread {
        if (foreground && !isDestroyed) fretboard.flashStrum()
    }

    override fun onFinished(directory: File?, error: String?) = runOnUiThread {
        if (isDestroyed) return@runOnUiThread
        fretboard.sensingReady(false)
        if (foreground && error != null) notifyUser(error.substringAfter(": ").take(160))
        if (startAgain) {
            startAgain = false
            begin()
        }
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        startAgain = capture.isActive
        begin()
    }

    override fun onPause() {
        foreground = false
        startAgain = false
        main.removeCallbacks(recalibrate)
        capture.stop()
        fretboard.sensingReady(false)
        prefs.edit()
            .putFloat("volume", volume)
            .putFloat("board_width", boardWidth)
            .putFloat("board_height", boardHeight)
            .apply()
        super.onPause()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 10) {
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) begin()
            else notifyUser("스트럼을 감지하려면 설정에서 마이크 권한을 허용해줘.")
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val result = super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP && event.keyCode == KeyEvent.KEYCODE_VOLUME_UP && !capture.isActive) {
            main.postDelayed({ begin() }, 150)
        }
        return result
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersive()
    }

    @Suppress("DEPRECATION")
    private fun immersive() {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }

    private fun notifyUser(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }
}
