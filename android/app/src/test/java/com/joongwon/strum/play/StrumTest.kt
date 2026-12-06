package com.joongwon.strum.play

import org.junit.Assert.assertEquals
import org.junit.Test

class StrumTest {
    @Test fun cnnWaitsForReverseMotionOrHalfSecondAfterDetection() {
        val scorer = object : CnnScorer {
            var score = 0.0
            override val threshold = 0.5
            override fun probability(ring: DoubleArray, oldest: Int) = score
        }
        val detector = CnnStrumDetector(scorer, useReversalGate = true)
        fun feed(start: Int, end: Int, delta: Double, score: Double): List<Int> {
            scorer.score = score
            return (start..end).filter { detector.update(it * 512L, delta) }
        }

        assertEquals(listOf(74), feed(0, 74, 1.0, 1.0))
        assertEquals(emptyList<Int>(), feed(75, 77, 0.0, 0.0))
        assertEquals(emptyList<Int>(), feed(78, 92, 1.0, 1.0))
        assertEquals(emptyList<Int>(), feed(93, 104, -2.0, 0.0))
        assertEquals(listOf(107), feed(105, 107, 1.0, 1.0))
        assertEquals(emptyList<Int>(), feed(108, 110, 0.0, 0.0))
        assertEquals(listOf(155), feed(111, 155, 1.0, 1.0))
    }

    @Test fun downstrokeOnlyTriggersAcrossRepeatedReversals() {
        val detector = StrumDetector(StrumThresholds.DEMO)
        val deltas = List(25) { 0.0 } + List(20) { 3.0 } + List(20) { -3.0 } + List(20) { 3.0 } + List(20) { 0.0 }
        val events = deltas.filterIndexed { index, delta -> detector.update(index * 512L, delta) }
        assertEquals(listOf(3.0, 3.0), events)
    }

    @Test fun badFramesAndSlowMotionDoNotTrigger() {
        val detector = StrumDetector(StrumThresholds.DEMO)
        val slow = List(30) { 0.8 } + List(30) { -0.8 }
        val outliers = List(50) { if (it % 4 == 0) 18.0 else null }
        val samples = slow + outliers
        assertEquals(emptyList<Double?>(), samples.filterIndexed { index, sample ->
            detector.update(index * 512L, sample)
        })
    }

    @Test fun discontinuityClearsWindow() {
        val detector = StrumDetector(StrumThresholds.DEMO)
        for (i in 0..5) assertEquals(false, detector.update(i * 512L, 4.0))
        for (i in 10..15) assertEquals(false, detector.update(i * 512L, 4.0))
    }

    @Test fun nextPromptMatchesNextTrialAndCountdownUsesAudioFrames() {
        val collection = StrumCollection(seed = 12)
        val events = mutableListOf<Pair<String, String>>()
        fun cue(frame: Long) = checkNotNull(collection.advance(frame, true) { label, note ->
            events.add(label to note)
        })

        val preview = cue(0)
        assertEquals(false, preview.active)
        assertEquals(144_000L, preview.remainingFrames(0))
        assertEquals(48_000L, preview.remainingFrames(96_000))
        assertEquals(emptyList<Pair<String, String>>(), events)
        val action = cue(144_384)
        assertEquals(true, action.active)
        assertEquals(preview.prompt, action.prompt)
        assertEquals(listOf("strum_trial_start" to "1:${preview.prompt.key}"), events)
        val next = cue(216_576)
        assertEquals(false, next.active)
        assertEquals(preview.next, next.prompt)
        assertEquals(2, next.index)
        assertEquals("strum_trial_end" to "1:${preview.prompt.key}", events.last())
    }

    @Test fun labelsPairAndWaitForCalibration() {
        val collection = StrumCollection(seed = 12)
        val events = mutableListOf<Triple<Long, String, String>>()
        for (frame in 0L..11_000_000L step 512) {
            collection.advance(frame, frame >= 72_000) { label, note -> events.add(Triple(frame, label, note)) }
        }
        assertEquals(true, collection.done)
        assertEquals("strum_collection_complete", events.last().second)
        val pairs = events.dropLast(1).chunked(2)
        assertEquals(48, pairs.size)
        for ((start, end) in pairs) {
            assertEquals("strum_trial_start", start.second)
            assertEquals("strum_trial_end", end.second)
            assertEquals(start.third, end.third)
            assertEquals(72_192L, end.first - start.first)
        }
        assertEquals(mapOf("strum_down" to 24, "return_up" to 8, "idle" to 4, "slow" to 3, "side" to 3, "grip" to 3, "touch" to 3),
            pairs.groupingBy { it[0].third.substringAfter(':') }.eachCount())
    }
}
