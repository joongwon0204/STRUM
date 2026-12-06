package com.joongwon.strum.dsp

import kotlin.math.*

object LlapParameters {
    const val POWER_THRESHOLD = 15000.0
    const val PEAK_THRESHOLD = 220.0
    const val PROFILE_BINS = 256
    const val PROFILE_COHERENCE = 0.55
    const val COARSE_WEIGHT = 0.02
    const val MAX_COARSE_CORRECTION_M = 0.15
    const val MIN_TRACKING_TONES = 2
}
enum class CalibrationState { ACQUIRING, READY, REJECTED }
data class CalibrationEstimate(
    val valid: Boolean, val rawPeakM: Double, val offsetM: Double?,
    val signalPower: Double, val coherence: Double, val validTones: Int, val reason: String,
    val amplitudeBound: Double = 0.0,
)
data class ToneSample(
    val rawI: Double, val rawQ: Double, val staticI: Double, val staticQ: Double,
    val dynamicI: Double, val dynamicQ: Double, val power: Double, val used: Boolean,
)
data class ChannelEstimate(
    val deltaPathM: Double, val pathM: Double?, val coarseM: Double?,
    val coherence: Double, val usedTones: Int, val tones: List<ToneSample>,
)
data class TrackingFrame(
    val firstFrame: Long, val calibrated: Boolean, val channels: List<ChannelEstimate>,
    val position: Point?, val status: String,
    val calibrationState: CalibrationState = if (calibrated) CalibrationState.READY else CalibrationState.ACQUIRING,
    val calibration: List<CalibrationEstimate> = emptyList(),
    val duplicatedInput: Boolean = false,
    val absoluteCalibrated: Boolean = false,
    val oneD: OneDEstimate? = null,
)

/**
 * Scalar Kotlin port of LLAP RangeFinder's mixer, CIC, LEVD and phase regression.
 * Copyright (c) 2016 Nanjing University; (c) 2017 Samsonsjarkal. MIT license;
 * see third_party/llap/LICENSE. Delay profiling/2D follow paper sections 4.1-4.5.
 * This is a research implementation, not a claim of measured paper-level accuracy.
 */
class LlapProcessor(
    val config: SignalConfig,
    private val channelCount: Int,
    geometry: Geometry?,
    private val channelMappingVerified: Boolean,
    private val relativeChannel: Int? = null,
) {
    init {
        require(channelCount in 1..2)
        require(relativeChannel == null || relativeChannel in 0 until channelCount) { "Selected 1D channel is not recorded" }
    }
    private val geometry = geometry // Optional absolute-path diagnostic; never fed into the 1D accumulator.
    private val oneDTracker = relativeChannel?.let { OneDTracker(it, config.blockFrames) }
    fun zeroOneD() { oneDTracker?.reset() }
    private fun withOneD(frame: TrackingFrame): TrackingFrame = oneDTracker?.let {
        frame.copy(position = null, oneD = it.update(frame))
    } ?: frame

    private class Band {
        val filterI = LlapCic()
        val filterQ = LlapCic()
        var dcI = 0.0
        var dcQ = 0.0
        var minI = 0.0
        var maxI = 0.0
        var minQ = 0.0
        var maxQ = 0.0
        var baselineI = 0.0
        var baselineQ = 0.0
    }
    private val bands = Array(channelCount) { Array(config.tones) { Band() } }
    private val basebandI = Array(channelCount) { Array(config.tones) { DoubleArray(32) } }
    private val basebandQ = Array(channelCount) { Array(config.tones) { DoubleArray(32) } }
    private val phaseDistance = Array(config.tones) { DoubleArray(32) }
    private val path = arrayOfNulls<Double>(channelCount)
    private val delayOffset = DoubleArray(channelCount)
    private val delayCalibrated = BooleanArray(channelCount)
    private fun hasAbsoluteCalibration(duplicated: Boolean): Boolean = !duplicated && geometry != null &&
        (relativeChannel?.let { delayCalibrated[it] } ?: delayCalibrated.all { it })
    private var frames = 0L
    private var calibrationFrames = 0L
    private var baselineSamples = 0L
    private var calibrationState = CalibrationState.ACQUIRING
    private var calibrationReports = emptyList<CalibrationEstimate>()
    private val calibrated get() = calibrationState == CalibrationState.READY
    private var previousPosition: Point? = null
    private val aliasM = config.soundSpeed / config.spacingHz
    private val profileSize = LlapParameters.PROFILE_BINS
    private val profileCos = Array(config.tones) { k -> DoubleArray(profileSize) { n -> cos(2 * PI * k * n / profileSize) } }
    private val profileSin = Array(config.tones) { k -> DoubleArray(profileSize) { n -> sin(2 * PI * k * n / profileSize) } }

    fun recalibrate() {
        oneDTracker?.reset()
        calibrationState = CalibrationState.ACQUIRING
        calibrationReports = emptyList()
        calibrationFrames = 0
        baselineSamples = 0
        previousPosition = null
        path.fill(null)
        delayCalibrated.fill(false)
        bands.forEach { channel -> channel.forEach { it.baselineI = 0.0; it.baselineQ = 0.0 } }
    }

    /** Exactly 512 interleaved PCM16 frames; the absolute capture frame index never resets. */
    fun process(pcm: ShortArray): TrackingFrame {
        require(pcm.size == config.blockFrames * channelCount)
        val duplicated = channelCount == 2 && (0 until config.blockFrames).all { pcm[it * 2] == pcm[it * 2 + 1] }
        val first = frames
        for (ch in 0 until channelCount) for (f in 0 until config.tones) {
            val band = bands[ch][f]
            for (k in 0 until 32) {
                var i = 0.0
                var q = 0.0
                for (j in 0 until 16) {
                    val n = k * 16 + j
                    val t = ((frames + n) % config.periodFrames).toInt()
                    val sample = pcm[n * channelCount + ch] / 32767.0
                    i += sample * config.cosTable[f][t]
                    q += sample * config.sinTable[f][t]
                }
                // Released code has four unnormalised 17-point sums after decimation.
                // Paper says three sections; this difference is recorded in docs/LLAP.md.
                i = band.filterI.add(i)
                q = band.filterQ.add(q)
                basebandI[ch][f][k] = i
                basebandQ[ch][f][k] = q
            }
        }
        frames += config.blockFrames
        if (!calibrated) {
            if (calibrationState == CalibrationState.ACQUIRING) calibrationFrames += config.blockFrames
            // Discard filter/stream startup, then estimate static LOS with no moving hand.
            if (calibrationState == CalibrationState.ACQUIRING && calibrationFrames > config.sampleRate / 2) {
                for (ch in 0 until channelCount) for (f in 0 until config.tones) {
                    bands[ch][f].baselineI += basebandI[ch][f].sum()
                    bands[ch][f].baselineQ += basebandQ[ch][f].sum()
                }
                baselineSamples += 32
            }
            if (calibrationState == CalibrationState.ACQUIRING &&
                calibrationFrames >= config.sampleRate * 3 / 2 && baselineSamples > 0) {
                calibrationReports = (0 until channelCount).map { ch ->
                    val si = DoubleArray(config.tones)
                    val sq = DoubleArray(config.tones)
                    for (f in 0 until config.tones) {
                        val b = bands[ch][f]
                        b.dcI = b.baselineI / baselineSamples
                        b.dcQ = b.baselineQ / baselineSamples
                        b.minI = b.dcI; b.maxI = b.dcI
                        b.minQ = b.dcQ; b.maxQ = b.dcQ
                        si[f] = b.dcI; sq[f] = b.dcQ
                    }
                    val los = if (geometry == null) 0.0 else if (ch == 0) geometry.mic0.norm else geometry.mic1.norm
                    val (peak, coherence) = profile(si, sq)
                    val powers = si.indices.map { si[it] * si[it] + sq[it] * sq[it] }
                    val amplitudeSum = powers.sumOf { sqrt(it) }
                    val amplitudeBound = if (powers.sum() > 0) amplitudeSum * amplitudeSum / (config.tones * powers.sum()) else 0.0
                    val validTones = powers.count { it >= LlapParameters.POWER_THRESHOLD }
                    val powered = validTones >= maxOf(2, config.tones / 2)
                    val absoluteReady = powered && geometry != null && coherence >= LlapParameters.PROFILE_COHERENCE && los < aliasM
                    val valid = if (relativeChannel != null) powered else powered &&
                        (geometry == null || coherence >= LlapParameters.PROFILE_COHERENCE) && los < aliasM
                    val reason = when {
                        !powered -> "insufficient transmitted-tone energy"
                        relativeChannel != null && geometry != null && !absoluteReady -> "relative 1D baseline accepted; absolute path diagnostic is unavailable"
                        geometry != null && coherence < LlapParameters.PROFILE_COHERENCE -> "static delay profile is not dominated by one peak"
                        los >= aliasM -> "microphone geometry exceeds unambiguous path range"
                        geometry == null -> "relative baseline accepted; absolute 2D calibration requires measured geometry"
                        else -> "accepted; LOS dominance still requires physical verification"
                    }
                    delayCalibrated[ch] = absoluteReady
                    if (absoluteReady) delayOffset[ch] = peak - los
                    CalibrationEstimate(valid, peak, if (absoluteReady) peak - los else null,
                        powers.average(), coherence, validTones, reason, amplitudeBound)
                }
                calibrationState = if (relativeChannel?.let { calibrationReports[it].valid } ?: calibrationReports.all { it.valid }) CalibrationState.READY else CalibrationState.REJECTED
            }
            val status = when (calibrationState) {
                CalibrationState.ACQUIRING -> "LOS calibration: keep the phone still, no hand nearby"
                CalibrationState.REJECTED -> "LOS calibration rejected: check tone energy / speaker routing, remove hand and recalibrate"
                CalibrationState.READY -> "LOS baseline accepted; waiting for a moving reflection"
            }
            return withOneD(TrackingFrame(first, calibrated, calibrationSnapshots(), null, status, calibrationState, calibrationReports,
                duplicated, calibrated && hasAbsoluteCalibration(duplicated)))
        }

        val estimates = (0 until channelCount).map { estimate(it) }
        val point = if (relativeChannel == null && channelCount == 2 && !duplicated && channelMappingVerified && geometry != null &&
            estimates.all { it.pathM != null && it.usedTones >= LlapParameters.MIN_TRACKING_TONES }) {
            geometry.locate(estimates[0].pathM!!, estimates[1].pathM!!, previousPosition)
        } else null
        previousPosition = point
        val status = when {
            relativeChannel != null -> "Relative 1D phase displacement"
            channelCount < 2 -> "Mono capture: 2D unavailable; raw data collection active"
            duplicated -> "Duplicated input channels: 2D unavailable; compare MIC / CAMCORDER input modes"
            geometry == null -> "Enter measured microphone geometry to enable 2D"
            !channelMappingVerified -> "Verify physical microphone / speaker mapping before enabling 2D"
            point == null -> "Waiting for a strong moving reflection / consistent ellipse intersection"
            else -> "LLAP-style 2D estimate (not ground truth)"
        }
        return withOneD(TrackingFrame(first, true, estimates, point, status, calibrationState, calibrationReports,
            duplicated, hasAbsoluteCalibration(duplicated)))
    }

    private fun calibrationSnapshots() = (0 until channelCount).map { ch ->
        ChannelEstimate(0.0, null, null, calibrationReports.getOrNull(ch)?.coherence ?: 0.0, 0,
            (0 until config.tones).map { f ->
                val b = bands[ch][f]
                val i = basebandI[ch][f].last()
                val q = basebandQ[ch][f].last()
                val di = i - b.dcI
                val dq = q - b.dcQ
                val power = basebandI[ch][f].indices.sumOf { k ->
                    val real = basebandI[ch][f][k] - b.dcI
                    val imag = basebandQ[ch][f][k] - b.dcQ
                    real * real + imag * imag
                } / basebandI[ch][f].size
                ToneSample(i, q, b.dcI, b.dcQ, di, dq, power, false)
            })
    }

    private fun estimate(ch: Int): ChannelEstimate {
        val peakThreshold = LlapParameters.PEAK_THRESHOLD
        val selected = BooleanArray(config.tones)
        val snapshots = ArrayList<ToneSample>(config.tones)
        val lastI = DoubleArray(config.tones)
        val lastQ = DoubleArray(config.tones)
        for (f in 0 until config.tones) {
            val b = bands[ch][f]
            val real = basebandI[ch][f]
            val imag = basebandQ[ch][f]
            var sumI = 0.0; var sumQ = 0.0; var sumSquare = 0.0
            for (k in real.indices) {
                val ri = real[k] - real[0]; val rq = imag[k] - imag[0]
                sumI += ri; sumQ += rq; sumSquare += ri * ri + rq * rq
            }
            val meanAbs = abs(sumI) / 32 + abs(sumQ) / 32
            if (sumSquare / 32 + meanAbs * meanAbs > LlapParameters.POWER_THRESHOLD) {
                val minI = real.minOrNull()!!; val maxI = real.maxOrNull()!!
                val minQ = imag.minOrNull()!!; val maxQ = imag.maxOrNull()!!
                if (maxI > b.maxI || (maxI > b.minI + peakThreshold && b.maxI - b.minI > peakThreshold * 4)) b.maxI = maxI
                if (minI < b.minI || (minI < b.maxI - peakThreshold && b.maxI - b.minI > peakThreshold * 4)) b.minI = minI
                if (maxQ > b.maxQ || (maxQ > b.minQ + peakThreshold && b.maxQ - b.minQ > peakThreshold * 4)) b.maxQ = maxQ
                if (minQ < b.minQ || (minQ < b.maxQ - peakThreshold && b.maxQ - b.minQ > peakThreshold * 4)) b.minQ = minQ
                if (b.maxI - b.minI > peakThreshold && b.maxQ - b.minQ > peakThreshold) {
                    b.dcI = 0.75 * b.dcI + 0.25 * (b.minI + b.maxI) / 2
                    b.dcQ = 0.75 * b.dcQ + 0.25 * (b.minQ + b.maxQ) / 2
                }
            }
            var power = 0.0
            var firstPhase = 0.0; var lastPhase = 0.0
            for (k in real.indices) {
                val i = real[k] - b.dcI; val q = imag[k] - b.dcQ
                power += i * i + q * q
                var phase = atan2(q, i)
                if (k == 0) { firstPhase = phase } else {
                    while (phase - lastPhase > PI) phase -= 2 * PI
                    while (phase - lastPhase < -PI) phase += 2 * PI
                }
                lastPhase = phase
                // This is total speaker->hand->microphone path change, not hand range/2.
                phaseDistance[f][k] = -(phase - firstPhase) * config.soundSpeed / (2 * PI * config.frequencies[f])
            }
            power /= 32
            selected[f] = power > LlapParameters.POWER_THRESHOLD
            lastI[f] = real.last() - b.dcI; lastQ[f] = imag.last() - b.dcQ
            snapshots.add(ToneSample(real.last(), imag.last(), b.dcI, b.dcQ, lastI[f], lastQ[f], power, false))
            if (selected[f] && abs(lastPhase - firstPhase) > PI / 4) {
                b.dcI = 0.5 * b.dcI + 0.5 * (b.minI + b.maxI) / 2
                b.dcQ = 0.5 * b.dcQ + 0.5 * (b.minQ + b.maxQ) / 2
            }
        }
        fun slope(): Double {
            val count = selected.count { it }
            if (count == 0) return 0.0
            var numerator = 0.0
            for (f in selected.indices) if (selected[f]) for (k in 0 until 32) numerator += (k - 15.5) * phaseDistance[f][k]
            return numerator / (2728.0 * count) // sum((k-15.5)^2), k=0..31
        }
        val initialSlope = slope()
        val errors = DoubleArray(config.tones) { f ->
            if (selected[f]) (0 until 32).sumOf { k -> (phaseDistance[f][k] - k * initialSlope).pow(2) } else 0.0
        }
        val meanError = errors.sum() / selected.count { it }.coerceAtLeast(1)
        for (f in selected.indices) if (selected[f] && errors[f] > meanError + 1e-15) selected[f] = false
        val used = selected.count { it }
        val delta = slope() * 32
        val (rawCoarse, coherence) = if (relativeChannel == null || (delayCalibrated[ch] && ch == relativeChannel)) profile(lastI, lastQ) else (0.0 to 0.0)
        val coarse = if (geometry != null && delayCalibrated[ch] && coherence >= LlapParameters.PROFILE_COHERENCE &&
            used >= LlapParameters.MIN_TRACKING_TONES) wrap(rawCoarse - delayOffset[ch]) else null
        var current = path[ch]?.plus(delta)
        if (coarse != null) {
            if (current == null) current = coarse
            else {
                val correction = coarse - current
                // Do not unwrap past the unambiguous path range without evidence.
                if (abs(correction) < LlapParameters.MAX_COARSE_CORRECTION_M) current += LlapParameters.COARSE_WEIGHT * correction
                else current = null
            }
        }
        if (current != null && (current !in 0.0..aliasM || used < LlapParameters.MIN_TRACKING_TONES)) current = null
        path[ch] = current
        return ChannelEstimate(delta, current, coarse, coherence, used,
            snapshots.mapIndexed { f, s -> s.copy(used = selected[f]) })
    }

    /** Zero-padded IDFT; interpolation adds sampling density, not physical bandwidth. */
    internal fun profile(real: DoubleArray, imag: DoubleArray): Pair<Double, Double> {
        val amplitudeSum = real.indices.sumOf { hypot(real[it], imag[it]) }
        if (amplitudeSum < 1e-6) return 0.0 to 0.0
        var best = -1.0; var peak = 0
        for (n in 0 until profileSize) {
            var i = 0.0; var q = 0.0
            for (k in real.indices) {
                i += real[k] * profileCos[k][n] - imag[k] * profileSin[k][n]
                q += real[k] * profileSin[k][n] + imag[k] * profileCos[k][n]
            }
            val power = i * i + q * q
            if (power > best) { best = power; peak = n }
        }
        // Cauchy's bound N*sum(|z|^2) assumes equal tone amplitudes. Real phone roll-off
        // can cap that old score below the acceptance threshold even for aligned phases.
        // Normalise by the achievable bound for these amplitudes; the IDFT peak is unchanged.
        return peak * aliasM / profileSize to (best / (amplitudeSum * amplitudeSum)).coerceIn(0.0, 1.0)
    }

    private fun wrap(value: Double) = ((value % aliasM) + aliasM) % aliasM
}
