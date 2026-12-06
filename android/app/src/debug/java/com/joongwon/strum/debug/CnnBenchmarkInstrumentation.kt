package com.joongwon.strum.debug

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import com.joongwon.strum.play.StrumCnn
import com.joongwon.strum.play.StrumModel
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil

/** Measures a single window-to-score call with real held-out inputs and warmed-up ART. */
class CnnBenchmarkInstrumentation : Instrumentation() {
    private var variant = "int8"

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        variant = arguments?.getString("variant") ?: "int8"
        start()
    }

    override fun onStart() {
        try {
            val directory = File(targetContext.filesDir, "cnn_benchmark")
            val floatModel = StrumModel.parse(File(directory, "float.json").readText())
            check(variant.matches(Regex("[a-zA-Z0-9_-]+")))
            val candidate = StrumModel.parse(File(directory, "$variant.json").readText())
            val floatScore = checkNotNull(floatModel.createScorer).invoke()
            val candidateScore = checkNotNull(candidate.createScorer).invoke()
            val samples = File(directory, if (variant == "int8") "windows.bin" else "windows_$variant.bin")
            val rowBytes = (StrumCnn.WINDOW + 2) * 8
            check(samples.length() in rowBytes.toLong()..1_000_000L && samples.length() % rowBytes == 0L)
            var floatError = 0.0
            var candidateError = 0.0
            val windows = DataInputStream(samples.inputStream().buffered()).use { data ->
                List((samples.length() / rowBytes).toInt()) {
                    val window = DoubleArray(StrumCnn.WINDOW) { data.readDouble() }
                    floatError = maxOf(floatError, abs(data.readDouble() - floatScore.probability(window, 0)))
                    candidateError = maxOf(candidateError, abs(data.readDouble() - candidateScore.probability(window, 0)))
                    window
                }
            }
            check(floatError < 1e-5 && candidateError < 1e-5) { "Reference mismatch: $floatError / $candidateError" }
            val rings = windows.mapIndexed { index, window ->
                val head = index % StrumCnn.WINDOW
                DoubleArray(window.size) { window[(it - head + window.size) % window.size] }
            }
            var checksum = 0.0
            repeat(8_000) { index ->
                val i = index % rings.size
                val oldest = i % StrumCnn.WINDOW
                checksum += floatScore.probability(rings[i], oldest) + candidateScore.probability(rings[i], oldest)
            }
            val counts = 10_000
            val floatTimes = LongArray(counts)
            val candidateTimes = LongArray(counts)
            repeat(counts) { sample ->
                val i = sample % rings.size
                val oldest = i % StrumCnn.WINDOW
                val ring = rings[i]
                if (sample % 2 == 0) {
                    var time = System.nanoTime()
                    val f = floatScore.probability(ring, oldest)
                    floatTimes[sample] = System.nanoTime() - time
                    time = System.nanoTime()
                    val q = candidateScore.probability(ring, oldest)
                    candidateTimes[sample] = System.nanoTime() - time
                    checksum += f + q
                } else {
                    var time = System.nanoTime()
                    val q = candidateScore.probability(ring, oldest)
                    candidateTimes[sample] = System.nanoTime() - time
                    time = System.nanoTime()
                    val f = floatScore.probability(ring, oldest)
                    floatTimes[sample] = System.nanoTime() - time
                    checksum += f + q
                }
            }
            val report = JSONObject()
                .put("model", android.os.Build.MODEL).put("sdk", android.os.Build.VERSION.SDK_INT)
                .put("windows", windows.size).put("warmup_per_model", 8_000).put("samples_per_model", counts)
                .put("float", summarize(floatTimes)).put(variant, summarize(candidateTimes))
                .put("float_reference_max_error", floatError).put("${variant}_reference_max_error", candidateError)
                .put("checksum", checksum)
            finish(Activity.RESULT_OK, Bundle().apply { putString("benchmark", report.toString()) })
        } catch (error: Exception) {
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("error", error.stackTraceToString()) })
        }
    }

    private fun summarize(times: LongArray): JSONObject {
        times.sort()
        fun percentile(p: Double) = times[ceil(p * times.size).toInt() - 1] / 1000.0
        return JSONObject().put("p50_us", percentile(0.50)).put("p95_us", percentile(0.95))
    }
}
