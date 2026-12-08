package com.devgineerclient.recorder
import com.devgineerclient.DevgineerClient
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.*
import com.adm.utils.skyblock.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.mojang.blaze3d.platform.InputConstants
import com.mojang.brigadier.arguments.StringArgumentType
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.*
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.SharedConstants
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.network.*
import net.minecraft.network.chat.*
import net.minecraft.network.protocol.*
import net.minecraft.network.protocol.game.*
import java.nio.file.Files
import java.util.concurrent.*
import java.util.concurrent.atomic.*
data class RecConfig(
    val hidePrivate: Boolean = true, val typedChat: Boolean = false, val compactEntities: Boolean = false,
    val minFreeGb: Double = 10.0, val maxFolderGb: Double = 0.0, val deleteOldest: Boolean = false,
)
class Sized(val est: Int, private val build: () -> String) : () -> String { override fun invoke() = build() }
object Rec {
    @Volatile var tick = 0; @Volatile var serverTicks = 0; @Volatile var config = RecConfig()
    @Volatile var settingsSource: (() -> Map<String, String>)? = null; @Volatile var gameThread: Thread? = null; private set
    @Volatile var keyframeId = 0L; @Volatile var chatChannel = "all"
    private val current = AtomicReference<RecorderSession?>(); private val seq = AtomicLong()
    val session: RecorderSession? get() = current.get(); val active: Boolean get() = current.get()?.running == true
    private val EVENT_KINDS = setOf("world", "end", "death", "revive", "leap", "settings"); private val UNTHROTTLED = setOf("confirm", "part", "enable")
    private val contributors = CopyOnWriteArrayList<Pair<String, (String) -> Unit>>(); private val pendingKeyframe = AtomicReference<String?>()
    private var lastKeyframeMs = 0L; private var lastSettings: Map<String, String>? = null; private val changedMap = ConcurrentHashMap<String, String>()
    fun nextSeq(): Long = seq.incrementAndGet(); internal fun nextSeqPeek(): Long = seq.get()
    fun nowNs(): Long = current.get()?.let { System.nanoTime() - it.startNs } ?: 0L
    fun envelope(kind: String, seq: Long = nextSeq()) = RecorderFiles.envelope(kind, seq, tick, serverTicks, System.currentTimeMillis(), nowNs())
    fun emit(kind: String, body: String) {
        val s = current.get()?.takeIf { it.running } ?: return; val sq = nextSeq(); val ms = System.currentTimeMillis()
        s.line(sq, kind, ms, close(RecorderFiles.envelope(kind, sq, tick, serverTicks, ms, System.nanoTime() - s.startNs), body))
        if (kind in EVENT_KINDS) index("events", "\"of\":$sq,\"kind\":${RecorderFiles.q(kind)}${if (body.isBlank()) "" else ",$body"}")
        else if (kind == "espawn" && body.contains("\"at\":\"load\"")) index("entities", "\"of\":$sq,$body")
    }
    fun emitLazy(kind: String, est: Int, typeTag: String, build: () -> String) {
        val s = current.get()?.takeIf { it.running } ?: return; val sq = nextSeq(); val ms = System.currentTimeMillis()
        val env = RecorderFiles.envelope(kind, sq, tick, serverTicks, ms, System.nanoTime() - s.startNs); s.lazyLine(sq, est, typeTag, ms) { close(env, build()) }
    }
    fun emitLine(seq: Long, est: Int, typeTag: String, ms: Long, build: () -> String) { current.get()?.takeIf { it.running }?.lazyLine(seq, est, typeTag, ms, build) }
    fun raw(seq: Long, dir: Int, phase: Int, bytes: ByteArray?, withheld: String?) { current.get()?.takeIf { it.running }?.raw(seq, dir, phase, bytes, withheld != null, bytes?.size ?: 0) }
    fun index(kind: String, json: String) { val s = current.get()?.takeIf { it.running } ?: return; val sq = nextSeq(); s.index(sq, kind.lowercase().replace(Regex("[^a-z0-9_]"), "").ifEmpty { "events" }, close(envelope(kind, sq), RecorderFiles.members(json))) }
    fun emitError(where: String, t: Throwable) = emit("error", "\"p\":${RecorderFiles.q(where)},\"err\":${RecorderFiles.q(t.toString())}")
    internal inline fun guard(where: String, block: () -> Unit) { try { block() } catch (t: Throwable) { DevgineerClient.logger.error("[dc] recorder $where failed", t); emitError(where, t) } }
    fun onKeyframe(name: String, fn: (reason: String) -> Unit) { contributors.removeIf { it.first == name }; contributors += name to fn }
    fun requestKeyframe(reason: String) { if (current.get() != null) pendingKeyframe.getAndUpdate { cur -> if (cur == null || (cur !in UNTHROTTLED && reason in UNTHROTTLED)) reason else cur } }
    private val PRIVATE_CHAT = Regex("""^(?:(?:From|To) (?:\[[^\]]+] )?\w{1,16}: |(?:Guild|Officer|Co-op|Friend) > |\w{1,16} whispers to you: |You whisper to \w{1,16}: )""")
    private val COLOR = Regex("§."); private val PRIVATE_CMDS = setOf("msg", "w", "whisper", "tell", "message", "pm", "r", "reply", "teammsg", "tm", "gc", "gchat", "guildchat", "oc", "ochat", "officerchat", "cc", "coopchat")
    private val PRIVATE_SUBS = setOf("chat", "c", "officerchat", "oc", "officer", "o"); private val PRIVATE_CHANS = setOf("g", "guild", "o", "officer", "coop", "co-op", "cc")
    fun privateText(plain: String) = config.hidePrivate && PRIVATE_CHAT.containsMatchIn(COLOR.replace(plain, ""))
    fun privateType(b: ChatType.Bound) = config.hidePrivate && runCatching { b.chatType().unwrapKey().map { it == ChatType.MSG_COMMAND_INCOMING || it == ChatType.MSG_COMMAND_OUTGOING || it == ChatType.TEAM_MSG_COMMAND_INCOMING || it == ChatType.TEAM_MSG_COMMAND_OUTGOING }.orElse(false) }.getOrDefault(false)
    val typedChat get() = config.typedChat
    fun privateCommand(cmd: String) = cmd.trim().removePrefix("/").split(' ', limit = 3).let { w -> w[0].lowercase().let { r -> r in PRIVATE_CMDS || ((r == "g" || r == "guild") && w.getOrNull(1)?.lowercase() in PRIVATE_SUBS) } }
    fun noteCommand(cmd: String) { cmd.trim().removePrefix("/").split(' ').let { if (it[0].equals("chat", true)) chatChannel = it.getOrNull(1)?.lowercase()?.ifEmpty { null } ?: "all" } }
    fun privateOutbound(text: String, command: Boolean) = config.hidePrivate && (if (command) privateCommand(text) else chatChannel in PRIVATE_CHANS)
    fun typedAllowed(text: String, command: Boolean) = typedChat && !privateOutbound(text, command)
    fun changed(key: String, value: String) = changedMap.put(key, value) != value; internal fun clearChanged() = changedMap.clear()
    fun mark(note: String?) {
        val s = current.get()?.takeIf { it.running } ?: return; val sq = nextSeq(); val ms = System.currentTimeMillis()
        s.line(sq, "mark", ms, "${RecorderFiles.envelope("mark", sq, tick, serverTicks, ms, System.nanoTime() - s.startNs)},\"note\":${RecorderFiles.q(note)}}")
        s.addMark(sq, ms, note); index("events", "\"of\":$sq,\"kind\":\"mark\",\"note\":${RecorderFiles.q(note)}"); requestKeyframe("mark")
    }
    fun begin(s: RecorderSession) { current.getAndSet(s)?.takeIf { it !== s }?.close(); pendingKeyframe.set(null); lastKeyframeMs = 0L; lastSettings = null; changedMap.clear(); PacketFate.setActive(true) }
    fun end() = current.getAndSet(null).also { PacketFate.setActive(false) }
    fun end(expected: RecorderSession) = current.compareAndSet(expected, null).also { if (it) PacketFate.setActive(false) }
    fun onTickEnd() {
        gameThread = Thread.currentThread(); val s = current.get()?.takeIf { it.running } ?: return
        settingsSource?.let { src -> val now = runCatching { src() }.getOrNull() ?: return@let; val before = lastSettings; lastSettings = now; if (before != null && before != now) { val changed = now.filter { (k, v) -> before[k] != v }.entries.joinToString(",") { "${RecorderFiles.q(it.key)}:${RecorderFiles.q(it.value)}" }; if (changed.isNotEmpty()) emit("settings", "\"changed\":{$changed}") } }
        val reason = pendingKeyframe.get() ?: return; val nowMs = System.currentTimeMillis()
        if ((reason !in UNTHROTTLED && nowMs - lastKeyframeMs < 10_000) || !pendingKeyframe.compareAndSet(reason, null)) return
        lastKeyframeMs = nowMs; val id = ++keyframeId; val sq = nextSeq()
        s.line(sq, "keyframe", nowMs, "${RecorderFiles.envelope("keyframe", sq, tick, serverTicks, nowMs, System.nanoTime() - s.startNs)},\"kf\":$id,\"reason\":${RecorderFiles.q(reason)}}", kf = id)
        for ((name, fn) in contributors) try { fn(reason) } catch (t: Throwable) { DevgineerClient.logger.error("[dc] recorder keyframe '$name' failed", t); emitError("keyframe:$name", t) }
    }
    private fun close(env: String, body: String) = if (body.isBlank()) "$env}" else "$env,$body}"
}
object RecorderLifecycle {
    private val lock = Any(); @Volatile private var owner: PacketListener? = null
    @Volatile private var confirmed = false; @Volatile private var startedTick = 0; @Volatile private var lastRespawnTick = -1; @Volatile private var confirmedTick = 0
    private const val GIVE_UP_TICKS = 20 * 60; private const val SETTLE_TICKS = 200
    fun beginWorld(via: String, owner: PacketListener?, selfId: Int): RecorderSession? = synchronized(lock) {
        if (!DungeonRecorder.enabled) return null; endLocked("replaced"); DungeonRecorder.pushConfig()
        val onGame = runCatching { DevgineerClient.mc.isSameThread }.getOrDefault(false); val base = baseMeta(via, selfId)
        val s = RecorderSession(DungeonRecorder.dir, if (onGame) "$base,${gameMeta()}" else base)
        this.owner = owner; confirmed = false; startedTick = Rec.tick; Rec.begin(s); WireTap.replay(s)
        if (!onGame) DevgineerClient.mc.execute { DevgineerClient.safely("recorder meta") { val more = gameMeta(); s.metaBody = "$base,$more"; if (Rec.session === s) Rec.emit("meta2", more) } }; s
    }
    fun endWorld(why: String) = synchronized(lock) { endLocked(why) }
    private fun endLocked(why: String) { val s = Rec.session ?: return; if (confirmed && s.running) Rec.emit("end", "\"why\":${RecorderFiles.q(why)}"); if (!Rec.end(s)) return; owner = null; if (!confirmed) s.abandon() else s.close(); confirmed = false }
    fun onJoin() { if (Rec.session == null && DungeonRecorder.enabled) { WireTap.adoptCurrent(); if (beginWorld("join", DevgineerClient.mc.connection, PacketDecode.selfId) != null) Rec.requestKeyframe("join") } }
    fun onDisconnect(listener: ClientPacketListener) = synchronized(lock) { if (owner == null || owner === listener) endLocked("disconnect") }
    fun onEnable() { if (DevgineerClient.mc.level != null && Rec.session == null) { WireTap.adoptCurrent(); if (beginWorld("enable", DevgineerClient.mc.connection, DevgineerClient.mc.player?.id ?: PacketDecode.selfId) != null) Rec.requestKeyframe("enable") } }
    fun onDisable() { endWorld("disabled"); WireTap.reset() }; fun onRespawn() { lastRespawnTick = Rec.tick }; fun onExit() = endWorld("exit")
    fun onTick() {
        val s = Rec.session ?: return
        if (confirmed) { if (lastRespawnTick > confirmedTick && Rec.tick - lastRespawnTick > SETTLE_TICKS && DungeonRecorder.knownUnwanted()) synchronized(lock) { if (Rec.session === s && confirmed) endLocked("left") }; return }
        if (DungeonRecorder.wanted()) { synchronized(lock) { if (Rec.session !== s) return; confirmed = true; confirmedTick = Rec.tick; s.confirm(DungeonRecorder.label()) }; Rec.requestKeyframe("confirm"); return }
        val age = Rec.tick - startedTick; if (age > GIVE_UP_TICKS || (age > SETTLE_TICKS && DungeonRecorder.knownUnwanted())) synchronized(lock) { if (Rec.session === s && !confirmed) endLocked("unwanted") }
    }
    private fun version(id: String) = FabricLoader.getInstance().getModContainer(id).map { it.metadata.version.friendlyString }.orElse(null) ?: "?"
    private fun baseMeta(via: String, selfId: Int) = runCatching { DevgineerClient.mc.user }.getOrNull().let { u ->
        J(256).s("via", via).s("mod", version("devgineerclient")).s("odin", version("odin")).s("fabricApi", version("fabric-api")).s("mc", runCatching { SharedConstants.getCurrentVersion().name() }.getOrDefault("?")).s("self", u?.name).s("uuid", u?.profileId?.toString()).n("selfId", selfId).toString()
    }
    private fun gameMeta() = "\"server\":${RecorderFiles.q(DevgineerClient.mc.currentServer?.ip)},\"settings\":${DungeonRecorder.settingsJson()},\"filters\":${DungeonRecorder.filtersJson()}"
}
object DungeonRecorder : Module(
    name = "Dungeon Recorder", key = null, category = Category.custom("Devgineer Client", 860, 10),
    description = "Records everything in a dungeon, losslessly - every packet both ways, the world, every entity, your input and state, screens and HUD, Odin's state - as context for building mods. Saved to devgineerclient-recordings/ in the game folder.",
) {
    internal enum class Where(private val label: String) { DUNGEONS("Dungeons"), DUNGEONS_AND_HUB("Dungeons + Hub"), EVERYWHERE("Everywhere"); override fun toString() = label }
    private val where by SelectorSetting("Where", Where.DUNGEONS, desc = "When to record: in dungeons only, also in the Dungeon Hub (party finder, queueing), or always.")
    private val inbound by BooleanSetting("Server Packets", true, desc = "Every packet the server sends.")
    private val outbound by BooleanSetting("Your Packets", true, desc = "Every packet you send (movement, clicks, container clicks, item use).")
    private val movement by BooleanSetting("Entity Movement", true, desc = "Other entities' movement and head turns (the bulk of the packets).")
    private val effects by BooleanSetting("Particles And Sounds", true, desc = "Particle and sound packets.")
    private val playedSounds by BooleanSetting("Played Sounds", true, desc = "Every sound the game played or tried to (the server's, the client's own and mods'): the file it resolved to, volume, and whether it started; and every stop.")
    private val spawnedParticles by BooleanSetting("Spawned Particles", true, desc = "Every particle requested from the world and every particle that actually spawned (client-made ones included), once per tick.")
    private val chunks by BooleanSetting("Chunk Data", true, desc = "Every block, block entity, biome, heightmap and light of each loaded chunk.")
    private val state by BooleanSetting("Client State", true, desc = "Your own state every tick at full precision, your inventory, effects and cooldowns.")
    private val perFrameCamera by BooleanSetting("Per-Frame Camera", true, desc = "The camera in every rendered frame (partial tick, look, position, FOV), so what was on screen can be rebuilt exactly.")
    private val typedChat by BooleanSetting("Typed Chat", false, desc = "What you type in chat, commands, signs, anvils and books. Off: only that something was sent.")
    private val hidePrivate by BooleanSetting("Hide Private Chats", true, desc = "Leaves private messages, guild, officer and co-op chat and friend notices out, those you send included (even with Typed Chat on).")
    internal val inputOn by BooleanSetting("Input", true, desc = "Every key, mouse button, scroll and look turn, the actions they start, what Odin cancelled, what the crosshair is on and what each interaction returned.")
    internal val cursorMovesOn by BooleanSetting("Cursor Moves", true, desc = "Every cursor move, with its time in the tick (the largest part of the input lines).")
    private val cookiePayloads by BooleanSetting("Cookie Payloads", false, desc = "Include server cookie bytes (may hold session tokens); off writes length and hash only")
    private val minFreeGb by NumberSetting("Min Free Disk GB", 10.0, 0.0..500.0, 1.0, desc = "Stops the recording (saying so in the file) when the disk has less free space than this.")
    private val maxFolderGb by NumberSetting("Max Recordings Folder GB", 0.0, 0.0..2000.0, 10.0, desc = "0 = no limit. Stops the recording when the recordings folder grows past this.")
    private val deleteOldest by BooleanSetting("Delete Oldest When Full", false, desc = "At the folder limit, deletes the oldest finished recordings instead of stopping. Never the one being written.")
    internal val entityTicks by BooleanSetting("Entity Ticks", true, desc = "Every entity's position, rotation, motion and health each tick it changes, and each move the client applies.")
    internal val renderedEntities by BooleanSetting("Rendered Entities", true, desc = "Which entities were drawn each tick, with their name tags and outlines.")
    private val compactEntities by BooleanSetting("Compact Entity Rows", false, desc = "Writes the per-tick entity rows to a separate xz file per part (smaller, slower to read).")
    private val rawPackets by BooleanSetting("Raw Packets", true, desc = "Also keeps every packet's exact bytes as they crossed the wire, both ways, in a sidecar file (the ground truth behind each line).")
    internal val odinInternals by BooleanSetting("Odin Internals", true, desc = "Odin's private solver/tracker state via reflection (version-fragile, read-only).")
    private val thumbs by BooleanSetting("Frame Thumbnails", false, desc = "Small JPEGs of the screen as you saw it (what other mods draw: HUDs, waypoints, custom GUIs). They show private chat too and cannot be redacted; none are taken while you type (unless Typed Chat is on). Adds 100-400 MB an hour and a little frame time.")
    private val thumbFps by NumberSetting("Thumbnail FPS", 1.0, 0.5..4.0, 0.5, desc = "Frame thumbnails a second (plus one on each screen open and title).")
    private val bookmark by KeybindSetting("Bookmark", InputConstants.UNKNOWN, "Marks this moment in the recording (also /dcrec mark [note]).").onPress { DevgineerClient.safely("recorder bookmark") { Rec.mark(null) } }
    private val openFolder by ActionSetting("Open Folder", desc = "Opens the folder the recordings are saved in.") { DevgineerClient.safely("recorder folder") { Files.createDirectories(dir); com.mojang.blaze3d.Blaze3D.openPath(dir) } }
    private const val FOLDER = "devgineerclient-recordings"; internal val dir get() = DevgineerClient.mc.gameDirectory.toPath().resolve(FOLDER)
    private val MOVEMENT = setOf("minecraft:move_entity_pos", "minecraft:move_entity_pos_rot", "minecraft:move_entity_rot", "minecraft:rotate_head", "minecraft:set_entity_motion", "minecraft:entity_position_sync", "minecraft:teleport_entity")
    private val EFFECTS = setOf("minecraft:level_particles", "minecraft:sound", "minecraft:sound_entity")
    init {
        on<LevelEvent.Load> { DevgineerClient.safely("recorder world") { RecorderLifecycle.onJoin() } }
        ClientPlayConnectionEvents.DISCONNECT.register { h, _ -> DevgineerClient.safely("recorder world end") { RecorderLifecycle.onDisconnect(h) } }
        on<TickEvent.End> { DevgineerClient.safely("recorder tick") { Rec.tick++; pushConfig(); Rec.onTickEnd(); RecorderLifecycle.onTick(); PlayerState.tick() } }
        listOf("world capture" to WorldCapture::install, "entities" to EntityCapture::install, "packet fate" to PacketFate::install,
            "input" to InputCapture::install, "player" to PlayerState::install, "frames" to FrameCapture::install, "env" to EnvOptions::install,
            "screens" to ScreenCapture::install, "hud" to HudCapture::install, "effects" to EffectsCapture::install, "odin state" to OdinState::install,
            "odin events" to OdinEvents::install, "odin internals" to OdinInternals::install, "thumbs" to ThumbCapture::install
        ).forEach { (name, fn) -> DevgineerClient.safely("recorder $name", fn) }
        Thread({ DevgineerClient.safely("recorder recovery") { RecorderFiles.recover(FabricLoader.getInstance().gameDir.resolve(FOLDER)).forEach { DevgineerClient.logger.info("[dc] recorder: $it") } } }, "dc-recorder-recover").start()
        ClientLifecycleEvents.CLIENT_STOPPING.register { DevgineerClient.safely("recorder exit") { RecorderLifecycle.onExit() }; RecorderSession.shutdownAll(3000) }
        ClientCommandRegistrationCallback.EVENT.register { d, _ -> d.register(literal("dcrec").then(literal("mark").executes { c -> markCmd(c.source, null); 1 }.then(argument("note", StringArgumentType.greedyString()).executes { c -> markCmd(c.source, StringArgumentType.getString(c, "note")); 1 }))) }
        onSend<Packet<*>>(priority = Int.MIN_VALUE) { ev ->
            if (Rec.active && outbound) DevgineerClient.safely("recorder out") {
                if (runCatching { type().flow() }.getOrNull() != PacketFlow.CLIENTBOUND) packetLine("out", PacketJson.type(this), this, outBody(this), ",\"ph\":\"${WireTap.phase()}\",\"cancelled\":${ev.isCancelled}")
            }
        }
    }
    internal fun outBody(p: Packet<*>): () -> String = WireTap.typedRedaction(p)?.let { r -> { r } } ?: PacketJson.capture(p)
    private fun markCmd(src: net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource, note: String?) {
        if (!Rec.active) { src.sendFeedback(Component.literal("${DevgineerClient.PREFIX}§7Dungeon Recorder is not recording.")); return }
        DevgineerClient.safely("recorder bookmark") { Rec.mark(note) }; src.sendFeedback(Component.literal("${DevgineerClient.PREFIX}§7recording marked" + (note?.let { ": §f$it" } ?: ".")))
    }
    fun tap(conn: Connection, packet: Packet<*>) { if (!enabled) { WireTap.clearPending(); return }; DevgineerClient.safely("recorder tap") { WireTap.tap(conn, packet); PacketFate.readBegin(packet) } }
    internal fun rawOn(): Boolean = enabled && rawPackets
    internal fun hiddenPrivate(p: Packet<*>): Boolean = when (p) {
        is ClientboundBundlePacket -> p.subPackets().any { hiddenPrivate(it) }
        is ClientboundSystemChatPacket -> Rec.privateText(p.content.string)
        is ClientboundPlayerChatPacket -> Rec.privateType(p.chatType()) || Rec.privateText(p.body.content)
        is ClientboundDisguisedChatPacket -> Rec.privateType(p.chatType()) || Rec.privateText(p.message().string); else -> false
    }
    internal fun inbound(p: Packet<*>, ph: String, raw: String?, rawLen: Int = 0) {
        if (!inbound) { (if (p is ClientboundBundlePacket) p.subPackets() else listOf(p)).forEach { follow(it) }; return }
        val rawM = raw?.let { ",\"raw\":$it" } ?: ""
        if (p is ClientboundBundlePacket) {
            val subs = p.subPackets().toList(); val b = Rec.nextSeq(); val env = Rec.envelope("bundle", b)
            Rec.emitLine(b, 96, "bundle", System.currentTimeMillis()) { "$env,\"b\":$b,\"count\":${subs.size},\"ph\":\"$ph\"$rawM}" }
            val each = if (subs.isEmpty()) 0 else rawLen / subs.size; subs.forEachIndexed { i, sub -> inboundOne(sub, ",\"ph\":\"$ph\",\"b\":$b,\"bi\":$i", each) }; PacketFate.rememberBundle(p, subs); return
        }
        inboundOne(p, ",\"ph\":\"$ph\"$rawM", rawLen)
    }
    private fun inboundOne(p: Packet<*>, extra: String, rawLen: Int) {
        val abs = follow(p); val type = PacketJson.type(p); if ((type in MOVEMENT && !movement) || (type in EFFECTS && !effects)) return
        val body: () -> String = when { hiddenPrivate(p) -> ({ "{\"hidden\":\"private\"}" }); p is ClientboundLevelChunkWithLightPacket -> ChunkCapture.capture(p); p is ClientboundChunksBiomesPacket -> ChunkCapture.biomes(p); else -> PacketJson.capture(p) }
        packetLine("in", type, p, body, extra, abs, rawLen)
    }
    private fun follow(p: Packet<*>): String? = (try { EntityMirror.annotate(p) } catch (t: Throwable) { "\"absErr\":${RecorderFiles.q(t.toString())}" }).also { ChunkCapture.observe(p) }
    private fun packetLine(dir: String, type: String, p: Packet<*>, body: () -> String, extra: String, tail: String? = null, rawLen: Int = 0) {
        val seq = Rec.nextSeq(); val env = Rec.envelope(dir, seq); val e = PacketDecode.entityMembers(p); val pt = RecorderFiles.q(type)
        if (dir == "in") PacketFate.remember(p, seq); val x = if (tail == null) "" else ",$tail"
        val est = maxOf(512, (body as? Sized)?.est ?: 0, 3 * rawLen) + extra.length + (tail?.length ?: 0)
        Rec.emitLine(seq, est, type, System.currentTimeMillis()) { "$env,\"p\":$pt$extra$e,\"f\":${body()}$x}" }
    }
    internal fun wanted(): Boolean = when (where) { Where.DUNGEONS -> DungeonUtils.inDungeons; Where.DUNGEONS_AND_HUB -> DungeonUtils.inDungeons || LocationUtils.isCurrentArea(Island.DungeonHub); Where.EVERYWHERE -> DevgineerClient.mc.level != null }
    internal fun knownUnwanted(): Boolean = where != Where.EVERYWHERE && LocationUtils.currentArea != Island.Unknown && !wanted()
    internal fun label() = DungeonUtils.floor?.name ?: LocationUtils.currentArea.name
    internal fun pushConfig() {
        PacketJson.cookiePayloads = cookiePayloads; ChunkCapture.enabled = chunks; PlayerState.enabled = state; FrameCapture.perFrame = perFrameCamera
        EffectsCapture.sounds = playedSounds; EffectsCapture.particles = spawnedParticles; ThumbCapture.on = thumbs; ThumbCapture.fps = thumbFps
        val c = RecConfig(hidePrivate, typedChat, compactEntities, minFreeGb, maxFolderGb, deleteOldest); if (c != Rec.config) Rec.config = c
        if (Rec.settingsSource == null) Rec.settingsSource = { settingsSnapshot() }
    }
    private fun settingsSnapshot(): Map<String, String> = settings.entries.filter { it.value !is ActionSetting }.associate { (k, v) -> k to runCatching { v.value.toString() }.getOrDefault("?") }
    internal fun settingsJson() = settingsSnapshot().entries.joinToString(",", "{", "}") { "${RecorderFiles.q(it.key)}:${RecorderFiles.q(it.value)}" }
    internal fun filtersJson(): String {
        val off = buildList { if (!inbound) add("in"); if (!outbound) add("out"); if (!movement) addAll(MOVEMENT); if (!effects) addAll(EFFECTS) }
        return "{\"skip\":[],\"off\":${off.joinToString(",", "[", "]") { RecorderFiles.q(it) }},\"chunkData\":$chunks,\"raw\":$rawPackets,\"typedChat\":$typedChat,\"hidePrivate\":$hidePrivate}"
    }
    override fun onEnable() { super.onEnable(); DevgineerClient.safely("recorder on") { RecorderLifecycle.onEnable() } }
    override fun onDisable() { super.onDisable(); DevgineerClient.safely("recorder off") { RecorderLifecycle.onDisable() } }
}
