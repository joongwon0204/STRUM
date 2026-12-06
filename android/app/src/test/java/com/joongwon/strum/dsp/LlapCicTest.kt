package com.joongwon.strum.dsp

import org.junit.Assert.assertEquals
import org.junit.Test

class LlapCicTest {
    @Test fun matchesPinnedAndroidCppImpulseAcrossBlockBoundaries() {
        val cic = LlapCic()
        val stream = javaClass.getResourceAsStream("/legacy_cic_impulse.csv")!!
        stream.bufferedReader().useLines { lines ->
            for (line in lines.drop(1)) {
                val (indexText, expectedText) = line.split(',')
                val index = indexText.toInt()
                val actual = cic.add(if (index == 0) 16384.0 / 32767.0 else 0.0)
                // Reference is float32; production arithmetic is float64.
                assertEquals("decimated index $index", expectedText.toDouble(), actual, 0.002)
            }
        }
    }
}
