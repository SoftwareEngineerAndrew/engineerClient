package com.devgineerclient.bossrecorder

import com.devgineerclient.DevgineerClient
import com.adm.clickgui.settings.impl.ActionSetting
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.events.core.onSend
import com.adm.features.Category
import com.adm.features.Module
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.network.protocol.game.ServerboundPunchPacket
import java.util.Locale

// Boss fights + Watcher blood camp packet by packet -> config/devgineerclient/bossrecorder/.
object BossRecorder : Module(
    name = "Boss Recorder",
    key = null,
    category = Category.custom("Devgineer Client", 860, 10),
    description = "Records the boss fights packet by packet, each stamped with its server tick: bosses' health and damage, every mob's and player's exact movement, projectiles, blocks and sounds. For working out the bosses' mechanics.",
) {
    val watcherCamp by BooleanSetting("Watcher Camp", true, desc = "Also records the blood camp, from the blood door opening until the Watcher is done.")
    val sounds by BooleanSetting("Sounds", true, desc = "Records the sounds the server plays during the fights (lightning, explosions, abilities).")
    val blocks by BooleanSetting("Blocks", true, desc = "Records block changes during the fights (Storm's pillars, Goldor's doors, Necron's platforms), to the tick.")
    private val hidePrivateChats by BooleanSetting("Hide Private Chats", true, desc = "Leaves private messages, guild, officer and co-op chat, and friends coming online out of recordings. Party chat stays in.")
    val startMessage by BooleanSetting("Recording Message", true, desc = "Says in chat when a boss fight starts being recorded.")
    val savedMessage by BooleanSetting("Saved Message", true, desc = "Says in chat, with the file's size, when a recording is saved.")
    private val openFolder by ActionSetting("Open Folder", desc = "Opens the folder the recordings are saved in.") {
        DevgineerClient.safely("boss recorder folder") {
            java.nio.file.Files.createDirectories(dir)
            com.mojang.blaze3d.Blaze3D.openPath(dir)
        }
    }

    private var switchedOn by BooleanSetting("Switched On", false, desc = "").hide()

    // Default-on: modules start off, only saved config enables -> switched on once (fresh + existing installs); off sticks. Call after configs load.
    fun enableByDefault() {
        if (switchedOn) return
        switchedOn = true
        if (!enabled) toggle()
        com.adm.features.ModuleManager.saveConfigurations()
    }

    private val dir get() = DevgineerClient.mc.gameDirectory.toPath().resolve("config").resolve("devgineerclient").resolve("bossrecorder")

    // Read on network thread.
    @Volatile var current: BossRecording? = null
        private set

    // Last ended; file may still be writing; exit waits on it.
    private var closing: BossRecording? = null

    private fun end() {
        current?.let { it.finish(); closing = it }
        current = null
    }

    private val PRIVATE_CHAT = Regex("""^(?:(?:From|To) (?:\[[^\]]+] )?\w{1,16}: |(?:Guild|Officer|Co-op|Friend) > )""")
    private val CONTROL_CODES = Regex("§.")

    init {
        on<LevelEvent.Load> { DevgineerClient.safely("boss recorder start") { end(); current = BossRecording(dir) } }
        on<LevelEvent.Unload> { DevgineerClient.safely("boss recorder end") { end() } }
        // Writer thread is daemon -> exit wouldn't wait for gzip end + rename.
        ClientLifecycleEvents.CLIENT_STOPPING.register {
            DevgineerClient.safely("boss recorder exit") { end(); closing?.awaitFinished(3000) }
        }
        // Crash leftovers salvaged; listed before any world opens this game's own, read off game thread.
        val leftovers = runCatching {
            BossRecording.leftovers(FabricLoader.getInstance().gameDir.resolve("config").resolve("devgineerclient").resolve("bossrecorder"))
        }.getOrDefault(emptyList())
        if (leftovers.isNotEmpty()) Thread({
            leftovers.forEach { DevgineerClient.safely("boss recorder recovery") { BossRecording.salvage(it) } }
        }, "dc-bossrecorder-recover").start()
        on<TickEvent.End> { DevgineerClient.safely("boss recorder tick") { current?.onTick() } }

        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) {
            if (overlay) return@onReceive
            val s = current ?: return@onReceive
            val text = content.string.replace(CONTROL_CODES, "")
            if (hidePrivateChats && PRIVATE_CHAT.containsMatchIn(text)) return@onReceive
            val n = s.serverTicks
            DevgineerClient.mc.execute { DevgineerClient.safely("boss recorder chat") { if (current === s) s.onChat(text, n) } }
        }

        // Own movement as sent (server never echoes it) + swings.
        onSend<ServerboundMovePlayerPacket> {
            val s = current ?: return@onSend
            if (!s.focus) return@onSend
            val n = s.serverTicks
            val pos = if (hasPosition()) "${b(getX(0.0))},${b(getY(0.0))},${b(getZ(0.0))}" else "null,null,null"
            val rot = if (hasRotation()) "${a(getYRot(0f))},${a(getXRot(0f))}" else "null,null"
            val entry = "\"me\",$pos,$rot,${if (isOnGround()) 1 else 0}"
            DevgineerClient.mc.execute { if (current === s) s.net(n, entry) }
        }
        // 26.3: punch packet only on left click (attack/mine); right-click swing sends nothing.
        onSend<ServerboundPunchPacket> {
            val s = current ?: return@onSend
            if (!s.focus) return@onSend
            val n = s.serverTicks
            DevgineerClient.mc.execute { if (current === s) s.net(n, "\"msw\"") }
        }
    }

    override fun onEnable() {
        super.onEnable()
        if (DevgineerClient.mc.level != null && current == null) current = BossRecording(dir)
    }

    override fun onDisable() {
        super.onDisable()
        DevgineerClient.safely("boss recorder off") { end() }
    }

    // Every inbound packet, network thread, before any mod can cancel (ConnectionTapMixin).
    fun tap(packet: Packet<*>) {
        if (!enabled) return
        val s = current ?: return
        DevgineerClient.safely("boss recorder tap") { BossLog.tap(packet, s) }
    }

    private fun b(v: Double) = String.format(Locale.ROOT, "%.5f", v)
    private fun a(v: Float) = String.format(Locale.ROOT, "%.1f", v)
}
