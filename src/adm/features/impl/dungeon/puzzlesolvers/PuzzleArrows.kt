package com.adm.features.impl.dungeon.puzzlesolvers

import com.engineerclient.mixin.ArrowInGroundInvoker
import com.engineerclient.p3sim.Bows
import com.engineerclient.p3sim.ShotPlan
import com.adm.AdmMod.mc
import com.adm.utils.itemId
import com.adm.utils.lore
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.item.BowItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.cos
import kotlin.math.sin

object PuzzleArrows {
    // Arrow a->b on tick start, then +v/t, matching Hypixel server movement.
    class Flight(val a: Vec3, val b: Vec3, val v: Vec3, val start: Int, val shot: Boolean)

    // box = index into requested boxes, else block.
    class Landing(val box: Int, val block: BlockPos?, val tick: Int)

    // A volley about to be fired: its arrows along the aim (center), and the same volley with the server's spread applied.
    class Shot internal constructor(
        val left: Boolean,
        private val bow: String,
        private val speed: Double,
        private val pos: Vec3,
        private val yaw: Float,
        private val pitch: Float,
        private val crouch: Boolean,
    ) {
        val center: List<Flight> = plan(Vec3.ZERO)

        private fun plan(noise: Vec3) = ShotPlan.plan(bow, pos, yaw, pitch, crouch, 0, noise, 3, speed).map { Flight(it.from, it.at, it.v, 1 + it.delay, true) }

        // The volley with the main arrow's heading pushed sds * ARROW_SPREAD off the aim, along `lines` directions evenly spread
        // round the look (the side arrows follow from the main arrow's spawn, as ShotPlan has them).
        fun spread(sds: Double, lines: Int): List<List<Flight>> {
            val look = ShotPlan.look(yaw, pitch)
            val side = look.cross(UP)
            val right = if (side.lengthSqr() < 1e-9) Vec3(1.0, 0.0, 0.0) else side.normalize()
            val up = right.cross(look).normalize()
            val r = sds * ARROW_SPREAD
            return List(lines) { i ->
                val a = 2 * Math.PI * i / lines
                plan(right.scale(r * cos(a)).add(up.scale(r * sin(a))))
            }
        }
    }

    // Hypixel's 1.8 EntityArrow.setThrowableHeading: each axis of the unit heading + nextGaussian() * 0.0075 * inaccuracy, and a bow
    // passes inaccuracy 1.0. Server source, not a fit.
    const val ARROW_SPREAD = 0.0075
    private val UP = Vec3(0.0, 1.0, 0.0)

    private const val FLIGHT_TICKS = 60
    private const val G = 0.05

    fun shortbowShot(left: Boolean): Shot? {
        val bow = mc.player?.mainHandItem?.let(::shortbowId) ?: return null
        if (left && bow == Bows.MOSQUITO) return null
        return shot(bow, 3.0, left)
    }

    fun releaseShot(): Shot? {
        val player = mc.player ?: return null
        val stack = player.useItem
        if (!stack.`is`(Items.BOW) || shortbowId(stack) != null) return null
        val power = BowItem.getPowerForTime(player.ticksUsingItem)
        return if (power < 0.1f) null else shot(stack.itemId, power * 3.0, false)
    }

    // An arrow in the air as a Flight from its current state (the client moves it as the server does).
    fun flightOf(arrow: AbstractArrow): Flight {
        val v = arrow.deltaMovement
        return Flight(arrow.position(), arrow.position().add(v), v.scale(0.99).subtract(0.0, G, 0.0), 1, false)
    }

    fun inGround(arrow: AbstractArrow): Boolean = (arrow as ArrowInGroundInvoker).`ec$isInGround`()

    // client ticks since it stuck (0 the first tick in ground)
    fun inGroundTicks(arrow: AbstractArrow): Int = (arrow as ArrowInGroundInvoker).`ec$inGroundTime`()

    fun flying(own: Boolean): List<Flight> {
        val player = mc.player ?: return emptyList()
        val level = mc.level ?: return emptyList()
        return level.getEntitiesOfClass(AbstractArrow::class.java, player.boundingBox.inflate(64.0)) { arrow ->
            !inGround(arrow) && (!own || arrow.owner === player)
        }.map(::flightOf)
    }

    // stops: boxes that end flight without a Landing.
    fun land(f: Flight, boxes: List<AABB>, stops: List<AABB> = emptyList()): Landing? {
        val level = mc.level ?: return null
        val player = mc.player ?: return null
        var a = f.a; var b = f.b; var v = f.v
        for (tick in f.start until f.start + FLIGHT_TICKS) {
            val wall = level.clip(ClipContext(a, b, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player))
            val end = if (wall.type == HitResult.Type.MISS) b else wall.location
            var hit = -1; var best = Double.MAX_VALUE
            for (i in 0 until boxes.size + stops.size) {
                val box = if (i < boxes.size) boxes[i] else stops[i - boxes.size]
                val d = if (box.contains(a)) 0.0 else box.clip(a, end).map { a.distanceToSqr(it) }.orElse(Double.MAX_VALUE)
                if (d < best) { best = d; hit = i }
            }
            if (hit >= boxes.size) return null
            if (hit >= 0) return Landing(hit, null, tick)
            if (wall.type != HitResult.Type.MISS) return Landing(-1, (wall as net.minecraft.world.phys.BlockHitResult).blockPos, tick)
            a = b; b = b.add(v); v = v.scale(0.99).subtract(0.0, G, 0.0)
        }
        return null
    }

    private fun shot(bow: String, speed: Double, left: Boolean): Shot? {
        val player = mc.player ?: return null
        return Shot(left, bow, speed, player.position(), player.yRot, player.xRot, player.isShiftKeyDown)
    }

    private fun shortbowId(stack: ItemStack): String? {
        if (!stack.`is`(Items.BOW)) return null
        val id = stack.itemId
        return id.takeIf { it in Bows.SHORTBOWS || stack.lore.any { line -> "Shortbow: Instantly shoots!" in line.string } }
    }

    // All puzzle bow/punch blocking routes here; true = swallow input.
    private inline val armed get() = PuzzleSolvers.enabled && DungeonUtils.inClear

    @JvmStatic
    fun blocksUse(): Boolean = armed && anyWantsShots() && shortbowShot(false)?.let(::blocksShot) ?: false

    @JvmStatic
    fun blocksAttack(): Boolean = armed && (BeamsSolver.blocksPunch() || IcePathSolver.blocksPunch() || (anyWantsShots() && shortbowShot(true)?.let(::blocksShot) ?: false))

    // MultiPlayerGameMode.startDestroyBlock: the dig packet a held attack sends when the crosshair moves onto a new block, which
    // never passes startAttack. A click's own dig was judged there already in the same tick (BeamsSolver skips it).
    @JvmStatic
    fun blocksDig(pos: BlockPos): Boolean = armed && BeamsSolver.blocksDig(pos)

    private var lastBlockSoundMs = 0L

    @JvmStatic
    fun blocksRelease(): Boolean {
        if (!armed || !anyWantsShots()) return false
        val shot = releaseShot() ?: return false
        return blocksShot(shot)
    }

    // Plan shot only if some solver could block it.
    private fun anyWantsShots() = BlazeSolver.wantsShots() || BeamsSolver.wantsShots() || IcePathSolver.wantsShots()

    private fun blocksShot(shot: Shot): Boolean {
        val blocked = BlazeSolver.blocksShot(shot.center) || BeamsSolver.blocksShot(shot) || IcePathSolver.blocksShot(shot.center)
        if (blocked) blockedFeedback()
        return blocked
    }

    // One blocked sound per 250 ms however many inputs a held key repeats.
    fun blockedFeedback() {
        val now = System.currentTimeMillis()
        if (now - lastBlockSoundMs >= 250L) {
            lastBlockSoundMs = now
            PuzzleSolvers.blocked()
        }
    }
}
