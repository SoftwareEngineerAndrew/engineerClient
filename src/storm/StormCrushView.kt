package com.engineerclient.storm

import com.engineerclient.EngineerClient.mc
import com.adm.events.RenderExtractEvent
import com.adm.utils.Color
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.render.drawText
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.Locale

// Sub Splits > Show Crush Info: from Storm's lightning, at each 20t crush check with Storm within RANGE of a pillar, his hitbox as the check had it
// (hitbox from recorded runs, StormCrush) for a few s: green fit (in pillar square, head up into pillar) else red, + margin.
// pos = last server-sent (positionCodec.base); drawn wither trails it by the 3t the game takes to slide him
class StormCrushView {

    // server tick each pillar last stepped down
    private val lastStep = HashMap<StormCrush.Pillar, Int>()

    private class Snapshot(val box: AABB, val verdict: StormCrush.Verdict, val bottom: Int?, val armed: Boolean, val at: Long)
    private val snapshots = ArrayList<Snapshot>()
    // retained crush boxes (World Overlays): content-keyed; static while shown, per-frame only during each snapshot's last-second fade
    // (the volatile-streak rule draws those frames on the per-frame path)
    private val layer = OverlayLayer(OverlayOwner.STORM_CRUSH, "crush")

    fun reset() { lastStep.clear(); snapshots.clear() }

    fun inArena(): Boolean = mc.player?.let { ARENA.contains(it.position()) } == true

    fun onStep(pillar: StormCrush.Pillar, tick: Int) { lastStep[pillar] = tick }

    // now = server tick; -> verdict + whether pillar was lowered (armed), or null
    fun check(now: Int): Pair<StormCrush.Verdict, Boolean>? {
        val r = read() ?: return null
        val armed = StormCrush.armed(lastStep[r.verdict.pillar], now)
        val box = AABB(r.at.x, r.at.y, r.at.z, r.at.x + 1, r.at.y + StormCrush.HEAD, r.at.z + 1)
        snapshots += Snapshot(box, r.verdict, r.bottom, armed, System.currentTimeMillis())
        return r.verdict to armed
    }

    fun RenderExtractEvent.render(seconds: Int, margins: Boolean, outline: Boolean, insideColor: Color, outsideColor: Color) {
        if (snapshots.isEmpty()) return
        val now = System.currentTimeMillis()
        val life = seconds * 1000L
        snapshots.removeIf { now - it.at > life }
        if (!inArena()) return
        layer.drawContent(this) { batch ->
            for (s in snapshots) {
                val fade = ((life - (now - s.at)) / 1000f).coerceIn(0f, 1f)
                val colour = if (s.verdict.inside) insideColor else outsideColor
                batch.filled(s.box, colour.withAlpha(colour.alphaFloat * fade), depth = false)
                batch.outline(s.box, colour.withAlpha(fade), depth = false)
                val p = s.verdict.pillar
                if (outline && s.bottom != null) {
                    val y = s.bottom.toDouble()
                    batch.outline(
                        p.minX.toDouble(), y, p.minZ.toDouble(), (p.minX + StormCrush.PILLAR).toDouble(), y + 0.02, (p.minZ + StormCrush.PILLAR).toDouble(),
                        colour.withAlpha(0.6f * fade).rgba, depth = false,
                    )
                }
            }
        }
        if (!margins) return
        for (s in snapshots) {
            drawText(label(s), Vec3((s.box.minX + s.box.maxX) / 2, s.box.maxY + 0.5, (s.box.minZ + s.box.maxZ) / 2), 1f, false)
        }
    }

    private fun label(s: Snapshot): String {
        val v = s.verdict
        val side = (if (v.inset >= 0) "§a" else "§c") + fmt(kotlin.math.abs(v.inset)) + if (v.inset >= 0) " in" else " out"
        val head = v.head?.let { (if (it >= 0) "§a" else "§c") + "head " + (if (it >= 0) "+" else "-") + fmt(kotlin.math.abs(it)) } ?: "§7no pillar"
        return v.pillar.colour + v.pillar.name + " §7· " + side + " §7· " + head + if (s.armed) "" else " §8(not lowered)"
    }

    private fun fmt(d: Double) = String.format(Locale.ROOT, "%.2f", d)

    class Reading(val verdict: StormCrush.Verdict, val bottom: Int?, val at: Vec3)

    companion object {
        const val RANGE = 5.0

        // boss rooms stack vertically; Storm's floor y 150-215
        private val ARENA = AABB(0.0, 150.0, 0.0, 140.0, 215.0, 145.0)

        // Storm as the crush check sees him, when within RANGE of a pillar; also Tick Timers' Storm Stuck
        fun read(): Reading? {
            val level = mc.level ?: return null
            val storm = level.entitiesForRendering().filterIsInstance<WitherBoss>()
                .filter { it.isAlive && ARENA.contains(it.position()) && com.engineerclient.misc.Witherborn.isBoss(it) }
                .minByOrNull { it.distanceToSqr(70.0, 180.0, 53.0) } ?: return null
            val at = storm.positionCodec.base.takeIf { it != Vec3.ZERO } ?: storm.position()
            val pillar = StormCrush.nearest(at.x, at.z)
            if (StormCrush.distance(pillar, at.x, at.z) > RANGE) return null
            val bottom = bottomOf(level, pillar)
            return Reading(StormCrush.judge(pillar, at.x, at.y, at.z, bottom), bottom, at)
        }

        // pillar's lowest block: down piston column from top to first air
        private fun bottomOf(level: ClientLevel, p: StormCrush.Pillar): Int? {
            val pos = BlockPos.MutableBlockPos(p.columnX, StormCrush.TOP, p.columnZ)
            if (level.getBlockState(pos).isAir) return null
            var y = StormCrush.TOP
            while (y > StormCrush.FLOOR && !level.getBlockState(pos.setY(y - 1)).isAir) y--
            return y
        }
    }
}
