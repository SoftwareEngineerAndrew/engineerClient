package com.adm.features.impl.dungeon.puzzlesolvers

import com.adm.AdmMod.mc
import com.adm.utils.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.mixin.ArrowInGroundInvoker
import com.engineerclient.p3sim.*
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.item.*
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.*

object PuzzleArrows {
    class Flight(val a: Vec3, val b: Vec3, val v: Vec3, val start: Int, val shot: Boolean)
    class Landing(val box: Int, val block: BlockPos?, val tick: Int)

    fun shortbowShot(left: Boolean) = mc.player?.mainHandItem?.let(::shortbowId)?.let { bow -> if (left && bow == Bows.MOSQUITO) null else shot(bow, 3.0) }
    fun releaseShot(): List<Flight>? {
        val p = mc.player ?: return null; val s = p.useItem; if (!s.`is`(Items.BOW) || shortbowId(s) != null) return null
        val power = BowItem.getPowerForTime(p.ticksUsingItem); return if (power < 0.1f) null else shot(s.itemId, power * 3.0)
    }
    fun flying(own: Boolean): List<Flight> {
        val player = mc.player ?: return emptyList(); val level = mc.level ?: return emptyList()
        return level.getEntitiesOfClass(AbstractArrow::class.java, player.boundingBox.inflate(64.0)) { !(it as ArrowInGroundInvoker).`ec$isInGround`() && (!own || it.owner === player) }
            .map { val v = it.deltaMovement; Flight(it.position(), it.position().add(v), v.scale(0.99).subtract(0.0, 0.05, 0.0), 1, false) }
    }
    fun land(f: Flight, boxes: List<AABB>, stops: List<AABB> = emptyList()): Landing? {
        val level = mc.level ?: return null; val player = mc.player ?: return null; var a = f.a; var b = f.b; var v = f.v
        for (tick in f.start until f.start + 60) {
            val wall = level.clip(ClipContext(a, b, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)); val end = if (wall.type == HitResult.Type.MISS) b else wall.location
            var hit = -1; var best = Double.MAX_VALUE
            for (i in 0 until boxes.size + stops.size) {
                val box = if (i < boxes.size) boxes[i] else stops[i - boxes.size]
                val d = if (box.contains(a)) 0.0 else box.clip(a, end).map { a.distanceToSqr(it) }.orElse(Double.MAX_VALUE)
                if (d < best) { best = d; hit = i }
            }
            if (hit >= boxes.size) return null; if (hit >= 0) return Landing(hit, null, tick)
            if (wall.type != HitResult.Type.MISS) return Landing(-1, (wall as BlockHitResult).blockPos, tick)
            a = b; b = b.add(v); v = v.scale(0.99).subtract(0.0, 0.05, 0.0)
        }
        return null
    }
    private fun shot(bow: String, speed: Double) = mc.player?.let { p -> ShotPlan.plan(bow, p.position(), p.yRot, p.xRot, p.isShiftKeyDown, 0, Vec3.ZERO, 3, speed).map { Flight(it.from, it.at, it.v, 1 + it.delay, true) } } ?: emptyList()
    private fun shortbowId(s: ItemStack) = if (s.`is`(Items.BOW)) s.itemId.takeIf { it in Bows.SHORTBOWS || s.lore.any { l -> "Shortbow: Instantly shoots!" in l.string } } else null
    private inline val armed get() = PuzzleSolvers.enabled && DungeonUtils.inClear
    @JvmStatic fun blocksUse() = armed && anyWantsShots() && shortbowShot(false)?.let(::blocksShot) ?: false
    @JvmStatic fun blocksAttack() = armed && (BeamsSolver.blocksPunch() || IcePathSolver.blocksPunch() || (anyWantsShots() && shortbowShot(true)?.let(::blocksShot) ?: false))
    private var lastBlockSoundMs = 0L
    @JvmStatic fun blocksRelease() = armed && anyWantsShots() && releaseShot()?.let(::blocksShot) ?: false
    private fun anyWantsShots() = BlazeSolver.wantsShots() || BeamsSolver.wantsShots() || IcePathSolver.wantsShots()
    private fun blocksShot(shot: List<Flight>): Boolean {
        val blocked = BlazeSolver.blocksShot(shot) || BeamsSolver.blocksShot(shot) || IcePathSolver.blocksShot(shot)
        if (blocked) { val now = System.currentTimeMillis(); if (now - lastBlockSoundMs >= 250L) { lastBlockSoundMs = now; PuzzleSolvers.blocked() } } else BeamsSolver.fired(shot)
        return blocked
    }
}
