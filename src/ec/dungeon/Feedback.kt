package com.engineerclient.dungeon

import com.engineerclient.EngineerClient.mc
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.ActionSetting
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.features.Module
import adm.ec.utils.playSoundSettings
import net.minecraft.network.chat.Component

internal fun showTitle(text: String, seconds: Double) {
    val hud = mc.gui.hud
    com.engineerclient.terminals.TermTitles.pass {
        hud.setTimes(2, (seconds * 20).toInt().coerceAtLeast(10), 4)
        hud.setTitle(Component.empty())
        hud.setSubtitle(Component.literal(text.replace('&', '§')))
    }
}

internal class SoundOption(register: (adm.ec.settings.Setting<*>) -> Unit, default: String, pitch: Float = 1f, prefix: String = "", start: Boolean = true, shown: () -> Boolean = { true }) {
    constructor(module: Module, default: String, pitch: Float = 1f, prefix: String = "", start: Boolean = true, shown: () -> Boolean = { true }) :
        this(module::registerSetting, default, pitch, prefix, start, shown)

    private val on = BooleanSetting("${prefix}Sound", start, desc = "Play a sound with it.").withDependency { shown() }
    private val id = StringSetting("${prefix}Sound Id", default, 64, desc = "Sound id, as /playsound takes it.", placeholder = "").withDependency { shown() && on.value }
    private val pitch = NumberSetting("${prefix}Sound Pitch", pitch, 0.1..2.0, 0.01f, desc = "Pitch.").withDependency { shown() && on.value }
    private val volume = NumberSetting("${prefix}Sound Volume", 1f, 0.0..4.0, 0.05f, desc = "Volume.").withDependency { shown() && on.value }

    init {
        register(on)
        register(id)
        register(this.pitch)
        register(volume)
        register(ActionSetting("${prefix}Play Sound", desc = "Plays it.") { force() }.withDependency { shown() && on.value })
    }

    val enabled get() = on.value

    fun play() { if (on.value) force() }

    private fun force() = playSoundSettings(Triple(id.value, volume.value, pitch.value))
}
