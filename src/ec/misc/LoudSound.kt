package com.engineerclient.misc

import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundSource

// Master sound > MC volume cap 1: played at 1, then ×gain after cap (SoundGainMixin).
class LoudSound(event: SoundEvent, pitch: Float, val gain: Float) : SimpleSoundInstance(
    event.location(), SoundSource.MASTER, 1f, pitch, SoundInstance.createUnseededRandom(),
    false, 0, SoundInstance.Attenuation.NONE, 0.0, 0.0, 0.0, true,
) {
    companion object {
        fun isLoud(volume: Float) = volume > 1f

        // Others stay ≤1, as OpenAL clamped before the channel allowed more.
        fun gain(loud: Float?, scaled: Float): Float = if (loud != null) scaled * loud else scaled

        @JvmStatic
        fun gain(sound: SoundInstance, scaled: Float): Float = gain((sound as? LoudSound)?.gain, scaled)
    }
}
