package com.devgineerclient.misc

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.events.core.*
import com.adm.features.*
import com.adm.utils.sendCommand
import com.adm.utils.skyblock.LocationUtils
import com.devgineerclient.DevgineerClient
import com.devgineerclient.DevgineerClient.mc
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal
import net.fabricmc.fabric.api.client.event.lifecycle.v1.*
import net.fabricmc.fabric.api.client.networking.v1.*
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.*
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen
import net.minecraft.client.multiplayer.*
import net.minecraft.client.multiplayer.resolver.ServerAddress
import net.minecraft.network.protocol.configuration.ClientboundFinishConfigurationPacket
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket
import java.lang.management.ManagementFactory
import java.net.*
import java.nio.channels.*
import java.nio.file.*
import java.time.LocalDateTime

object FastLaunch : Module(name = "Fast Launch", key = null, category = Category.custom("Devgineer Client", 860, 10), description = "Launch-speed helpers for the f7 launcher: joining while textures load, a quick quit, launch timings.") {
    private val earlyJoinSetting by BooleanSetting("Early Join", true, desc = "Connect to the join-on-launch server while textures are still loading; only the switch into the world waits for them.")
    private val fastExitSetting by BooleanSetting("Fast Exit", true, desc = "End dtmap's image watcher on quit, so the game closes at once instead of after ~16 s.")
    private val timelineSetting by BooleanSetting("Launch Timeline", true, desc = "Write each launch's timings to logs/launch-timeline.log.")
    private val buildChatSetting by BooleanSetting("Build In Chat", true, desc = "On reaching Skyblock, a chat line with the build you're on and how long the launch took.")
    private var switchedOn by BooleanSetting("Switched On", false, desc = "").hide()
    val earlyJoin get() = enabled && earlyJoinSetting; val fastExit get() = enabled && fastExitSetting; val timeline get() = enabled && timelineSetting; val buildChat get() = enabled && buildChatSetting
    fun enableByDefault() { if (!switchedOn) { switchedOn = true; if (!enabled) toggle(); ModuleManager.saveConfigurations() } }
}

object RenderTweaks : Module(name = "Render Tweaks", key = null, category = Category.custom("Devgineer Client", 860, 10), description = "Rendering experiments.") {
    private val persistentBuffersSetting by BooleanSetting("NVIDIA Persistent Buffers", true, desc = "Minecraft turns off persistent (ARB_buffer_storage) buffers on NVIDIA, so every frame maps, waits on the GPU and unmaps instead (a third of the render thread in a profile). This turns them back on. Restart to apply; turn off if you see flicker or corruption.")
    private val fastParticlesSetting by BooleanSetting("Fast Particle Movement", true, desc = "Particles skip block collisions: they pass through blocks and drips never splash.")
    val persistentBuffers get() = enabled && persistentBuffersSetting; val fastParticles get() = enabled && fastParticlesSetting
}

object EarlyJoin {
    @JvmStatic var started = false; private set; private var held: Pair<ClientConfigurationPacketListenerImpl, ClientboundFinishConfigurationPacket>? = null; private var heldAt = 0L
    fun install() {
        if (System.getProperty("dc.earlyJoin") == "false") return
        val args = FabricLoader.getInstance().getLaunchArguments(false); val address = args.indexOf("--quickPlayMultiplayer").takeIf { it >= 0 }?.let { args.getOrNull(it + 1) } ?: return
        ClientLifecycleEvents.CLIENT_STARTED.register { mc -> if (!mc.isGameLoadFinished && FastLaunch.earlyJoin) connect(mc, address) }
        ClientTickEvents.END_CLIENT_TICK.register { mc -> val (l, p) = held ?: return@register; if (!mc.isGameLoadFinished) return@register; held = null; DevgineerClient.logger.info("[dc] early join: the switch to play waited {} ms for the resource load", (System.nanoTime() - heldAt) / 1_000_000); if (l.isAcceptingMessages) l.handleConfigurationFinished(p) }
    }
    private fun connect(mc: Minecraft, address: String) = runCatching {
        val data = ServerList(mc).apply { load() }.get(address) ?: ServerData(address, address, ServerData.Type.OTHER)
        ConnectScreen.startConnecting(JoinMultiplayerScreen(TitleScreen()), mc, ServerAddress.parseString(address), data, true, null); started = true; DevgineerClient.logger.info("[dc] early join: connecting to {} during the resource load", address)
    }.onFailure { DevgineerClient.logger.warn("[dc] early join failed, quick play will connect after the load", it) }
    @JvmStatic fun hold(listener: ClientConfigurationPacketListenerImpl, packet: ClientboundFinishConfigurationPacket) = if (Minecraft.getInstance().isGameLoadFinished) false else { held = listener to packet; heldAt = System.nanoTime(); true }
    @JvmStatic fun skipQuickPlay() = started && Minecraft.getInstance().gui.screen() !is DisconnectedScreen
}

object F7Control {
    fun install() {
        val dir = Path.of(System.getenv("XDG_RUNTIME_DIR") ?: return, "f7-ctl").also { Files.createDirectories(it) }
        val path = dir.resolve("${ProcessHandle.current().pid()}.sock").also { Files.deleteIfExists(it); it.toFile().deleteOnExit() }
        val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(UnixDomainSocketAddress.of(path))
        Thread.ofPlatform().daemon().name("dc-f7-control").start { while (true) runCatching { server.accept().use { ch -> val r = when (Channels.newInputStream(ch).bufferedReader().readLine()?.trim()) { "state" -> "running"; "quit" -> { mc.execute { mc.stop() }; "ok" }; else -> "?" }; Channels.newOutputStream(ch).write("$r\n".toByteArray()) } } }
    }
}

object FastExit { fun install() = ClientLifecycleEvents.CLIENT_STOPPING.register { if (FastLaunch.fastExit) Thread.getAllStackTraces().keys.filter { it.name == "DTM-ImageLoader" }.forEach(Thread::interrupt) } }
object Edt { fun install() = ClientCommandRegistrationCallback.EVENT.register { d, _ -> d.register(literal("edt").executes { sendCommand("pc #EndDungeonsToxicity"); 1 }) } }

object LaunchTimeline {
    private val startMs = runCatching { val t = Files.readString(Path.of("/proc/self/stat")).let { it.substring(it.lastIndexOf(')') + 2).split(' ')[19].toLong() }; val u = Files.readString(Path.of("/proc/uptime")).substringBefore(' ').toDouble(); System.currentTimeMillis() - (u * 1000).toLong() + t * 10 }.getOrNull() ?: ProcessHandle.current().info().startInstant().map { it.toEpochMilli() }.orElse(ManagementFactory.getRuntimeMXBean().startTime)
    private val marks = LinkedHashMap<String, Long>(); private var written = false; private var overlayWasUp = false; private var joins = 0; private var configs = 0; private var firstJoinAt = 0L
    fun mark(name: String) { if (!written && name !in marks) { marks[name] = System.currentTimeMillis() - startMs; com.engineerclient.visual.PerfMonitor.mark(name) } }
    fun install() {
        marks["jvm-main"] = ManagementFactory.getRuntimeMXBean().startTime - startMs; mark("dc-init")
        ClientLifecycleEvents.CLIENT_STARTED.register { mark("started") }; ScreenEvents.AFTER_INIT.register { _, s, _, _ -> if (s is TitleScreen) mark("title") else if (s is ConnectScreen) mark("connect") }
        ClientLoginConnectionEvents.INIT.register { _, _ -> mark("login") }; ClientConfigurationConnectionEvents.START.register { _, _ -> configs++; mark(if (configs == 1) "config" else "config$configs") }
        ClientPlayConnectionEvents.JOIN.register { _, _, _ -> joins++; mark(if (joins == 1) "join" else "join$joins"); if (joins == 1) firstJoinAt = System.currentTimeMillis() }
        ClientTickEvents.END_CLIENT_TICK.register { c ->
            if (written) return@register; if (c.gui.overlay() != null) overlayWasUp = true else if (overlayWasUp) mark("loaded")
            val inWorld = c.level != null && c.gui.screen() == null; if (inWorld && joins == 1) mark("world"); if (LocationUtils.isInSkyblock) mark("skyblock")
            if (inWorld && "skyblock" in marks) { mark("sb-world"); write() } else if (firstJoinAt != 0L && System.currentTimeMillis() - firstJoinAt > 60_000) write()
        }
        onSend<ServerboundChatCommandPacket> { if (command == "skyblock") mark("/skyblock") }; EventBus.subscribe(this)
    }
    private fun write() {
        written = true; var prev = 0L; val line = marks.entries.joinToString("  ") { (k, v) -> "$k ${v}ms (+${v - prev})".also { prev = v } }; DevgineerClient.logger.info("[dc] launch timeline: {}", line)
        if (FastLaunch.buildChat) runCatching { val b = FabricLoader.getInstance().getModContainer("engineerclient").map { it.metadata.version.friendlyString }.orElse("?"); DevgineerClient.chat("§8[dc] §7build §f$b${marks["sb-world"]?.let { " §8· §7%.1f s to Skyblock".format(it / 1000.0) } ?: ""}") }
        if (FastLaunch.timeline) runCatching { Files.writeString(mc.gameDirectory.toPath().resolve("logs/launch-timeline.log"), "${LocalDateTime.now().withNano(0)}  $line\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND) }
    }
}
