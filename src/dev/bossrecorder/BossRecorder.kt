package com.devgineerclient.bossrecorder

import com.adm.clickgui.settings.impl.*; import com.adm.events.*; import com.adm.events.core.*; import com.adm.features.*
import com.adm.utils.skyblock.dungeon.DungeonUtils; import com.devgineerclient.DevgineerClient; import com.devgineerclient.mixin.*
import com.google.gson.*; import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents; import net.fabricmc.loader.api.FabricLoader
import net.minecraft.SharedConstants; import net.minecraft.commands.arguments.blocks.BlockStateParser; import net.minecraft.core.*
import net.minecraft.core.registries.BuiltInRegistries; import net.minecraft.network.chat.Component; import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ClientboundPingPacket; import net.minecraft.network.protocol.game.*; import net.minecraft.sounds.SoundEvent
import net.minecraft.world.*; import net.minecraft.world.entity.*; import net.minecraft.world.level.block.state.BlockState; import net.minecraft.world.phys.Vec3
import java.io.*; import java.nio.file.*; import java.time.LocalDateTime; import java.time.format.DateTimeFormatter; import java.util.*; import java.util.concurrent.*; import java.util.zip.*

object BossRecorder : Module(name = "Boss Recorder", key = null, category = Category.custom("Devgineer Client", 860, 10), description = "Records the boss fights packet by packet, each stamped with its server tick: bosses' health and damage, every mob's and player's exact movement, projectiles, blocks and sounds. For working out the bosses' mechanics.") {
    val watcherCamp by BooleanSetting("Watcher Camp", true, desc = "Also records the blood camp, from the blood door opening until the Watcher is done.")
    val sounds by BooleanSetting("Sounds", true, desc = "Records the sounds the server plays during the fights (lightning, explosions, abilities).")
    val blocks by BooleanSetting("Blocks", true, desc = "Records block changes during the fights (Storm's pillars, Goldor's doors, Necron's platforms), to the tick.")
    private val hidePrivateChats by BooleanSetting("Hide Private Chats", true, desc = "Leaves private messages, guild, officer and co-op chat, and friends coming online out of recordings. Party chat stays in.")
    val startMessage by BooleanSetting("Recording Message", true, desc = "Says in chat when a boss fight starts being recorded.")
    val savedMessage by BooleanSetting("Saved Message", true, desc = "Says in chat, with the file's size, when a recording is saved.")
    private val openFolder by ActionSetting("Open Folder", desc = "Opens the folder the recordings are saved in.") { DevgineerClient.safely("boss recorder folder") { Files.createDirectories(dir); com.mojang.blaze3d.Blaze3D.openPath(dir) } }
    private var switchedOn by BooleanSetting("Switched On", false, desc = "").hide()
    fun enableByDefault() { if (!switchedOn) { switchedOn = true; if (!enabled) toggle(); ModuleManager.saveConfigurations() } }

    private val dir get() = DevgineerClient.mc.gameDirectory.toPath().resolve("config/devgineerclient/bossrecorder")
    @Volatile var current: BossRecording? = null; private set; private var closing: BossRecording? = null
    private fun end() { current?.let { it.finish(); closing = it }; current = null }
    private val PRIVATE_CHAT = Regex("""^(?:(?:From|To) (?:\[[^\]]+] )?\w{1,16}: |(?:Guild|Officer|Co-op|Friend) > )"""); private val CONTROL_CODES = Regex("§.")

    init {
        on<LevelEvent.Load> { DevgineerClient.safely("boss recorder start") { end(); current = BossRecording(dir) } }
        on<LevelEvent.Unload> { DevgineerClient.safely("boss recorder end") { end() } }
        ClientLifecycleEvents.CLIENT_STOPPING.register { DevgineerClient.safely("boss recorder exit") { end(); closing?.awaitFinished(3000) } }
        runCatching { BossRecording.leftovers(FabricLoader.getInstance().gameDir.resolve("config/devgineerclient/bossrecorder")) }.getOrDefault(emptyList()).takeIf { it.isNotEmpty() }?.let { l -> Thread({ l.forEach { DevgineerClient.safely("boss recorder recovery") { BossRecording.salvage(it) } } }, "dc-bossrecorder-recover").start() }
        on<TickEvent.End> { DevgineerClient.safely("boss recorder tick") { current?.onTick() } }
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) {
            if (overlay) return@onReceive; val s = current ?: return@onReceive; if (!s.inDungeon) return@onReceive; val text = content.string.replace(CONTROL_CODES, "")
            if ((!s.open && !text.startsWith("The BLOOD DOOR has been opened!") && !text.startsWith("[BOSS] The Watcher: You have proven yourself")) || (hidePrivateChats && PRIVATE_CHAT.containsMatchIn(text))) return@onReceive
            val n = s.serverTicks; DevgineerClient.mc.execute { DevgineerClient.safely("boss recorder chat") { if (current === s) s.onChat(text, n) } }
        }
        onSend<ServerboundMovePlayerPacket> { val s = current ?: return@onSend; if (!s.focus) return@onSend; val n = s.serverTicks; val e = "\"me\",${if (hasPosition()) "${b(getX(0.0))},${b(getY(0.0))},${b(getZ(0.0))}" else "null,null,null"},${if (hasRotation()) "${a(getYRot(0f))},${a(getXRot(0f))}" else "null,null"},${if (isOnGround()) 1 else 0}"; DevgineerClient.mc.execute { if (current === s) s.net(n, e) } }
        onSend<ServerboundPunchPacket> { val s = current ?: return@onSend; if (s.focus) { val n = s.serverTicks; DevgineerClient.mc.execute { if (current === s) s.net(n, "\"msw\"") } } }
    }

    override fun onEnable() { super.onEnable(); if (DevgineerClient.mc.level != null && current == null) current = BossRecording(dir) }
    override fun onDisable() { super.onDisable(); DevgineerClient.safely("boss recorder off") { end() } }
    fun tap(packet: Packet<*>) { if (enabled) current?.let { s -> DevgineerClient.safely("boss recorder tap") { tapPacket(packet, s) } } }

    private fun tapPacket(packet: Packet<*>, s: BossRecording) {
        if (!s.inDungeon || (!s.open && !s.focus && packet !is ClientboundPingPacket && packet !is ClientboundBundlePacket && packet !is ClientboundAddEntityPacket && packet !is ClientboundRemoveEntitiesPacket)) return
        val tasks = ArrayList<(BossRecording) -> Unit>(1); collect(packet, s, tasks); if (tasks.isNotEmpty() && s.open) DevgineerClient.mc.execute { DevgineerClient.safely("boss recorder") { if (current === s) tasks.forEach { it(s) } } }
    }

    private fun collect(p: Packet<*>, s: BossRecording, out: MutableList<(BossRecording) -> Unit>, inBundle: Boolean = false) {
        if (p is ClientboundPingPacket && p.id != 0 && !inBundle) s.serverTicks++
        val n = s.serverTicks; val focus = s.focus; val open = s.open
        fun watched(id: Int) = focus || (open && id in s.bossIds)
        fun add(entry: String) { if (open) out += { it.net(n, entry) } }
        when (p) {
            is ClientboundBundlePacket -> p.subPackets().forEach { collect(it, s, out, true) }
            is ClientboundSetTimePacket -> if (open) add("\"time\",${p.gameTime()}")
            is ClientboundPingPacket -> if (focus) add(if (inBundle) "\"pg\",${p.id},1" else "\"pg\",${p.id}")
            is ClientboundMoveEntityPacket -> { val id = (p as MoveEntityPacketAccessor).ec_getEntityId(); if (!watched(id)) return; val pos = p.hasPosition(); val (dx, dy, dz) = delta(p.positionDelta); val rot = if (p.hasRotation()) "${a(p.getYRot())},${a(p.getXRot())}" else "null,null"; val g = if (p.isOnGround()) 1 else 0; out += { r -> val e = DevgineerClient.mc.level?.getEntity(id); when { !pos -> r.net(n, "\"m\",$id,null,null,null,$rot,$g"); e != null -> { val v = p.positionDelta.decode(e.positionCodec).endPosition(); r.net(n, "\"m\",$id,${b(v.x)},${b(v.y)},${b(v.z)},$rot,$g") }; else -> r.net(n, "\"md\",$id,$dx,$dy,$dz,$rot,$g") } } }
            is ClientboundTeleportEntityPacket -> { val id = p.id(); if (!watched(id)) return; val ch = p.change(); val rel = p.relatives(); val g = if (p.onGround()) 1 else 0; out += { r -> val e = DevgineerClient.mc.level?.getEntity(id); val abs = if (e != null) PositionMoveRotation.calculateAbsolute(PositionMoveRotation.of(e), ch, rel) else ch; r.net(n, "\"tp\",$id,${pmr(abs)},$g${if (e == null && rel.isNotEmpty()) ",1" else ""}") } }
            is ClientboundEntityPositionSyncPacket -> if (watched(p.id())) add("\"sy\",${p.id()},${pmr(PositionMoveRotation(p.position().endPosition(), Vec3.ZERO, p.yRot(), p.xRot()))},${if (p.onGround()) 1 else 0}")
            is ClientboundRotateHeadPacket -> (p as RotateHeadPacketAccessor).ec_getEntityId().let { id -> if (watched(id)) add("\"h\",$id,${a(p.getYHeadRot())}") }
            is ClientboundSetEntityMotionPacket -> if (watched(p.id())) add("\"v\",${p.id()},${v(p.movement().x)},${v(p.movement().y)},${v(p.movement().z)}")
            is ClientboundAddEntityPacket -> { if (p.type == EntityTypes.WITHER) s.bossIds += p.id; if (!(focus || p.type == EntityTypes.WITHER)) return; val m = p.movement; val entry = "\"a\",${p.id},${js(BuiltInRegistries.ENTITY_TYPE.getKey(p.type).toString())},${b(p.x)},${b(p.y)},${b(p.z)},${v(m.x)},${v(m.y)},${v(m.z)},${a(p.yRot)},${a(p.xRot)},${a(p.yHeadRot)},${p.data}"; if (p.type != EntityTypes.PLAYER) add(entry) else { val uuid = p.uuid; out += { r -> r.net(n, "$entry,${js(DevgineerClient.mc.connection?.getPlayerInfo(uuid)?.profile?.name ?: "")}") } } }
            is ClientboundRemoveEntitiesPacket -> { val ids = p.entityIds.filter(::watched); p.entityIds.forEach(s.bossIds::remove); if (ids.isNotEmpty()) add("\"r\",[${ids.joinToString(",")}]") }
            is ClientboundEntityEventPacket -> (p as EntityEventPacketAccessor).ec_getEntityId().let { id -> if (watched(id)) add("\"ev\",$id,${p.eventId}") }
            is ClientboundDamageEventPacket -> if (watched(p.entityId())) add("\"dmg\",${p.entityId()},${js(p.sourceType().registeredName)},${p.sourceCauseId()},${p.sourceDirectId()}${p.sourcePosition().map { ",${b(it.x)},${b(it.y)},${b(it.z)}" }.orElse("")}")
            is ClientboundHurtAnimationPacket -> if (watched(p.id())) add("\"hurt\",${p.id()},${a(p.yaw())}")
            is ClientboundAnimatePacket -> if (watched(p.id)) add("\"an\",${p.id},${p.action + if (p.action == ClientboundAnimatePacket.WAKE_UP) 2 else 3}")
            is ClientboundSwingAnimationPacket -> if (watched(p.entityId())) add("\"an\",${p.entityId()},${if (p.hand() == InteractionHand.MAIN_HAND) 0 else 3}")
            is ClientboundSetEntityDataPacket -> if (watched(p.id())) p.packedItems().mapNotNull { d -> dataValue(d.value())?.let { "[${d.id()},$it]" } }.takeIf { it.isNotEmpty() }?.let { add("\"d\",${p.id()},[${it.joinToString(",")}]") }
            is ClientboundSetPassengersPacket -> if (focus) add("\"pas\",${p.vehicle},[${p.passengers.joinToString(",")}]")
            is ClientboundBossEventPacket -> p.dispatch(object : ClientboundBossEventPacket.Handler {
                override fun add(id: UUID, name: Component, progress: Float, color: BossEvent.BossBarColor, overlay: BossEvent.BossBarOverlay, d: Boolean, m: Boolean, f2: Boolean) = add("\"bb\",\"add\",${js(id.toString())},${js(name.string)},${f(progress)},${js(color.name)}")
                override fun remove(id: UUID) = add("\"bb\",\"remove\",${js(id.toString())}")
                override fun updateProgress(id: UUID, progress: Float) = add("\"bb\",\"progress\",${js(id.toString())},${f(progress)}")
                override fun updateName(id: UUID, name: Component) = add("\"bb\",\"name\",${js(id.toString())},${js(name.string)}")
            })
            is ClientboundExplodePacket -> if (focus) { val c = p.center(); add("\"ex\",${b(c.x)},${b(c.y)},${b(c.z)},${f(p.radius())},${p.blockCount()}${p.playerKnockback().map { ",${v(it.x)},${v(it.y)},${v(it.z)}" }.orElse("")}") }
            is ClientboundSoundPacket -> if (focus && sounds) add("\"snd\",${js(sound(p.sound))},${js(p.source.getName())},${b(p.x)},${b(p.y)},${b(p.z)},${f(p.volume)},${f(p.pitch)}")
            is ClientboundSoundEntityPacket -> if (focus && sounds) add("\"sde\",${js(sound(p.sound))},${p.id},${f(p.volume)},${f(p.pitch)}")
            is ClientboundSetHealthPacket -> if (focus) add("\"hp\",${f(p.health)},${p.food},${f(p.saturation)}")
            is ClientboundBlockUpdatePacket -> if (focus && blocks) { val pos = p.pos; val st = p.blockState; out += { it.netBlock(n, pos, st) } }
            is ClientboundSectionBlocksUpdatePacket -> if (focus && blocks) { val ch = ArrayList<Pair<BlockPos, BlockState>>(); p.runUpdates { pos, st -> ch += pos.immutable() to st }; out += { r -> ch.forEach { (pos, st) -> r.netBlock(n, pos, st) } } }
        }
    }

    private fun dataValue(v: Any?): String? = when (v) { is Boolean, is Byte, is Short, is Int, is Long -> v.toString(); is Float -> if (v.isFinite()) v.toString() else null; is Double -> if (v.isFinite()) v.toString() else null; is String -> js(v); is Component -> js(v.string); is Optional<*> -> (v.orElse(null) as? Component)?.let { js(it.string) }; else -> null }
    private fun sound(h: Holder<SoundEvent>) = h.unwrapKey().map { it.identifier().toString() }.orElseGet { h.value().location().toString() }
    private fun pmr(p: PositionMoveRotation) = "${b(p.position().x)},${b(p.position().y)},${b(p.position().z)},${a(p.yRot())},${a(p.xRot())}"
    private fun delta(d: VecDelta) = when (d) { is VecDelta.Linear -> Triple(d.xa.toLong(), d.ya.toLong(), d.za.toLong()); is VecDelta.Stepped -> Triple(d.steps.sumOf { it.xa.toLong() }, d.steps.sumOf { it.ya.toLong() }, d.steps.sumOf { it.za.toLong() }) }
    private fun js(s: String) = JsonPrimitive(s).toString(); private fun b(v: Double) = String.format(Locale.ROOT, "%.5f", v); private fun v(v: Double) = String.format(Locale.ROOT, "%.4f", v); private fun a(v: Float) = String.format(Locale.ROOT, "%.1f", v); private fun f(v: Float) = if (v.isFinite()) v.toString() else "null"

    class BossRecording(private val dir: Path) {
        private var tick = 0; @Volatile var open = false; private set; private var io: ExecutorService? = null; private var finished = false; private var writer: BufferedWriter? = null; private var tempFile: Path? = null
        private var linesWritten = 0L; private val startedAt = LocalDateTime.now(); private var floorName: String? = null; private var partyKey = ""; @Volatile var serverTicks = 0; @Volatile var inDungeon = false; private set
        val bossIds: MutableSet<Int> = ConcurrentHashMap.newKeySet(); @Volatile var focus = false; private set; private var bloodOpen = false; private var watcherDone = false; private val netLog = StringBuilder(); private val palette = HashMap<BlockState, Int>()

        fun onTick() {
            inDungeon = DungeonUtils.inDungeons; if (open) flushNet(); tick++; if (!inDungeon) { focus = false; return }
            focus = DungeonUtils.inBoss || (watcherCamp && (DungeonUtils.currentRoomName == "Blood" || (bloodOpen && !watcherDone))); if (focus && !open) openFile(); if (!open) return
            if (tick % 20 == 0) emit("""{"k":"time","t":$tick,"ms":${System.currentTimeMillis()}}""")
            DungeonUtils.floor?.name?.let { if (it != floorName) { floorName = it; emit("""{"k":"floor","t":$tick,"floor":${js(it)}}""") } }
            val party = DungeonUtils.dungeonTeammates; val key = party.joinToString("|") { "${it.name}:${it.clazz.name}" }; if (key != partyKey && party.isNotEmpty()) { partyKey = key; emit("""{"k":"party","t":$tick,"m":[${party.joinToString(",") { "[${js(it.name)},${js(it.clazz.name)}]" }}]}""") }
        }
        fun net(n: Int, entry: String) { if (open) { if (netLog.isNotEmpty()) netLog.append(','); netLog.append('[').append(n).append(',').append(entry).append(']') } }
        fun netBlock(n: Int, pos: BlockPos, state: BlockState) { if (open) net(n, "\"b\",${pos.x},${pos.y},${pos.z},${palette.getOrPut(state) { palette.size.also { emit("""{"k":"pal","i":$it,"s":${js(BlockStateParser.serialize(state))}}""") } }}") }
        fun onChat(message: String, n: Int) { if (message.startsWith("The BLOOD DOOR has been opened!")) bloodOpen = true; if (message.startsWith("[BOSS] The Watcher: You have proven yourself")) watcherDone = true; if (open) emit("""{"k":"chat","t":$tick,"n":$n,"m":${js(message)}}""") }
        fun finish() {
            if (finished) return; finished = true; val exec = io; if (!open || exec == null) { exec?.shutdown(); return }; flushNet(); emit("""{"k":"end","t":$tick,"ms":${System.currentTimeMillis()}}""")
            val w = writer; val temp = tempFile; writer = null; if (w == null || temp == null) { exec.shutdown(); return }; val finalName = "${startedAt.format(STAMP)}_${(floorName ?: "unknown").replace(Regex("[^A-Za-z0-9]+"), "")}.jsonl.gz"; val lines = linesWritten
            exec.execute { runCatching { w.close(); val target = temp.resolveSibling(finalName); Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING); if (savedMessage) DevgineerClient.msg("§7Boss Recorder: saved §f$finalName §7(${String.format(Locale.ROOT, "%.1f", Files.size(target) / 1e6)} MB, $lines lines)") }.onFailure { DevgineerClient.logger.error("[dc] boss recorder: failed to finish file", it) } }; exec.shutdown()
        }
        fun awaitFinished(ms: Long) { io?.let { runCatching { it.awaitTermination(ms, TimeUnit.MILLISECONDS) } } }
        private fun openFile() {
            open = true; val temp = dir.resolve("bosses-${startedAt.format(STAMP)}.jsonl.gz.part")
            try { Files.createDirectories(dir); val out = Files.newOutputStream(temp); writer = runCatching { BufferedWriter(OutputStreamWriter(GZIPOutputStream(out), Charsets.UTF_8), 1 shl 16) }.getOrElse { runCatching { out.close() }; throw it } }
            catch (t: Throwable) { DevgineerClient.logger.error("[dc] boss recorder: could not open file", t); DevgineerClient.msg("§cBoss Recorder: could not create the recording file (${t.javaClass.simpleName}), so this world is not recorded."); runCatching { Files.deleteIfExists(temp) }; return }
            io = Executors.newSingleThreadExecutor { Thread(it, "dc-bossrecorder-writer").apply { isDaemon = true } }; tempFile = temp
            val p = DevgineerClient.mc.player; val ver = FabricLoader.getInstance().getModContainer("devgineerclient").map { it.metadata.version.friendlyString }.orElse("?"); val mcVer = runCatching { SharedConstants.getCurrentVersion().name() }.getOrDefault("?")
            emit("""{"k":"meta","format":"bosses-1","mod":${js(ver)},"mc":${js(mcVer)},"self":${js(p?.name?.string ?: "?")},"selfId":${p?.id ?: -1},"startMs":${System.currentTimeMillis()},"t":$tick,"n":$serverTicks}"""); if (startMessage) DevgineerClient.msg("§7Boss Recorder: recording")
        }
        private fun flushNet() { if (netLog.isNotEmpty()) { emit("""{"k":"net","t":$tick,"ms":${System.currentTimeMillis()},"d":[$netLog]}"""); netLog.setLength(0) } }
        private fun emit(line: String) { val w = writer ?: return; val exec = io ?: return; linesWritten++; exec.execute { runCatching { w.write(line); w.newLine() }.onFailure { DevgineerClient.logger.error("[dc] boss recorder write failed", it) } } }
        companion object {
            private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"); private val PART_NAME = Regex("""^bosses-(.+)\.jsonl\.gz\.part$""")
            fun leftovers(dir: Path) = if (!Files.isDirectory(dir)) emptyList() else System.currentTimeMillis().let { now -> Files.list(dir).use { s -> s.filter { PART_NAME.matches(it.fileName.toString()) && now - Files.getLastModifiedTime(it).toMillis() > 1_800_000L }.toList() } }
            fun salvage(part: Path) {
                val stamp = PART_NAME.find(part.fileName.toString())?.groupValues?.get(1) ?: return; val temp = part.resolveSibling("salvage-$stamp.tmp"); var lines = 0; var floor = "unknown"; var meta = false
                BufferedWriter(OutputStreamWriter(GZIPOutputStream(Files.newOutputStream(temp)), Charsets.UTF_8), 1 shl 16).use { w -> runCatching { BufferedReader(InputStreamReader(GZIPInputStream(Files.newInputStream(part)), Charsets.UTF_8)).use { r -> while (true) { val line = r.readLine() ?: break; if (lines == 0) meta = line.startsWith("{\"k\":\"meta\""); if (line.startsWith("{\"k\":\"floor\"")) runCatching { floor = JsonParser.parseString(line).asJsonObject["floor"].asString }; w.write(line); w.newLine(); lines++ } } } }
                val target = part.resolveSibling("${stamp}_${floor.replace(Regex("[^A-Za-z0-9]+"), "")}.jsonl.gz"); if (!meta || Files.exists(target)) { Files.deleteIfExists(temp); Files.deleteIfExists(part); return }
                Files.move(temp, target); Files.deleteIfExists(part); DevgineerClient.logger.info("[dc] boss recorder: saved $lines lines of an unfinished recording as ${target.fileName}")
            }
        }
    }
}
