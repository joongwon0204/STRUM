package com.joongwon.strum.play

import kotlin.math.exp

internal interface CnnScorer {
    val threshold: Double
    fun probability(ring: DoubleArray, oldest: Int): Double
}

/** Same causal conv/ReLU/readout as tools/train_strum_cnn.py. */
internal class StrumCnn(
    private val filters: Array<DoubleArray>,
    private val bias: DoubleArray,
    private val dense: DoubleArray,
    private val offset: Double,
    override val threshold: Double,
) : CnnScorer {
    init {
        require(filters.size in 1..48 && filters.all { k -> k.size == KERNEL && k.all { it.isFinite() } })
        require(bias.size == filters.size && bias.all { it.isFinite() })
        require(dense.size == POSITIONS * filters.size && dense.all { it.isFinite() })
        require(offset.isFinite() && threshold > 0.0 && threshold < 1.0)
    }

    override fun probability(ring: DoubleArray, oldest: Int): Double {
        var logit = offset
        for (position in 0 until POSITIONS) {
            for (filter in filters.indices) {
                var activation = bias[filter]
                for (tap in 0 until KERNEL) {
                    activation += filters[filter][tap] * ring[(oldest + position * STRIDE + tap) % WINDOW]
                }
                logit += maxOf(0.0, activation) * dense[position * filters.size + filter]
            }
        }
        return 1.0 / (1.0 + exp(-logit.coerceIn(-30.0, 30.0)))
    }

    companion object {
        const val WINDOW = 75
        const val KERNEL = 9
        const val STRIDE = 3
        const val POSITIONS = 1 + (WINDOW - KERNEL) / STRIDE
    }
}

internal class CnnStrumDetector(
    private val cnn: CnnScorer,
    private val useReversalGate: Boolean = false,
) : StrumEventDetector {
    private val values = DoubleArray(StrumCnn.WINDOW)
    private val recentMm = DoubleArray(REVERSE_BLOCKS)
    private val valid = BooleanArray(StrumCnn.WINDOW)
    private var cursor = 0
    private var seen = 0
    private var previous: Long? = null
    private var lastEvent = -18
    private var armed = true
    private var allowAgain = true
    private var reversing = false

    override fun update(firstFrame: Long, deltaMm: Double?): Boolean {
        if (previous?.let { firstFrame != it + StrumDetector.BLOCK_FRAMES } == true) reset()
        previous = firstFrame
        val finite = deltaMm != null && deltaMm.isFinite()
        if (useReversalGate) recentMm[seen % REVERSE_BLOCKS] = if (finite) deltaMm!! else Double.NaN
        valid[cursor] = finite
        values[cursor] = if (finite) (deltaMm!! / 2.0).coerceIn(-6.0, 6.0) else 0.0
        cursor = (cursor + 1) % StrumCnn.WINDOW
        seen++
        if (seen < StrumCnn.WINDOW || seen % 3 != 0) return false
        val probability = if (valid.count { it } >= 60) cnn.probability(values, cursor) else 0.0
        if (probability <= cnn.threshold * 0.55) armed = true
        if (useReversalGate) {
            val reverseNow = hasReverseMotion()
            if ((!reversing && reverseNow) || seen - lastEvent >= TIMEOUT_BLOCKS) allowAgain = true
            reversing = reverseNow
        } else allowAgain = seen - lastEvent >= 18
        if (!armed || !allowAgain || probability < cnn.threshold) return false
        allowAgain = false
        armed = false
        lastEvent = seen
        return true
    }

    private fun hasReverseMotion(): Boolean {
        var net = 0.0
        var usable = 0
        for (delta in recentMm) {
            if (delta.isFinite()) {
                usable++
                net += delta
            }
        }
        return usable >= 8 && net <= -1.0
    }

    override fun reset() {
        cursor = 0
        seen = 0
        previous = null
        lastEvent = -18
        armed = true
        allowAgain = true
        reversing = false
    }

    private companion object {
        const val REVERSE_BLOCKS = 10 // 106.7 ms of signed relative motion.
        const val TIMEOUT_BLOCKS = 47 // First inference step after reaching 0.5 s.
    }
}
