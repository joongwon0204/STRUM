package com.joongwon.strum

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.*
import com.joongwon.strum.audio.*
import com.joongwon.strum.dsp.CalibrationState
import com.joongwon.strum.dsp.SignalConfig
import com.joongwon.strum.play.*
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Foreground-only 1D measurement, labelled collection, and downstroke detection. */
class MainActivity : Activity(), AudioCapture.Listener {
    private lateinit var capture: AudioCapture
    private lateinit var scroll: ScrollView
    private lateinit var mode: Spinner
    private lateinit var status: TextView
    private lateinit var instruction: TextView
    private lateinit var collectionGuide: CollectionGuideView
    private lateinit var value: TextView
    private lateinit var metrics: TextView
    private lateinit var trace: TraceView
    private lateinit var start: Button
    private lateinit var stop: Button
    private lateinit var zero: Button
    private lateinit var recalibrate: Button
    private lateinit var export: Button
    private lateinit var exportTraining: Button
    private lateinit var importModel: Button
    private lateinit var demo: Button
    private lateinit var profile: LinearLayout
    private lateinit var channel: Spinner
    private lateinit var tones: Spinner
    private lateinit var source: Spinner
    private lateinit var output: Spinner
    private lateinit var layout: Spinner
    private lateinit var amplitude: EditText
    private lateinit var temperature: EditText
    private lateinit var note: EditText
    private lateinit var spatialization: CheckBox

    private var active = false
    private var busy = false
    private var acceptingStrums = false
    private var captureMode = CaptureMode.MEASURE
    private var model: StrumModel? = null
    private val selectedModel get() = model?.takeIf { prefs.getBoolean("use_strum_model", true) }
    private var trainingSessions = emptyList<File>()
    private var latestSession: File? = null
    private var pendingExport = emptyList<File>()
    private var completedTrials = 0
    private var strumsDetected = 0
    private var lastStrumMs = 0L
    private val prefs by lazy { getSharedPreferences("collector", MODE_PRIVATE) }
    private val modelFile by lazy { File(filesDir, StrumModel.FILE) }
    private val io = Executors.newSingleThreadExecutor()
    private val s24 get() = Build.MODEL == "SM-S926N"
    private val modes = listOf(CaptureMode.DETECT, CaptureMode.COLLECT, CaptureMode.MEASURE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        capture = AudioCapture(applicationContext, this)
        model = loadModel()
        pendingExport = savedInstanceState?.getStringArrayList("export_sessions").orEmpty()
            .map { File(filesDir, "sessions/$it") }.filter { it.isDirectory }
        volumeControlStream = android.media.AudioManager.STREAM_MUSIC
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(24))
            setBackgroundColor(Color.rgb(244, 247, 251))
            isFocusableInTouchMode = true
        }
        scroll = ScrollView(this).apply { addView(root) }
        scroll.setOnApplyWindowInsetsListener { view, insets ->
            view.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            insets
        }
        setContentView(scroll)
        root.addView(text("STRUM", 32, true))
        root.addView(text("Dolby Atmos를 끄고 폰을 왼손에 들어. 폰 하단이 오른손이 움직이는 대각선 쪽을 향하게 잡아.", 14))
        mode = spinner(listOf("스트럼 감지", "학습 데이터 수집", "1D 신호 확인")).also(root::addView)
        status = text("준비됨", 14, true).also(root::addView)
        instruction = text("", 19, true).also(root::addView)
        collectionGuide = CollectionGuideView(this).also(root::addView)
        value = text("상대 이동 · 기준점 대기", 23, true).also(root::addView)
        val mainControls = row()
        start = button("시작") { beginCapture() }.also { mainControls.addView(it, weighted()) }
        stop = button("종료·저장") { stopCapture() }.also { mainControls.addView(it, weighted()) }
        root.addView(mainControls)
        trace = TraceView().also { root.addView(it, LinearLayout.LayoutParams(-1, dp(168))) }
        val adjust = row()
        zero = button("1D 0점") { trace.clear(); capture.zeroOneD() }.also { adjust.addView(it, weighted()) }
        recalibrate = button("기준 다시 측정") {
            trace.clear()
            capture.recalibrate()
        }.also { adjust.addView(it, weighted()) }
        root.addView(adjust)
        metrics = text("", 13).also(root::addView)

        exportTraining = button("학습 회차 ZIP 내보내기") {
            exportSessions(trainingSessions, "STRUM-1D-training.zip", bundle = true)
        }.also(root::addView)
        export = button("최근 기록 ZIP 내보내기") {
            val session = latestSession ?: return@button
            exportSessions(listOf(session), "STRUM-${session.name}.zip", bundle = false)
        }.also(root::addView)
        importModel = button("학습 모델 가져오기") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }, IMPORT)
        }.also(root::addView)
        demo = button("시범 규칙 사용") {
            val activate = selectedModel == null
            prefs.edit().putBoolean("use_strum_model", activate).apply()
            applyMode()
            status.text = if (activate) "설치한 모델 사용 중" else "시범 규칙 사용 중"
        }.also(root::addView)

        profile = LinearLayout(this).also { it.orientation = LinearLayout.VERTICAL; root.addView(it) }
        root.addView(button("송수신 설정 보기") {
            profile.visibility = if (profile.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        })
        buildSettings()
        profile.visibility = View.GONE
        mode.setSelection(prefs.getInt("binary_app_mode", 0).coerceIn(modes.indices))
        mode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                prefs.edit().putInt("binary_app_mode", position).apply()
                if (!active) applyMode()
            }
        }
        refreshSessions()
        applyMode()
    }

    private fun loadModel(): StrumModel? {
        val imported = runCatching {
            StrumModel.parse(android.util.AtomicFile(modelFile).readFully().toString(Charsets.UTF_8))
        }.getOrNull()
        if (imported != null || !s24) return imported
        return assets.open(StrumModel.FILE).bufferedReader().use { StrumModel.parse(it.readText()) }
    }

    private fun buildSettings() {
        val speakerCheck = android.content.ComponentName(this, "com.joongwon.strum.debug.SpeakerCheckActivity")
        if (runCatching { packageManager.getActivityInfo(speakerCheck, 0) }.isSuccess) {
            profile.addView(button("스피커 좌우 출력 확인") { startActivity(Intent().setComponent(speakerCheck)) })
        }
        if (s24) profile.addView(button("S24+ 1D 설정 적용") {
            channel.setSelection(0); tones.setSelection(0); source.setSelection(4)
            layout.setSelection(0); output.setSelection(1)
            amplitude.setText("0.2"); temperature.setText("20"); spatialization.isChecked = true
        })
        channel = spinner(listOf("입력 ch1", "입력 ch0")).also(profile::addView)
        tones = spinner(listOf("16 tones · 17.5–22.75 kHz", "8 tones · 17.5–19.95 kHz")).also(profile::addView)
        source = spinner(listOf("입력 자동", "UNPROCESSED", "VOICE_RECOGNITION", "MIC", "CAMCORDER")).also(profile::addView)
        layout = spinner(listOf("입력 좌/우", "입력 앞/뒤", "입력 인덱스 0/1")).also(profile::addView)
        output = spinner(listOf("왼쪽 출력", "오른쪽 출력")).also(profile::addView)
        amplitude = input("신호 크기", prefs.getString("amplitude", if (s24) "0.2" else "0.1").orEmpty())
        temperature = input("온도 (°C)", prefs.getString("temperature", "20").orEmpty())
        note = input("실험 메모 · 참가자 ID / 환경", prefs.getString("note", "").orEmpty(), false)
        spatialization = CheckBox(this).apply {
            text = "Android 공간화 제외 요청"
            isChecked = prefs.getBoolean("exclude_spatialization", true)
        }.also(profile::addView)
        channel.setSelection(if (prefs.getInt("one_d_channel", 1) == 1) 0 else 1)
        tones.setSelection(prefs.getInt("preset", 0))
        source.setSelection(prefs.getInt("source", if (s24) 4 else 0))
        layout.setSelection(prefs.getInt("input_layout", 0))
        output.setSelection(prefs.getInt("output", if (s24) 1 else 0))
    }

    private fun applyMode() {
        val selected = modes[mode.selectedItemPosition.coerceAtLeast(0)]
        val detecting = selected == CaptureMode.DETECT
        val measuring = selected == CaptureMode.MEASURE
        val collecting = selected == CaptureMode.COLLECT
        collectionGuide.visibility = if (collecting) View.VISIBLE else View.GONE
        if (collecting) collectionGuide.showExample(trainingSessions.size)
        instruction.visibility = if (collecting) View.GONE else View.VISIBLE
        trace.visibility = if (measuring) View.VISIBLE else View.GONE
        value.visibility = if (measuring || detecting) View.VISIBLE else View.GONE
        value.text = if (detecting) "감지 대기" else "상대 이동 · 기준점 대기"
        value.setTextColor(INK)
        zero.visibility = trace.visibility
        recalibrate.visibility = if (selected == CaptureMode.COLLECT) View.GONE else View.VISIBLE
        exportTraining.visibility = if (selected == CaptureMode.COLLECT) View.VISIBLE else View.GONE
        importModel.visibility = if (detecting) View.VISIBLE else View.GONE
        demo.visibility = if (detecting && model != null) View.VISIBLE else View.GONE
        demo.text = if (selectedModel == null) "설치한 모델 사용" else "시범 규칙 사용"
        instruction.text = when (selected) {
            CaptureMode.MEASURE -> "멀어짐 + · 가까워짐 −\n+/- 값은 시작점 기준 상대 이동이야."
            CaptureMode.COLLECT -> ""
            else -> "오른손으로 대각선 위에서 아래로 빠르게 쓸어줘. ${if (selectedModel == null) "시범 규칙 · 폰 하단을 대각선 위쪽에 둬." else if (selectedModel?.classifier == "relative_delta_cnn_int8_v5") "INT8 CNN 사용 중" else if (selectedModel?.classifier == "relative_delta_cnn_pruned_v4") "프루닝 CNN 사용 중" else if (selectedModel?.classifier in setOf("relative_delta_cnn_v4", "relative_delta_cnn_wide_v4")) "CNN 모델 사용 중" else "학습 모델 사용 중"}"
        }
        start.text = when (selected) {
            CaptureMode.MEASURE -> "측정 시작"
            CaptureMode.COLLECT -> "안내 수집 시작"
            else -> "감지 시작"
        }
        syncControls()
    }

    private fun beginCapture() {
        if (busy || active) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), RECORD)
            return
        }
        captureMode = modes[mode.selectedItemPosition]
        try {
            val selectedChannel = 1 - channel.selectedItemPosition
            val signal = SignalConfig(if (tones.selectedItemPosition == 0) 16 else 8,
                amplitude.text.toString().toDouble(), temperature.text.toString().toDouble())
            val requestedSource = listOf(null, MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.CAMCORDER)[source.selectedItemPosition]
            prefs.edit().putInt("one_d_channel", selectedChannel)
                .putInt("preset", tones.selectedItemPosition).putInt("source", source.selectedItemPosition)
                .putInt("input_layout", layout.selectedItemPosition).putInt("output", output.selectedItemPosition)
                .putString("amplitude", amplitude.text.toString()).putString("temperature", temperature.text.toString())
                .putString("note", note.text.toString()).putBoolean("exclude_spatialization", spatialization.isChecked).apply()
            active = true
            acceptingStrums = captureMode == CaptureMode.DETECT
            completedTrials = 0
            strumsDetected = 0
            lastStrumMs = 0L
            trace.clear()
            value.text = if (captureMode == CaptureMode.DETECT) "감지 대기" else "상대 이동 · 기준점 대기"
            metrics.text = ""
            status.text = "송수신 준비 중"
            if (captureMode == CaptureMode.COLLECT) collectionGuide.showWaiting("오른손을 잠시 치워줘")
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            syncControls()
            currentFocus?.clearFocus()
            profile.visibility = View.GONE
            scroll.smoothScrollTo(0, 0)
            capture.start(CaptureConfig(
                signal = signal, outputChannel = output.selectedItemPosition, source = requestedSource,
                geometry = null, mappingVerified = false, note = note.text.toString(),
                inputLayout = InputLayout.entries[layout.selectedItemPosition], oneDChannel = selectedChannel,
                excludeSpatialization = spatialization.isChecked, mode = captureMode, strumModel = selectedModel,
            ))
            syncControls()
        } catch (error: Exception) {
            acceptingStrums = false
            onFinished(null, error.message ?: "시작 오류")
        }
    }

    private fun syncControls() {
        val idle = !active && !busy
        start.isEnabled = idle
        stop.isEnabled = active && capture.isActive
        zero.isEnabled = active
        recalibrate.isEnabled = active
        mode.isEnabled = idle
        for (index in 0 until profile.childCount) profile.getChildAt(index).isEnabled = idle
        spatialization.isEnabled = idle && Build.VERSION.SDK_INT >= 32
        export.isEnabled = idle && latestSession != null
        exportTraining.isEnabled = idle && trainingSessions.isNotEmpty()
        importModel.isEnabled = idle
        demo.isEnabled = idle
    }

    override fun onFrame(state: CaptureState) = runOnUiThread {
        if (isDestroyed || !active || !stop.isEnabled) return@runOnUiThread
        val tracking = state.tracking
        val oneD = tracking.oneD
        status.text = when {
            tracking.calibrationState == CalibrationState.REJECTED ->
                "기준 신호 부족 · 종료 후 폰 하단을 가리지 않은 상태에서 음량을 확인하고 다시 시작해줘."
            !tracking.calibrated -> "기준 신호 측정 중 · 왼손을 고정하고 오른손을 치워줘"
            captureMode == CaptureMode.COLLECT -> "기준 신호 확보 · 안내에 맞춰 움직여"
            captureMode == CaptureMode.DETECT -> "기준 신호 확보 · ${if (selectedModel == null) "시범 규칙" else "학습 모델"}"
            oneD?.valid != true -> "1D 움직임 신호 대기"
            oneD.continuous.not() -> "누적 이동에 신호 누락이 있어 · 필요하면 0점을 맞춰줘"
            else -> "기준 신호 확보 · ch${oneD.channel}"
        }
        when (captureMode) {
            CaptureMode.MEASURE -> {
                val displacement = oneD?.takeIf { it.continuous && it.valid }?.displacementM
                value.text = displacement?.let { String.format(Locale.US, "%+.1f cm", it * 100) }
                    ?: "상대 이동 · 신호 대기"
                trace.add(state.durationSeconds, displacement)
            }
            CaptureMode.COLLECT -> {
                val cue = state.cue
                if (cue != null) completedTrials = cue.index - 1
                else if (tracking.calibrated) completedTrials = StrumCollection.TRIALS
                if (cue != null) collectionGuide.showCue(cue, tracking.firstFrame)
                else collectionGuide.showWaiting(if (tracking.calibrated) "48개 완료" else "오른손을 잠시 치워줘")
            }
            CaptureMode.DETECT -> {
                if (tracking.calibrated && android.os.SystemClock.elapsedRealtime() - lastStrumMs > 400L) {
                    value.text = "그 외 · ${strumsDetected}회 감지"
                    value.setTextColor(INK)
                }
            }
            CaptureMode.DIAGNOSTIC -> Unit
        }
        val ch = oneD?.channel ?: (1 - channel.selectedItemPosition)
        val baseline = tracking.calibration.getOrNull(ch)?.validTones ?: 0
        metrics.text = String.format(Locale.US, "%.1f초 · %s · ch%d 기준 톤 %d",
            state.durationSeconds, state.sourceName, ch, baseline)
    }

    override fun onStrum() = runOnUiThread {
        if (acceptingStrums && !isDestroyed) {
            strumsDetected++
            lastStrumMs = android.os.SystemClock.elapsedRealtime()
            value.text = "스트럼 · ${strumsDetected}회"
            value.setTextColor(Color.rgb(14, 91, 179))
        }
    }

    private fun stopCapture() {
        acceptingStrums = false
        stop.isEnabled = false
        capture.stop()
        if (active) {
            status.text = "저장 중"
            if (captureMode == CaptureMode.COLLECT) collectionGuide.showWaiting("저장 중")
        }
    }

    override fun onFinished(directory: File?, error: String?) = runOnUiThread {
        if (isDestroyed) return@runOnUiThread
        acceptingStrums = false
        active = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        refreshSessions()
        applyMode()
        status.text = when {
            error != null -> "종료 · $error"
            directory == null -> "저장된 기록 없음"
            captureMode == CaptureMode.COLLECT -> "저장 완료 · 안내 동작 ${completedTrials}회"
            else -> "저장 완료"
        }
    }

    private fun refreshSessions() {
        val sessions = File(filesDir, "sessions").listFiles().orEmpty()
            .filter { it.isDirectory && File(it, "audio.wav").isFile && File(it, "metadata.json").isFile }
            .sortedBy { it.name }
        latestSession = sessions.lastOrNull()
        trainingSessions = sessions.filter {
            runCatching {
                val meta = JSONObject(File(it, "metadata.json").readText())
                meta.optBoolean("complete") && meta.optString("collection_protocol") == StrumCollection.PROTOCOL &&
                    File(it, "events.csv").useLines { lines -> lines.any { line -> line.contains("\"strum_collection_complete\"") } }
            }.getOrDefault(false)
        }
    }

    private fun exportSessions(sessions: List<File>, name: String, bundle: Boolean) {
        if (sessions.isEmpty()) return
        pendingExport = sessions
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
            putExtra(Intent.EXTRA_TITLE, name)
        }, if (bundle) EXPORT_TRAINING else EXPORT)
    }

    @Deprecated("Platform activity result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode !in listOf(EXPORT, EXPORT_TRAINING, IMPORT)) return
        val sessions = pendingExport
        pendingExport = emptyList()
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        busy = true
        syncControls()
        status.text = if (requestCode == IMPORT) "모델 확인 중" else "수집 파일 내보내는 중"
        io.execute {
            val result = runCatching {
                if (requestCode == IMPORT) {
                    val raw = contentResolver.openInputStream(uri)?.use { input ->
                        val buffer = ByteArray(131_073)
                        var length = 0
                        while (length < buffer.size) {
                            val count = input.read(buffer, length, buffer.size - length)
                            if (count < 0) break
                            length += count
                        }
                        buffer.copyOf(length)
                    } ?: error("모델 파일을 열 수 없어.")
                    require(raw.size <= 131_072) { "모델 파일이 너무 커." }
                    val text = raw.toString(Charsets.UTF_8)
                    val imported = StrumModel.parse(text)
                    val atomic = android.util.AtomicFile(modelFile)
                    val stream = atomic.startWrite()
                    try {
                        stream.write(raw)
                        atomic.finishWrite(stream)
                    } catch (error: Exception) {
                        atomic.failWrite(stream)
                        throw error
                    }
                    imported
                } else {
                    val stream = contentResolver.openOutputStream(uri) ?: error("출력 파일을 열 수 없어.")
                    ZipOutputStream(stream.buffered()).use { zip ->
                        for (session in sessions) for (file in session.listFiles().orEmpty().filter { it.isFile }.sortedBy { it.name }) {
                            val path = if (requestCode == EXPORT_TRAINING) "${session.name}/${file.name}" else file.name
                            zip.putNextEntry(ZipEntry(path))
                            file.inputStream().use { it.copyTo(zip) }
                            zip.closeEntry()
                        }
                    }
                    null
                }
            }
            runOnUiThread {
                if (!isDestroyed) {
                    busy = false
                    result.onSuccess {
                        if (it != null) {
                            model = it
                            prefs.edit().putBoolean("use_strum_model", true).apply()
                        }
                    }
                    applyMode()
                    status.text = result.fold(
                        { if (requestCode == IMPORT) "학습 모델 설치 완료" else "ZIP 저장 완료" },
                        { "실패 · ${it.message}" },
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList("export_sessions", ArrayList(pendingExport.map { it.name }))
        super.onSaveInstanceState(outState)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == RECORD && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) beginCapture()
        else status.text = "마이크 권한을 허용한 뒤 시작해줘."
    }

    override fun onStop() { stopCapture(); super.onStop() }
    override fun onDestroy() { capture.stop(); io.shutdown(); super.onDestroy() }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    private fun weighted() = LinearLayout.LayoutParams(0, -2, 1f)
    private fun text(value: String, size: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(INK)
        setPadding(0, dp(6), 0, dp(6))
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun button(value: String, action: () -> Unit) = Button(this).apply { text = value; setOnClickListener { action() } }
    private fun spinner(values: List<String>) = Spinner(this).apply {
        minimumHeight = dp(48)
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, values)
    }
    private fun input(label: String, value: String, numeric: Boolean = true) = EditText(this).apply {
        hint = label
        textSize = 14f
        isSingleLine = true
        inputType = if (numeric) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        else InputType.TYPE_CLASS_TEXT
        setText(value)
        contentDescription = label
    }.also(profile::addView)

    companion object {
        private val INK = Color.rgb(24, 42, 64)
        private const val RECORD = 10
        private const val EXPORT = 20
        private const val EXPORT_TRAINING = 21
        private const val IMPORT = 22
    }

    private inner class TraceView : View(this@MainActivity) {
        private val samples = ArrayDeque<Pair<Double, Double?>>()
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG)

        fun clear() { samples.clear(); invalidate() }
        fun add(time: Double, value: Double?) {
            samples.addLast(time to value)
            while (time - samples.first().first > 10.5) samples.removeFirst()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(Color.WHITE)
            val left = dp(44).toFloat(); val top = dp(15).toFloat()
            val w = width - left - dp(12); val h = height - top - dp(30)
            val end = samples.lastOrNull()?.first ?: 0.0
            val start = maxOf(0.0, end - 10.0)
            val maximum = samples.mapNotNull { it.second }.maxOfOrNull { kotlin.math.abs(it) } ?: 0.0
            val scale = maxOf(0.15, kotlin.math.ceil(maximum / 0.05) * 0.05)
            pen.strokeWidth = dp(1).toFloat(); pen.color = Color.rgb(220, 228, 238)
            for (i in 0..4) {
                canvas.drawLine(left, top + h * i / 4, left + w, top + h * i / 4, pen)
                canvas.drawLine(left + w * i / 4, top, left + w * i / 4, top + h, pen)
            }
            pen.color = Color.DKGRAY; pen.textSize = dp(10).toFloat()
            canvas.drawText(String.format(Locale.US, "+%.0f", scale * 1000), 0f, top + dp(9), pen)
            canvas.drawText("0 mm", 0f, top + h / 2 + dp(4), pen)
            canvas.drawText(String.format(Locale.US, "−%.0f", scale * 1000), 0f, top + h, pen)
            canvas.drawText(String.format(Locale.US, "%.0f s", start), left, top + h + dp(20), pen)
            canvas.drawText(String.format(Locale.US, "%.0f s", start + 10), left + w - dp(34), top + h + dp(20), pen)
            pen.color = Color.rgb(23, 116, 222); pen.strokeWidth = dp(2).toFloat()
            var previous: Pair<Double, Double>? = null
            canvas.save(); canvas.clipRect(left, top, left + w, top + h)
            for ((time, value) in samples) {
                if (value == null) { previous = null; continue }
                val x = left + ((time - start) / 10 * w).toFloat()
                val y = top + ((scale - value) / (2 * scale) * h).toFloat()
                previous?.let { p ->
                    val px = left + ((p.first - start) / 10 * w).toFloat()
                    val py = top + ((scale - p.second) / (2 * scale) * h).toFloat()
                    canvas.drawLine(px, py, x, y, pen)
                }
                previous = time to value
            }
            canvas.restore()
            if (samples.none { it.second != null }) {
                pen.color = Color.GRAY; pen.textSize = dp(13).toFloat()
                canvas.drawText("1D 상대 이동 신호 대기", left + dp(8), top + h / 2 - dp(10), pen)
            }
        }
    }
}
