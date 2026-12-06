package com.joongwon.strum.play

import org.json.JSONObject

class StrumModel private constructor(
    val classifier: String, private val profile: JSONObject, val createDetector: () -> StrumEventDetector,
    internal val createScorer: (() -> CnnScorer)? = null,
) {
    fun matches(actual: JSONObject): Boolean = PROFILE_FIELDS.all {
        val expected = profile.get(it)
        val observed = actual.get(it)
        if (expected is Number && observed is Number) expected.toDouble() == observed.toDouble()
        else expected.toString() == observed.toString()
    }

    companion object {
        const val FILE = "strum_model.json"
        private val PROFILE_FIELDS = listOf(
            "device", "sample_rate", "block_frames", "channels", "audio_source", "requested_input_layout",
            "output_logical_channel", "one_d_channel", "frequencies_hz", "digital_amplitude",
            "temperature_c", "media_volume", "spatialization_excluded", "one_d_frontend",
        )

        fun parse(text: String): StrumModel {
            val value = JSONObject(text)
            val profile = value.getJSONObject("profile")
            require(PROFILE_FIELDS.all { profile.has(it) && !profile.isNull(it) })
            require(profile.getInt("sample_rate") == StrumDetector.SAMPLE_RATE &&
                profile.getInt("block_frames") == StrumDetector.BLOCK_FRAMES)
            return when (value.getInt("version")) {
                3 -> {
                    val thresholds = StrumThresholds(value.getDouble("travel_mm"), value.getDouble("coherence"),
                        value.getDouble("release_ratio"), value.getInt("down_sign"))
                    StrumModel("fitted_downstroke_thresholds_v3", profile, { StrumDetector(thresholds) })
                }
                4 -> {
                    val kernels = value.getJSONArray("filters")
                    val filters = Array(kernels.length()) { i ->
                        val kernel = kernels.getJSONArray(i)
                        DoubleArray(kernel.length()) { j -> kernel.getDouble(j) }
                    }
                    fun weights(key: String): DoubleArray {
                        val array = value.getJSONArray(key)
                        return DoubleArray(array.length()) { array.getDouble(it) }
                    }
                    val cnn = StrumCnn(filters, weights("conv_bias"), weights("dense"),
                        value.getDouble("offset"), value.getDouble("threshold"))
                    val gate = value.optString("event_gate")
                    require(gate.isEmpty() || gate == "reversal_or_500ms")
                    val classifier = when {
                        value.has("pruning") || filters.size < 12 -> "relative_delta_cnn_pruned_v4"
                        filters.size > 12 -> "relative_delta_cnn_wide_v4"
                        else -> "relative_delta_cnn_v4"
                    }
                    StrumModel(classifier, profile, { CnnStrumDetector(cnn, gate.isNotEmpty()) }, { cnn })
                }
                5 -> {
                    fun bytes(array: org.json.JSONArray) = ByteArray(array.length()) { index ->
                        array.getInt(index).also { require(it in -127..127) }.toByte()
                    }
                    val kernels = value.getJSONArray("filters")
                    val filters = Array(kernels.length()) { index -> bytes(kernels.getJSONArray(index)) }
                    val bias = value.getJSONArray("conv_bias")
                    val convBias = IntArray(bias.length()) { bias.getInt(it) }
                    val dense = bytes(value.getJSONArray("dense"))
                    val multiplier = value.getInt("multiplier")
                    val scale = value.getDouble("logit_scale")
                    val offset = value.getDouble("offset")
                    val threshold = value.getDouble("threshold")
                    val scorer = { Int8StrumCnn(filters, convBias, dense, multiplier, scale, offset, threshold) }
                    scorer() // Validate the model at import.
                    StrumModel("relative_delta_cnn_int8_v5", profile, { CnnStrumDetector(scorer()) }, scorer)
                }
                else -> error("지원하지 않는 모델 형식이야.")
            }
        }
    }
}
