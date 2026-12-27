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
            adm.ec.events.EventDispatcher.withLocalSystemMessage {
                mc.gui.chatListener().handleSystemMessage(Component.literal("§8[§6EC§8] §f$msg"), false)
            }
        }
    }

    @Volatile private var lastCommand: String = ""
    @Volatile private var lastCommandMs: Long = 0L

    fun sendCommand(command: String) {
        if (!Encoder.live) return
        val mc = runCatching { Minecraft.getInstance() }.getOrNull() ?: return
        val cmd = command.removePrefix("/").trim()
        if (cmd.isEmpty()) return
        val now = System.currentTimeMillis()
        if (cmd == lastCommand && now - lastCommandMs < 200L) return
        lastCommand = cmd
        lastCommandMs = now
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
        if (!Encoder.live || volume <= 0f) return
        val mc = runCatching { Minecraft.getInstance() }.getOrNull() ?: return
        mc.execute {
            val inst = if (com.engineerclient.misc.LoudSound.isLoud(volume)) {
                com.engineerclient.misc.LoudSound(event, pitch, volume)
            } else {
                net.minecraft.client.resources.sounds.SimpleSoundInstance(
                    event.location(),
                    net.minecraft.sounds.SoundSource.MASTER,
                    volume.coerceIn(0f, 1f),
                    pitch,
                    net.minecraft.client.resources.sounds.SoundInstance.createUnseededRandom(),
                    false,
                    0,
                    net.minecraft.client.resources.sounds.SoundInstance.Attenuation.NONE,
                    0.0,
                    0.0,
                    0.0,
                    true,
                )
            }
            mc.soundManager.play(inst)
        }
    }
}
