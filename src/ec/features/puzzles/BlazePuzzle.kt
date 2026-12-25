package adm.ec.features.puzzles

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
 * Detects room variant (higher vs lower) by checking the elevated chest/platform,
 * sorts live Blaze armor stands by HP, highlights top 3 + remaining, draws chain lines,
 * standing spot, tracer, hides non-target blazes, and blocks wrong shots.
 */
object BlazePuzzle {
    private const val ROOM_HIGHER = "Higher Or Lower"
    private const val ROOM_BLAZE = "Blaze"

    private val HP_RE = Regex("""Blaze\s+([\d,]+(?:\.\d+)?)([kKmM]?)\s*/""", RegexOption.IGNORE_CASE)

    data class BlazeEntry(val stand: ArmorStand, val hp: Long)

    private var entries: List<BlazeEntry> = emptyList()
    private var descending = false // true = shoot highest first ("Lower"), false = lowest first ("Higher")
    private var standingSpot: BlockPos? = null
    private var completed = false
    private var sentComplete = false
    private var activeFrame: RoomFrame? = null

    fun reset() {
        entries = emptyList()
        descending = false
        standingSpot = null
        completed = false
        sentComplete = false
        activeFrame = null
    }

    fun isInRoom(): Boolean {
        val name = RoomFrame.currentRoom()?.kind?.name ?: return false
        return name.equals(ROOM_HIGHER, ignoreCase = true) || name.equals(ROOM_BLAZE, ignoreCase = true)
    }

    fun parseHp(raw: String): Long? {
        val clean = TextPlain.strip(raw)
        val m = HP_RE.find(clean) ?: return null
        val base = m.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        val mult = when (m.groupValues[2].lowercase()) {
            "k" -> 1_000.0
            "m" -> 1_000_000.0
            else -> 1.0
        }
        return (base * mult).toLong()
    }

    fun onTick(mc: Minecraft, sendComplete: Boolean) {
        val level = mc.level ?: return
        val room = RoomFrame.currentRoom()
        if (room == null || !isInRoom()) return
        val frame = RoomFrame.fromRoom(room) ?: return

        if (activeFrame != frame) {
            reset()
            activeFrame = frame
            val ironBlock = frame.toWorld(15, 118, 15)
            descending = level.getBlockState(ironBlock).`is`(Blocks.IRON_BARS) ||
                level.getBlockState(frame.toWorld(15, 117, 15)).`is`(Blocks.CHEST)
            standingSpot = frame.toWorld(15, 69, 15)
        }

        val found = ArrayList<BlazeEntry>(10)
        for (entity in level.entitiesForRendering()) {
            if (entity !is ArmorStand) continue
            if (!frame.contains(entity.x, entity.z)) continue
            val name = entity.customName?.string ?: continue
            val hp = parseHp(name) ?: continue
            found += BlazeEntry(entity, hp)
        }

        if (found.isEmpty()) {
            if (entries.isNotEmpty() && !completed) {
                completed = true
                if (sendComplete && !sentComplete) {
                    sentComplete = true
                    Alert.sendCommand("pc Blaze done!")
                }
            }
            entries = emptyList()
            return
        }

        completed = false
        found.sortBy { if (descending) -it.hp else it.hp }
        entries = found
    }

    fun shouldHideBlaze(entity: Entity): Boolean {
        if (!isInRoom() || entries.isEmpty()) return false
        val target = entries.firstOrNull()?.stand ?: return false
        if (entity === target) return false
        val distSq = entity.distanceToSqr(target)
        return entity is ArmorStand && entity.customName?.string?.contains("Blaze", ignoreCase = true) == true && distSq > 1.5
    }

    fun blocksWrongShot(mc: Minecraft): Boolean {
        if (!isInRoom() || entries.isEmpty()) return false
        val target = entries.firstOrNull()?.stand ?: return false
        val hit = mc.hitResult as? EntityHitResult ?: return false
        val hitEntity = hit.entity
        val hitDist = hitEntity.distanceToSqr(target)
        if (hitDist <= 4.0) return false
        return entries.drop(1).any { it.stand.distanceToSqr(hitEntity) <= 4.0 }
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

        if (entries.isEmpty()) return

        for (i in entries.indices) {
            val e = entries[i].stand
            val col = when (i) {
                0 -> firstColor
                1 -> secondColor
                2 -> thirdColor
                else -> otherColor
            }
            val box = AABB(e.x - 0.5, e.y - 1.9, e.z - 0.5, e.x + 0.5, e.y, e.z + 0.5)
            PuzzleDraw.box(ctx, box, col, style, depth = true, lineWidth = lineWidth)

            if (i == 0 && showTracer) {
                PuzzleDraw.tracer(ctx, Vec3(e.x, e.y - 0.9, e.z), tracerColor, lineWidth)
            }
        }

        if (entries.size >= 2) {
            if (nextLine) {
                val a = entries[0].stand
                val b = entries[1].stand
                ctx.line(a.x, a.y - 0.9, a.z, b.x, b.y - 0.9, b.z, firstColor.rgba, lineWidth, depth = false)
            }
            if (fullLine) {
                for (i in 1 until entries.size - 1) {
                    val a = entries[i].stand
                    val b = entries[i + 1].stand
                    val col = if (i == 1) secondColor else thirdColor
                    ctx.line(a.x, a.y - 0.9, a.z, b.x, b.y - 0.9, b.z, col.rgba, lineWidth, depth = true)
                }
            }
        }
    }
}
