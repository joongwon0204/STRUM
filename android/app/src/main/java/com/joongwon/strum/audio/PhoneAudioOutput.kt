package com.joongwon.strum.audio

import android.media.*
import android.os.Build
import org.json.JSONObject
import kotlin.math.max

/** Shared playback setup. A logical device/channel does not attest to one physical speaker. */
object PhoneAudioOutput {
    fun open(manager: AudioManager, sampleRate: Int, excludeSpatialization: Boolean = true): AudioTrack {
        val minimum = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0)
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        if (Build.VERSION.SDK_INT >= 32) attributes.setSpatializationBehavior(
            if (excludeSpatialization) AudioAttributes.SPATIALIZATION_BEHAVIOR_NEVER else AudioAttributes.SPATIALIZATION_BEHAVIOR_AUTO)
        val output = AudioTrack.Builder()
            .setAudioAttributes(attributes.build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(sampleRate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setTransferMode(AudioTrack.MODE_STREAM).setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setBufferSizeInBytes(max(minimum * 2, 512 * 4 * 4)).build()
        try {
            check(output.state == AudioTrack.STATE_INITIALIZED)
            manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                ?.let { check(output.setPreferredDevice(it)) { "Built-in speaker preference rejected" } }
            return output
        } catch (e: Throwable) { output.release(); throw e }
    }

    /** These fields describe the platform request/capabilities, not a measured Dolby bypass. */
    fun diagnostics(manager: AudioManager, output: AudioTrack, requested: Boolean): JSONObject {
        val value = JSONObject().put("exclusion_requested", requested).put("api_supported", Build.VERSION.SDK_INT >= 32)
        if (Build.VERSION.SDK_INT >= 32) runCatching {
            val spatializer = manager.spatializer
            value.put("audio_attributes_behavior", output.audioAttributes.spatializationBehavior)
                .put("framework_enabled", spatializer.isEnabled).put("framework_available", spatializer.isAvailable)
                .put("framework_immersive_level", spatializer.immersiveAudioLevel)
                .put("can_be_spatialized_capability_query", spatializer.canBeSpatialized(output.audioAttributes, output.format))
        }.onFailure { value.put("query_error", it.javaClass.simpleName) }
        return value
    }

}
