package com.engineerclient.adr

import com.engineerclient.EngineerClient
import com.google.gson.JsonParser
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.utils.itemId
import com.adm.utils.skyblock.Island
import com.adm.utils.skyblock.LocationUtils
import com.adm.utils.skyblock.dungeon.DungeonUtils
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.core.BlockPos
import net.minecraft.core.Rotations
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.item.FallingBlockEntity
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.decoration.ItemFrame
import net.minecraft.world.item.ItemStack
import net.minecraft.world.entity.player.Player
import com.engineerclient.mixin.ArrowInGroundInvoker
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.entity.projectile.hurtingprojectile.AbstractHurtingProjectile
import net.minecraft.world.entity.projectile.hurtingprojectile.WitherSkull
import net.minecraft.util.Mth
import net.minecraft.world.level.block.AbstractSkullBlock
import net.minecraft.world.level.block.entity.SkullBlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.status.ChunkStatus
import java.io.BufferedWriter
import java.io.OutputStreamWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import java.util.zip.GZIPOutputStream

// One session = one world from load. File: gzipped JSONL, line {k:kind, t:client ticks since world load (run events), ...}; read by ADR site viewer.
// Lines buffer in memory until DungeonUtils.inDungeons, then file opens + backlog flushed (recording still starts at load). Known non-dungeon or ABANDON_AFTER_TICKS (1 min) w/o one -> dropped, no disk.
// Disk I/O on one writer thread; client thread builds strings, hands one batch per tick.
class RunRecorder(
    private val dir: Path,
    private val captureGeometry: Boolean,
    private val onSaved: (Path) -> Unit = {},
) {
    // Mobs farther than this (blocks) written every other tick. Captured once per recording (the meta line records it, so a
    // setting change mid-run cannot desync the viewer). Guessed: Tick Engine > Entities > ADR Far Distance.
    private val farHalf = AdrStats.farHalf
    private val farHalfSq = (farHalf * farHalf).toDouble()


    private var tick = 0

    init { com.engineerclient.cleargallery.ClearCapture.begin() }
    private var confirmed = false
    var abandoned = false
        private set
    private val backlog = ArrayList<Any>()

    private val io = Executors.newSingleThreadExecutor { Thread(it, "engineerclient-adr-writer").apply { isDaemon = true } }
    private var writer: BufferedWriter? = null
    private var tempFile: Path? = null
    private var linesWritten = 0L

    private val startedAt = LocalDateTime.now()
    // Dungeon began = Mort's map line, a boss line, or 2nd room. Party leaving/warping from start room (unready, requeue) gives none -> not a run (finish discards).
    private var began = false
    private val roomsSeen = HashSet<String>()
    private var floorName: String? = null
    private var partyKey = ""

    private class Tracked(var x: Double, var y: Double, var z: Double, var yaw: Float, var name: String, var headYaw: Float, var flight: Int = NO_FLIGHT) {
        val ballistic get() = flight != NO_FLIGHT
        // Viewer re-runs game physics from last written flight; new line only when projectile strays > ARC_SLACK.
        var px = 0.0; var py = 0.0; var pz = 0.0; var vx = 0.0; var vy = 0.0; var vz = 0.0
        var accel = 0.0; var inertia = 0.0
        // Client position at launch: until client moves it (server updates skulls every few t) it hasn't strayed.
        var lx = Double.NaN; var ly = Double.NaN; var lz = Double.NaN
        fun launch(x: Double, y: Double, z: Double, v: net.minecraft.world.phys.Vec3) {
            lx = x; ly = y; lz = z
            px = r(x, 1000.0); py = r(y, 1000.0); pz = r(z, 1000.0); vx = r(v.x, 10000.0); vy = r(v.y, 10000.0); vz = r(v.z, 10000.0)
        }
        fun fly() {
            if (flight == ARROW) {
                // Arrows: move, v*=0.99, vy-=0.05 (blocks/t).
                px += vx; py += vy; pz += vz; vx *= 0.99; vy = vy * 0.99 - 0.05; vz *= 0.99
            } else {
                // Skulls/fireballs: v += accel along dir, v*=inertia, move.
                val len = Math.sqrt(vx * vx + vy * vy + vz * vz)
                if (len > 1e-9) { vx += vx / len * accel; vy += vy / len * accel; vz += vz / len * accel }
                vx *= inertia; vy *= inertia; vz *= inertia
                px += vx; py += vy; pz += vz
            }
        }
        fun flight() = ",\"x\":$px,\"y\":$py,\"z\":$pz,\"v\":[$vx,$vy,$vz]" + if (flight == POWERED) ",\"a\":$accel,\"i\":$inertia" else ""
        private fun r(v: Double, s: Double) = Math.round(v * s) / s
    }
    private val tracked = Int2ObjectOpenHashMap<Tracked>()

    // Rooms are in server's room library; run only records doorways (GeometryCapture).
    private val geometry = GeometryCapture(::emit)
    val hud = HudCapture(::emit)
    private val probes = Probes(::emitLater)
    private val palette = HashMap<BlockState, Int>()

    fun onTick(level: ClientLevel) {
        flushFrames()
        flushMouse()
        tick++
        if (!confirmed && com.engineerclient.p3sim.P3Sim.inSim) {
            // Never record P3 Sim as Hypixel run: ADM is told it's F7 there.
            abandon(); return
        } else if (!confirmed) {
            if (DungeonUtils.inDungeons) confirm()
            // Area known ~1-2 s after load; known non-dungeon dropped at once.
            else if (tick > ABANDON_AFTER_TICKS || !LocationUtils.isCurrentArea(Island.Unknown)) { abandon(); return }
        }
        // Viewer assumes 50 ms/t from last "time" line (interpolated between two) -> write only when >50 ms off.
        val now = System.currentTimeMillis()
        if (lastClockTick < 0 || Math.abs(now - (lastClockMs + (tick - lastClockTick) * 50L)) > 50) {
            emit("""{"k":"time","t":$tick,"ms":$now}""")
            lastClockMs = now; lastClockTick = tick
        }
        // Viewer assumes +1 server tick per client tick since last "st" (meta "stx") -> write only when server lags/catches up.
        val st = serverTicks
        if (st != lastServerTicks + (tick - lastServerTickAt)) emit("""{"k":"st","t":$tick,"n":$st}""")
        lastServerTicks = st; lastServerTickAt = tick
        recordEther()
        recordFloorAndParty()
        if (tick % 10 == 0) recordRooms()
        recordPlayers(level)
        recordHotbar()
        recordSwings(level)
        if (tick % 5 == 0) recordMapPlayers()
        recordEntities(level)
        if (confirmed) recordSkulls(level)
        if (confirmed && captureGeometry) geometry.tick(level, tick)
        hud.tick(tick)
        if (confirmed) probes.tick(level, tick)
        flushPending()
    }

    // Own camera per rendered frame (mouse turns between ticks), flushed once/t as "cam". Still frames dropped except last before a move -> replay holds still, no drift.
    private val frames = StringBuilder()
    private var lastFrameYaw = Float.NaN
    private var lastFramePitch = Float.NaN
    private var hasHeldFrame = false
    private var heldPartialTick = 0f
    private var heldYaw = 0f
    private var heldPitch = 0f
    private var lastFrameNs = 0L

    fun onFrame(partialTick: Float, yaw: Float, pitch: Float) {
        // Cap = ADR Camera FPS (20-160) regardless of game fps; interval slightly short so uneven frame times keep every frame.
        val now = System.nanoTime()
        if (now - lastFrameNs < 960_000_000L / ADR.cameraFps.coerceIn(20, 160)) return
        lastFrameNs = now
        if (yaw == lastFrameYaw && pitch == lastFramePitch) {
            heldPartialTick = partialTick
            heldYaw = yaw
            heldPitch = pitch
            hasHeldFrame = true
            return
        }
        if (hasHeldFrame) {
            if (frames.isNotEmpty()) frames.append(',')
            frames.append('[').append(f2(heldPartialTick)).append(',').append(f2(Mth.wrapDegrees(heldYaw))).append(',').append(f2(heldPitch)).append(']')
            hasHeldFrame = false
        }
        lastFrameYaw = yaw; lastFramePitch = pitch
        if (frames.isNotEmpty()) frames.append(',')
        frames.append('[').append(f2(partialTick)).append(',').append(f2(Mth.wrapDegrees(yaw))).append(',').append(f2(pitch)).append(']')
    }

    private fun flushFrames() {
        if (frames.isEmpty()) return
        emit("""{"k":"cam","t":$tick,"d":[$frames]}""")
        frames.setLength(0)
    }

    fun onBlockUpdate(pos: BlockPos, state: BlockState) {
        if (state.block is AbstractSkullBlock && freshSkulls.size < FRESH_SKULLS) freshSkulls.putIfAbsent(pos.immutable(), tick)
        emit("""{"k":"block","t":$tick,"x":${pos.x},"y":${pos.y},"z":${pos.z},"s":${paletteIndex(state)}}""")
    }

    // Server tick count (ADM per-tick ping), written on change; split/tick timers count these, lag behind client ticks when server lags.
    @Volatile private var serverTicks = 0
    private var lastServerTicks = 0
    private var lastServerTickAt = 0
    private var lastClockMs = 0L
    private var lastClockTick = -1
    fun onServerTick() { serverTicks++ }

    // Network thread reads (pings counted there).
    val serverTickCount: Int get() = serverTicks
    val currentTick: Int get() = tick
    val isConfirmed: Boolean get() = confirmed
    // Saved file name prefix.
    val stamp: String get() = startedAt.format(STAMP)

    fun onSlotClick(slot: Int, button: Int, type: String) =
        emit("""{"k":"slotclick","t":$tick,"slot":$slot,"button":$button,"type":${str(type)}}""")

    fun onBlockUse(pos: BlockPos) = emit("""{"k":"use","t":$tick,"x":${pos.x},"y":${pos.y},"z":${pos.z}}""")

    // Absolute dest; rel = axes packet gave relative to you when unresolved.
    fun onTeleport(x: Double, y: Double, z: Double, yaw: Float, pitch: Float, rel: List<String>) {
        val r = if (rel.isEmpty()) "" else rel.joinToString(",", ",\"rel\":[", "]") { str(it) }
        emit("""{"k":"tp","t":$tick,"x":${n(x)},"y":${n(y)},"z":${n(z)},"yaw":${w(yaw)},"pitch":${a(pitch)}$r}""")
    }

    // Secret bats squeak at vol 0.1.
    fun onBatSound(x: Double, y: Double, z: Double, volume: Float) =
        emit("""{"k":"batsound","t":$tick,"x":${n(x)},"y":${n(y)},"z":${n(z)},"v":${f2(volume)}}""")

    fun onPickup(itemId: Int, collectorId: Int) {
        val by = EngineerClient.mc.level?.getEntity(collectorId)?.let { if (it is Player) str(it.name.string) else null } ?: collectorId.toString()
        emit("""{"k":"pickup","t":$tick,"id":$itemId,"by":$by}""")
    }

    // Held item's Etherwarp merge + Transmission Tuners (+1 block range each), on change.
    private var lastEther = ""
    private var lastEtherStack: ItemStack? = null
    private fun recordEther() {
        // same stack == no change: game swaps in new stack on change
        val stack = EngineerClient.mc.player?.mainHandItem
        if (stack != null && stack === lastEtherStack) return
        lastEtherStack = stack
        val tag = stack?.get(DataComponents.CUSTOM_DATA)?.copyTag()
        val entry = """"merge":${tag?.getIntOr("ethermerge", 0) ?: 0},"tuners":${tag?.getIntOr("tuned_transmission", 0) ?: 0}"""
        if (entry == lastEther) return
        lastEther = entry
        emit("""{"k":"ether","t":$tick,$entry}""")
    }

    fun onChat(message: String, colored: String? = null, n: Int? = null) {
        val c = if (colored != null && colored != message) ",\"c\":${str(colored)}" else ""
        val st = if (n != null) ",\"n\":$n" else ""
        if (!began && (message.startsWith(MORT) || message.startsWith("[BOSS] "))) began = true
        emit("""{"k":"chat","t":$tick$st,"m":${str(message)}$c}""")
    }

    // openCount = players with lid open; 0 = closes.
    fun onChestEvent(pos: BlockPos, openCount: Int) =
        emit("""{"k":"bev","t":$tick,"x":${pos.x},"y":${pos.y},"z":${pos.z},"b":$openCount}""")

    fun onRoomEnter(name: String?) {
        if (name != null && roomsSeen.add(name) && roomsSeen.size > 1) began = true
        emitRoom(name)
    }

    private fun emitRoom(name: String?) = emit("""{"k":"room","t":$tick,"name":${str(name ?: "Unknown")}}""")

    fun onGuiClose() {
        flushMouse()
        lastSlots.clear(); slotStacks = arrayOfNulls(0); lastCarried = null; lastMouseX = Float.NaN
        emit("""{"k":"guiclose","t":$tick}""")
    }

    // Open-container lines (gui layout, slot diffs, cursor item, mouse ≤60/s, clicks) let viewer redraw window; positions = GUI px from window top-left.
    fun onContainerOpen(title: String, menu: String, w: Int, h: Int, slots: List<IntArray>) {
        lastSlots.clear(); slotStacks = arrayOfNulls(0); lastCarried = null; lastMouseX = Float.NaN
        val sb = StringBuilder()
        slots.forEachIndexed { i, p -> if (i > 0) sb.append(','); sb.append('[').append(p[0]).append(',').append(p[1]).append(']') }
        emit("""{"k":"gui","t":$tick,"title":${str(title)},"menu":${str(menu)},"w":$w,"h":$h,"slots":[$sb]}""")
    }

    private val lastSlots = HashMap<Int, String>()
    private var slotStacks = arrayOfNulls<ItemStack>(0)
    private var slotCounts = IntArray(0)
    private var lastCarried: String? = null

    // Per tick while a recorded window is open: reads slots in place (no list copy), builds strings only for changed slots.
    fun onContainerTick(slots: List<net.minecraft.world.inventory.Slot>, carried: ItemStack) {
        var sb: StringBuilder? = null
        val n = slots.size
        if (slotStacks.size != n) { slotStacks = arrayOfNulls(n); slotCounts = IntArray(n) }
        for (i in 0 until n) {
            val stack = slots[i].item
            // Click prediction mutates count in place: same stack only counts as same at same count.
            if (stack === slotStacks[i] && stack.count == slotCounts[i]) continue
            slotStacks[i] = stack; slotCounts[i] = stack.count
            val entry = slotEntry(i, stack)
            if (lastSlots.put(i, entry) == entry) continue
            if (sb == null) sb = StringBuilder() else sb.append(',')
            sb.append(entry)
        }
        if (sb != null) emit("""{"k":"slots","t":$tick,"s":[$sb]}""")
        // same stack at same count = same line (vanillaId/count only change with a new stack or count)
        if (lastCarried != null && carried === lastCarriedStack && carried.count == lastCarriedCount) return
        lastCarriedStack = carried; lastCarriedCount = carried.count
        val c = """"id":${str(vanillaId(carried))},"count":${if (carried.isEmpty) 0 else carried.count}"""
        if (c != lastCarried) { lastCarried = c; emit("""{"k":"carried","t":$tick,$c}""") }
    }
    private var lastCarriedStack: ItemStack? = null
    private var lastCarriedCount = -1

    private fun slotEntry(i: Int, stack: ItemStack): String {
        val tex = stack.get(DataComponents.PROFILE)?.let { texturesOf(it.partialProfile().properties()) }
        // [index, id, count, head skin|"", plain name, glint 0/1]: terminals solve by name; Hypixel marks clicked items with glint.
        val name = if (stack.isEmpty) "" else stack.hoverName.string.replace(FORMAT_CODES, "")
        val glint = if (!stack.isEmpty && (stack.has(DataComponents.ENCHANTMENT_GLINT_OVERRIDE) || stack.hasFoil())) 1 else 0
        return "[$i,${str(vanillaId(stack))},${if (stack.isEmpty) 0 else stack.count},${str(tex ?: "")},${str(name)},$glint]"
    }

    private val mouse = StringBuilder()
    private var lastMouseNs = 0L
    private var lastMouseX = Float.NaN
    private var lastMouseY = Float.NaN
    private var heldMouse: String? = null

    fun onContainerMouse(partialTick: Float, x: Float, y: Float) {
        val now = System.nanoTime()
        if (now - lastMouseNs < FRAME_NS) return
        lastMouseNs = now
        val entry = "[${f2(partialTick)},${f2(x)},${f2(y)}]"
        if (x == lastMouseX && y == lastMouseY) { heldMouse = entry; return }
        heldMouse?.let { if (mouse.isNotEmpty()) mouse.append(','); mouse.append(it) }
        heldMouse = null
        lastMouseX = x; lastMouseY = y
        if (mouse.isNotEmpty()) mouse.append(',')
        mouse.append(entry)
    }

    private fun flushMouse() {
        if (mouse.isEmpty()) return
        emit("""{"k":"mouse","t":$tick,"d":[$mouse]}""")
        mouse.setLength(0)
    }

    fun onContainerClick(x: Float, y: Float, button: Int) =
        emit("""{"k":"click","t":$tick,"x":${f2(x)},"y":${f2(y)},"button":$button}""")

    fun finish() {
        if (!confirmed) { abandon(); return }
        if (!began) { discard(); return }
        if (hasHeldFrame) {
            if (frames.isNotEmpty()) frames.append(',')
            frames.append('[').append(f2(heldPartialTick)).append(',').append(f2(Mth.wrapDegrees(heldYaw))).append(',').append(f2(heldPitch)).append(']')
            hasHeldFrame = false
        }
        heldMouse?.let { if (mouse.isNotEmpty()) mouse.append(','); mouse.append(it) }
        heldMouse = null
        flushFrames()
        flushMouse()
        // Unresolvable clear = not a clear; run saved either way.
        val (verdict, clear) = runCatching { com.engineerclient.cleargallery.ClearCapture.verdict() to com.engineerclient.cleargallery.ClearCapture.take() }
            .getOrElse { EngineerClient.logger.warn("[ec] clears: $it"); (false to 0) to null }
        val (isClear, players) = verdict
        emit("""{"k":"end","t":$tick,"ms":${System.currentTimeMillis()},"clear":$isClear,"players":$players}""")
        flushPending()
        val temp = tempFile ?: return
        val finalName = "${startedAt.format(STAMP)}_${(floorName ?: "unknown").replace(Regex("[^A-Za-z0-9]+"), "")}.jsonl.gz"
        val lines = linesWritten
        io.execute {
            try {
                writer?.close()
                val target = temp.resolveSibling(finalName)
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
                val mb = Files.size(target) / 1_000_000.0
                if (ADR.savedMessage) EngineerClient.msg("§7ADR: saved ${if (isClear) "clear" else "run"} §f$finalName §7(${String.format(Locale.ROOT, "%.1f", mb)} MB, $lines lines, ${tick / 20}s)")
                com.engineerclient.cleargallery.ClearCapture.saved(target, clear)
                onSaved(target)
            } catch (t: Throwable) {
                EngineerClient.logger.error("[ec] adr: failed to finish run file", t)
            }
        }
        io.shutdown()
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
        fun modVersion(id: String) = net.fabricmc.loader.api.FabricLoader.getInstance().getModContainer(id)
            .map { it.metadata.version.friendlyString }.orElse("?")
        val version = modVersion("engineerclient")
        // Runtime MC version, not literal: file ships on multiple MC versions.
        val mc = modVersion("minecraft")
        writeNow("""{"k":"meta","format":2,"mod":${str(version)},"mc":${str(mc)},"self":${str(self)},"startMs":${System.currentTimeMillis() - tick * 50L},"confirmedAtTick":$tick,"geometry":$captureGeometry,"farHalf":$farHalf,"stx":1}""")
        for (item in backlog) if (item is String) writeNow(item) else writeDeferred(item as Deferred)
        backlog.clear()
        flushPending()
    }


    // Dungeon never began: file deleted, neither kept nor uploaded.
    private fun discard() {
        val temp = tempFile
        abandon()
        Thread.ofVirtual().start {
            try {
                io.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS)
                writer?.close()
                temp?.let(Files::deleteIfExists)
                EngineerClient.logger.info("[ec] adr: the dungeon never started (left from the start room), not saved: ${temp?.fileName}")
            } catch (t: Throwable) {
                EngineerClient.logger.warn("[ec] adr: couldn't remove an unstarted run's file", t)
            }
        }
    }

    private fun abandon() {
        abandoned = true
        backlog.clear()
        tracked.clear()
        io.shutdown()
    }

    private fun emit(line: String) {
        if (abandoned) return
        if (confirmed) writeNow(line) else backlog.add(line)
    }

    // Line built on the writer thread from an immutable snapshot (keeps its place among the tick's other lines).
    private fun emit(line: Deferred) {
        if (abandoned) return
        if (confirmed) writeDeferred(line) else backlog.add(line)
    }

    private fun writeDeferred(line: Deferred) {
        if (!confirmed || abandoned) return
        linesWritten++
        AdrStats.deferredLines++
        if (pending.isNotEmpty()) { queue.add(pending.toString()); pending.setLength(0) }
        queue.add(line)
    }

    // Strings and Deferred lines in emission order since the last flush.
    private var queue = ArrayList<Any>()

    private fun emitLater(line: () -> String) {
        if (!confirmed || abandoned) return
        linesWritten++
        io.execute {
            val w = writer ?: return@execute
            try { w.write(line() + "\n") } catch (t: Throwable) { EngineerClient.logger.error("[ec] adr write failed", t) }
        }
    }

    private val pending = StringBuilder(1 shl 14)

    private fun writeNow(line: String) {
        if (!confirmed || abandoned) return
        linesWritten++
        pending.append(line).append('\n')
    }

    private fun flushPending() {
        if (!confirmed || abandoned) return
        if (queue.isEmpty()) {
            if (pending.isEmpty()) return
            val chunk = pending.toString()
            pending.setLength(0)
            io.execute {
                val w = writer ?: return@execute
                try { w.write(chunk) } catch (t: Throwable) { EngineerClient.logger.error("[ec] adr write failed", t) }
            }
            return
        }
        if (pending.isNotEmpty()) { queue.add(pending.toString()); pending.setLength(0) }
        val items = queue
        queue = ArrayList(items.size)
        io.execute {
            val w = writer ?: return@execute
            try {
                for (item in items) {
                    if (item is String) w.write(item)
                    else { val sb = writerSb; sb.setLength(0); (item as Deferred).format(sb); sb.append('\n'); w.append(sb) }
                }
            } catch (t: Throwable) { EngineerClient.logger.error("[ec] adr write failed", t) }
        }
    }

    // writer thread only
    private val writerSb = StringBuilder(1 shl 12)

    private var partyHash = 0
    private var partySize = 0

    private fun recordFloorAndParty() {
        val floor = DungeonUtils.floor?.name
        if (floor != null && floor != floorName) {
            floorName = floor
            emit("""{"k":"floor","t":$tick,"floor":${str(floor)}}""")
        }
        val party = DungeonUtils.dungeonTeammates
        if (party.isNotEmpty()) {
            var h = 1
            for (i in 0 until party.size) {
                val m = party[i]
                h = 31 * h + m.name.hashCode()
                h = 31 * h + m.clazz.ordinal
            }
            if (h != partyHash || party.size != partySize) {
                partyHash = h
                partySize = party.size
                val key = party.joinToString("|") { "${it.name}:${it.clazz.name}" }
                if (key != partyKey) {
                    partyKey = key
                    emit("""{"k":"party","t":$tick,"m":[${party.joinToString(",") { "[${str(it.name)},${str(it.clazz.name)}]" }}]}""")
                }
            }
        }
    }

    private var roomsKey = ""

    // ADM room classification (map + named once core seen): rewritten on any change -> also tracks cleared/failed over time.
    // entry: [name, type, shape, rotation, checkmark, [[tx,tz]], found|-1, max|-1, libraryKey?]
    private fun recordRooms() {
        val rooms = DungeonScan.rooms
        if (rooms.isEmpty()) return
        val sb = StringBuilder()
        rooms.forEachIndexed { i, r ->
            if (i > 0) sb.append(',')
            sb.append('[').append(str(r.name ?: "")).append(',').append(str(r.type.name)).append(',')
                .append(str(r.shape.name)).append(',').append(str(r.rotation?.name ?: "")).append(',')
                .append(str(r.checkmark.name)).append(",[")
            r.tiles.forEachIndexed { j, t -> if (j > 0) sb.append(','); sb.append('[').append(t.x).append(',').append(t.z).append(']') }
            // found: from action bar (own room) + other ADM users -> lower bound where no ADM user was.
            sb.append("],").append(r.foundSecrets ?: -1).append(',').append(r.data?.maxSecrets ?: -1)
            // [8]: library key when known (rotation found, variant resolved).
            RoomKeys.key(r)?.let { sb.append(',').append(str(it)) }
            sb.append(']')
        }
        val body = sb.toString()
        if (body == roomsKey) return
        roomsKey = body
        emit("""{"k":"rooms","t":$tick,"r":[$body]}""")
    }

    // name -> last entry; only changed players go in "p" line.
    private val lastPlayer = HashMap<String, String>()

    private var lastHotbar = ""
    private val lastHotbarStacks = arrayOfNulls<ItemStack>(9)
    private var lastHotbarSel = -1
    private fun recordHotbar() {
        val inv = EngineerClient.mc.player?.inventory ?: return
        // Skip: same 9 stacks, same selection.
        if (lastHotbarSel == inv.selectedSlot && (0 until 9).all { lastHotbarStacks[it] === inv.getItem(it) }) return
        for (i in 0 until 9) lastHotbarStacks[i] = inv.getItem(i)
        lastHotbarSel = inv.selectedSlot
        val items = (0 until 9).joinToString(",", "[", "]") { str(vanillaId(inv.getItem(it))) }
        val tex = (0 until 9).mapNotNull { i ->
            inv.getItem(i).get(DataComponents.PROFILE)?.let { texturesOf(it.partialProfile().properties()) }?.let { "\"$i\":${str(it)}" }
        }.joinToString(",", "{", "}")
        val body = """"items":$items,"sel":${inv.selectedSlot},"tex":$tex"""
        if (body == lastHotbar) return
        lastHotbar = body
        emit("""{"k":"hotbar","t":$tick,$body}""")
    }

    // Skin of player head someone holds (e.g. leap item), on change.
    private val lastHeldHead = HashMap<String, String>()
    private val lastHeldStack = HashMap<String, ItemStack>()
    private fun recordHeldHead(p: Player, name: String) {
        if (lastHeldStack.put(name, p.mainHandItem) === p.mainHandItem) return
        val tex = p.mainHandItem.get(DataComponents.PROFILE)?.let { texturesOf(it.partialProfile().properties()) } ?: ""
        val prev = lastHeldHead.put(name, tex)
        if (prev != tex && !(prev == null && tex.isEmpty())) emit("""{"k":"held","t":$tick,"name":${str(name)},"tex":${str(tex)}}""")
    }

    private class PlayerRaw(var x: Double = Double.NaN, var y: Double = 0.0, var z: Double = 0.0, var yRot: Float = 0f, var xRot: Float = 0f,
                            var crouching: Boolean = false, var stack: ItemStack? = null, var held: String = "", var vanilla: String = "")
    private val playerRaw = HashMap<String, PlayerRaw>()

    private fun recordPlayers(level: ClientLevel) {
        val sb = StringBuilder()
        var changed = 0
        val seen = HashSet<String>()
        for (p in level.players()) {
            // Hypixel player-shaped mobs (uuid v2) share names (e.g. 16x "Crypt Souleater") -> key "name#entityId"; else viewer shows one jumping mob.
            val name = if (p.uuid.version() == 2) "${p.gameProfile.name()}#${p.id}" else p.gameProfile.name()
            seen += name
            if (skinsWritten.add(name)) texturesOf(p.gameProfile.properties())?.let { emit("""{"k":"skin","t":$tick,"name":${str(name)},"tex":${str(it)}}""") }
            recordPlayerEquipment(p, name)
            recordHeldHead(p, name)
            // Same pos/rot/stack -> same line, skip rebuild.
            val raw = playerRaw.getOrPut(name) { PlayerRaw() }
            val stack = p.mainHandItem
            if (lastPlayer.containsKey(name) && raw.x == p.x && raw.y == p.y && raw.z == p.z && raw.yRot == p.yRot &&
                raw.xRot == p.xRot && raw.stack === stack && raw.crouching == p.isCrouching) continue
            raw.x = p.x; raw.y = p.y; raw.z = p.z; raw.yRot = p.yRot; raw.xRot = p.xRot; raw.crouching = p.isCrouching
            if (raw.stack !== stack) {
                raw.stack = stack
                // ADM itemId copies whole custom data: once per stack, not per tick
                raw.vanilla = vanillaId(stack)
                raw.held = if (stack.isEmpty) "" else stack.itemId.ifEmpty { raw.vanilla }
            }
            // [6] Skyblock id if any; [8] vanilla item for drawing; [9] crouching 1/0.
            val entry = "[${str(name)},${m(p.x)},${m(p.y)},${m(p.z)},${w(p.yRot)},${a(p.xRot)},${str(raw.held)},${p.uuid.version()},${str(raw.vanilla)},${if (raw.crouching) 1 else 0}]"
            if (lastPlayer.put(name, entry) == entry) continue
            if (changed++ > 0) sb.append(',')
            sb.append(entry)
        }
        if (changed > 0) emit("""{"k":"p","t":$tick,"d":[$sb]}""")
        for (name in lastPlayer.keys.filter { it !in seen }) {
            lastPlayer.remove(name)
            playerRaw.remove(name)
            if ('#' in name) {
                skinsWritten.remove(name); lastHeldStack.remove(name); lastHeldHead.remove(name)
                playerEquipment.remove(name); playerStacks.remove(name); lastSwing.remove(name)
            }
            emit("""{"k":"pgone","t":$tick,"name":${str(name)}}""")
        }
    }

    // Swings: left click or right click that hit (terminal open swings too); others' via animation packets. 26.3+: every swing (incl. restart) = new SwingDescription -> different object than last tick = new swing.
    private val lastSwing = HashMap<String, Any?>()

    private fun recordSwings(level: ClientLevel) {
        val sb = StringBuilder()
        var count = 0
        for (p in level.players()) {
            val name = if (p.uuid.version() == 2) "${p.gameProfile.name()}#${p.id}" else p.gameProfile.name()
            val swing = p.currentSwing
            val prev = lastSwing.put(name, swing)
            if (swing == null || swing === prev) continue
            if (count++ > 0) sb.append(',')
            sb.append(str(name))
        }
        if (count > 0) emit("""{"k":"sw","t":$tick,"d":[$sb]}""")
    }

    // Own SS button click (start/grid), once per click. blocked = a mod cancelled it (ADM Block Wrong Clicks / Block Wrong on Start); powered = already showed pressed. Start button presses ~never show as block change, likely because already powered.
    fun onSsClick(pos: BlockPos, blocked: Boolean) {
        val state = EngineerClient.mc.level?.getBlockState(pos)
        val powered = state != null && state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.POWERED) &&
            state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.POWERED)
        emit("""{"k":"ssclick","t":${tick},"x":${pos.x},"y":${pos.y},"z":${pos.z},"blocked":${if (blocked) 1 else 0},"powered":${if (powered) 1 else 0}}""")
    }

    fun isSsButton(pos: BlockPos) = pos in SS_BUTTONS
    // Any sound at SS device, anyone's presses incl.

    fun onSsSound(id: String, x: Double, y: Double, z: Double, volume: Float, pitch: Float) =
        emit("""{"k":"sssound","t":$tick,"id":${str(id)},"x":${n(x)},"y":${n(y)},"z":${n(z)},"v":${f2(volume)},"p":${f2(pitch)}}""")

    // Teammates not rendered: pos from dungeon map markers -> world coords as ADM map does. Clear only (map = room grid, not boss).
    private val lastMapPos = HashMap<String, String>()

    private fun recordMapPlayers() {
        if (!DungeonUtils.inDungeons || DungeonUtils.inBoss) return
        val sb = StringBuilder()
        var count = 0
        for (p in DungeonUtils.dungeonTeammatesNoSelf) {
            if (p.isDead || p.entity != null) { lastMapPos.remove(p.name); continue }
            val x = ((p.mapPos.x + 128) / 2.0 - DungeonScan.startX) * 32.0 / DungeonScan.roomGap - 200
            val z = ((p.mapPos.z + 128) / 2.0 - DungeonScan.startY) * 32.0 / DungeonScan.roomGap - 200
            val entry = "[${str(p.name)},${n(x)},${n(z)},${a(p.yaw)}]"
            if (lastMapPos.put(p.name, entry) == entry) continue
            if (count++ > 0) sb.append(',')
            sb.append(entry)
        }
        if (count > 0) emit("""{"k":"mp","t":$tick,"d":[$sb]}""")
    }

    // Stand spawned just after a mob (id+1 or +3), directly above = Hypixel name tag: written once as "tag" {of: mob, offset}, moves skipped while in place; leaves -> "tag" of:null + moves resume.
    private class Tag(val mob: Int, val dx: Double, val dy: Double, val dz: Double)
    private val tags = Int2ObjectOpenHashMap<Tag>()

    private fun tagOf(level: ClientLevel, stand: ArmorStand): Tag? {
        for (back in intArrayOf(1, 3)) {
            val mob = level.getEntity(stand.id - back) as? LivingEntity ?: continue
            if (mob is ArmorStand || mob is Player) continue
            val dx = q(stand.x - mob.x); val dy = q(stand.y - mob.y); val dz = q(stand.z - mob.z)
            if (kotlin.math.abs(dx) <= 0.05 && kotlin.math.abs(dz) <= 0.05 && dy in 0.0..4.0) return Tag(mob.id, dx, dy, dz)
        }
        return null
    }

    // Plain+§-coloured name cached while game keeps same Component (it replaces on change); computing per tick dominated this method.
    private class Named(val of: net.minecraft.network.chat.Component?, val name: String, val colored: String)
    private val names = Int2ObjectOpenHashMap<Named>()
    // nameChanged: last namesOf() made a new entry (Component replaced)
    private var nameChanged = false
    private fun namesOf(e: Entity): Named {
        val c = e.customName
        names.get(e.id)?.let { if (it.of === c) { nameChanged = false; return it } }
        nameChanged = true
        return Named(c, c?.string ?: "", c?.let { ADR.legacyText(it) } ?: "").also { names.put(e.id, it) }
    }

    private val seenIds = IntOpenHashSet()
    private val goneIds = IntArrayList()

    // Event-driven diff (AdrStats.dirtyDiff): name, equipment, stand flags/pose and item frame contents of a tracked
    // entity are re-read only for entities marked here. Coverage (client side, non-player entities):
    // - custom name, invisibility/marker/small/arms/base plate flags, stand poses, item frame item/rotation are all
    //   SynchedEntityData -> written only by SynchedEntityData.assignValues (packets) -> EntityEvent.SetData;
    // - equipment is written only by LivingEntity.setItemSlot (no overrides in 26.3; EntityEquipment.set callers are
    //   LivingEntity.setItemSlot, ArmorStand server-side breaking, player inventory) -> EntityEvent.SetItemSlot;
    // - first full check of a new entity happens on its 2nd visit (old path did the same): spawn path queues it in carry;
    // - an arrow landing (ballistic -> ordinary) is checked in full that visit.
    // Position, head yaw, name-tag binding and arc simulation stay per tick for every entity (interpolated client side).
    // Shadow (AdrStats.shadow): clean entities are checked anyway; any change found is written (output stays exact) and
    // counted as a missed event; sampled (AdrStats.shadowSampleEvery), so at most shadowSampleEvery - 1 ticks late.
    private var shadowEvery = 1
    private val dirty = IntOpenHashSet()
    private val carry = IntOpenHashSet()

    fun markDirty(id: Int) { dirty.add(id) }

    // Moves of one tick, formatted on the writer thread.
    private var mIds = IntArray(64)
    private var mX = DoubleArray(64)
    private var mY = DoubleArray(64)
    private var mZ = DoubleArray(64)
    private var mYaw = IntArray(64)
    private var mHead = IntArray(64)
    private var mCount = 0

    private fun addMove(id: Int, x: Double, y: Double, z: Double, yaw: Int, head: Int) {
        if (mCount == mIds.size) {
            val n = mCount * 2
            mIds = mIds.copyOf(n); mX = mX.copyOf(n); mY = mY.copyOf(n); mZ = mZ.copyOf(n); mYaw = mYaw.copyOf(n); mHead = mHead.copyOf(n)
        }
        mIds[mCount] = id; mX[mCount] = x; mY[mCount] = y; mZ[mCount] = z; mYaw[mCount] = yaw; mHead[mCount] = head
        mCount++
    }

    internal class Moves(val t: Int, val ids: IntArray, val xs: DoubleArray, val ys: DoubleArray, val zs: DoubleArray, val yaw: IntArray, val head: IntArray) : Deferred {
        // = {"k":"e","t":T,"d":[[id,x,y,z,yaw(,head)],...]} as the client thread used to build it
        override fun format(sb: StringBuilder) {
            sb.append("{\"k\":\"e\",\"t\":").append(t).append(",\"d\":[")
            for (i in ids.indices) {
                if (i > 0) sb.append(',')
                sb.append('[').append(ids[i]).append(',')
                appendM(sb, xs[i]); sb.append(',')
                appendM(sb, ys[i]); sb.append(',')
                appendM(sb, zs[i]); sb.append(',').append(yaw[i])
                if (head[i] != NO_HEAD) sb.append(',').append(head[i])
                sb.append(']')
            }
            sb.append("]}")
        }
    }

    private fun recordEntities(level: ClientLevel) {
        seenIds.clear()
        mCount = 0
        val me = EngineerClient.mc.player
        // Mobs > farHalf blocks away written every other tick (viewer interpolates): 10/s enough, and they're most moves.
        val oddTick = tick % 2 == 1
        val dirtyDiff = AdrStats.dirtyDiff
        val shadow = dirtyDiff && AdrStats.shadow
        shadowEvery = AdrStats.shadowSampleEvery.coerceAtLeast(1)
        var visited = 0; var checked = 0; var skipped = 0
        if (com.engineerclient.performance.EntityIndex.enabled) {
            com.engineerclient.performance.EntityIndex.ensure(level)
            val list = com.engineerclient.performance.EntityIndex.nonPlayers
            for (i in list.indices) {
                when (entity(list[i].entity, level, me, oddTick, dirtyDiff, shadow)) { 1 -> { visited++; checked++ }; 2 -> { visited++; skipped++ }; 3 -> visited++ }
            }
        } else for (e in level.entitiesForRendering()) {
            if (e is Player) continue
            when (entity(e, level, me, oddTick, dirtyDiff, shadow)) { 1 -> { visited++; checked++ }; 2 -> { visited++; skipped++ }; 3 -> visited++ }
        }
        AdrStats.entitiesVisited += visited; AdrStats.checksRun += checked; AdrStats.checksSkipped += skipped
        AdrStats.lastTickChecked = checked; AdrStats.lastTickVisited = visited; AdrStats.ticks++
        // marks consumed: every tracked entity was visited or is gone below; new ones get their first check next tick
        dirty.clear()
        dirty.addAll(carry)
        carry.clear()
        if (mCount > 0) emit(Moves(tick, mIds.copyOf(mCount), mX.copyOf(mCount), mY.copyOf(mCount), mZ.copyOf(mCount), mYaw.copyOf(mCount), mHead.copyOf(mCount)))
        // everything seen is tracked -> same count = same entities
        if (tracked.size == seenIds.size) return
        goneIds.clear()
        val it = tracked.keys.intIterator()
        while (it.hasNext()) {
            val id = it.nextInt()
            if (!seenIds.contains(id)) goneIds.add(id)
        }
        for (i in 0 until goneIds.size) {
            val id = goneIds.getInt(i)
            tracked.remove(id)
            names.remove(id)
            tags.remove(id)
            entityEquipment.remove(id)
            entityStacks.remove(id)
            lastStand.remove(id)
            lastStandRaw.remove(id)
            lastFrame.remove(id)
            lastFrameRaw.remove(id)
            dirty.remove(id)
            emit("""{"k":"gone","t":$tick,"id":$id}""")
        }
    }

    // Name / equipment / stand / frame of a tracked entity; -> whether anything it reads changed.
    private fun checks(e: Entity, id: Int, t: Tracked): Boolean {
        var changed = false
        if (e is LivingEntity && (e !is ArmorStand || (!e.isMarker && (!e.isInvisible || e.showArms() || !e.getItemBySlot(EquipmentSlot.HEAD).isEmpty || !e.mainHandItem.isEmpty || entityStacks.containsKey(id))))) {
            if (recordEntityEquipment(e, id)) changed = true
        }
        if (e is ArmorStand && recordStand(e)) changed = true
        if (e is ItemFrame && recordFrame(e)) changed = true
        val named = namesOf(e)
        if (nameChanged) changed = true
        val colored = named.colored
        if (colored != t.name) {
            t.name = colored
            val c = if (colored.isNotEmpty() && colored != named.name) ",\"c\":${str(colored)}" else ""
            emit("""{"k":"name","t":$tick,"id":$id,"name":${str(named.name)}$c}""")
            changed = true
        }
        return changed
    }

    private fun shadowMiss(e: Entity, id: Int) {
        AdrStats.shadowMismatches++
        if (AdrStats.shadowMismatches <= AdrStats.shadowLogLimit) EngineerClient.logger.warn("[TickWave][AdrShadow] tick={} id={} type={} changed with no SetData/SetItemSlot event", tick, id, typeOf(e))
    }

    // -> 0 skipped (player / NaN pos), 1 checked, 2 clean (checks skipped), 3 new/ballistic
    private fun entity(e: Entity, level: ClientLevel, me: Player?, oddTick: Boolean, dirtyDiff: Boolean, shadow: Boolean): Int {
            // NaN pos (not placed yet) -> unreadable line.
            if (!e.x.isFinite() || !e.y.isFinite() || !e.z.isFinite()) return 0
            val id = e.id
            seenIds.add(id)
            val t = tracked.get(id)
            val headYaw = if (e is LivingEntity) e.yHeadRot else e.yRot
            if (t == null) {
                val named0 = namesOf(e)
                val name = named0.name
                val colored = named0.colored
                // first name/gear/pose check next visit, as the full diff did (also if the diff mode is switched meanwhile)
                carry.add(id)
                // Arrows/skulls/fireballs: flight = spawn pos + velocity "v" (blocks/t), viewer simulates; new "arc" only when off by > ARC_SLACK (hit, server correction). Stuck arrow -> ordinary entity (one move), "gone" ends it.
                val flight = when {
                    name.isNotEmpty() -> NO_FLIGHT
                    e is AbstractArrow -> if ((e as ArrowInGroundInvoker).`ec$isInGround`()) NO_FLIGHT else ARROW
                    e is AbstractHurtingProjectile -> POWERED
                    else -> NO_FLIGHT
                }
                val tr = Tracked(q(e.x), q(e.y), q(e.z), deg(e.yRot), colored, deg(headYaw), flight)
                tracked.put(id, tr)
                if (e is AbstractHurtingProjectile && flight == POWERED) {
                    tr.accel = Math.round(e.accelerationPower * 10000) / 10000.0
                    // game inertia: 0.95; blue wither skull 0.73
                    tr.inertia = if (e is WitherSkull && e.isDangerous) 0.73 else 0.95
                }
                if (flight != NO_FLIGHT) {
                    tr.launch(e.x, e.y, e.z, e.deltaMovement)
                    emit("""{"k":"spawn","t":$tick,"id":$id,"type":${str(typeOf(e))}${tr.flight()}}""")
                    return 3
                }
                val block = (e as? FallingBlockEntity)?.let { ",\"block\":" + str(BlockStateParser.serialize(it.blockState)) } ?: ""
                val item = (e as? ItemEntity)?.item?.let { ",\"item\":" + str(it.hoverName.string.replace(FORMAT_CODES, "")) + ",\"itemId\":" + str(vanillaId(it)) } ?: ""
                val c = if (colored.isNotEmpty() && colored != name) ",\"c\":${str(colored)}" else ""
                val named = if (name.isEmpty()) "" else ",\"name\":${str(name)}$c"
                emit("""{"k":"spawn","t":$tick,"id":$id,"type":${str(typeOf(e))}$named,"x":${n(e.x)},"y":${n(e.y)},"z":${n(e.z)},"yaw":${w(e.yRot)}${if (e is LivingEntity) ",\"headYaw\":" + w(headYaw) else ""}${if (e is LivingEntity && e.isBaby) ",\"baby\":1" else ""}$block$item}""")
                if (e is ArmorStand) {
                    recordStand(e)
                    tagOf(level, e)?.let { tg -> tags.put(id, tg); emit("""{"k":"tag","t":$tick,"id":$id,"of":${tg.mob},"dx":${tg.dx},"dy":${tg.dy},"dz":${tg.dz}}""") }
                }
                if (e is ItemFrame) recordFrame(e)
                return 3
            }
            if (t.ballistic) {
                // In ground (game flag from server): ordinary entity from now.
                if (!(e is AbstractArrow && (e as ArrowInGroundInvoker).`ec$isInGround`())) {
                    t.fly()
                    if (e.x == t.lx && e.y == t.ly && e.z == t.lz) return 3
                    val dx = e.x - t.px; val dy = e.y - t.py; val dz = e.z - t.pz
                    if (dx * dx + dy * dy + dz * dz > ARC_SLACK * ARC_SLACK) {
                        t.launch(e.x, e.y, e.z, e.deltaMovement)
                        emit("""{"k":"arc","t":$tick,"id":$id${t.flight()}}""")
                    }
                    return 3
                }
                t.flight = NO_FLIGHT
                // checks never ran while it flew
                checks(e, id, t)
                return position(e, id, t, level, me, oddTick, headYaw, 1)
            }
            val result: Int
            if (!dirtyDiff || dirty.contains(id)) {
                checks(e, id, t)
                result = 1
            } else {
                if (shadow && AdrStats.sampled(id, tick, shadowEvery)) {
                    AdrStats.shadowSampled++
                    if (checks(e, id, t)) shadowMiss(e, id)
                }
                result = 2
            }
            return position(e, id, t, level, me, oddTick, headYaw, result)
    }

    private fun position(e: Entity, id: Int, t: Tracked, level: ClientLevel, me: Player?, oddTick: Boolean, headYaw: Float, result: Int): Int {
            // Mobs quantised to 0.01 block + whole degrees (finer invisible); write only on change.
            val qx = q(e.x); val qy = q(e.y); val qz = q(e.z); val qYaw = deg(e.yRot); val qHead = deg(headYaw)
            // Tag still in place over its mob: nothing (viewer follows mob).
            val tag = tags.get(id)
            if (tag != null) {
                val mob = level.getEntity(tag.mob)
                if (mob != null && kotlin.math.abs(mob.x + tag.dx - e.x) < 0.006 && kotlin.math.abs(mob.y + tag.dy - e.y) < 0.006 && kotlin.math.abs(mob.z + tag.dz - e.z) < 0.006) { t.x = qx; t.y = qy; t.z = qz; return result }
                tags.remove(id)
                emit("""{"k":"tag","t":$tick,"id":$id,"of":null}""")
            }
            if (oddTick && me != null && e.distanceToSqr(me) > farHalfSq) return result
            if (qx != t.x || qy != t.y || qz != t.z || qYaw != t.yaw || qHead != t.headYaw) {
                t.x = qx; t.y = qy; t.z = qz; t.yaw = qYaw; t.headYaw = qHead
                addMove(id, e.x, e.y, e.z, qYaw.toInt(), if (e is LivingEntity) qHead.toInt() else NO_HEAD)
            }
            return result
    }

    // Item frames: item + rotation (0-7) on spawn/change (Arrow Align device arrows).
    private class FrameRaw(var stack: ItemStack, var rot: Int)
    private val lastFrame = Int2ObjectOpenHashMap<String>()
    private val lastFrameRaw = Int2ObjectOpenHashMap<FrameRaw>()
    private fun recordFrame(f: ItemFrame): Boolean {
        val id = f.id
        val item = f.item
        val rot = f.rotation
        val raw = lastFrameRaw.get(id)
        if (raw != null && raw.stack === item && raw.rot == rot) return false
        if (raw != null) { raw.stack = item; raw.rot = rot } else lastFrameRaw.put(id, FrameRaw(item, rot))
        val entry = """"item":${str(vanillaId(item))},"rot":$rot"""
        if (lastFrame.put(id, entry) == entry) return true
        emit("""{"k":"frame","t":$tick,"id":$id,$entry}""")
        return true
    }

    // Skins (profile "textures", base64) once per name.
    private val skinsWritten = HashSet<String>()

    // Equipment per player name / entity id on change: vanilla ids + head skin when player head (dungeon mobs wear them).
    private val playerEquipment = HashMap<String, String>()
    private val playerStacks = HashMap<String, Array<ItemStack>>()
    private val entityEquipment = Int2ObjectOpenHashMap<String>()
    private val entityStacks = Int2ObjectOpenHashMap<Array<ItemStack>>()

    // Stands: size/visibility/arms/baseplate flags + pose on change; Hypixel poses stands for heads, held items, nametags.
    private class StandRaw(
        var f: Int,
        var head: Rotations,
        var body: Rotations,
        var leftArm: Rotations,
        var rightArm: Rotations,
        var leftLeg: Rotations,
        var rightLeg: Rotations,
    )
    private val lastStand = Int2ObjectOpenHashMap<String>()
    // Game allocates new pose objects on change -> identity compare suffices (most stands static).
    private val lastStandRaw = Int2ObjectOpenHashMap<StandRaw>()

    private fun recordStand(e: ArmorStand): Boolean {
        val f = (if (e.isSmall) 1 else 0) or (if (e.isInvisible) 2 else 0) or (if (e.showArms()) 4 else 0) or
            (if (!e.showBasePlate()) 8 else 0) or (if (e.isMarker) 16 else 0)
        val raw = lastStandRaw.get(e.id)
        if (raw != null && raw.f == f && raw.head === e.headPose && raw.body === e.bodyPose && raw.leftArm === e.leftArmPose &&
            raw.rightArm === e.rightArmPose && raw.leftLeg === e.leftLegPose && raw.rightLeg === e.rightLegPose) return false
        if (raw != null) {
            raw.f = f; raw.head = e.headPose; raw.body = e.bodyPose; raw.leftArm = e.leftArmPose
            raw.rightArm = e.rightArmPose; raw.leftLeg = e.leftLegPose; raw.rightLeg = e.rightLegPose
        } else {
            lastStandRaw.put(e.id, StandRaw(f, e.headPose, e.bodyPose, e.leftArmPose, e.rightArmPose, e.leftLegPose, e.rightLegPose))
        }
        val pose = "${a(e.headPose.x())},${a(e.headPose.y())},${a(e.headPose.z())}," +
            "${a(e.bodyPose.x())},${a(e.bodyPose.y())},${a(e.bodyPose.z())}," +
            "${a(e.leftArmPose.x())},${a(e.leftArmPose.y())},${a(e.leftArmPose.z())}," +
            "${a(e.rightArmPose.x())},${a(e.rightArmPose.y())},${a(e.rightArmPose.z())}," +
            "${a(e.leftLegPose.x())},${a(e.leftLegPose.y())},${a(e.leftLegPose.z())}," +
            "${a(e.rightLegPose.x())},${a(e.rightLegPose.y())},${a(e.rightLegPose.z())}"
        val body = """"f":$f,"pose":[$pose]"""
        if (lastStand.put(e.id, body) == body) return true
        emit("""{"k":"stand","t":$tick,"id":${e.id},$body}""")
        return true
    }

    // Placed player-head skins, once per pos + on change; else viewer draws default head.
    private val lastSkull = HashMap<BlockPos, String>()
    // Fresh heads rechecked next ticks until skin present: sweep misses heads gone < 1 s (boss arena's animated ones).
    private val freshSkulls = HashMap<BlockPos, Int>()

    // Chunks within SKULL_CHUNKS swept once/s, 1/20 per tick: all 625 in one tick spiked.
    private fun recordSkulls(level: ClientLevel) {
        val player = EngineerClient.mc.player ?: return
        val cx = player.blockPosition().x shr 4
        val cz = player.blockPosition().z shr 4
        val fresh = freshSkulls.entries.iterator()
        while (fresh.hasNext()) {
            val (pos, at) = fresh.next()
            val be = level.getBlockEntity(pos) as? SkullBlockEntity
            val tex = be?.ownerProfile?.let { texturesOf(it.partialProfile().properties()) }
            if (tex == null) { if (tick - at > FRESH_TICKS) fresh.remove(); continue }
            fresh.remove()
            if (lastSkull.put(pos, tex) != tex) emit("""{"k":"skull","t":$tick,"x":${pos.x},"y":${pos.y},"z":${pos.z},"tex":${str(tex)}}""")
        }
        val slice = tick % 20
        for (x in cx - SKULL_CHUNKS..cx + SKULL_CHUNKS) for (z in cz - SKULL_CHUNKS..cz + SKULL_CHUNKS) {
            if (Math.floorMod(x * 7 + z, 20) != slice) continue
            val chunk = level.chunkSource.getChunk(x, z, ChunkStatus.FULL, false) ?: continue
            for (be in chunk.blockEntities.values) {
                if (be !is SkullBlockEntity) continue
                val tex = be.ownerProfile?.let { texturesOf(it.partialProfile().properties()) } ?: continue
                val pos = be.blockPos
                if (lastSkull.put(pos.immutable(), tex) == tex) continue
                emit("""{"k":"skull","t":$tick,"x":${pos.x},"y":${pos.y},"z":${pos.z},"tex":${str(tex)}}""")
            }
        }
    }

    private fun recordPlayerEquipment(e: LivingEntity, name: String) {
        val main = e.mainHandItem
        val head = e.getItemBySlot(EquipmentSlot.HEAD)
        val chest = e.getItemBySlot(EquipmentSlot.CHEST)
        val legs = e.getItemBySlot(EquipmentSlot.LEGS)
        val feet = e.getItemBySlot(EquipmentSlot.FEET)
        val was = playerStacks[name]
        if (was != null && was[0] === main && was[1] === head && was[2] === chest && was[3] === legs && was[4] === feet) return
        if (was != null) {
            was[0] = main; was[1] = head; was[2] = chest; was[3] = legs; was[4] = feet
        } else {
            playerStacks[name] = arrayOf(main, head, chest, legs, feet)
        }
        val (same, body) = buildEquipmentBody(main, head, chest, legs, feet)
        val previous = playerEquipment.put(name, same)
        if (previous == same || (previous == null && body == NO_EQUIPMENT)) return
        emit("""{"k":"eq","t":$tick,"name":${str(name)},"eq":$body}""")
    }

    private fun recordEntityEquipment(e: LivingEntity, id: Int): Boolean {
        val main = e.mainHandItem
        val head = e.getItemBySlot(EquipmentSlot.HEAD)
        val chest = e.getItemBySlot(EquipmentSlot.CHEST)
        val legs = e.getItemBySlot(EquipmentSlot.LEGS)
        val feet = e.getItemBySlot(EquipmentSlot.FEET)
        val was = entityStacks.get(id)
        if (was != null && was[0] === main && was[1] === head && was[2] === chest && was[3] === legs && was[4] === feet) return false
        if (was != null) {
            was[0] = main; was[1] = head; was[2] = chest; was[3] = legs; was[4] = feet
        } else {
            entityStacks.put(id, arrayOf(main, head, chest, legs, feet))
        }
        val (same, body) = buildEquipmentBody(main, head, chest, legs, feet)
        val previous = entityEquipment.put(id, same)
        if (previous == same || (previous == null && body == NO_EQUIPMENT)) return true
        emit("""{"k":"eq","t":$tick,"id":$id,"eq":$body}""")
        return true
    }

    private fun buildEquipmentBody(main: ItemStack, head: ItemStack, chest: ItemStack, legs: ItemStack, feet: ItemStack): Pair<String, String> {
        val headTex = head.get(DataComponents.PROFILE)?.let { texturesOf(it.partialProfile().properties()) }
        val body = "[${str(vanillaId(main))},${str(vanillaId(head))},${str(vanillaId(chest))},${str(vanillaId(legs))},${str(vanillaId(feet))}]" +
            (headTex?.let { ",\"headTex\":${str(it)}" } ?: "")
        // Rainbow armour re-dyes every 1-2 t -> nearly every line a dye change + head texture. Compare without dye; first colour kept.
        return body.replace(DYE, "") to body
    }

    // Item id + "#rrggbb" if dyed so viewer colours it.
    private fun vanillaId(stack: ItemStack): String {
        if (stack.isEmpty) return ""
        // Hypixel puts other models on base items (paper drawn as TNT): vanilla item_model wins over base item.
        val modelId = stack.get(DataComponents.ITEM_MODEL)
        val model = modelId?.takeIf { it.namespace == "minecraft" }?.toString()
        var id = model ?: BuiltInRegistries.ITEM.getKey(stack.item).toString()
        // Non-minecraft model (Hypixel's) appended after "@" for viewer to map.
        if (modelId != null && model == null) id += "@" + modelId
        val dye = stack.get(DataComponents.DYED_COLOR) ?: return id
        return id + "#" + Integer.toHexString((dye.rgb() and 0xFFFFFF) or 0x1000000).substring(1)
    }

    // Skin -> texture hash on textures.minecraft.net (+":s" if slim); full base64 profile 3x size, unused by viewer. Unparseable -> kept whole.
    private fun texturesOf(props: com.mojang.authlib.properties.PropertyMap): String? {
        val value = props.get("textures").firstOrNull()?.value() ?: return null
        return skinHashes.getOrPut(value) {
            runCatching {
                val skin = JsonParser.parseString(String(java.util.Base64.getDecoder().decode(value))).asJsonObject["textures"].asJsonObject["SKIN"].asJsonObject
                val hash = skin["url"].asString.substringAfterLast('/')
                if (!hash.matches(SKIN_HASH)) value
                else hash + if (skin["metadata"]?.asJsonObject?.get("model")?.asString == "slim") ":s" else ""
            }.getOrDefault(value)
        }
    }
    private val skinHashes = HashMap<String, String>()

    private fun paletteIndex(state: BlockState): Int = palette.getOrPut(state) {
        val i = palette.size
        emit("""{"k":"pal","i":$i,"s":${str(BlockStateParser.serialize(state))}}""")
        i
    }

    private fun typeOf(e: Entity): String = BuiltInRegistries.ENTITY_TYPE.getKey(e.type).toString()

    // n: 3 decimals; q/m: 1/100 block, m writes "12.5" not "12.500".
    private fun n(v: Double) = fixed(v, 3)
    private fun q(v: Double) = Math.round(v * 100) / 100.0
    private fun m(v: Double): String { val r = Math.round(v * 100); return if (r % 100 == 0L) (r / 100).toString() else (r / 100.0).toString() }
    private fun deg(v: Float) = Math.round(Mth.wrapDegrees(v)).toFloat()
    // Yaw to 0.1°, wrapped -180..180 (game lets yaw exceed 360).
    private fun w(v: Float) = a(Mth.wrapDegrees(v))
    private fun a(v: Float) = fixed(v.toDouble(), 1)
    private fun f2(v: Float) = fixed(v.toDouble(), 2)

    // = String.format("%.Nf") (half up, trailing zeros) without its cost; runs thousands/s.
    private fun fixed(v: Double, decimals: Int): String {
        if (!v.isFinite()) return "0"
        val scale = POW10[decimals]
        val r = Math.round(v * scale)
        val abs = kotlin.math.abs(r)
        val sb = StringBuilder(20)
        if (r < 0) sb.append('-')
        sb.append(abs / scale)
        if (decimals == 0) return sb.toString()
        sb.append('.')
        val frac = (abs % scale).toString()
        for (i in frac.length until decimals) sb.append('0')
        return sb.append(frac).toString()
    }

    private fun str(s: String): String {
        val sb = StringBuilder(s.length + 2).append('"')
        for (ch in s) when {
            ch == '"' -> sb.append("\\\"")
            ch == '\\' -> sb.append("\\\\")
            ch == '\n' -> sb.append("\\n")
            ch < ' ' -> sb.append(String.format(Locale.ROOT, "\\u%04x", ch.code))
            else -> sb.append(ch)
        }
        return sb.append('"').toString()
    }

    // Line formatted later on the writer thread; must only read its own immutable snapshot.
    fun interface Deferred { fun format(sb: StringBuilder) }

    private companion object {
        // Moves: entity has no head yaw (not living)
        const val NO_HEAD = Int.MIN_VALUE

        // = m() into sb: 1/100 block, "12.5" not "12.500"
        fun appendM(sb: StringBuilder, v: Double) {
            val r = Math.round(v * 100)
            if (r % 100L == 0L) {
                sb.append(r / 100L)
            } else {
                if (r < 0L) sb.append('-')
                val abs = kotlin.math.abs(r)
                sb.append(abs / 100L).append('.')
                val frac = (abs % 100L).toInt()
                if (frac % 10 == 0) {
                    sb.append(frac / 10)
                } else {
                    if (frac < 10) sb.append('0')
                    sb.append(frac)
                }
            }
        }

        const val ABANDON_AFTER_TICKS = 20 * 60
        const val MORT = "[NPC] Mort: Here, I found this map when I first entered the dungeon."
        private val POW10 = longArrayOf(1, 10, 100, 1000, 10000)
        // Max arrow drift (blocks) from last flight before a new one.
        private const val ARC_SLACK = 0.1
        private const val NO_FLIGHT = 0
        private const val ARROW = 1
        private const val POWERED = 2
        private val SKIN_HASH = Regex("[0-9a-f]{20,80}")
        private val FORMAT_CODES = Regex("\u00a7.")
        // Slightly < 1/60 s so 60 fps w/ uneven frame times keeps every frame.
        const val FRAME_NS = 16_000_000L
        // SS start button + 16 grid buttons.
        private val SS_BUTTONS = listOf(BlockPos(110, 121, 91)) + (120..123).flatMap { y -> (92..95).map { z -> BlockPos(110, y, z) } }

        const val NO_EQUIPMENT = """["","","","",""]"""
        // Dye suffix, ignored when comparing equipment.
        private val DYE = Regex("#[0-9a-f]{6}")
        // Placed-head sweep radius (chunks), once/s.
        const val SKULL_CHUNKS = 12
        private const val FRESH_SKULLS = 4096
        private const val FRESH_TICKS = 5
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")
    }
}
