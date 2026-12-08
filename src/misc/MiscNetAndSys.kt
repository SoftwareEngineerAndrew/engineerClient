package com.engineerclient.misc

import com.adm.clickgui.settings.RenderableSetting
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.impl.boss.MelodyMessage
import com.adm.utils.*
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.engineerclient.adr.ADR
import com.engineerclient.devices.Devices
import com.engineerclient.mixin.ChatCopyAccessor
import com.engineerclient.party.PartyChat
import com.engineerclient.practice.SimonSaysSolver
import com.engineerclient.terminals.*
import com.google.gson.*
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal
import net.fabricmc.fabric.api.client.event.lifecycle.v1.*
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.loader.api.FabricLoader
import net.fabricmc.loader.api.metadata.ModOrigin
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.components.ChatComponent
import net.minecraft.client.resources.sounds.*
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.*
import net.minecraft.network.protocol.game.*
import net.minecraft.sounds.*
import net.minecraft.world.entity.*
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.*
import net.minecraft.world.phys.*
import java.net.URI
import java.net.http.*
import java.nio.file.*
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.*

object DiskWrites {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "engineerclient-disk-writes").apply { isDaemon = true } }
    init { Runtime.getRuntime().addShutdownHook(Thread({ executor.shutdown(); executor.awaitTermination(5, TimeUnit.SECONDS) }, "engineerclient-disk-writes-flush")) }
    fun write(task: () -> Unit) { try { executor.execute { run(task) } } catch (_: RejectedExecutionException) { run(task) } }
    fun flush() { try { executor.submit {}.get(5, TimeUnit.SECONDS) } catch (_: RejectedExecutionException) {} catch (t: Throwable) { EngineerClient.logger.warn("[ec] disk write didn't finish", t) } }
    private fun run(task: () -> Unit) { try { task() } catch (t: Throwable) { EngineerClient.logger.warn("[ec] disk write failed", t) } }
}
class LoudSound(event: SoundEvent, pitch: Float, val gain: Float) : SimpleSoundInstance(event.location(), SoundSource.UI, 1f, pitch, SoundInstance.createUnseededRandom(), false, 0, SoundInstance.Attenuation.NONE, 0.0, 0.0, 0.0, true) {
    companion object { fun isLoud(volume: Float) = volume > 1f; fun gain(loud: Float?, scaled: Float) = if (loud != null) scaled * loud else scaled; @JvmStatic fun gain(sound: SoundInstance, scaled: Float) = gain((sound as? LoudSound)?.gain, scaled) }
}
object FreezeReport {
    @Volatile private var lastTick = System.currentTimeMillis(); @Volatile private var idleAt = System.currentTimeMillis()
    @Volatile private var reported = false; @Volatile private var packetReportedFor = -1L
    fun install() {
        ClientTickEvents.END_CLIENT_TICK.register { lastTick = System.currentTimeMillis(); reported = false; if (mc.connection == null) idleAt = lastTick }
        Thread({
            while (true) {
                try { Thread.sleep(1000) } catch (_: InterruptedException) { return@Thread }
                val now = System.currentTimeMillis()
                if (now - lastTick >= 10_000L && !reported) { reported = true; EngineerClient.safely("freeze report") { report("game not ticking", now - lastTick) } }
                val lp = maxOf(ServerUtils.lastPacketAt, idleAt)
                if (now - lp >= 10_000L && now - lastTick < 10_000L && packetReportedFor != lp) { packetReportedFor = lp; EngineerClient.safely("freeze report") { report("no packets", now - lp) } }
            }
        }, "engineerclient-freeze-report").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }
    private fun report(what: String, stalled: Long) {
        val out = StringBuilder("[ec] $what for ${stalled / 1000}s, threads:\n")
        for ((t, stack) in Thread.getAllStackTraces().entries.sortedBy { (t, _) -> if (t.name == "Render thread") 0 else 1 }) {
            if (stack.isEmpty()) continue; out.append('"').append(t.name).append("\" ").append(t.state).append('\n')
            for (f in stack.take(40)) out.append("    at ").append(f).append('\n')
        }
        EngineerClient.logger.warn(out.toString())
    }
}
object UpdateCheck {
    enum class Level { NONE, SOFT, HARD, NOW }
    class Update(val version: String, val note: String, val hard: String, val now: String, val sha256: String, val sha256Dev: String = "") {
        constructor(version: String, note: String, hard: String, now: String) : this(version, note, hard, now, "")
    }
    private const val REPO = "https://github.com/SoftwareEngineerAndrew/engineerClient"
    private val devgineer by lazy { runCatching { Class.forName("com.devgineerclient.DevgineerClient", false, UpdateCheck::class.java.classLoader) }.isSuccess }
    private val mcVer by lazy { FabricLoader.getInstance().getModContainer("minecraft").map { it.metadata.version.friendlyString }.orElse("") }
    private val mine by lazy { FabricLoader.getInstance().getModContainer("engineerclient").map { it.metadata.version.friendlyString }.orElse("") }
    private val jarUrl get() = "$REPO/releases/download/release-$mcVer/EngineerClient-$mcVer${if (devgineer) "-Devgineer" else ""}.jar"
    private val seenFile by lazy { FabricLoader.getInstance().configDir.resolve("engineerclient").resolve("update-seen.txt") }
    @Volatile private var found: Update? = null; @Volatile private var staged: Path? = null; private var toldThisLaunch = false; private var alerted: String? = null
    private val VERSION = Regex("""\d+(\.\d+)*(\+[0-9a-f]{7,40})?"""); private val SHA256 = Regex("[0-9a-f]{64}"); private val CODE = Regex("§.")
    fun compare(a: String, b: String): Int {
        val x = a.substringBefore('+').split('.'); val y = b.substringBefore('+').split('.')
        for (i in 0 until maxOf(x.size, y.size)) { val d = (x.getOrNull(i)?.toIntOrNull() ?: 0).compareTo(y.getOrNull(i)?.toIntOrNull() ?: 0); if (d != 0) return d }
        return 0
    }
    fun level(version: String, u: Update) = when {
        version == u.version -> Level.NONE
        '+' in version && '+' in u.version -> if (compare(version, u.version) <= 0) Level.HARD else Level.NONE
        compare(version, u.version) >= 0 -> Level.NONE
        u.now.isNotEmpty() && compare(version, u.now) < 0 -> Level.NOW
        u.hard.isNotEmpty() && compare(version, u.hard) < 0 -> Level.HARD; else -> Level.SOFT
    }
    fun parse(text: String): Update? = runCatching {
        val o = JsonParser.parseString(text).asJsonObject; fun s(k: String) = o.get(k)?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
        val v = s("version"); val hard = s("hard"); val now = s("now")
        if (!VERSION.matches(v) || (hard.isNotEmpty() && !VERSION.matches(hard)) || (now.isNotEmpty() && !VERSION.matches(now))) return null
        fun sha(k: String) = s(k).lowercase().takeIf { SHA256.matches(it) }.orEmpty()
        Update(v, s("note").replace(CODE, "").take(160), hard, now, sha("sha256"), sha("sha256Dev"))
    }.getOrNull()
    fun install() {
        ClientCommandRegistrationCallback.EVENT.register { d, _ -> for (name in EngineerClient.COMMANDS) d.register(literal(name).then(literal("update").executes { sendLink(); 1 }.then(literal("install").executes { download(); 1 }))) }
        EngineerClient.HELP += "§f /adm update§7 — the link to the newest EngineerClient jar"
        EngineerClient.HELP += "§f /adm update install§7 — downloads it and swaps it in when the game closes"
        if (!VERSION.matches(mine) || mcVer.isEmpty()) return
        ClientPlayConnectionEvents.JOIN.register { _, _, client -> client.execute { EngineerClient.safely("update check") { onJoin() } } }
        Thread.ofVirtual().name("adm-update").start {
            val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(10)).build()
            while (true) {
                runCatching {
                    val res = http.send(HttpRequest.newBuilder(URI.create("$REPO/releases/download/release-$mcVer/update.json")).timeout(Duration.ofSeconds(15)).GET().build(), HttpResponse.BodyHandlers.ofString())
                    if (res.statusCode() == 200) parse(res.body())?.let { u -> found = u; if (level(mine, u) == Level.NOW) mc.execute { EngineerClient.safely("update alert") { if (mc.player != null) alert(u) } } }
                }; Thread.sleep(15 * 60_000L)
            }
        }
    }
    private fun onJoin() {
        val u = found ?: return
        when (level(mine, u)) {
            Level.NONE -> {}
            Level.SOFT -> if (!toldThisLaunch && seen() != u.version) { toldThisLaunch = true; markSeen(u.version); tell(u, "§e") }
            Level.HARD -> if (!toldThisLaunch) { toldThisLaunch = true; tellBlock(u) }
            Level.NOW -> if (alerted != u.version) alert(u) else tell(u, "§c§l")
        }
    }
    private fun alert(u: Update) { if (alerted != u.version) { alerted = u.version; tell(u, "§c§l"); com.adm.utils.alert("§c§lUpdate EngineerClient") } }
    private fun tell(u: Update, colour: String) = EngineerClient.msg(Component.literal("$colour EngineerClient ${u.version} is out §7(you have $mine)$colour" + if (u.note.isNotEmpty()) ": §f${u.note} " else " ").append(link()))
    fun block(mine: String, u: Update) = buildList { add("§c§lEngineerClient is out of date!"); add("§7You have §c$mine§7, the newest is §a${u.version}"); if (u.note.isNotEmpty()) add("§f${u.note}") }
    private const val BAR = "§9§m                                                                              "
    private fun tellBlock(u: Update) {
        val font = mc.font; val w = ChatComponent.getWidth(mc.options.chatWidth().get())
        fun centre(c: Component) = Component.literal(" ".repeat(((w - font.width(c)) / 2 / font.width(" ")).coerceAtLeast(0))).append(c)
        val box = Component.literal(BAR); for (line in block(mine, u)) box.append("\n").append(centre(Component.literal(line)))
        EngineerClient.chat(box.append("\n").append(centre(link())).append("\n").append(Component.literal(BAR)))
    }
    private fun link() = Component.literal("§b§n[Download]").withStyle { it.withClickEvent(ClickEvent.OpenUrl(URI.create(jarUrl))).withHoverEvent(HoverEvent.ShowText(Component.literal("§7$jarUrl"))) }
    private fun sendLink() {
        val u = found; val state = when { !VERSION.matches(mine) -> "§7(a dev build: it updates itself)"; u == null -> "§7(you have $mine)"; level(mine, u) == Level.NONE -> "§a(you have the newest, $mine)"; else -> "§e(${u.version} is out, you have $mine)" }
        EngineerClient.msg(Component.literal("§7EngineerClient jar: ").append(link()).append(Component.literal(" $state"))); EngineerClient.msg(Component.literal("§8 $jarUrl"))
    }
    private fun download() {
        val u = found; val jar = FabricLoader.getInstance().getModContainer("engineerclient").map { it.origin }.orElse(null)?.takeIf { it.kind == ModOrigin.Kind.PATH }?.paths?.singleOrNull()?.takeIf { it.toString().endsWith(".jar") }
        when {
            !VERSION.matches(mine) || jar == null -> return EngineerClient.msg("§7A dev build updates itself."); u == null -> return EngineerClient.msg("§7No update info yet; try again in a moment.")
            level(mine, u) == Level.NONE -> return EngineerClient.msg("§aYou have the newest, $mine.")
            (if (devgineer) u.sha256Dev else u.sha256).isEmpty() -> return EngineerClient.msg("§cThis release has no checksum; download it by hand: ").also { sendLink() }
            staged != null -> return EngineerClient.msg("§a${u.version} is ready and goes in when the game closes.")
        }
        val up = u ?: return; val cur = jar ?: return; EngineerClient.msg("§7Downloading EngineerClient ${up.version}...")
        Thread.ofVirtual().name("adm-update-download").start {
            val res = runCatching {
                val r = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(10)).build().send(HttpRequest.newBuilder(URI.create(jarUrl)).timeout(Duration.ofMinutes(2)).GET().build(), HttpResponse.BodyHandlers.ofByteArray())
                check(r.statusCode() == 200) { "HTTP ${r.statusCode()}" }; val bytes = r.body()
                check(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) } == if (devgineer) up.sha256Dev else up.sha256) { "checksum does not match" }
                val dir = FabricLoader.getInstance().configDir.resolve("engineerclient"); Files.createDirectories(dir); dir.resolve("update.jar").also { Files.write(it, bytes) }
            }
            mc.execute { res.onSuccess { f -> if (staged == null) Runtime.getRuntime().addShutdownHook(Thread({ swap(cur) }, "adm-update-swap")); staged = f; EngineerClient.msg("§aEngineerClient ${up.version} downloaded; it goes in when the game closes.") }.onFailure { EngineerClient.msg("§cUpdate failed: ${it.message}") } }
        }
    }
    private fun swap(current: Path) {
        val file = staged ?: return
        try { Files.move(file, current, StandardCopyOption.REPLACE_EXISTING) } catch (_: Exception) {
            if (!System.getProperty("os.name").startsWith("Windows")) return; fun q(p: Path) = "'" + p.toString().replace("'", "''") + "'"
            runCatching { ProcessBuilder("powershell", "-NoProfile", "-WindowStyle", "Hidden", "-Command", "Wait-Process -Id ${ProcessHandle.current().pid()} -ErrorAction SilentlyContinue; Start-Sleep -Milliseconds 500; Move-Item -Force -LiteralPath ${q(file)} -Destination ${q(current)}").start() }
        }
    }
    private fun seen() = runCatching { Files.readString(seenFile).trim() }.getOrNull()
    private fun markSeen(v: String) { runCatching { Files.createDirectories(seenFile.parent); Files.writeString(seenFile, v) } }
}
object Witherborn {
    private val minions: MutableSet<Int> = ConcurrentHashMap.newKeySet(); private val seen: MutableSet<Int> = ConcurrentHashMap.newKeySet(); @Volatile private var playerCoords = DoubleArray(0)
    private fun refreshPlayers() { val players = mc.level?.players(); if (players.isNullOrEmpty()) { if (playerCoords.isNotEmpty()) playerCoords = DoubleArray(0); return }; val coords = DoubleArray(players.size * 3); for (i in players.indices) { val p = players[i]; val o = i * 3; coords[o] = p.x; coords[o + 1] = p.y; coords[o + 2] = p.z }; playerCoords = coords }
    fun register() { onReceive<ClientboundAddEntityPacket>(priority = Int.MAX_VALUE) { if (type == EntityTypes.WITHER) onSpawn(id, x, y, z) }; on<TickEvent.End> { refreshPlayers() }; on<EntityEvent.Add> { if (entity is Player) refreshPlayers() }; on<LevelEvent.Load> { minions.clear(); seen.clear(); playerCoords = DoubleArray(0) }; EventBus.subscribe(this) }
    @JvmStatic fun onSpawn(id: Int, x: Double, y: Double, z: Double): Boolean {
        if (id in seen) return id in minions; val coords = playerCoords; if (coords.isEmpty()) return false; var near = false; var i = 0
        while (i < coords.size) { val dx = coords[i] - x; val dy = coords[i + 1] - y; val dz = coords[i + 2] - z; if (dx * dx + dy * dy + dz * dz <= 20.25) { near = true; break }; i += 3 }
        if (near) minions += id; seen += id; return near
    }
    @JvmStatic fun isMinion(e: Entity) = e.id in minions || (e is WitherBoss && e.scale < 0.9f)
    @JvmStatic fun isBoss(e: Entity?) = e is WitherBoss && !isMinion(e)
    fun soundFromMinion(x: Double, y: Double, z: Double) = mc.level?.let { l -> minions.any { l.getEntity(it)?.let { e -> e.distanceToSqr(x, y, z) <= 4.0 } == true } } == true
}
object MelodyChat {
    private val chatRows = BooleanSetting("Chat Melody", true, desc = "Teammates who only post melody in party chat get a row too.")
    private val compactChat = BooleanSetting("Compact Melody Chat", false, desc = "Keeps only each teammate's latest melody line in chat.")
    class Heard(val percent: Int, val at: Long)
    private val PARTY = Regex("""^Party > (?:\[[^]]*] )?(\w{1,16}): (.*)$"""); private val PERCENT = Regex("""(?i)melody\D*?(\d{1,3})%""")
    private val ROWS = Regex("""(?i)melody.*?\b([0-3])/3\b"""); private val DONE = Regex("""(?i)\b(done|completed?|finished)\b"""); private val TERMINAL = Regex("""^(\w{1,16}) activated a terminal! \(\d+/\d+\)$""")
    private val chat = ConcurrentHashMap<String, Heard>(); private val called = ConcurrentHashMap.newKeySet<String>(); private val going = ConcurrentHashMap.newKeySet<String>(); private val lastLine = HashMap<String, String>()
    @Volatile var section = 0; private set; private var p3 = false
    internal fun heard(): Map<String, Heard> = chat; internal fun called(): Set<String> = called; internal fun going(): Set<String> = going
    private fun clear() { chat.clear(); called.clear(); going.clear(); MelodyMessage.chatDone() }
    private fun onChat(message: String) {
        if (!p3 || (!message.startsWith("Party > ") && !message.endsWith(")"))) return
        TERMINAL.matchEntire(message)?.let { val n = it.groupValues[1]; chat.keys.removeIf { k -> k.equals(n, true) }; called.removeIf { k -> k.equals(n, true) }; going.removeIf { k -> k.equals(n, true) }; MelodyMessage.chatDone(n); return }
        val party = PARTY.matchEntire(message) ?: return; val sender = party.groupValues[1]; if (sender.equals(mc.user.name, true)) return; val said = party.groupValues[2]
        val pct = PERCENT.find(said)?.groupValues?.get(1)?.toIntOrNull()?.coerceAtMost(100) ?: ROWS.find(said)?.groupValues?.get(1)?.toIntOrNull()?.let { (it * 100 + 1) / 3 }
        val over = (pct != null && pct >= 100) || DONE.containsMatchIn(said); if (said.contains("melody", true)) { if (over) called -= sender else called += sender }
        if (pct == null) return; if (over) going -= sender else going += sender
        val heard = Heard(maxOf(pct, chat[sender]?.percent ?: 0), System.nanoTime()); chat[sender] = heard
        if (chatRows.value) MelodyMessage.chatProgress(sender, heard.percent)
        if (compactChat.value && MelodyMessage.enabled) lastLine.put(sender, message)?.let { t -> val c = mc.gui.hud.chat as ChatCopyAccessor; val all = c.`ec$messages`(); for (i in 0 until minOf(100, all.size)) { val old = all[i]; if (ChatFormatting.stripFormatting(old.content().string) == t) { all.removeAt(i); c.`ec$lines`().removeIf { it.parent() === old }; break } } }
    }
    fun install() {
        MelodyMessage.registerSetting(chatRows); MelodyMessage.registerSetting(compactChat); on<MessageEvent.Chat> { EngineerClient.safely("chat melody") { onChat(message) } }
        on<TickEvent.End> { EngineerClient.safely("chat melody section") { p3 = DungeonUtils.inBoss && DungeonUtils.getF7Phase() == M7Phases.P3; val sec = if (p3) P3Terminals.liveSection() else 0; if (sec != section) { section = sec; clear() } } }
        on<LevelEvent.Load> { chat.clear(); called.clear(); going.clear(); lastLine.clear(); section = 0; p3 = false }
        SubscribeWhile.add(this, { clear(); lastLine.clear(); section = 0; p3 = false }) { (MelodyMessage.enabled && (chatRows.value || compactChat.value)) || (TerminalSection.progressOn && TerminalSection.progressChatMelody) || TerminalSection.stackAlertOn }
    }
}
object SimonSaysAlerts {
    private const val STAGES = SimonSaysSolver.MAX_ROUNDS
    private val lamps = (120..123).flatMap { y -> (92..95).map { z -> BlockPos(111, y, z) } }.toTypedArray(); private val buttons = Array(lamps.size) { lamps[it].west() }
    private val deviceRegex = Regex("""^\w{1,16} (?:activated|completed) a device! \(\d/\d\)$"""); private val shown = HashSet<BlockPos>()
    private val runTick = Runnable { EngineerClient.safely("ss alerts") { tick() } }
    private var roundLength = 0; private var pendingStage = 0; private var goneTicks = 0; private var running = false; private var wasBroken = false; private var lineTicks = -1
    private fun active() = Devices.simonSaysOn && DungeonUtils.getF7Phase() == M7Phases.P3
    fun reset() { shown.clear(); roundLength = 0; pendingStage = 0; goneTicks = 0; running = false; wasBroken = false; lineTicks = -1 }
    private fun stageDone(stage: Int) { if (Devices.stageMessages) { val t = "SS $stage/$STAGES"; if (Devices.stageTarget == Devices.Target.PARTY) PartyChat.say(t) else modMessage(t) } }
    private fun cleared() = mc.level?.let { l -> lamps.none { l.getBlockState(it).block == Blocks.SEA_LANTERN } && buttons.all { l.getBlockState(it).isAir } } == true
    private fun deviceDone() { if (active() && running) { val last = maxOf(pendingStage, roundLength); if (last > 0) stageDone(last); reset() } }
    private fun tick() {
        if (!active()) return; val level = mc.level ?: return; if (lineTicks >= 0) { if (cleared()) return deviceDone(); lineTicks-- }
        var lit = false; for (l in lamps) if (level.getBlockState(l).block == Blocks.SEA_LANTERN) { lit = true; shown.add(l) }
        if (lit) { if (pendingStage > 0) stageDone(pendingStage); pendingStage = 0; goneTicks = 0; if (!running) { if (wasBroken && Devices.restartMessage) PartyChat.say("SS Started Again!"); wasBroken = false; running = true }; return }
        if (!running) return
        if (buttons.any { level.getBlockState(it).block is ButtonBlock }) { if (shown.isNotEmpty()) roundLength = shown.size.coerceAtMost(STAGES); shown.clear(); goneTicks = 0; return }
        if (!buttons.all { level.getBlockState(it).isAir }) return; if (roundLength > 0) pendingStage = roundLength; roundLength = 0; if (++goneTicks < 12) return
        running = false; wasBroken = true; pendingStage = 0; shown.clear()
        if (Devices.breakAlert) { if (Devices.breakParty) PartyChat.say("SS Broke!"); if (Devices.breakTitle) setTitle("§c§l§nSS BROKE!"); if (Devices.breakSound) playSoundAtPlayer(SoundEvents.ANVIL_LAND, 5f, 0f) }
    }
    fun install() {
        on<LevelEvent.Load> { mc.execute { reset() } }; on<TickEvent.Server> { if (active()) mc.execute(runTick) }
        on<MessageEvent.Chat> { if (deviceRegex.matches(message)) mc.execute { EngineerClient.safely("ss alerts device") { if (active() && running) { lineTicks = 2; if (cleared()) deviceDone() } } } }
    }
}
object I4Complete {
    private val STAND_BOX = AABB(62.5, 124.5, 33.5, 64.5, 127.5, 35.5); private val SS_SPOT = Vec3(110.0, 121.0, 93.5)
    private val CONTROL_CODES = Regex("§."); private val DEVICE_LINE = Regex("^(.{1,16}) completed a device! \\(\\d/\\d\\)$")
    private var tagWasActive: Boolean? = null; private var shown = false; private var ssShown = false
    fun register() = SubscribeWhile.add(this, ::reset) { RandomStuff.enabled }
    private fun reset() { tagWasActive = null; shown = false; ssShown = false }
    private fun inP3() = RandomStuff.enabled && DungeonUtils.getF7Phase() == M7Phases.P3
    internal fun onPlate() = mc.player?.boundingBox?.let { b -> b.maxX > 63 && b.minX < 64 && b.maxZ > 35 && b.minZ < 36 && b.minY >= 126.99 && b.minY < 127.25 } == true
    private fun done() { if (!shown && RandomStuff.enabled && onPlate()) { shown = true; mc.execute { alert("§a§li4 Complete!", true) } } }
    init {
        on<LevelEvent.Load> { reset() }
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) {
            if (overlay) return@onReceive; val msg = it.chatText; if (msg == "[BOSS] Goldor: Who dares trespass into my domain?") { reset(); return@onReceive }
            if (!msg.contains(" completed a device! (")) return@onReceive; val m = DEVICE_LINE.matchEntire(msg) ?: return@onReceive; if (m.groupValues[1] != mc.player?.gameProfile?.name) return@onReceive
            done(); mc.execute { if (!ssShown && inP3() && (mc.player?.position()?.distanceToSqr(SS_SPOT) ?: 99.0) <= 25.0) { ssShown = true; alert("§a§lSS Complete!", true) } }
        }
        on<TickEvent.End> {
            if (!inP3()) { tagWasActive = null; return@on }
            val active = mc.level?.getEntitiesOfClass(ArmorStand::class.java, STAND_BOX) { it.hasCustomName() }?.any { it.customName?.string?.replace(CONTROL_CODES, "") == "Active" } == true
            val was = tagWasActive; tagWasActive = active; if (active && was == false) done()
        }
    }
}
