package com.adm.utils

import com.adm.AdmMod.mc
import com.engineerclient.misc.LoudSound
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundEvents
import net.minecraft.util.StringUtil

// Loud: a volume above 1 really is louder; others keep Minecraft's cap, as callers sending 8 or 5 expect.
fun playSoundSettings(soundSettings: Triple<String, Float, Float>, loud: Boolean = false) {
    val (soundName, volume, pitch) = soundSettings
    val identifier = Identifier.tryParse(StringUtil.filterText(soundName.lowercase())) ?: return
    playSoundAtPlayer(SoundEvent.createVariableRangeEvent(identifier), volume, pitch, loud)
}

fun playSoundAtPlayer(event: SoundEvent, volume: Float = 1f, pitch: Float = 1f, loud: Boolean = false) = mc.execute {
    val sound = if (loud && LoudSound.isLoud(volume)) LoudSound(event, pitch, volume) else SimpleSoundInstance.forUI(event, pitch, volume)
    mc.soundManager.playDelayed(sound, 0)
}

fun setTitle(title: String) {
    mc.gui.hud.setTimes(0, 20, 5)
    mc.gui.hud.setTitle(Component.literal(title))
}

fun setSubtitle(subtitle: String) {
    mc.gui.hud.setTimes(0, 20, 5)
    mc.gui.hud.setSubtitle(Component.literal(subtitle))
}

fun alert(title: String, playSound: Boolean = true) {
    setTitle(title)
    if (playSound) playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value())
}

fun getPositionString(): String {
    with(mc.player?.blockPosition() ?: BlockPos(0, 0, 0)) {
        return "x: $x, y: $y, z: $z"
    }
}