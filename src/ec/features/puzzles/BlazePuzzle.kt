package adm.ec.features.puzzles

import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.Color
import adm.ec.utils.render.BoxStyle
import adm.kit.Alert
import adm.kit.WorldRender
import adm.line.TextPlain
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.Vec3

/**
 * Clean-room Higher or Lower (Blaze) solver.
 * Matches Higher Blaze / Lower Blaze room names, detects shooting order from
 * top/bottom chest & iron bars (with Blaze Y-level & room-name fallback),
 * sorts live Blaze armor stands by max HP, highlights top 3 + remaining, draws
 * order labels, chain lines, standing spot, tracer, hides non-target blazes,
 * and blocks wrong shots.
 */
object BlazePuzzle {
    private val HP_RE = Regex(
        """Blaze\s+([\d,]+(?:\.\d+)?)([kKmM]?)(?:\s*/\s*([\d,]+(?:\.\d+)?)([kKmM]?))?""",
        RegexOption.IGNORE_CASE,
    )

    data class BlazeEntry(val stand: ArmorStand, val hp: Long)

    private var entries: List<BlazeEntry> = emptyList()
    private var descending = false // false = shoot lowest HP first (Higher Blaze / top chest), true = shoot highest HP first (Lower Blaze / bottom chest)
    private var variantResolved = false
    private var topChestFound = false
    private var bottomChestFound = false
    private var standingSpot: BlockPos? = null
    private var completed = false
    private var sentComplete = false
    private var activeFrame: RoomFrame? = null

    fun reset() {
        entries = emptyList()
        descending = false
        variantResolved = false
        topChestFound = false
        bottomChestFound = false
        standingSpot = null
        completed = false
        sentComplete = false
        activeFrame = null
    }

    internal fun isBlazeRoomName(name: String?): Boolean {
        if (name == null) return false
        return name.equals("Higher Or Lower", ignoreCase = true) || name.contains("Blaze", ignoreCase = true)
    }

    private fun currentRoomName(): String? =
        RoomFrame.currentRoom()?.kind?.name ?: DungeonUtils.currentRoom?.name

    fun isInRoom(): Boolean =
        isBlazeRoomName(RoomFrame.currentRoom()?.kind?.name) || isBlazeRoomName(DungeonUtils.currentRoom?.name)

    private fun parseNumberWithSuffix(raw: String, suffix: String): Long? {
        val base = raw.replace(",", "").toDoubleOrNull() ?: return null
        val mult = when (suffix.lowercase()) {
            "k" -> 1_000.0
            "m" -> 1_000_000.0
            else -> 1.0
        }
        return (base * mult).toLong()
    }

    fun parseHp(raw: String): Long? {
        val clean = TextPlain.strip(raw)
        val m = HP_RE.find(clean) ?: return null
        val curHp = parseNumberWithSuffix(m.groupValues[1], m.groupValues[2]) ?: return null
        if (curHp <= 0L) return null
        val maxRaw = m.groupValues[3]
        if (maxRaw.isNotEmpty()) {
            val maxHp = parseNumberWithSuffix(maxRaw, m.groupValues[4])
            if (maxHp != null && maxHp > 0L) return maxHp
        }
        return curHp
    }

    internal fun resolveDescending(
        roomName: String?,
        topChestFound: Boolean,
        bottomChestFound: Boolean,
        avgBlazeY: Double?,
    ): Boolean = when {
        // Hypixel Higher Or Lower rule:
        // Higher Blaze (top chest) -> shoot lowest HP to highest HP (descending = false)
        // Lower Blaze (bottom chest) -> shoot highest HP to lowest HP (descending = true)
        topChestFound -> false
        bottomChestFound -> true
        avgBlazeY != null && avgBlazeY > 70.0 -> false
        avgBlazeY != null && avgBlazeY < 68.0 -> true
        else -> roomName?.contains("Lower", ignoreCase = true) == true
    }

    private fun isChestOrBars(block: net.minecraft.world.level.block.Block): Boolean =
        block === Blocks.CHEST || block === Blocks.TRAPPED_CHEST || block === Blocks.IRON_BARS

    private fun scanChestVariant(mc: Minecraft, frame: RoomFrame) {
        val level = mc.level ?: return
        var foundTop = false
        var foundBottom = false
        for (rx in 13..17) {
            for (rz in 13..17) {
                for (ry in listOf(117, 118, 119)) {
                    val p = frame.toWorld(rx, ry, rz)
                    if (level.isLoaded(p) && isChestOrBars(level.getBlockState(p).block)) {
                        foundTop = true
                    }
                }
                for (ry in listOf(18, 19, 20)) {
                    val p = frame.toWorld(rx, ry, rz)
                    if (level.isLoaded(p) && isChestOrBars(level.getBlockState(p).block)) {
                        foundBottom = true
                    }
                }
            }
        }
        topChestFound = foundTop
        bottomChestFound = foundBottom
        variantResolved = foundTop || foundBottom
    }

    fun onTick(mc: Minecraft, sendComplete: Boolean) {
        val level = mc.level ?: return
        if (!isInRoom()) return
        val roomName = currentRoomName()
        val frame = RoomFrame.fromRoom(RoomFrame.currentRoom())

        if (frame != null && activeFrame != frame) {
            reset()
            activeFrame = frame
            standingSpot = frame.toWorld(15, 69, 15)
        }
        if (frame != null && !variantResolved) {
            scanChestVariant(mc, frame)
        }

        val player = mc.player
        val found = ArrayList<BlazeEntry>(10)
        for (entity in level.entitiesForRendering()) {
            if (entity !is ArmorStand || entity.isRemoved) continue
            if (frame != null) {
                if (!frame.contains(entity.x, entity.z)) continue
            } else if (player != null && entity.distanceToSqr(player) > 36.0 * 36.0) {
                continue
            }
            val name = entity.customName?.string ?: continue
            val hp = parseHp(name) ?: continue
            found += BlazeEntry(entity, hp)
        }

        if (found.isEmpty()) {
            if (entries.isNotEmpty() && !completed) {
                completed = true
                PuzzleSolvers.onPuzzleComplete("Higher Or Lower")
                if (sendComplete && !sentComplete) {
                    sentComplete = true
                    Alert.sendCommand("pc Blaze done!")
                }
            }
            entries = emptyList()
            return
        }

        completed = false
        val avgBlazeY = found.map { it.stand.y }.average()
        descending = resolveDescending(roomName, topChestFound, bottomChestFound, avgBlazeY)
        found.sortBy { if (descending) -it.hp else it.hp }
        entries = found
    }

    fun shouldHideBlaze(entity: Entity): Boolean {
        if (!isInRoom() || entries.isEmpty()) return false
        val target = entries.firstOrNull()?.stand ?: return false
        if (target.isRemoved) return false
        if (entity === target) return false
        if (entity is net.minecraft.world.entity.monster.Blaze) {
            if (entity.id + 1 == target.id) return false
            return entity.distanceToSqr(target) > 4.0
        }
        val distSq = entity.distanceToSqr(target)
        return entity is ArmorStand && entity.customName?.string?.contains("Blaze", ignoreCase = true) == true && distSq > 1.5
    }

    private fun blazeBox(level: net.minecraft.world.level.Level, stand: ArmorStand): AABB {
        val mob = level.getEntity(stand.id - 1) as? net.minecraft.world.entity.monster.Blaze
        if (mob != null && !mob.isRemoved) return mob.boundingBox.inflate(0.35)
        return AABB(stand.x - 0.55, stand.y - 2.0, stand.z - 0.55, stand.x + 0.55, stand.y + 0.1, stand.z + 0.55)
    }

    internal fun firstHitIndexAlongRay(
        origin: Vec3,
        velocity: Vec3,
        boxes: List<AABB>,
        maxTicks: Int = 60,
        blockClip: ((Vec3, Vec3) -> Vec3?)? = null,
    ): Int {
        var pos = origin
        var vel = velocity
        for (step in 0 until maxTicks) {
            val next = pos.add(vel)
            val wallEnd = blockClip?.invoke(pos, next) ?: next
            var bestIdx = -1
            var bestDistSq = Double.MAX_VALUE
            for (i in boxes.indices) {
                val hit = boxes[i].clip(pos, wallEnd)
                if (hit.isPresent) {
                    val d = pos.distanceToSqr(hit.get())
                    if (d < bestDistSq) {
                        bestDistSq = d
                        bestIdx = i
                    }
                }
            }
            if (bestIdx >= 0) return bestIdx
            if (wallEnd !== next) return -1
            pos = next
            vel = Vec3(vel.x * 0.99, vel.y * 0.99 - 0.05, vel.z * 0.99)
        }
        return -1
    }

    fun blocksArrowShot(mc: Minecraft, speed: Double = 3.0, tripleShot: Boolean = false): Boolean {
        if (!isInRoom() || entries.size < 2) return false
        val player = mc.player ?: return false
        val level = mc.level ?: return false
        val live = entries.filter { !it.stand.isRemoved }
        if (live.size < 2) return false
        val boxes = live.map { blazeBox(level, it.stand) }
        val origin = Vec3(player.x, player.eyeY - 0.1, player.z)
        val yawOffsets = if (tripleShot) floatArrayOf(0f, -5f, 5f) else floatArrayOf(0f)
        val clipFn: (Vec3, Vec3) -> Vec3? = { a, b ->
            val res = level.clip(
                net.minecraft.world.level.ClipContext(
                    a, b,
                    net.minecraft.world.level.ClipContext.Block.COLLIDER,
                    net.minecraft.world.level.ClipContext.Fluid.NONE,
                    player,
                ),
            )
            if (res.type == net.minecraft.world.phys.HitResult.Type.BLOCK) res.location else null
        }
        for (dyaw in yawOffsets) {
            val dir = Vec3.directionFromRotation(player.xRot, player.yRot + dyaw)
            val hitIdx = firstHitIndexAlongRay(origin, dir.scale(speed), boxes, 60, clipFn)
            if (hitIdx > 0) return true
        }
        return false
    }

    fun blocksWrongShot(mc: Minecraft): Boolean {
        if (!isInRoom() || entries.size < 2) return false
        val target = entries.firstOrNull()?.stand ?: return false
        if (target.isRemoved) return false
        val hit = mc.hitResult as? EntityHitResult ?: return false
        val hitEntity = hit.entity
        val hitDist = hitEntity.distanceToSqr(target)
        if (hitDist <= 4.0) return false
        return entries.drop(1).any { !it.stand.isRemoved && it.stand.distanceToSqr(hitEntity) <= 4.0 }
    }

    fun render(
        ctx: WorldRender.Context,
        nextLine: Boolean,
        fullLine: Boolean,
        lineWidth: Float,
        style: BoxStyle,
        firstColor: Color,
        secondColor: Color,
        thirdColor: Color,
        otherColor: Color,
        showStandingSpot: Boolean,
        standingSpotColor: Color,
        showTracer: Boolean,
        tracerColor: Color,
    ) {
        if (!isInRoom()) return

        val spot = standingSpot
        if (showStandingSpot && spot != null && !completed) {
            val spotBox = AABB(spot.x + 0.1, spot.y.toDouble(), spot.z + 0.1, spot.x + 0.9, spot.y + 0.15, spot.z + 0.9)
            PuzzleDraw.box(ctx, spotBox, standingSpotColor, BoxStyle.FILLED_OUTLINE, depth = true, lineWidth = 2f)
        }

        val live = entries.filter { !it.stand.isRemoved }
        if (live.isEmpty()) return

        for (i in live.indices) {
            val e = live[i].stand
            val col = when (i) {
                0 -> firstColor
                1 -> secondColor
                2 -> thirdColor
                else -> otherColor
            }
            val box = AABB(e.x - 0.5, e.y - 1.9, e.z - 0.5, e.x + 0.5, e.y, e.z + 0.5)
            PuzzleDraw.box(ctx, box, col, style, depth = (i != 0), lineWidth = lineWidth)

            if (i < 3) {
                val label = when (i) {
                    0 -> "§a§l#1"
                    1 -> "§e#2"
                    else -> "§6#3"
                }
                ctx.label(e.x, e.y + 0.45, e.z, label)
            }

            if (i == 0 && showTracer) {
                PuzzleDraw.tracer(ctx, Vec3(e.x, e.y - 0.9, e.z), tracerColor, lineWidth)
            }
        }

        if (live.size >= 2) {
            if (nextLine) {
                val a = live[0].stand
                val b = live[1].stand
                ctx.line(a.x, a.y - 0.9, a.z, b.x, b.y - 0.9, b.z, firstColor.rgba, lineWidth, depth = false)
            }
            if (fullLine) {
                for (i in 1 until live.size - 1) {
                    val a = live[i].stand
                    val b = live[i + 1].stand
                    val col = if (i == 1) secondColor else thirdColor
                    ctx.line(a.x, a.y - 0.9, a.z, b.x, b.y - 0.9, b.z, col.rgba, lineWidth, depth = true)
                }
            }
        }
    }
}
