package com.joongwon.strum.play

import kotlin.math.abs

data class StrumThresholds(val travelMm: Double, val coherence: Double, val releaseRatio: Double, val downSign: Int) {
    init {
        require(travelMm in 2.0..100.0 && coherence in 0.5..1.0 && releaseRatio in 0.15..0.85)
        require(downSign == -1 || downSign == 1)
    }

    companion object {
        // Used for an immediate play test when no fitted model has been imported.
        val DEMO = StrumThresholds(12.0, 0.80, 0.45, 1)
    }
}

interface StrumEventDetector {
    fun update(firstFrame: Long, deltaMm: Double?): Boolean
    fun reset()
}

/** Sliding ~107 ms window of LLAP deltas. Inference uses the same rules as train_strum.py. */
class StrumDetector(private val thresholds: StrumThresholds) : StrumEventDetector {
    private val delta = DoubleArray(WINDOW_BLOCKS)
    private val valid = BooleanArray(WINDOW_BLOCKS)
    private var cursor = 0
    private var blocks = 0
    private var sequence = 0L
    private var previousFrame: Long? = null
    private var lastEvent = -REFRACTORY_BLOCKS.toLong()
    private var latched = false
    private var quietBlocks = 0

    override fun update(firstFrame: Long, deltaMm: Double?): Boolean {
        if (previousFrame?.let { it + BLOCK_FRAMES != firstFrame } == true) {
            blocks = 0
            quietBlocks = 0
        }
        previousFrame = firstFrame
        sequence++
        valid[cursor] = deltaMm?.isFinite() == true
        delta[cursor] = if (valid[cursor]) deltaMm!! else 0.0
        cursor = (cursor + 1) % WINDOW_BLOCKS
        blocks = (blocks + 1).coerceAtMost(WINDOW_BLOCKS)
        if (blocks < WINDOW_BLOCKS) return false

        val net = delta.sum()
        val walked = delta.sumOf { abs(it) }
        val forward = net * thresholds.downSign
        val enoughSignal = valid.count { it } >= MIN_VALID_BLOCKS
        val strong = enoughSignal &&
            forward >= thresholds.travelMm && forward >= thresholds.coherence * walked
        if (walked <= thresholds.travelMm * thresholds.releaseRatio ||
            (enoughSignal && forward <= -thresholds.travelMm)) {
            quietBlocks++
            if (quietBlocks >= RELEASE_BLOCKS) latched = false
        } else quietBlocks = 0

        if (!strong || latched || sequence - lastEvent < REFRACTORY_BLOCKS) return false
        latched = true
        lastEvent = sequence
        return true
    }

    override fun reset() {
        blocks = 0
        previousFrame = null
        quietBlocks = 0
        sequence = 0L
        lastEvent = -REFRACTORY_BLOCKS.toLong()
        latched = false
    }

    companion object {
        const val SAMPLE_RATE = 48_000
        const val BLOCK_FRAMES = 512
        const val WINDOW_BLOCKS = 10
        const val MIN_VALID_BLOCKS = 8
        const val RELEASE_BLOCKS = 4
        const val REFRACTORY_BLOCKS = 17
    }
}
