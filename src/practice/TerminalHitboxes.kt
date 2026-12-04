package com.engineerclient.practice

import com.engineerclient.EngineerClient.mc
import com.adm.events.RenderExtractEvent
import com.adm.events.core.listen
import com.adm.events.core.on
import com.engineerclient.terminals.P3Terminals
import com.engineerclient.terminals.TerminalSection
import com.engineerclient.terminals.Terminals
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.render.drawFilledBox
import com.adm.utils.render.drawWireFrameBox
import net.minecraft.world.entity.player.Player

/**
 * Terminal Hitboxes: each P3 terminal's clickable box (both its stands) while terminals run, in F7/M7 and the P3 Sim,
 * coloured by whether it's this section's or another's, and aimed at, in reach or out of it. Done ones aren't drawn.
 *
 * From 430 terminal clicks in 81 recorded Hypixel runs (Dungeon Recorder, Oct 8-10): Hypixel answers every left
 * (attack) or right (interact) click the client sends on either stand, once per terminal per tick, a tick later: a fresh
 * window, "already been completed" if it's done, "doesn't seem to be responsive" if it's another section's. It never
 * turned one down for distance (the farthest answered 2.90 blocks from the eyes it knew, 3.39 from the feet), so what
 * decides a click is the client's own pick: the crosshair on either stand's box, under the entity reach (3 blocks) from
 * your eyes and before any block (375 crosshair hits on a stand, the farthest 2.998). The box drawn is both stands'
 * together, and it's in range when a point of it is that close with nothing in front.
 *
 * Which are done and the live section are [P3Terminals]'.
 */
object TerminalHitboxes {
    private fun RenderExtractEvent.drawTerminals() {
        if (!P3Terminals.tracking || !P3Terminals.inFight()) return
        val level = mc.level ?: return
        val player = mc.player ?: return
        // Only while terminals run (Goldor's first line to the core opening), not over P1, P2 or P4.
        val live = P3Terminals.liveSection()
        if (live == 0) return
        val eye = player.getEyePosition(mc.deltaTracker.getGameTimeDeltaPartialTick(false))
        val reach = player.entityInteractionRange()
        val aimedAt = (mc.hitResult as? net.minecraft.world.phys.EntityHitResult)?.entity?.let { P3Terminals.of(it) } ?: -1
        P3Terminals.all.forEachIndexed { i, t ->
            // Done ones, and any of an earlier section (it only ended once all its terminals were done).
            if (t.section < live || P3Terminals.isDone(i)) return@forEachIndexed
            val at = t.at
            var box: net.minecraft.world.phys.AABB? = null
            for (e in P3Terminals.stands[i]) if (!e.isRemoved) box = box?.minmax(e.boundingBox) ?: e.boundingBox
            box = box ?: net.minecraft.world.phys.AABB(at.x - 0.25, at.y - 0.355, at.z - 0.25, at.x + 0.25, at.y + 1.995, at.z + 0.25)
            // Aiming: the game's own pick (what a click goes to) is one of its stands.
            val aimed = aimedAt == i
            val near = aimed || inReach(level, player, eye, box, reach)
            val color = if (t.section == live) { if (aimed) TerminalSection.aimColor else if (near) TerminalSection.readyColor else TerminalSection.farColor }
                else { if (aimed) TerminalSection.idleAimColor else if (near) TerminalSection.idleNearColor else TerminalSection.idleColor }
            if (TerminalSection.hitboxFill) drawFilledBox(box, color.withAlpha(color.alphaFloat * 0.2f), depth = !TerminalSection.hitboxWalls)
            drawWireFrameBox(box, color, depth = !TerminalSection.hitboxWalls)
        }
    }

    /**
     * Whether a click could reach [box]: vanilla picks an entity when the crosshair ray meets its box closer than [reach]
     * to your eyes and before any block (outline shapes). So some point of the box that close with a clear line to it:
     * the nearest point, else a grid over the box (a stand's foot sits in the floor block).
     */
    private fun inReach(level: net.minecraft.world.level.Level, player: Player, eye: net.minecraft.world.phys.Vec3, box: net.minecraft.world.phys.AABB, reach: Double): Boolean {
        if (box.contains(eye)) return true
        val r2 = reach * reach
        val near = net.minecraft.world.phys.Vec3(eye.x.coerceIn(box.minX, box.maxX), eye.y.coerceIn(box.minY, box.maxY), eye.z.coerceIn(box.minZ, box.maxZ))
        if (near.distanceToSqr(eye) >= r2) return false
        fun clear(p: net.minecraft.world.phys.Vec3): Boolean {
            val hit = level.clip(net.minecraft.world.level.ClipContext(eye, p, net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.NONE, player))
            return hit.type == net.minecraft.world.phys.HitResult.Type.MISS || hit.location.distanceToSqr(eye) >= p.distanceToSqr(eye) - 1e-6
        }
        if (clear(near)) return true
        val e = 1e-3
        for (i in 0..2) for (j in 0..8) for (k in 0..2) {
            val p = net.minecraft.world.phys.Vec3(
                box.minX + e + (box.maxX - box.minX - 2 * e) * i / 2, box.minY + e + (box.maxY - box.minY - 2 * e) * j / 8, box.minZ + e + (box.maxZ - box.minZ - 2 * e) * k / 2)
            if (p.distanceToSqr(eye) < r2 && clear(p)) return true
        }
        return false
    }

    fun install() = listen({ TerminalSection.hitboxesOn }) {
        on<RenderExtractEvent> { com.engineerclient.EngineerClient.safely("terminal hitboxes") { drawTerminals() } }
    }
}
