package com.engineerclient.misc

import com.adm.events.LevelEvent
import com.adm.events.MessageEvent
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.events.core.onSend
import com.adm.AdmMod.mc
import com.adm.events.core.SubscribeWhile
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.features.impl.render.Etherwarp
import com.adm.utils.customData
import com.adm.utils.isEtherwarpItem
import com.adm.utils.itemId
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.world.entity.Pose
import net.minecraft.world.phys.Vec3
import kotlin.math.floor

// Legit Zpew: on etherwarp/blink (AOTE/AOTV/Hyperion) click, camera (ZpewCameraMixin) moves to server's landing a round trip early; player waits for real TP.
// Rules = alldata content/11-items: landing TeleportLaw, cast look #items.teleport-look, acting-block clicks #items.teleport-door-click,
// refusing rooms #items.room-refusals, Wither Impact 100 ms recast gate (run/server). Waiting clicks = ZpewQueue -> high-ping spam chains, corrects per landing.
object Zpew {
    private val enabled get() = LegitZpew.enabled
    private val etherwarp get() = LegitZpew.etherwarp
    private val aotv get() = LegitZpew.aotv
    private val hyperion get() = LegitZpew.hyperion
    private val debug get() = LegitZpew.debug
    private val capture get() = LegitZpew.capture
    private val captureHits get() = LegitZpew.captureHits
    private var lastTeleportMs = 0L
    private var wasEnabled = false

    private var logOut: java.io.Writer? = null
    private val startMs = System.currentTimeMillis()

    private fun log(line: String) {
        if (!debug || !com.engineerclient.adr.ADR.onHypixel()) return
        val text = "${System.currentTimeMillis() - startMs} t=$ticks st=${serverTicks.get()} $line\n"
        val path = mc.gameDirectory.toPath().resolve("config/engineerclient/zpew-debug.log")
        DiskWrites.write {
            try {
                val w = logOut ?: path.let {
                    fresh(it)
                    java.nio.file.Files.newBufferedWriter(it, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND)
                }.also { logOut = it }
                w.write(text); w.flush()
            } catch (_: Throwable) {}
        }
    }

    private val started = java.util.Collections.synchronizedSet(HashSet<java.nio.file.Path>())

    // Each launch restarts file; previous kept as .old.
    private fun fresh(path: java.nio.file.Path) {
        if (!started.add(path)) return
        java.nio.file.Files.createDirectories(path.parent)
        if (java.nio.file.Files.exists(path)) {
            val name = path.fileName.toString()
            val old = path.resolveSibling(name.substringBeforeLast('.') + ".old." + name.substringAfterLast('.'))
            java.nio.file.Files.move(path, old, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun fmt(p: DoubleArray?) = p?.joinToString(",") { "%.3f".format(it) } ?: "-"
    private fun fmt(p: Vec3?) = p?.let { fmt(doubleArrayOf(it.x, it.y, it.z)) } ?: "-"

    // distance etc. at click; cells = blocks around ray (Capture Misses).
    private class Click(val ether: Boolean, val yaw: Float, val pitch: Float, val sneaking: Boolean, val distance: Double, val witherImpact: Boolean = false, val swimming: Boolean = false) {
        val eye get() = if (swimming) TeleportLaw.SWIM_EYE else if (ether || sneaking) TeleportLaw.SNEAK_EYE else TeleportLaw.STAND_EYE
        var from: DoubleArray? = null
        // Law's landing at send: world may change before drop.
        var predicted: DoubleArray? = null
        var cells: String? = null
        var player: DoubleArray? = null
        var sinceTeleport = -1L
        var own = "-"
        var block = "-"
    }

    private val queue = ZpewQueue<Click>(::land)
    @Volatile private var camera: Vec3? = null
    private var ticks = 0L
    private var lastSneakStartTick = -100L
    private var wasSneaking = false
    // Counted on netty thread: stop while server lags.
    private val serverTicks = java.util.concurrent.atomic.AtomicLong()
    private var lastWitherImpactTick = -10L
    private var lastWitherImpactMs = 0L

    // Block click cast w/ last move packet's look.
    private var moveYaw = Float.NaN
    private var movePitch = Float.NaN
    // Last wire pos sent in MovePlayerPacket or accepted in PositionPacket.
    private var lastSentX = Double.NaN
    private var lastSentY = Double.NaN
    private var lastSentZ = Double.NaN
    // This t's block click: null | false (plain block) | true (acting block -> no TP).
    private var blockClick: Boolean? = null
    private var clickedBlockPos: BlockPos? = null
    private var clickedBlock = "-"

    private val WITHER_BLADES = setOf("NECRON_BLADE", "SCYLLA", "HYPERION", "VALKYRIE", "ASTRAEA")
    val ACTS = Regex("^(chest|trapped_chest|ender_chest|lever|barrier)$|_button$|_sign$|_fence_gate$|(_head|_skull)$")
    private val NO_TELEPORT = setOf("Teleport Maze", "Boulder")
    // Max dist from pre-TP pos for non-centred sync/lagback.
    private const val NEAR_SYNC = 6.0
    private const val TAB = "\t"
    private const val NL = "\n"
    private val REFUSALS = listOf(
        "You cannot use abilities in this room!",
        "You cannot do that in this room!",
        "A mystical force in this room prevents you from using that ability!",
    )

    // Feet; ZpewCameraMixin adds eye height.
    @JvmStatic fun cameraPos(): Vec3? = com.adm.features.impl.dungeon.LeapMenu.visualPos() ?: if (enabled) camera else null

    // Pos before server position packet; set at ZpewTeleportMixin HEAD.
    private var before: DoubleArray? = null

    @JvmStatic fun beforeTeleport(x: Double, y: Double, z: Double) { before = doubleArrayOf(x, y, z) }

    // Sync/lagback vs real centred landing, even walking within 1 block of it or rubberbanding >1 block sprinting.
    internal fun isMovementSync(tp: DoubleArray, was: DoubleArray): Boolean {
        val distSq = (0..2).sumOf { (tp[it] - was[it]).let { d -> d * d } }
        if (distSq >= NEAR_SYNC * NEAR_SYNC) return false
        if (distSq < 1e-4) return true
        return !ZpewQueue.isCenteredTeleportLanding(tp[0], tp[1], tp[2])
    }

    internal fun inServerReach(originX: Double, originY: Double, originZ: Double, eye: Double, block: BlockPos, maxReach: Double = 4.5): Boolean {
        val ey = originY + eye
        val dx = originX.coerceIn(block.x.toDouble(), block.x + 1.0) - originX
        val dy = ey.coerceIn(block.y.toDouble(), block.y + 1.0) - ey
        val dz = originZ.coerceIn(block.z.toDouble(), block.z + 1.0) - originZ
        return dx * dx + dy * dy + dz * dz <= maxReach * maxReach
    }

    // >=2 client t (98-99 ms timer jitter flips phase) AND >=85 ms wall (hitch catch-up can send 2t in 1 ms -> false same-server-t recast).
    internal fun canRecastWitherImpact(ticks: Long, lastTick: Long, nowMs: Long, lastMs: Long): Boolean =
        (ticks - lastTick >= 2L) && (nowMs - lastMs >= 85L)

    // Tile t spans -200 + 32t..+31; exact tile index avoids refusing valid teleports from/into 1-block doorways adjacent to Trap/Boulder/Maze.
    internal fun tileIndex(coord: Double): Int = Math.floorDiv(floor(coord).toInt() + 200, 32)

    // Player != camera means mc.hitResult was picked from predicted camera rather than server pos -> UseItemOn ignored on server, UseItem casts with own look.
    // Same-tick teleports (without movedFromCamera) still cast using moveYaw/movePitch on Hypixel.
    internal fun useMoveLook(effectiveBlockClick: Boolean?, moveYaw: Float, movedFromCamera: Boolean): Boolean =
        effectiveBlockClick == false && !moveYaw.isNaN() && !movedFromCamera

    internal fun isRefusalMessage(message: String, overlay: Boolean): Boolean =
        REFUSALS.any { message.contains(it) } || (overlay && message.contains("NOT ENOUGH MANA"))

    private fun lastSentPos(p: net.minecraft.client.player.LocalPlayer): DoubleArray =
        if (!lastSentX.isNaN() && !lastSentY.isNaN() && !lastSentZ.isNaN()) doubleArrayOf(lastSentX, lastSentY, lastSentZ)
        else doubleArrayOf(p.x, p.y, p.z)

    @JvmStatic fun onTeleportApplied(x: Double, y: Double, z: Double) {
        lastSentX = x; lastSentY = y; lastSentZ = z
        val waited = queue.size
        val was = before.also { before = null }
        val tp = doubleArrayOf(x, y, z)
        // Hypixel also sends near-in-place position packets (often just before a TP landing). Unless one matches a waiting click it
        // answers nothing: taking it as the oldest click made the real landing look unasked.
        if (was != null && !queue.isEmpty && !queue.matches(tp) && isMovementSync(tp, was)) {
            if (debug) log("SYNC to=${fmt(tp)} was=${fmt(was)} waiting=$waited")
            queue.synced(tp)
            sync("server-sync")
            return
        }
        val oldest = queue.oldestCounting()
        if (queue.teleport(tp, ticks)) {
            if (queue.lastMatch < 0 && oldest != null) miss(if (queue.lastExpected == null) "law-refused" else "wrong-landing", oldest, queue.lastExpected, tp)
            val e = queue.lastExpected
            val off = e?.let { Math.sqrt((it[0] - x) * (it[0] - x) + (it[1] - y) * (it[1] - y) + (it[2] - z) * (it[2] - z)) }
            val answered = queue.lastAnswered
            if (captureHits && queue.lastMatch >= 0 && answered != null) miss("hit", answered, tp, tp)
            lastTeleportMs = System.currentTimeMillis()
            if (debug) log("TP to=${fmt(tp)} expected=${fmt(e)} off=${off?.let { "%.3f".format(it) } ?: "-"} match=${queue.lastMatch} waiting=$waited left=${queue.size}")
            sync("tp")
        } else if (debug) log("TP-UNASKED to=${fmt(tp)}")
    }

    private fun sync(why: String = "") {
        val old = camera
        camera = queue.camera?.let { Vec3(it[0], it[1], it[2]) }
        if (debug) {
            // View before/after: player pos if no camera.
            val p = mc.player?.position()
            val a = old ?: p; val b = camera ?: p
            val jump = if (a != null && b != null) a.distanceTo(b) else 0.0
            log("CAM $why ${fmt(old)} -> ${fmt(camera)} player=${fmt(p)} jump=${"%.3f".format(jump)}")
        }
    }

    // Capture Misses line (TSV): kind, ether|blink, sneaking, distance, from, "yaw pitch", predicted, actual, ray blocks ("x y z id top state"
    // joined ';'), ms since last TP, where you were (from = chain start). "hit" lines w/ Capture Hits.
    private fun miss(kind: String, c: Click, predicted: DoubleArray?, actual: DoubleArray?) {
        // Non-Hypixel TPs would mislead the law.
        if (!capture || !com.engineerclient.adr.ADR.onHypixel()) return
        val from = c.from ?: return
        val cells = c.cells ?: return
        try {
            val f = mc.gameDirectory.toPath().resolve("config/engineerclient/zpew-misses.txt")
            fresh(f)
            val p = { a: DoubleArray? -> a?.joinToString(",") { it.toString() } ?: "-" }
            val line = listOf(kind, if (c.ether) "ether" else "blink", c.sneaking, c.distance, p(from), "${c.yaw} ${c.pitch}", p(predicted), p(actual), cells, c.sinceTeleport, p(c.player), c.own, c.block).joinToString(TAB)
            java.nio.file.Files.writeString(f, line + NL, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND)
            if (kind != "hit") mc.player?.sendSystemMessage(net.minecraft.network.chat.Component.literal("§7Legit Zpew: saved a $kind miss to zpew-misses.txt"))
        } catch (_: Throwable) {}
    }

    // Blocks within 1 of ray (up to 3 above), law view + full state.
    private fun snapshot(from: DoubleArray, c: Click): String? {
        val level = mc.level ?: return null
        val look = TeleportLaw.look(c.yaw, c.pitch)
        val ey = from[1] + c.eye
        val seen = LinkedHashSet<Long>()
        val out = StringBuilder()
        val pos = BlockPos.MutableBlockPos()
        val cells = LevelCells(level)
        var t = 0.0
        while (t <= c.distance + 1.5) {
            val bx = floor(from[0] + look[0] * t).toInt(); val by = floor(ey + look[1] * t).toInt(); val bz = floor(from[2] + look[2] * t).toInt()
            for (dx in -1..1) for (dz in -1..1) for (dy in -2..3) {
                val x = bx + dx; val y = by + dy; val z = bz + dz
                if (!seen.add(BlockPos.asLong(x, y, z))) continue
                val state = level.getBlockState(pos.set(x, y, z))
                if (state.isAir) continue
                if (out.isNotEmpty()) out.append(';')
                out.append("$x $y $z ${cells.id(x, y, z)} ${cells.top(x, y, z)} ${state.toString().substringAfter('{').substringBefore('}')}${state.toString().substringAfter('}', "")}")
            }
            t += 0.25
        }
        return out.toString()
    }

    private fun reset() {
        queue.clear()
        camera = null
        lastWitherImpactTick = -10L
        lastWitherImpactMs = 0L
        lastSentX = Double.NaN
        lastSentY = Double.NaN
        lastSentZ = Double.NaN
        lastSneakStartTick = -100L
        wasSneaking = false
        blockClick = null
        clickedBlockPos = null
        clickedBlock = "-"
    }

    // Off -> waiting clicks dropped.
    private fun live(): Boolean {
        val on = enabled
        if (wasEnabled && !on) reset()
        wasEnabled = on
        return on
    }

    private class LevelCells(val level: ClientLevel) : TeleportLaw.Cells {
        private val pos = BlockPos.MutableBlockPos()
        override fun id(x: Int, y: Int, z: Int): String = BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos.set(x, y, z)).block).path
        override fun top(x: Int, y: Int, z: Int): Double {
            val shape = level.getBlockState(pos.set(x, y, z)).getCollisionShape(level, pos)
            return if (shape.isEmpty) 0.0 else shape.max(Direction.Axis.Y)
        }

        // 1.8 server collision boxes (TeleportLaw.shapes): blink line check passes beside walls/fences/stairs.
        override fun boxes(x: Int, y: Int, z: Int): List<DoubleArray> {
            val state = level.getBlockState(pos.set(x, y, z))
            return SHAPES.getOrPut(state) {
                val props = HashMap<String, String>()
                state.getValues().forEach { props[it.property().name] = it.valueName() }
                TeleportLaw.shapes(BuiltInRegistries.BLOCK.getKey(state.block).path) { props[it] }
            }
        }
    }

    // Block states shared -> shapes cached by identity.
    private val SHAPES = java.util.IdentityHashMap<net.minecraft.world.level.block.state.BlockState, List<DoubleArray>>()

    // null = server won't move you.
    private fun land(from: DoubleArray, c: Click): DoubleArray? {
        val cells = LevelCells(mc.level ?: return null)
        if (nearRoom(from) { it.type == RoomType.TRAP || it.data?.name in NO_TELEPORT }) return null
        val to = if (c.ether) TeleportLaw.etherwarp(from[0], from[1], from[2], c.yaw, c.pitch, c.distance, cells, c.eye)
        else TeleportLaw.blink(from[0], from[1], from[2], c.yaw, c.pitch, c.sneaking, c.distance.toInt(), cells, c.eye)
        return to?.takeUnless { nearRoom(it) { r -> r.data?.name in NO_TELEPORT } }
    }

    private fun nearRoom(p: DoubleArray, test: (DungeonRoom) -> Boolean): Boolean {
        val tx = tileIndex(p[0])
        val tz = tileIndex(p[2])
        return DungeonScan.rooms.any { room ->
            test(room) && room.tiles.any { t -> t.x == tx && t.z == tz }
        }
    }

    fun blinkLanding(): Vec3? {
        val p = mc.player ?: return null
        val stack = p.mainHandItem
        if (p.isShiftKeyDown && stack.isEtherwarpItem() != null) return null
        val id = stack.itemId
        val distance = when {
            id == "ASPECT_OF_THE_END" || id == "ASPECT_OF_THE_VOID" -> 8 + stack.customData.getInt("tuned_transmission").orElse(0)
            id in WITHER_BLADES && stack.customData.getListOrEmpty("ability_scroll").size == 3 -> 10
            else -> return null
        }
        val c = Click(false, p.yRot, p.xRot, p.isShiftKeyDown, distance.toDouble(), id in WITHER_BLADES, p.pose == Pose.SWIMMING)
        return land(doubleArrayOf(p.x, p.y, p.z), c)?.let { Vec3(it[0], it[1], it[2]) }
    }

    // Click as server casts it; null if not a shown TP.
    private fun click(packet: ServerboundUseItemPacket): Click? {
        val p = mc.player ?: return null
        val sneaking = p.lastSentInput.shift()
        val swimming = p.pose == Pose.SWIMMING
        val eye = if (swimming) TeleportLaw.SWIM_EYE else if (sneaking) TeleportLaw.SNEAK_EYE else TeleportLaw.STAND_EYE
        val pos = clickedBlockPos
        val cam = camera
        // Server checks UseItemOn reach against its own last-acked position, not our predicted camera.
        val ox = if (!lastSentX.isNaN()) lastSentX else p.x
        val oy = if (!lastSentY.isNaN()) lastSentY else p.y
        val oz = if (!lastSentZ.isNaN()) lastSentZ else p.z
        val effectiveBlockClick = if (pos != null && !inServerReach(ox, oy, oz, eye, pos)) null else blockClick
        if (effectiveBlockClick == true || (DungeonUtils.inBoss && DungeonUtils.isFloor(7)) || (!LegitZpew.inPuzzles && DungeonUtils.currentRoom?.type == RoomType.PUZZLE)) return null
        val stack = p.getItemInHand(packet.hand)
        val movedFromCamera = cam != null && (
            if (!lastSentX.isNaN() && !lastSentY.isNaN() && !lastSentZ.isNaN()) cam.distanceToSqr(lastSentX, lastSentY, lastSentZ) > 1e-4
            else cam.distanceToSqr(p.x, p.y, p.z) > 1e-4
        )
        val (yaw, pitch) = if (useMoveLook(effectiveBlockClick, moveYaw, movedFromCamera)) moveYaw to movePitch else packet.yRot to packet.xRot
        // Eye = click's own sneak state (alldata), even right after sneak change: server pose then is a coin flip.
        if (sneaking) stack.isEtherwarpItem()?.let { return if (etherwarp) Click(true, yaw, pitch, true, Etherwarp.getEtherwarpDistance(it), swimming = swimming) else null }
        val id = stack.itemId
        val distance = when {
            id == "ASPECT_OF_THE_END" || id == "ASPECT_OF_THE_VOID" -> if (aotv) 8 + stack.customData.getInt("tuned_transmission").orElse(0) else return null
            id in WITHER_BLADES && stack.customData.getListOrEmpty("ability_scroll").size == 3 -> if (hyperion) 10 else return null
            else -> return null
        }
        return Click(false, yaw, pitch, sneaking, distance.toDouble(), id in WITHER_BLADES, swimming)
    }

    fun register() {
        queue.onDrop = { c ->
            // Law warped, server never did (screenshot case).
            if (capture) c.predicted?.let { miss("server-refused", c, it, null) }
        }

        on<LevelEvent.Load> { if (live()) { reset(); EtherSound.clear() } }

        on<MessageEvent.Chat> { refused(message, overlay = false) }
        on<MessageEvent.Overlay> { refused(message, overlay = true) }

        on<TickEvent.Server> { if (enabled) serverTicks.incrementAndGet() }

        on<TickEvent.End> {
            if (!live()) return@on
            blockClick = null
            clickedBlockPos = null
            clickedBlock = "-"
            ticks++
            val sneakingNow = mc.player?.lastSentInput?.shift() == true
            if (sneakingNow && !wasSneaking) lastSneakStartTick = ticks
            wasSneaking = sneakingNow
            // Prefer keeping valid TPs during lag spikes over early snap-back; wait p95+350ms (or ping+400ms), up to 2500ms.
            val ping = com.adm.utils.ServerUtils.currentPing.takeIf { it in 1..1000 } ?: 250
            val limit = maxOf(queue.p95AnswerMs?.plus(350) ?: 0L, ping + 400L).coerceIn(300L, 2500L)
            if (queue.expire(serverTicks.get(), ticks, System.currentTimeMillis(), limit, hardLimitMs = 2500L)) sync("expire limit=$limit")
            queue.oldestCounting()?.let { c ->
                // Server ticks pause in TPS stalls -> blocked settlement uses client t.
                if (queue.settleBlocked(ticks)) {
                    // Law warped, server said blocked: miss to learn from.
                    if (capture) c.predicted?.let { miss("server-refused", c, it, null) }
                    sync("blocked")
                }
            }
        }

        onSend<ServerboundMovePlayerPacket> {
            if (!enabled) return@onSend
            if (hasPosition()) {
                lastSentX = getX(lastSentX)
                lastSentY = getY(lastSentY)
                lastSentZ = getZ(lastSentZ)
            }
            if (hasRotation()) {
                moveYaw = getYRot(0f)
                movePitch = getXRot(0f)
            }
        }

        onSend<ServerboundUseItemOnPacket> {
            if (!enabled) return@onSend
            val level = mc.level ?: return@onSend
            val bpos = hitResult.blockPos
            clickedBlockPos = bpos
            clickedBlock = BuiltInRegistries.BLOCK.getKey(level.getBlockState(bpos).block).path
            blockClick = ACTS.containsMatchIn(clickedBlock)
        }

        onSend<ServerboundUseItemPacket> {
            if (!enabled) return@onSend
            val usedBlock = clickedBlock
            val usedBlockClick = blockClick
            val c = click(this)
            blockClick = null
            clickedBlockPos = null
            clickedBlock = "-"
            if (c == null) return@onSend
            c.own = "$yRot $xRot"
            c.block = (mc.hitResult as? net.minecraft.world.phys.EntityHitResult)?.entity?.let { "entity:" + BuiltInRegistries.ENTITY_TYPE.getKey(it.type).path } ?: usedBlock
            val p = mc.player ?: return@onSend
            var counts = true
            if (c.witherImpact) {
                val now = System.currentTimeMillis()
                counts = canRecastWitherImpact(ticks, lastWitherImpactTick, now, lastWitherImpactMs)
                if (counts) {
                    lastWitherImpactTick = ticks
                    lastWitherImpactMs = now
                }
            }
            val serverFrom = lastSentPos(p)
            val from = if (counts) camera?.let { doubleArrayOf(it.x, it.y, it.z) } ?: serverFrom else null
            val pred = if (from != null) land(from, c) else null
            if (capture && counts && from != null) {
                c.from = from
                c.predicted = pred
                c.cells = snapshot(from, c)
                c.player = serverFrom
                c.sinceTeleport = System.currentTimeMillis() - lastTeleportMs
            }
            val sound = when {
                c.ether -> EtherSound.Kind.ETHER.takeIf { LegitZpew.etherwarpSound }
                c.witherImpact -> EtherSound.Kind.HYPE.takeIf { LegitZpew.hyperionSound }
                else -> EtherSound.Kind.AOTV.takeIf { LegitZpew.aotvSound }
            }
            if (sound != null && pred != null) EtherSound.played(sound)
            // Keep refused (null-prediction) clicks queued with counts=false so they don't stall camera/blocked/fallback attribution,
            // while still allowing answers() to match them if a prior TP moves w.from into a valid cast.
            queue.click(c, serverTicks.get(), serverFrom, counts && pred != null, ticks)
            if (debug) log("CLICK ${if (c.ether) "ether" else if (c.witherImpact) "hype" else "aotv"} yaw=${c.yaw} pitch=${c.pitch} sneak=${c.sneaking}${if (c.ether) " sneakAge=${ticks - lastSneakStartTick}" else ""}${if (c.swimming) " swim" else ""} dist=${c.distance} counts=$counts block=$usedBlockClick on=${c.block} hit=${mc.hitResult?.type} own=${c.own.replace(' ', ',')} player=${fmt(serverFrom)} ping=${com.adm.utils.ServerUtils.currentPing}")
            sync("click")
        }
        SubscribeWhile.add(this, { reset(); wasEnabled = false }) { enabled }
    }

    private fun refused(message: String, overlay: Boolean = false) {
        if (!enabled) return
        if (!queue.isEmpty && isRefusalMessage(message, overlay)) { log("REFUSED $message"); queue.refuse(); sync("refuse") }
        if (!queue.isEmpty && message.contains("There are blocks in the way!")) {
            val mark = { log("BLOCKED"); queue.blocked(ticks) }
            if (mc.isSameThread) mark() else mc.execute { mark() }
        }
    }
}
