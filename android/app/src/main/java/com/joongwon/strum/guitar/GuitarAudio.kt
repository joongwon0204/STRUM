package com.joongwon.strum.guitar

import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** Plucked string voices, mixed into the existing speaker track. Only the guitar gets the UI gain. */
class GuitarAudio(private val outputChannel: Int = 1) {
    @Volatile var volume = 0.24f
    @Volatile private var fingering = IntArray(6)
    private val pending = AtomicReference<IntArray?>()
    private val notes = Array(6) { string -> Array(5) { fret -> render(OPEN_MIDI[string] + fret) } }
    private val position = IntArray(6)
    private val ringing = arrayOfNulls<FloatArray>(6)
    private val fading = arrayOfNulls<FloatArray>(6)
    private val fadePosition = IntArray(6)
    private val fadeRemaining = IntArray(6)
    private val room = FloatArray(4096)
    private var roomCursor = 0
    private var gain = 0.24f

    fun setFingering(frets: IntArray) {
        require(frets.size == 6 && frets.all { it in -1..4 })
        fingering = frets.copyOf()
    }

    fun strum() {
        pending.set(fingering)
    }

    fun resetOutput() {
        pending.set(null)
        ringing.fill(null)
        fading.fill(null)
        room.fill(0f)
        roomCursor = 0
        gain = volume
    }

    // Called exclusively by the audio output thread.
    fun mix(carrier: ShortArray, output: ShortArray) {
        pending.getAndSet(null)?.let { frets ->
            var stagger = 0
            for (string in frets.indices) {
                fading[string] = ringing[string]
                fadePosition[string] = position[string]
                fadeRemaining[string] = FADE_FRAMES
                val fret = frets[string]
                ringing[string] = if (fret < 0) null else notes[string][fret]
                position[string] = -stagger
                if (fret >= 0) stagger += STRUM_STEP
            }
        }
        carrier.copyInto(output)
        val targetGain = volume.coerceIn(0f, 1f)
        if (targetGain == 0f) gain = 0f
        for (frame in 0 until output.size / 2) {
            var sample = 0f
            for (string in ringing.indices) {
                ringing[string]?.let { note ->
                    val index = position[string]++
                    if (index >= 0) sample += note[index]
                    if (index == note.lastIndex) ringing[string] = null
                }
                fading[string]?.let { note ->
                    val index = fadePosition[string]++
                    val count = fadeRemaining[string]--
                    if (index in note.indices) sample += note[index] * count / FADE_FRAMES
                    if (count <= 1 || index >= note.lastIndex) fading[string] = null
                }
            }
            // A few low-level reflections stay entirely in the guitar bus.
            val reflection = room[(roomCursor - 1103) and ROOM_MASK] * 0.18f +
                room[(roomCursor - 1723) and ROOM_MASK] * 0.12f +
                room[(roomCursor - 2591) and ROOM_MASK] * 0.07f
            room[roomCursor] = sample + reflection * 0.48f
            roomCursor = (roomCursor + 1) and ROOM_MASK
            gain += (targetGain - gain) * 0.004f
            val audible = ((sample + reflection) * gain * 5500f).roundToInt()
            val index = frame * 2 + outputChannel
            output[index] = (carrier[index] + audible.coerceIn(-24000, 24000)).toShort()
        }
    }

    companion object {
        private const val RATE = 48_000
        private const val STRUM_STEP = 528 // 11 ms between strings.
        private const val ROOM_MASK = 4095
        private const val FADE_FRAMES = 240
        private val OPEN_MIDI = intArrayOf(40, 45, 50, 55, 59, 64)

        private fun render(note: Int): FloatArray {
            val frequency = 440 * 2.0.pow((note - 69) / 12.0)
            val length = RATE * 5 / 2
            val pcm = DoubleArray(length)
            // Pluck position sets the overtone balance; fine detuning lets the long tail shimmer.
            for (partial in 1..18) {
                val hz = frequency * partial * (1 + 0.000016 * partial * partial)
                if (hz > 6500) break
                val weight = sin(partial * 0.38) / partial.toDouble().pow(1.13) * 0.56
                val step = 2 * PI * hz / RATE
                val decay = exp(-(1.5 + partial * 0.52) / RATE)
                var envelope = weight
                var phase = 0.0
                val drift = step * 0.0019
                for (i in pcm.indices) {
                    pcm[i] += envelope * (sin(phase) + 0.20 * sin(phase + drift * i))
                    phase += step
                    envelope *= decay
                }
            }
            return FloatArray(length) { i ->
                (pcm[i] * minOf(1.0, i / 52.0, (length - 1 - i) / 3200.0)).toFloat()
            }
        }
    }
}
