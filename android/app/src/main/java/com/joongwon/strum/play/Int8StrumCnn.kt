package com.joongwon.strum.play

import kotlin.math.exp
import kotlin.math.roundToInt

/** Symmetric INT8 weights/activations with signed INT32 dot products. */
internal class Int8StrumCnn(
    private val filters: Array<ByteArray>,
    private val bias: IntArray,
    private val dense: ByteArray,
    private val multiplier: Int,
    private val logitScale: Double,
    private val offset: Double,
    override val threshold: Double,
) : CnnScorer {
    private val input = ByteArray(StrumCnn.WINDOW)

    init {
        require(filters.size == 12 && filters.all { it.size == StrumCnn.KERNEL })
        require(bias.size == filters.size && bias.all { it in -1_000_000..1_000_000 })
        require(dense.size == StrumCnn.POSITIONS * filters.size && multiplier > 0)
        require(logitScale.isFinite() && logitScale > 0 && offset.isFinite() && threshold in 0.01..0.99)
    }

    override fun probability(ring: DoubleArray, oldest: Int): Double {
        for (i in input.indices) {
            input[i] = (ring[(oldest + i) % input.size] * (127.0 / 6.0))
                .roundToInt().coerceIn(-127, 127).toByte()
        }
        var output = 0
        for (position in 0 until StrumCnn.POSITIONS) {
            for (filter in filters.indices) {
                val kernel = filters[filter]
                var sum = bias[filter]
                for (tap in kernel.indices) {
                    sum += kernel[tap] * input[position * StrumCnn.STRIDE + tap]
                }
                val requantized = (maxOf(0, sum).toLong() * multiplier + (1 shl 19)) shr 20
                output += requantized.coerceAtMost(127).toInt() * dense[position * filters.size + filter]
            }
        }
        val logit = (offset + output * logitScale).coerceIn(-30.0, 30.0)
        return 1.0 / (1.0 + exp(-logit))
    }
}
