package com.joongwon.strum.play

import kotlin.random.Random

enum class StrumPrompt(val key: String, val title: String, val prepare: String) {
    DOWN("strum_down", "빠르게 아래로", "오른손을 대각선 위쪽에"),
    RETURN("return_up", "빠르게 위로", "오른손을 대각선 아래쪽에"),
    IDLE("idle", "그대로 멈춰", "왼손과 오른손을 그대로"),
    SLOW("slow", "천천히 아래로", "오른손을 대각선 위쪽에"),
    SIDE("side", "옆으로 한 번", "오른손을 편한 위치에"),
    GRIP("grip", "폰 고쳐 잡기", "오른손을 멈추고"),
    TOUCH("touch", "화면 한 번 터치", "오른손을 화면 가까이에"),
}

data class CollectionCue(
    val index: Int,
    val total: Int,
    val prompt: StrumPrompt,
    val next: StrumPrompt?,
    val active: Boolean,
    val phaseStartFrame: Long,
    val phaseFrames: Int,
) {
    fun remainingFrames(frame: Long) = (phaseStartFrame + phaseFrames - frame).coerceIn(0L, phaseFrames.toLong())
}

/** Labels use the first audio frame at each cue boundary. The cue is a trial-level annotation. */
class StrumCollection(seed: Int) {
    private val plan = Random(seed).let { random ->
        val negatives = (List(8) { StrumPrompt.RETURN } + List(4) { StrumPrompt.IDLE } +
            List(3) { StrumPrompt.SLOW } + List(3) { StrumPrompt.SIDE } +
            List(3) { StrumPrompt.GRIP } + List(3) { StrumPrompt.TOUCH }).shuffled(random)
        negatives.chunked(2).flatMap { pair ->
            (pair + listOf(StrumPrompt.DOWN, StrumPrompt.DOWN)).shuffled(random)
        }
    }
    private var index = 0
    private var phaseStart: Long? = null
    private var active = false
    val done get() = index == plan.size

    private fun cue() = CollectionCue(index + 1, plan.size, plan[index], plan.getOrNull(index + 1), active,
        checkNotNull(phaseStart), if (active) ACTIVE_FRAMES else PREPARE_FRAMES)

    private fun trialId() = "${index + 1}:${plan[index].key}"

    fun advance(frame: Long, ready: Boolean, mark: (label: String, note: String) -> Unit): CollectionCue? {
        if (done) return null
        if (!ready) {
            if (active) mark("strum_trial_cancel", trialId())
            phaseStart = null
            active = false
            return null
        }
        val started = phaseStart ?: frame.also { phaseStart = it }
        val duration = if (active) ACTIVE_FRAMES else PREPARE_FRAMES
        if (frame - started >= duration) {
            phaseStart = frame
            if (active) {
                mark("strum_trial_end", trialId())
                active = false
                index++
                if (done) {
                    mark("strum_collection_complete", PROTOCOL)
                    return null
                }
            } else {
                active = true
                mark("strum_trial_start", trialId())
            }
        }
        return cue()
    }

    companion object {
        const val TRIALS = 48
        const val PROTOCOL = "strum_handheld_downstroke_v3"
        private const val PREPARE_FRAMES = 144_000
        private const val ACTIVE_FRAMES = 72_000
    }
}
