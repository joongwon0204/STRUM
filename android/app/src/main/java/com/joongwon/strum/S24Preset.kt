package com.joongwon.strum

import android.content.SharedPreferences

/** Observed on SM-S926N / Android 16 at media volume 5/15; not a geometry calibration. */
object S24Preset {
    fun apply(prefs: SharedPreferences): Boolean = prefs.edit()
        .putInt("preset", 1) // 8 tones
        .putInt("source", 4) // CAMCORDER
        .putInt("input_layout", 0) // stereo
        .putInt("output", 1) // right logical output
        .putString("amplitude", "0.2")
        .putBoolean("s24_experimental_profile_applied", true)
        .commit()
}
