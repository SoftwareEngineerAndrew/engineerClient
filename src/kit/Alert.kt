package adm.kit

import adm.line.Encoder
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.sounds.SoundEvent

object Alert {
    fun chat(msg: String) {
        if (!Encoder.live) return
        val mc = runCatching { Minecraft.getInstance() }.getOrNull() ?: return
        mc.execute {
            if (mc.player == null) return@execute
            mc.gui.chatListener().handleSystemMessage(Component.literal("§8[§6EC§8] §f$msg"), false)
        }
    }

    fun sendCommand(command: String) {
        if (!Encoder.live) return
        val mc = runCatching { Minecraft.getInstance() }.getOrNull() ?: return
        val cmd = command.removePrefix("/")
        mc.execute {
            mc.connection?.sendCommand(cmd)
        }
    }

    fun title(main: String, sub: String = "", fadeIn: Int = 4, stay: Int = 35, fadeOut: Int = 8) {
        if (!Encoder.live) return
        val mc = runCatching { Minecraft.getInstance() }.getOrNull() ?: return
        mc.execute {
            if (mc.player == null) return@execute
            com.engineerclient.terminals.TermTitles.pass {
                mc.gui.hud.setTimes(fadeIn, stay, fadeOut)
                mc.gui.hud.setSubtitle(Component.literal(sub))
                mc.gui.hud.setTitle(Component.literal(main))
            }
        }
    }

    fun sound(event: SoundEvent, volume: Float = 1f, pitch: Float = 1f) {
        if (!Encoder.live) return
        val mc = runCatching { Minecraft.getInstance() }.getOrNull() ?: return
        mc.execute {
            mc.player?.playSound(event, volume, pitch)
        }
    }
}
