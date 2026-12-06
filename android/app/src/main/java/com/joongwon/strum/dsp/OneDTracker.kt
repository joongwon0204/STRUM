package com.joongwon.strum.dsp

enum class OneDStatus { WAITING_BASELINE, TRACKING, WEAK_SIGNAL, FRAME_GAP, PARTIAL_BLOCK }
data class OneDEstimate(
    val channel: Int, val displacementM: Double?, val deltaM: Double?,
    val valid: Boolean, val continuous: Boolean, val status: OneDStatus,
)

/** Phase-only relative displacement. Path/2 approximates hand motion along the acoustic ray. */
class OneDTracker(private val channel: Int, private val blockFrames: Int = 512) {
    init { require(channel in 0..1); require(blockFrames > 0) }
    private var displacement = 0.0
    private var started = false
    private var continuous = true
    private var lastFrame: Long? = null

    fun reset() { displacement = 0.0; started = false; continuous = true; lastFrame = null }

    fun update(frame: TrackingFrame): OneDEstimate {
        val previous = lastFrame
        val ordered = previous == null || frame.firstFrame > previous
        val contiguous = previous == null || frame.firstFrame == previous + blockFrames
        if (!contiguous && started) continuous = false
        if (ordered) lastFrame = frame.firstFrame
        if (!frame.calibrated) {
            displacement = 0.0; started = false; continuous = true
            return OneDEstimate(channel, null, null, false, true, OneDStatus.WAITING_BASELINE)
        }
        val estimate = frame.channels.getOrNull(channel)
        val usable = ordered && estimate != null && estimate.usedTones >= LlapParameters.MIN_TRACKING_TONES && estimate.deltaPathM.isFinite()
        if (!usable) {
            if (started) continuous = false
            return OneDEstimate(channel, if (started) displacement else null, null, false, continuous,
                if (!ordered || !contiguous) OneDStatus.FRAME_GAP else OneDStatus.WEAK_SIGNAL)
        }
        // Coarse absolute estimates must never pull this relative trace towards a delay peak.
        val delta = estimate!!.deltaPathM / 2
        displacement += delta
        started = true
        return OneDEstimate(channel, displacement, delta, true, continuous, OneDStatus.TRACKING)
    }
}
