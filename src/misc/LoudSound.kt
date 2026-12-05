package com.engineerclient.misc

import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundSource

/** A UI sound louder than Minecraft's cap of 1: played at 1, then [gain] times that after the cap. */
class LoudSound(event: SoundEvent, pitch: Float, val gain: Float) : SimpleSoundInstance(
    event.location(), SoundSource.UI, 1f, pitch, SoundInstance.createUnseededRandom(),
    false, 0, SoundInstance.Attenuation.NONE, 0.0, 0.0, 0.0, true,
) {
    companion object {
        fun isLoud(volume: Float) = volume > 1f

        // Every other sound stays at most 1, as OpenAL held it before the channel let more through.
        fun gain(loud: Float?, scaled: Float): Float = if (loud != null) scaled * loud else minOf(scaled, 1f)

        @JvmStatic
        fun gain(sound: SoundInstance, scaled: Float): Float = gain((sound as? LoudSound)?.gain, scaled)
    }
}
