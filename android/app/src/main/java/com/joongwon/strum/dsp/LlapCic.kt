package com.joongwon.strum.dsp

/** Exact streaming window alignment of the released RangeFinder GetBaseBand. */
internal class LlapCic {
    private class DelayedSum17 {
        private val history = DoubleArray(17)
        private var index = 0
        private var sum = 0.0

        fun add(value: Double): Double {
            // The reference window ends at k-1: it excludes the current sample.
            val output = sum
            sum += value - history[index]
            history[index] = value
            index = (index + 1) % history.size
            return output
        }
    }
    private val sections = Array(4) { DelayedSum17() }
    fun add(value: Double): Double {
        var result = value
        for (section in sections) result = section.add(result)
        return result
    }
}
