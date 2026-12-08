package com.engineerclient.adr

import com.adm.features.impl.dungeon.map.*
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.utils.*
import com.adm.utils.skyblock.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient
import com.engineerclient.cleargallery.ClearCapture
import com.engineerclient.mixin.ArrowInGroundInvoker
import com.engineerclient.p3sim.P3Sim
import com.google.gson.JsonParser
import com.mojang.authlib.properties.PropertyMap
import it.unimi.dsi.fastutil.ints.*
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.multiplayer.*
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.core.*
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.util.Mth
import net.minecraft.world.entity.*
import net.minecraft.world.entity.decoration.*
import net.minecraft.world.entity.item.*
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.entity.projectile.hurtingprojectile.*
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.GameType
import net.minecraft.world.level.block.*
import net.minecraft.world.level.block.entity.SkullBlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.phys.Vec3
import net.minecraft.world.scores.*
import java.io.*
import java.nio.file.*
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.*
import java.util.concurrent.*
import java.util.zip.GZIPOutputStream

class RunRecorder(private val dir: Path, private val captureGeometry: Boolean, private val onSaved: (Path) -> Unit = {}) {
    init { ClearCapture.begin() }
    private var tick = 0; private var confirmed = false; var abandoned = false; private set
    private val backlog = ArrayList<String>(); private val io = Executors.newSingleThreadExecutor { Thread(it, "engineerclient-adr-writer").apply { isDaemon = true } }
    private var writer: BufferedWriter? = null; private var tempFile: Path? = null; private var linesWritten = 0L
    private val startedAt = LocalDateTime.now(); private var began = false; private val roomsSeen = HashSet<String>()
    private var floorName: String? = null; private var partyKey = ""; @Volatile private var serverTicks = 0
    private var lastServerTicks = 0; private var lastServerTickAt = 0; private var lastClockMs = 0L; private var lastClockTick = -1
    private val geometry = GeometryCapture(::emit); val hud = HudCapture(::emit); private val probes = Probes(::emitLater)
    private val palette = HashMap<BlockState, Int>(); private val pending = StringBuilder(1 shl 14)
    private val camBuf = FrameBuf("cam"); private val mouseBuf = FrameBuf("mouse")

    private class Tracked(var x: Double, var y: Double, var z: Double, var yaw: Float, var name: String, var headYaw: Float, var flight: Int, var nameComp: Component?, var plain: String) {
        val ballistic get() = flight != NO_FLIGHT
        var px = 0.0; var py = 0.0; var pz = 0.0; var vx = 0.0; var vy = 0.0; var vz = 0.0; var accel = 0.0; var inertia = 0.0
        var lx = Double.NaN; var ly = Double.NaN; var lz = Double.NaN; var tagMob = Int.MIN_VALUE; var tagDx = 0.0; var tagDy = 0.0; var tagDz = 0.0
        var eqKey: String? = null; var eqStacks: Array<ItemStack>? = null; var standBody: String? = null; var standF = -1; var standPoses: Array<Rotations>? = null
        var frameEntry: String? = null; var frameStack: ItemStack? = null; var frameRot = Int.MIN_VALUE
        fun launch(x: Double, y: Double, z: Double, v: Vec3) { lx = x; ly = y; lz = z; px = r(x, 1000.0); py = r(y, 1000.0); pz = r(z, 1000.0); vx = r(v.x, 10000.0); vy = r(v.y, 10000.0); vz = r(v.z, 10000.0) }
        fun fly() {
            if (flight == ARROW) { px += vx; py += vy; pz += vz; vx *= 0.99; vy = vy * 0.99 - 0.05; vz *= 0.99 }
            else { val len = Math.sqrt(vx * vx + vy * vy + vz * vz); if (len > 1e-9) { vx += vx / len * accel; vy += vy / len * accel; vz += vz / len * accel }; vx *= inertia; vy *= inertia; vz *= inertia; px += vx; py += vy; pz += vz }
        }
        fun flight() = ",\"x\":$px,\"y\":$py,\"z\":$pz,\"v\":[$vx,$vy,$vz]" + if (flight == POWERED) ",\"a\":$accel,\"i\":$inertia" else ""
        private fun r(v: Double, s: Double) = Math.round(v * s) / s
    }
    private val tracked = Int2ObjectOpenHashMap<Tracked>()

    private inner class FrameBuf(private val key: String) {
        val sb = StringBuilder(); var lastNs = 0L; var lastX = Float.NaN; var lastY = Float.NaN; var held: String? = null
        fun push(intervalNs: Long, pt: Float, cmpX: Float, cmpY: Float, fmtX: Float, fmtY: Float) {
            val now = System.nanoTime(); if (now - lastNs < intervalNs) return; lastNs = now
            val entry = "[${f2(pt)},${f2(fmtX)},${f2(fmtY)}]"
            if (cmpX == lastX && cmpY == lastY) { held = entry; return }
            held?.let { if (sb.isNotEmpty()) sb.append(','); sb.append(it) }; held = null; lastX = cmpX; lastY = cmpY; if (sb.isNotEmpty()) sb.append(','); sb.append(entry)
        }
        fun flush(withHeld: Boolean = false) { if (withHeld) { held?.let { if (sb.isNotEmpty()) sb.append(','); sb.append(it) }; held = null }; if (sb.isEmpty()) return; emit("""{"k":"$key","t":$tick,"d":[$sb]}"""); sb.setLength(0) }
        fun reset() { lastX = Float.NaN; held = null }
    }

    val serverTickCount: Int get() = serverTicks; val currentTick: Int get() = tick; val isConfirmed: Boolean get() = confirmed
    val stamp: String get() = startedAt.format(STAMP); fun onServerTick() { serverTicks++ }; fun isSsButton(pos: BlockPos) = pos in SS_BUTTONS

    fun onTick(level: ClientLevel) {
        camBuf.flush(); mouseBuf.flush(); tick++
        if (!confirmed && P3Sim.inSim) { abandon(); return }
        if (!confirmed) { if (DungeonUtils.inDungeons) confirm() else if (tick > ABANDON_AFTER_TICKS || !LocationUtils.isCurrentArea(Island.Unknown)) { abandon(); return } }
        val now = System.currentTimeMillis()
        if (lastClockTick < 0 || kotlin.math.abs(now - (lastClockMs + (tick - lastClockTick) * 50L)) > 50) { emit("""{"k":"time","t":$tick,"ms":$now}"""); lastClockMs = now; lastClockTick = tick }
        val st = serverTicks; if (st != lastServerTicks + (tick - lastServerTickAt)) emit("""{"k":"st","t":$tick,"n":$st}"""); lastServerTicks = st; lastServerTickAt = tick
        recordEther(); recordFloorAndParty(); if (tick % 10 == 0) recordRooms()
        recordPlayers(level); recordHotbar(); recordSwings(level); if (tick % 5 == 0) recordMapPlayers(); recordEntities(level)
        if (confirmed) { recordSkulls(level); if (captureGeometry) geometry.tick(level, tick); probes.tick(level, tick) }
        hud.tick(tick); flushPending()
    }

    fun onFrame(pt: Float, yaw: Float, pitch: Float) = camBuf.push(960_000_000L / ADR.cameraFps.coerceIn(20, 160), pt, yaw, pitch, Mth.wrapDegrees(yaw), pitch)
    fun onContainerMouse(pt: Float, x: Float, y: Float) = mouseBuf.push(FRAME_NS, pt, x, y, x, y)
    fun onContainerClick(x: Float, y: Float, button: Int) = emit("""{"k":"click","t":$tick,"x":${f2(x)},"y":${f2(y)},"button":$button}""")
    fun onBlockUpdate(pos: BlockPos, state: BlockState) { if (state.block is AbstractSkullBlock && freshSkulls.size < FRESH_SKULLS) freshSkulls.putIfAbsent(pos.immutable(), tick); emit("""{"k":"block","t":$tick,"x":${pos.x},"y":${pos.y},"z":${pos.z},"s":${paletteIndex(state)}}""") }
    fun onSlotClick(slot: Int, button: Int, type: String) = emit("""{"k":"slotclick","t":$tick,"slot":$slot,"button":$button,"type":${str(type)}}""")
    fun onBlockUse(pos: BlockPos) = emit("""{"k":"use","t":$tick,"x":${pos.x},"y":${pos.y},"z":${pos.z}}""")
    fun onTeleport(x: Double, y: Double, z: Double, yaw: Float, pitch: Float, rel: List<String>) = emit("""{"k":"tp","t":$tick,"x":${n(x)},"y":${n(y)},"z":${n(z)},"yaw":${w(yaw)},"pitch":${a(pitch)}${if (rel.isEmpty()) "" else rel.joinToString(",", ",\"rel\":[", "]") { str(it) }}}""")
    fun onBatSound(x: Double, y: Double, z: Double, volume: Float) = emit("""{"k":"batsound","t":$tick,"x":${n(x)},"y":${n(y)},"z":${n(z)},"v":${f2(volume)}}""")
    fun onPickup(itemId: Int, collectorId: Int) = emit("""{"k":"pickup","t":$tick,"id":$itemId,"by":${EngineerClient.mc.level?.getEntity(collectorId)?.let { if (it is Player) str(it.name.string) else null } ?: collectorId.toString()}}""")
    fun onChat(message: String, colored: String? = null, n: Int? = null) { if (!began && (message.startsWith(MORT) || message.startsWith("[BOSS] "))) began = true; emit("""{"k":"chat","t":$tick${if (n != null) ",\"n\":$n" else ""},"m":${str(message)}${if (colored != null && colored != message) ",\"c\":${str(colored)}" else ""}}""") }
    fun onChestEvent(pos: BlockPos, openCount: Int) = emit("""{"k":"bev","t":$tick,"x":${pos.x},"y":${pos.y},"z":${pos.z},"b":$openCount}""")
    fun onRoomEnter(name: String?) { if (name != null && roomsSeen.add(name) && roomsSeen.size > 1) began = true; emit("""{"k":"room","t":$tick,"name":${str(name ?: "Unknown")}}""") }
    fun onGuiClose() { mouseBuf.flush(); lastSlots.clear(); slotStacks = arrayOfNulls(0); lastCarried = null; mouseBuf.reset(); emit("""{"k":"guiclose","t":$tick}""") }
    fun onContainerOpen(title: String, menu: String, w: Int, h: Int, slots: List<IntArray>) { lastSlots.clear(); slotStacks = arrayOfNulls(0); lastCarried = null; mouseBuf.reset(); emit("""{"k":"gui","t":$tick,"title":${str(title)},"menu":${str(menu)},"w":$w,"h":$h,"slots":[${slots.joinToString(",") { "[${it[0]},${it[1]}]" }}]}""") }

    private val lastSlots = HashMap<Int, String>(); private var slotStacks = arrayOfNulls<ItemStack>(0); private var slotCounts = IntArray(0); private var lastCarried: String? = null
    fun onContainerTick(items: List<ItemStack>, carried: ItemStack) {
        val sb = StringBuilder(); if (slotStacks.size != items.size) { slotStacks = arrayOfNulls(items.size); slotCounts = IntArray(items.size) }
        items.forEachIndexed { i, stack ->
            if (stack === slotStacks[i] && stack.count == slotCounts[i]) return@forEachIndexed
            slotStacks[i] = stack; slotCounts[i] = stack.count
            val tex = stack.get(DataComponents.PROFILE)?.let { texturesOf(it.partialProfile().properties()) } ?: ""
            val name = if (stack.isEmpty) "" else stack.hoverName.string.replace(AdrCodec.FORMAT_CODES, "")
            val glint = if (!stack.isEmpty && (stack.has(DataComponents.ENCHANTMENT_GLINT_OVERRIDE) || stack.hasFoil())) 1 else 0
            val entry = "[$i,${str(vanillaId(stack))},${if (stack.isEmpty) 0 else stack.count},${str(tex)},${str(name)},$glint]"
            if (lastSlots.put(i, entry) != entry) { if (sb.isNotEmpty()) sb.append(','); sb.append(entry) }
        }
        if (sb.isNotEmpty()) emit("""{"k":"slots","t":$tick,"s":[$sb]}""")
        val c = """"id":${str(vanillaId(carried))},"count":${if (carried.isEmpty) 0 else carried.count}"""
        if (c != lastCarried) { lastCarried = c; emit("""{"k":"carried","t":$tick,$c}""") }
    }

    fun finish() {
        if (!confirmed) { abandon(); return }; if (!began) { discard(); return }
        camBuf.flush(true); mouseBuf.flush(true)
        val (verdict, clear) = runCatching { ClearCapture.verdict() to ClearCapture.take() }.getOrElse { EngineerClient.logger.warn("[ec] clears: $it"); (false to 0) to null }
        val (isClear, players) = verdict; emit("""{"k":"end","t":$tick,"ms":${System.currentTimeMillis()},"clear":$isClear,"players":$players}"""); flushPending()
        val temp = tempFile ?: return; val finalName = "${startedAt.format(STAMP)}_${(floorName ?: "unknown").replace(Regex("[^A-Za-z0-9]+"), "")}.jsonl.gz"; val lines = linesWritten
        io.execute {
            try {
                writer?.close(); val target = temp.resolveSibling(finalName); Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
                if (ADR.savedMessage) EngineerClient.msg("§7ADR: saved ${if (isClear) "clear" else "run"} §f$finalName §7(${String.format(Locale.ROOT, "%.1f", Files.size(target) / 1_000_000.0)} MB, $lines lines, ${tick / 20}s)")
                ClearCapture.saved(target, clear); onSaved(target)
            } catch (t: Throwable) { EngineerClient.logger.error("[ec] adr: failed to finish run file", t) }
        }; io.shutdown()
    }
    private fun confirm() {
        confirmed = true
        val temp = dir.resolve("recording-${startedAt.format(STAMP)}.jsonl.gz.part")
        tempFile = temp
        io.execute {
            try {
                Files.createDirectories(dir)
                writer = BufferedWriter(OutputStreamWriter(GZIPOutputStream(Files.newOutputStream(temp)), Charsets.UTF_8), 1 shl 16)
            } catch (t: Throwable) {
                EngineerClient.logger.error("[ec] adr failed to open recording file", t)
            }
        }
        val self = EngineerClient.mc.player?.name?.string ?: "?"
        fun modVer(id: String) = FabricLoader.getInstance().getModContainer(id).map { it.metadata.version.friendlyString }.orElse("?")
        writeNow("""{"k":"meta","format":2,"mod":${str(modVer("engineerclient"))},"mc":${str(modVer("minecraft"))},"self":${str(self)},"startMs":${System.currentTimeMillis() - tick * 50L},"confirmedAtTick":$tick,"geometry":$captureGeometry,"farHalf":$FAR_HALF,"stx":1}""")
        backlog.forEach(::writeNow); backlog.clear(); flushPending()
    }
    private fun discard() {
        val temp = tempFile; abandon()
        Thread.ofVirtual().start { runCatching { io.awaitTermination(30, TimeUnit.SECONDS); writer?.close(); temp?.let(Files::deleteIfExists); EngineerClient.logger.info("[ec] adr: the dungeon never started (left from the start room), not saved: ${temp?.fileName}") }.onFailure { EngineerClient.logger.warn("[ec] adr: couldn't remove an unstarted run's file", it) } }
    }
    private fun abandon() { abandoned = true; backlog.clear(); tracked.clear(); io.shutdown() }
    private fun emit(line: String) { if (!abandoned) if (confirmed) writeNow(line) else backlog.add(line) }
    private fun emitLater(line: () -> String) { if (!confirmed || abandoned) return; linesWritten++; io.execute { val w = writer ?: return@execute; try { w.write(line() + "\n") } catch (t: Throwable) { EngineerClient.logger.error("[ec] adr write failed", t) } } }
    private fun writeNow(line: String) { if (!confirmed || abandoned) return; linesWritten++; pending.append(line).append('\n') }
    private fun flushPending() { if (!confirmed || abandoned || pending.isEmpty()) return; val c = pending.toString(); pending.setLength(0); io.execute { val w = writer ?: return@execute; try { w.write(c) } catch (t: Throwable) { EngineerClient.logger.error("[ec] adr write failed", t) } } }

    private var lastEther = ""; private var lastEtherStack: ItemStack? = null
    private fun recordEther() {
        val stack = EngineerClient.mc.player?.mainHandItem; if (stack != null && stack === lastEtherStack) return; lastEtherStack = stack
        val tag = stack?.get(DataComponents.CUSTOM_DATA)?.copyTag(); val entry = """"merge":${tag?.getIntOr("ethermerge", 0) ?: 0},"tuners":${tag?.getIntOr("tuned_transmission", 0) ?: 0}"""
        if (entry != lastEther) { lastEther = entry; emit("""{"k":"ether","t":$tick,$entry}""") }
    }
    private var partyHash = 0; private var partySize = 0
    private fun recordFloorAndParty() {
        DungeonUtils.floor?.name?.let { if (it != floorName) { floorName = it; emit("""{"k":"floor","t":$tick,"floor":${str(it)}}""") } }
        val party = DungeonUtils.dungeonTeammates
        if (party.isNotEmpty()) {
            var h = 1; for (i in 0 until party.size) { val m = party[i]; h = 31 * h + m.name.hashCode(); h = 31 * h + m.clazz.ordinal }
            if (h != partyHash || party.size != partySize) {
                partyHash = h; partySize = party.size
                val key = party.joinToString("|") { "${it.name}:${it.clazz.name}" }
                if (key != partyKey) { partyKey = key; emit("""{"k":"party","t":$tick,"m":[${party.joinToString(",") { "[${str(it.name)},${str(it.clazz.name)}]" }}]}""") }
            }
        }
    }
    private var roomsKey = ""
    private fun recordRooms() {
        val rooms = DungeonScan.rooms; if (rooms.isEmpty()) return
        val body = rooms.joinToString(",") { r ->
            val tiles = r.tiles.joinToString(",", "[", "]") { "[${it.x},${it.z}]" }; val lk = RoomKeys.key(r)?.let { "," + str(it) } ?: ""
            "[${str(r.name ?: "")},${str(r.type.name)},${str(r.shape.name)},${str(r.rotation?.name ?: "")},${str(r.checkmark.name)},$tiles,${r.foundSecrets ?: -1},${r.data?.maxSecrets ?: -1}$lk]"
        }
        if (body != roomsKey) { roomsKey = body; emit("""{"k":"rooms","t":$tick,"r":[$body]}""") }
    }
    private var lastHotbar = ""; private val lastHotbarStacks = arrayOfNulls<ItemStack>(9); private var lastHotbarSel = -1
    private fun recordHotbar() {
        val inv = EngineerClient.mc.player?.inventory ?: return
        if (lastHotbarSel == inv.selectedSlot && (0 until 9).all { lastHotbarStacks[it] === inv.getItem(it) }) return
        for (i in 0 until 9) lastHotbarStacks[i] = inv.getItem(i); lastHotbarSel = inv.selectedSlot
        val items = (0 until 9).joinToString(",", "[", "]") { str(vanillaId(inv.getItem(it))) }
        val tex = (0 until 9).mapNotNull { i -> inv.getItem(i).get(DataComponents.PROFILE)?.let { texturesOf(it.partialProfile().properties()) }?.let { "\"$i\":${str(it)}" } }.joinToString(",", "{", "}")
        val body = """"items":$items,"sel":${inv.selectedSlot},"tex":$tex"""
        if (body != lastHotbar) { lastHotbar = body; emit("""{"k":"hotbar","t":$tick,$body}""") }
    }

    private class PState {
        var inRange = false; var skinSent = false; var lastLine: String? = null; var x = Double.NaN; var y = 0.0; var z = 0.0
        var yRot = 0f; var xRot = 0f; var crouching = false; var stack: ItemStack? = null; var held = ""; var vanilla = ""
        var heldStack: ItemStack? = null; var heldHead: String? = null; var eqKey: String? = null; var eqStacks: Array<ItemStack>? = null; var lastSwing: Any? = null
    }
    private val players = HashMap<String, PState>()
    private fun recordPlayers(level: ClientLevel) {
        val sb = StringBuilder(); var changed = 0; val seen = HashSet<String>()
        for (p in level.players()) {
            val name = if (p.uuid.version() == 2) "${p.gameProfile.name()}#${p.id}" else p.gameProfile.name(); seen += name
            val ps = players.getOrPut(name) { PState() }; ps.inRange = true
            if (!ps.skinSent) { ps.skinSent = true; texturesOf(p.gameProfile.properties())?.let { emit("""{"k":"skin","t":$tick,"name":${str(name)},"tex":${str(it)}}""") } }
            equipDiff(p, ps.eqStacks) { ps.eqStacks = it }?.let { (same, body) -> val prev = ps.eqKey; ps.eqKey = same; if (prev != same && !(prev == null && body == NO_EQUIPMENT)) emit("""{"k":"eq","t":$tick,"name":${str(name)},"eq":$body}""") }
            if (ps.heldStack !== p.mainHandItem) {
                ps.heldStack = p.mainHandItem; val tex = p.mainHandItem.get(DataComponents.PROFILE)?.let { texturesOf(it.partialProfile().properties()) } ?: ""
                val prev = ps.heldHead; ps.heldHead = tex; if (prev != tex && !(prev == null && tex.isEmpty())) emit("""{"k":"held","t":$tick,"name":${str(name)},"tex":${str(tex)}}""")
            }
            val stack = p.mainHandItem
            if (ps.lastLine != null && ps.x == p.x && ps.y == p.y && ps.z == p.z && ps.yRot == p.yRot && ps.xRot == p.xRot && ps.stack === stack && ps.crouching == p.isCrouching) continue
            ps.x = p.x; ps.y = p.y; ps.z = p.z; ps.yRot = p.yRot; ps.xRot = p.xRot; ps.crouching = p.isCrouching
            if (ps.stack !== stack) { ps.stack = stack; ps.vanilla = vanillaId(stack); ps.held = if (stack.isEmpty) "" else stack.itemId.ifEmpty { ps.vanilla } }
            val entry = "[${str(name)},${m(p.x)},${m(p.y)},${m(p.z)},${w(p.yRot)},${a(p.xRot)},${str(ps.held)},${p.uuid.version()},${str(ps.vanilla)},${if (ps.crouching) 1 else 0}]"
            if (ps.lastLine != entry) { ps.lastLine = entry; if (changed++ > 0) sb.append(','); sb.append(entry) }
        }
        if (changed > 0) emit("""{"k":"p","t":$tick,"d":[$sb]}""")
        val it = players.entries.iterator()
        while (it.hasNext()) {
            val (name, ps) = it.next(); if (!ps.inRange || name in seen) continue
            if ('#' in name) it.remove() else { ps.inRange = false; ps.lastLine = null; ps.x = Double.NaN; ps.stack = null }; emit("""{"k":"pgone","t":$tick,"name":${str(name)}}""")
        }
    }
    private fun recordSwings(level: ClientLevel) {
        val sb = StringBuilder(); var count = 0
        for (p in level.players()) {
            val ps = players[if (p.uuid.version() == 2) "${p.gameProfile.name()}#${p.id}" else p.gameProfile.name()] ?: continue
            val swing = p.currentSwing; val prev = ps.lastSwing; ps.lastSwing = swing
            if (swing != null && swing !== prev) { if (count++ > 0) sb.append(','); sb.append(str(if (p.uuid.version() == 2) "${p.gameProfile.name()}#${p.id}" else p.gameProfile.name())) }
        }
        if (count > 0) emit("""{"k":"sw","t":$tick,"d":[$sb]}""")
    }
    fun onSsClick(pos: BlockPos, blocked: Boolean) { val st = EngineerClient.mc.level?.getBlockState(pos); val pow = st != null && st.hasProperty(BlockStateProperties.POWERED) && st.getValue(BlockStateProperties.POWERED); emit("""{"k":"ssclick","t":$tick,"x":${pos.x},"y":${pos.y},"z":${pos.z},"blocked":${if (blocked) 1 else 0},"powered":${if (pow) 1 else 0}}""") }
    fun onSsSound(id: String, x: Double, y: Double, z: Double, v: Float, p: Float) = emit("""{"k":"sssound","t":$tick,"id":${str(id)},"x":${n(x)},"y":${n(y)},"z":${n(z)},"v":${f2(v)},"p":${f2(p)}}""")

    private val lastMapPos = HashMap<String, String>()
    private fun recordMapPlayers() {
        if (!DungeonUtils.inDungeons || DungeonUtils.inBoss) return; val sb = StringBuilder(); var count = 0
        for (p in DungeonUtils.dungeonTeammatesNoSelf) {
            if (p.isDead || p.entity != null) { lastMapPos.remove(p.name); continue }
            val x = ((p.mapPos.x + 128) / 2.0 - DungeonScan.startX) * 32.0 / DungeonScan.roomGap - 200
            val z = ((p.mapPos.z + 128) / 2.0 - DungeonScan.startY) * 32.0 / DungeonScan.roomGap - 200
            val entry = "[${str(p.name)},${n(x)},${n(z)},${a(p.yaw)}]"; if (lastMapPos.put(p.name, entry) != entry) { if (count++ > 0) sb.append(','); sb.append(entry) }
        }
        if (count > 0) emit("""{"k":"mp","t":$tick,"d":[$sb]}""")
    }

    private val seenIds = IntOpenHashSet(); private val goneIds = IntArrayList(); private val moved = StringBuilder()
    private fun recordEntities(level: ClientLevel) {
        seenIds.clear(); moved.setLength(0); var movedCount = 0; val me = EngineerClient.mc.player; val oddTick = tick % 2 == 1
        for (e in level.entitiesForRendering()) {
            if (e is Player || !e.x.isFinite() || !e.y.isFinite() || !e.z.isFinite()) continue
            val id = e.id; seenIds.add(id); val t = tracked.get(id); val c = e.customName; val name: String; val colored: String
            if (t != null && t.nameComp === c) { name = t.plain; colored = t.name }
            else { name = c?.string ?: ""; colored = c?.let(ADR::legacyText) ?: ""; if (t != null) { t.nameComp = c; t.plain = name } }
            val headYaw = if (e is LivingEntity) e.yHeadRot else e.yRot
            if (t == null) {
                val flight = when { name.isNotEmpty() -> NO_FLIGHT; e is AbstractArrow -> if ((e as ArrowInGroundInvoker).`ec$isInGround`()) NO_FLIGHT else ARROW; e is AbstractHurtingProjectile -> POWERED; else -> NO_FLIGHT }
                val tr = Tracked(q(e.x), q(e.y), q(e.z), deg(e.yRot), colored, deg(headYaw), flight, c, name); tracked.put(id, tr)
                if (e is AbstractHurtingProjectile && flight == POWERED) { tr.accel = Math.round(e.accelerationPower * 10000) / 10000.0; tr.inertia = if (e is WitherSkull && e.isDangerous) 0.73 else 0.95 }
                if (flight != NO_FLIGHT) { tr.launch(e.x, e.y, e.z, e.deltaMovement); emit("""{"k":"spawn","t":$tick,"id":$id,"type":${str(typeOf(e))}${tr.flight()}}"""); continue }
                val block = (e as? FallingBlockEntity)?.let { ",\"block\":" + str(BlockStateParser.serialize(it.blockState)) } ?: ""
                val item = (e as? ItemEntity)?.item?.let { ",\"item\":" + str(it.hoverName.string.replace(AdrCodec.FORMAT_CODES, "")) + ",\"itemId\":" + str(vanillaId(it)) } ?: ""
                val named = if (name.isEmpty()) "" else ",\"name\":${str(name)}${if (colored.isNotEmpty() && colored != name) ",\"c\":${str(colored)}" else ""}"
                emit("""{"k":"spawn","t":$tick,"id":$id,"type":${str(typeOf(e))}$named,"x":${n(e.x)},"y":${n(e.y)},"z":${n(e.z)},"yaw":${w(e.yRot)}${if (e is LivingEntity) ",\"headYaw\":" + w(headYaw) else ""}${if (e is LivingEntity && e.isBaby) ",\"baby\":1" else ""}$block$item}""")
                if (e is ArmorStand) {
                    recordStand(e, tr)
                    for (back in intArrayOf(1, 3)) {
                        val mob = level.getEntity(id - back) as? LivingEntity ?: continue; if (mob is ArmorStand || mob is Player) continue
                        val dx = q(e.x - mob.x); val dy = q(e.y - mob.y); val dz = q(e.z - mob.z)
                        if (kotlin.math.abs(dx) <= 0.05 && kotlin.math.abs(dz) <= 0.05 && dy in 0.0..4.0) { tr.tagMob = mob.id; tr.tagDx = dx; tr.tagDy = dy; tr.tagDz = dz; emit("""{"k":"tag","t":$tick,"id":$id,"of":${mob.id},"dx":$dx,"dy":$dy,"dz":$dz}"""); break }
                    }
                }
                if (e is ItemFrame) recordFrame(e, tr); continue
            }
            if (t.ballistic) {
                if (!(e is AbstractArrow && (e as ArrowInGroundInvoker).`ec$isInGround`())) {
                    t.fly(); if (e.x == t.lx && e.y == t.ly && e.z == t.lz) continue
                    val dx = e.x - t.px; val dy = e.y - t.py; val dz = e.z - t.pz
                    if (dx * dx + dy * dy + dz * dz > ARC_SLACK * ARC_SLACK) { t.launch(e.x, e.y, e.z, e.deltaMovement); emit("""{"k":"arc","t":$tick,"id":$id${t.flight()}}""") }; continue
                }
                t.flight = NO_FLIGHT
            }
            if (e is LivingEntity && (e !is ArmorStand || (!e.isMarker && (!e.isInvisible || e.showArms() || !e.getItemBySlot(EquipmentSlot.HEAD).isEmpty || !e.mainHandItem.isEmpty || t.eqStacks != null)))) {
                equipDiff(e, t.eqStacks) { t.eqStacks = it }?.let { (same, body) -> val prev = t.eqKey; t.eqKey = same; if (prev != same && !(prev == null && body == NO_EQUIPMENT)) emit("""{"k":"eq","t":$tick,"id":$id,"eq":$body}""") }
            }
            if (e is ArmorStand) recordStand(e, t); if (e is ItemFrame) recordFrame(e, t)
            if (colored != t.name) { t.name = colored; emit("""{"k":"name","t":$tick,"id":$id,"name":${str(name)}${if (colored.isNotEmpty() && colored != name) ",\"c\":${str(colored)}" else ""}}""") }
            val qx = q(e.x); val qy = q(e.y); val qz = q(e.z); val qYaw = deg(e.yRot); val qHead = deg(headYaw)
            if (t.tagMob != Int.MIN_VALUE) {
                val mob = level.getEntity(t.tagMob)
                if (mob != null && kotlin.math.abs(mob.x + t.tagDx - e.x) < 0.006 && kotlin.math.abs(mob.y + t.tagDy - e.y) < 0.006 && kotlin.math.abs(mob.z + t.tagDz - e.z) < 0.006) { t.x = qx; t.y = qy; t.z = qz; continue }
                t.tagMob = Int.MIN_VALUE; emit("""{"k":"tag","t":$tick,"id":$id,"of":null}""")
            }
            if (oddTick && me != null && e.distanceToSqr(me) > FAR_HALF * FAR_HALF) continue
            if (qx != t.x || qy != t.y || qz != t.z || qYaw != t.yaw || qHead != t.headYaw) {
                t.x = qx; t.y = qy; t.z = qz; t.yaw = qYaw; t.headYaw = qHead; if (movedCount++ > 0) moved.append(',')
                moved.append('[').append(id).append(','); AdrCodec.appendCompact2(moved, e.x).append(','); AdrCodec.appendCompact2(moved, e.y).append(',')
                AdrCodec.appendCompact2(moved, e.z).append(',').append(qYaw.toInt()); if (e is LivingEntity) moved.append(',').append(qHead.toInt()); moved.append(']')
            }
        }
        if (movedCount > 0) emit("""{"k":"e","t":$tick,"d":[$moved]}""")
        if (tracked.size == seenIds.size) return; goneIds.clear(); val it = tracked.keys.intIterator(); while (it.hasNext()) { val id = it.nextInt(); if (!seenIds.contains(id)) goneIds.add(id) }
        for (i in 0 until goneIds.size) { val id = goneIds.getInt(i); tracked.remove(id); emit("""{"k":"gone","t":$tick,"id":$id}""") }
    }
    private fun recordFrame(f: ItemFrame, t: Tracked) { val item = f.item; val rot = f.rotation; if (t.frameStack === item && t.frameRot == rot) return; t.frameStack = item; t.frameRot = rot; val entry = """"item":${str(vanillaId(item))},"rot":$rot"""; if (entry != t.frameEntry) { t.frameEntry = entry; emit("""{"k":"frame","t":$tick,"id":${f.id},$entry}""") } }
    private fun recordStand(e: ArmorStand, t: Tracked) {
        val f = (if (e.isSmall) 1 else 0) or (if (e.isInvisible) 2 else 0) or (if (e.showArms()) 4 else 0) or (if (!e.showBasePlate()) 8 else 0) or (if (e.isMarker) 16 else 0)
        val p = t.standPoses; if (t.standF == f && p != null && p[0] === e.headPose && p[1] === e.bodyPose && p[2] === e.leftArmPose && p[3] === e.rightArmPose && p[4] === e.leftLegPose && p[5] === e.rightLegPose) return
        t.standF = f; t.standPoses = arrayOf(e.headPose, e.bodyPose, e.leftArmPose, e.rightArmPose, e.leftLegPose, e.rightLegPose)
        val psb = StringBuilder(96); for (r in t.standPoses!!) { if (psb.isNotEmpty()) psb.append(','); AdrCodec.appendFixed(psb, r.x().toDouble(), 1).append(','); AdrCodec.appendFixed(psb, r.y().toDouble(), 1).append(','); AdrCodec.appendFixed(psb, r.z().toDouble(), 1) }
        val body = """"f":$f,"pose":[$psb]"""; if (body != t.standBody) { t.standBody = body; emit("""{"k":"stand","t":$tick,"id":${e.id},$body}""") }
    }

    private val lastSkull = HashMap<BlockPos, String>(); private val freshSkulls = HashMap<BlockPos, Int>()
    private fun emitSkull(pos: BlockPos, tex: String) { if (lastSkull.put(pos, tex) != tex) emit("""{"k":"skull","t":$tick,"x":${pos.x},"y":${pos.y},"z":${pos.z},"tex":${str(tex)}}""") }
    private fun recordSkulls(level: ClientLevel) {
        val player = EngineerClient.mc.player ?: return; val cx = player.blockPosition().x shr 4; val cz = player.blockPosition().z shr 4; val fresh = freshSkulls.entries.iterator()
        while (fresh.hasNext()) {
            val (pos, at) = fresh.next(); val tex = (level.getBlockEntity(pos) as? SkullBlockEntity)?.ownerProfile?.let { texturesOf(it.partialProfile().properties()) }
            if (tex == null) { if (tick - at > FRESH_TICKS) fresh.remove(); continue }; fresh.remove(); emitSkull(pos, tex)
        }
        val slice = tick % 20
        for (x in cx - SKULL_CHUNKS..cx + SKULL_CHUNKS) for (z in cz - SKULL_CHUNKS..cz + SKULL_CHUNKS) {
            if (Math.floorMod(x * 7 + z, 20) != slice) continue; val chunk = level.chunkSource.getChunk(x, z, ChunkStatus.FULL, false) ?: continue
            for (be in chunk.blockEntities.values) if (be is SkullBlockEntity) be.ownerProfile?.let { texturesOf(it.partialProfile().properties()) }?.let { emitSkull(be.blockPos.immutable(), it) }
        }
    }
    private inline fun equipDiff(e: LivingEntity, was: Array<ItemStack>?, save: (Array<ItemStack>) -> Unit): Pair<String, String>? {
        val m = e.mainHandItem; val h = e.getItemBySlot(EquipmentSlot.HEAD); val c = e.getItemBySlot(EquipmentSlot.CHEST); val l = e.getItemBySlot(EquipmentSlot.LEGS); val f = e.getItemBySlot(EquipmentSlot.FEET)
        if (was != null && was[0] === m && was[1] === h && was[2] === c && was[3] === l && was[4] === f) return null
        if (was != null) { was[0] = m; was[1] = h; was[2] = c; was[3] = l; was[4] = f } else save(arrayOf(m, h, c, l, f))
        val headTex = h.get(DataComponents.PROFILE)?.let { texturesOf(it.partialProfile().properties()) }
        val body = "[${str(vanillaId(m))},${str(vanillaId(h))},${str(vanillaId(c))},${str(vanillaId(l))},${str(vanillaId(f))}]" + (headTex?.let { ",\"headTex\":${str(it)}" } ?: "")
        return body.replace(AdrCodec.DYE_RE, "") to body
    }
    private fun vanillaId(stack: ItemStack): String {
        if (stack.isEmpty) return ""
        val modelId = stack.get(DataComponents.ITEM_MODEL); val model = modelId?.takeIf { it.namespace == "minecraft" }?.toString()
        var id = model ?: BuiltInRegistries.ITEM.getKey(stack.item).toString(); if (modelId != null && model == null) id += "@$modelId"
        val dye = stack.get(DataComponents.DYED_COLOR) ?: return id; return id + "#" + Integer.toHexString((dye.rgb() and 0xFFFFFF) or 0x1000000).substring(1)
    }
    private val skinHashes = HashMap<String, String>()
    private fun texturesOf(props: PropertyMap): String? {
        val value = props.get("textures").firstOrNull()?.value() ?: return null
        return skinHashes.getOrPut(value) {
            runCatching { val skin = JsonParser.parseString(String(Base64.getDecoder().decode(value))).asJsonObject["textures"].asJsonObject["SKIN"].asJsonObject; val hash = skin["url"].asString.substringAfterLast('/'); if (!hash.matches(SKIN_HASH)) value else hash + if (skin["metadata"]?.asJsonObject?.get("model")?.asString == "slim") ":s" else "" }.getOrDefault(value)
        }
    }
    private fun paletteIndex(state: BlockState) = palette.getOrPut(state) { palette.size.also { emit("""{"k":"pal","i":$it,"s":${str(BlockStateParser.serialize(state))}}""") } }
    private fun typeOf(e: Entity) = BuiltInRegistries.ENTITY_TYPE.getKey(e.type).toString()
    private fun n(v: Double) = AdrCodec.fixed(v, 3); private fun q(v: Double) = Math.round(v * 100) / 100.0; private fun m(v: Double) = AdrCodec.compact2(v)
    private fun deg(v: Float) = Math.round(Mth.wrapDegrees(v)).toFloat(); private fun w(v: Float) = a(Mth.wrapDegrees(v)); private fun a(v: Float) = AdrCodec.fixed(v.toDouble(), 1)
    private fun f2(v: Float) = AdrCodec.fixed(v.toDouble(), 2); private fun str(s: String) = AdrCodec.jsonString(s)

    private companion object {
        const val ABANDON_AFTER_TICKS = 20 * 60; const val MORT = "[NPC] Mort: Here, I found this map when I first entered the dungeon."
        const val ARC_SLACK = 0.1; const val NO_FLIGHT = 0; const val ARROW = 1; const val POWERED = 2; const val FRAME_NS = 16_000_000L
        const val FAR_HALF = 32; const val SKULL_CHUNKS = 12; const val FRESH_SKULLS = 4096; const val FRESH_TICKS = 5
        const val NO_EQUIPMENT = """["","","","",""]"""; val SKIN_HASH = Regex("[0-9a-f]{20,80}")
        val SS_BUTTONS = listOf(BlockPos(110, 121, 91)) + (120..123).flatMap { y -> (92..95).map { z -> BlockPos(110, y, z) } }
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")
    }
}

class GeometryCapture(private val emit: (String) -> Unit) {
    private val spots = IntArray(120).also { a -> var k = 0; for (i in 1..5) for (j in 0..5) { val g = GRID_ORIGIN - 1 + 32 * i; val m = GRID_ORIGIN + 32 * j + 15; a[k++] = g; a[k++] = m; a[k++] = m; a[k++] = g } }
    private val done = BooleanArray(60); private val sb = StringBuilder(256)
    fun tick(level: ClientLevel, t: Int) {
        if (t % 10 != 0) return; sb.setLength(0)
        for (i in 0 until 60) {
            if (done[i]) continue; val x = spots[i * 2]; val z = spots[i * 2 + 1]; if (level.chunkSource.getChunk(x shr 4, z shr 4, ChunkStatus.FULL, false) == null) continue; done[i] = true
            val top = level.getBlockState(BlockPos(x, 73, z)); val door = level.getBlockState(BlockPos(x, 69, z)).block
            val what = when { top.isAir -> "-"; door == Blocks.COAL_BLOCK -> "w"; door == Blocks.DYED_TERRACOTTA.red() -> "b"; door is InfestedBlock -> "e"; door == Blocks.BARRIER -> "f"; else -> "n" }
            if (sb.isNotEmpty()) sb.append(','); sb.append('[').append(x).append(',').append(z).append(",\"").append(what).append("\","); AdrCodec.jsonStr(sb, if (top.isAir) "" else BuiltInRegistries.BLOCK.getKey(top.block).toString()).append(']')
        }
        if (sb.isNotEmpty()) emit("""{"k":"dslots","t":$t,"d":[$sb]}""")
    }
    companion object { const val GRID_ORIGIN = -200; fun jsonString(s: String) = AdrCodec.jsonString(s) }
}

class HudCapture(private val emit: (String) -> Unit) {
    private val tabRows = ArrayList<String>(); private val tabComps = ArrayList<Component?>(); private val tabScratch = ArrayList<PlayerInfo>(80)
    private val lastTabInfos = ArrayList<PlayerInfo>(80); private val lastTabRawComps = ArrayList<Component?>(80)
    private val lastTabTeams = ArrayList<PlayerTeam?>(80); private val lastTabPrefixes = ArrayList<Component?>(80)
    private val lastTabSuffixes = ArrayList<Component?>(80); private val lastTabOrders = IntArrayList(80)
    private val sideRows = ArrayList<String>(); private val sideScratch = ArrayList<PlayerScoreEntry>(16); private val sideRefs = ArrayList<Any?>()
    private val sb = StringBuilder(512); private var sideTitle = ""; private var sideTitleComp: Component? = null
    private val bars = Object2IntOpenHashMap<UUID>().apply { defaultReturnValue(-1) }; private val barProgress = Int2IntOpenHashMap().apply { defaultReturnValue(Int.MIN_VALUE) }; private var actionBar = ""

    fun tick(t: Int) { tab(t); sidebar(t) }
    private fun tab(t: Int) {
        val infos = EngineerClient.mc.connection?.listedOnlinePlayers ?: return
        if (infos.size == lastTabInfos.size) {
            var unchanged = true; var idx = 0
            for (info in infos) {
                val comp = info.tabListDisplayName; val team = info.team
                if (info !== lastTabInfos[idx] || comp !== lastTabRawComps[idx] || team !== lastTabTeams[idx] ||
                    info.tabListOrder != lastTabOrders.getInt(idx) ||
                    (comp == null && (team?.playerPrefix !== lastTabPrefixes[idx] || team?.playerSuffix !== lastTabSuffixes[idx]))
                ) { unchanged = false; break }
                idx++
            }
            if (unchanged) return
        }
        lastTabInfos.clear(); lastTabRawComps.clear(); lastTabTeams.clear()
        lastTabPrefixes.clear(); lastTabSuffixes.clear(); lastTabOrders.clear(); tabScratch.clear()
        for (info in infos) {
            val team = info.team
            lastTabInfos.add(info); lastTabRawComps.add(info.tabListDisplayName); lastTabTeams.add(team)
            lastTabPrefixes.add(team?.playerPrefix); lastTabSuffixes.add(team?.playerSuffix)
            lastTabOrders.add(info.tabListOrder); tabScratch.add(info)
        }
        tabScratch.sortWith(ORDER)
        val limit = minOf(tabScratch.size, 80); val was = tabRows.size; sb.setLength(0)
        for (i in 0 until limit) {
            val info = tabScratch[i]; val comp = info.tabListDisplayName; if (i < tabComps.size && comp != null && comp === tabComps[i]) continue
            val text = ADR.legacyText(comp ?: PlayerTeam.formatNameForTeam(info.team, Component.literal(info.profile.name())))
            if (i < tabComps.size) tabComps[i] = comp else tabComps.add(comp); if (i < tabRows.size && tabRows[i] == text) continue
            if (i < tabRows.size) tabRows[i] = text else tabRows.add(text); if (sb.isNotEmpty()) sb.append(','); sb.append('[').append(i).append(','); AdrCodec.jsonStr(sb, text).append(']')
        }
        val resized = limit != was; while (tabRows.size > limit) { tabRows.removeAt(tabRows.size - 1); tabComps.removeAt(tabComps.size - 1) }
        if (sb.isNotEmpty() || resized) emit("""{"k":"tab","t":$t${if (resized) ",\"n\":$limit" else ""},"d":[$sb]}""")
    }
    private fun sidebar(t: Int) {
        val board = EngineerClient.mc.level?.scoreboard ?: return; val obj = board.getDisplayObjective(DisplaySlot.SIDEBAR); val titleComp = obj?.displayName
        val title = if (titleComp === sideTitleComp) sideTitle else (titleComp?.let(ADR::legacyText) ?: "").also { sideTitleComp = titleComp }
        sideScratch.clear(); if (obj != null) { for (s in board.listPlayerScores(obj)) if (!s.isHidden) sideScratch.add(s); sideScratch.sortWith(SIDEBAR_ORDER) }
        val limit = minOf(sideScratch.size, 15); val was = sideRows.size; sb.setLength(0)
        for (i in 0 until limit) {
            val entry = sideScratch[i]; val ownerName = entry.ownerName(); val team = board.getPlayersTeam(entry.owner())
            val p = team?.playerPrefix; val s = team?.playerSuffix; val c: Any? = team?.color; val b = i * 5
            if (i < sideRows.size && ownerName === sideRefs[b] && team === sideRefs[b + 1] && p === sideRefs[b + 2] && s === sideRefs[b + 3] && c == sideRefs[b + 4]) continue
            if (b < sideRefs.size) { sideRefs[b] = ownerName; sideRefs[b + 1] = team; sideRefs[b + 2] = p; sideRefs[b + 3] = s; sideRefs[b + 4] = c } else { sideRefs.add(ownerName); sideRefs.add(team); sideRefs.add(p); sideRefs.add(s); sideRefs.add(c) }
            val text = ADR.legacyText(PlayerTeam.formatNameForTeam(team, ownerName)); if (i < sideRows.size && sideRows[i] == text) continue
            if (i < sideRows.size) sideRows[i] = text else sideRows.add(text); if (sb.isNotEmpty()) sb.append(','); sb.append('[').append(i).append(','); AdrCodec.jsonStr(sb, text).append(']')
        }
        val resized = limit != was; while (sideRows.size > limit) { sideRows.removeAt(sideRows.size - 1); repeat(5) { sideRefs.removeAt(sideRefs.size - 1) } }
        val retitled = title != sideTitle; sideTitle = title
        if (sb.isNotEmpty() || resized || retitled) emit("""{"k":"sb","t":$t${if (retitled) ",\"title\":${AdrCodec.jsonString(title)}" else ""}${if (resized) ",\"n\":$limit" else ""},"d":[$sb]}""")
    }
    fun bossBar(t: Int, id: UUID, name: Component?, progress: Float?, removed: Boolean) {
        var i = bars.getInt(id); if (i < 0) { i = bars.size; bars.put(id, i) }
        if (removed) { barProgress.remove(i); emit("""{"k":"bar","t":$t,"i":$i,"x":1}"""); return }
        val p = progress?.let { Math.round(it * 1000) }; val pChanged = p != null && barProgress.put(i, p) != p; if (name == null && !pChanged) return
        sb.setLength(0); sb.append("""{"k":"bar","t":$t,"i":$i"""); if (name != null) { sb.append(",\"m\":"); AdrCodec.jsonStr(sb, ADR.legacyText(name)) }; if (pChanged) sb.append(",\"p\":").append(p!! / 1000.0); emit(sb.append('}').toString())
    }
    fun title(t: Int, sub: Boolean, text: Component?) = emit("""{"k":"${if (sub) "sub" else "title"}","t":$t,"m":${AdrCodec.jsonString(text?.let(ADR::legacyText) ?: "")}}""")
    fun actionBar(t: Int, text: Component) { val s = ADR.legacyText(text); if (s != actionBar) { actionBar = s; emit("""{"k":"ab","t":$t,"m":${AdrCodec.jsonString(s)}}""") } }
    private companion object {
        val ORDER: Comparator<PlayerInfo> = compareBy<PlayerInfo> { -it.tabListOrder }.thenBy { if (it.gameMode == GameType.SPECTATOR) 1 else 0 }.thenBy { it.team?.name ?: "" }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.profile.name() }
        val SIDEBAR_ORDER: Comparator<PlayerScoreEntry> = compareByDescending<PlayerScoreEntry> { it.value() }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.owner() }
    }
}

class Probes(private val emit: (() -> String) -> Unit) {
    private val done = HashSet<String>()
    fun tick(level: ClientLevel, t: Int) {
        if (t % 20 != 0) return
        for (room in DungeonScan.rooms) {
            if (room.type != RoomType.PUZZLE) continue; val name = room.name ?: continue; if (name !in ROOMS || name in done) continue
            val tile = room.tiles.firstOrNull() ?: continue; val x0 = GeometryCapture.GRID_ORIGIN + 32 * tile.x; val z0 = GeometryCapture.GRID_ORIGIN + 32 * tile.z
            if (!AdrCodec.chunksLoaded(level, x0, z0, SIDE, SIDE)) continue; done += name
            val cx0 = x0 shr 4; val cz0 = z0 shr 4; val sy0 = Y0 shr 4
            val sec = Array(((x0 + SIDE - 1) shr 4) - cx0 + 1) { cx -> Array(((z0 + SIDE - 1) shr 4) - cz0 + 1) { cz -> val ch = level.getChunk(cx0 + cx, cz0 + cz); Array(((Y0 + H - 1) shr 4) - sy0 + 1) { sy -> ch.getSection(ch.getSectionIndexFromSectionY(sy0 + sy)).states.copy() } } }
            emit { line(t, name, x0, z0) { x, y, z -> sec[(x shr 4) - cx0][(z shr 4) - cz0][(y shr 4) - sy0].get(x and 15, y and 15, z and 15) } }
        }
    }
    private fun line(t: Int, name: String, x0: Int, z0: Int, block: (Int, Int, Int) -> BlockState): String {
        val palIdx = Object2IntOpenHashMap<BlockState>(64).apply { defaultReturnValue(-1) }; val pal = ArrayList<BlockState>(64); val rle = StringBuilder(4096); var last = -1; var run = 0
        for (y in Y0 until Y0 + H) for (z in z0 until z0 + SIDE) for (x in x0 until x0 + SIDE) {
            val st = block(x, y, z); var i = palIdx.getInt(st); if (i < 0) { i = pal.size; palIdx.put(st, i); pal.add(st) }
            if (i == last) { run++; continue }; if (run > 0) { if (rle.isNotEmpty()) rle.append(','); rle.append(last).append(',').append(run) }; last = i; run = 1
        }
        if (run > 0) { if (rle.isNotEmpty()) rle.append(','); rle.append(last).append(',').append(run) }
        val palSb = StringBuilder(pal.size * 24); for (idx in pal.indices) { if (idx > 0) palSb.append(','); palSb.append(synchronized(STATE_JSON) { STATE_JSON.getOrPut(pal[idx]) { AdrCodec.jsonString(BlockStateParser.serialize(pal[idx])) } }) }
        return """{"k":"probe","t":$t,"what":"room","name":${AdrCodec.jsonString(name)},"at":[$x0,$Y0,$z0],"size":[$SIDE,$H,$SIDE],"pal":[$palSb],"rle":[$rle]}"""
    }
    private companion object { val ROOMS = setOf("Boulder", "Water Board"); const val SIDE = 31; const val Y0 = 50; const val H = 50; val STATE_JSON = IdentityHashMap<BlockState, String>() }
}

object RoomKeys {
    private val cores = Long2IntOpenHashMap()
    fun reset() = cores.clear()
    fun core(room: DungeonRoom): Int? {
        val data = room.data ?: return null; if (room.shape != RoomShape.OneByOne || data.cores.size < 2) return null
        val tile = room.tiles.firstOrNull() ?: return null; val k = (tile.x.toLong() shl 32) or (tile.z.toLong() and 0xffffffffL); if (cores.containsKey(k)) return cores.get(k)
        val cx = (tile.x - 6) * 2; val cz = (tile.z - 6) * 2; val chunk = EngineerClient.mc.level?.chunkSource?.getChunk(cx, cz, ChunkStatus.FULL, false) as? LevelChunk ?: return null
        val core = WorldScan.getRoomCore(chunk, IVec2(cx * 16 + 7, cz * 16 + 7)).first; if (core !in data.cores) return null; cores.put(k, core); return core
    }
    fun rotationKnown(room: DungeonRoom) = room.shape != RoomShape.OneByOne || room.clayPos != null || room.data?.name == "Fairy"
    fun key(room: DungeonRoom): String? {
        val name = room.data?.name ?: return null; val rotation = room.rotation ?: return null; if (!rotationKnown(room)) return null
        if (room.shape != RoomShape.OneByOne || (room.data?.cores?.size ?: 0) <= 1) return "$name|${rotation.name}"
        return "$name|${rotation.name}|${core(room) ?: return null}"
    }
}
