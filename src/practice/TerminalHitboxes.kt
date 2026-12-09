package com.engineerclient.practice

import com.engineerclient.EngineerClient.mc
import com.adm.events.RenderExtractEvent
import com.adm.events.core.listen
import com.adm.events.core.on
import com.engineerclient.terminals.P3Terminals
import com.engineerclient.terminals.TerminalSection
import com.engineerclient.terminals.Terminals
import com.engineerclient.ClassDetect
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.render.drawText
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.engineerclient.render.overlay.OverlayTracer
import net.minecraft.world.entity.player.Player

// P3 terminal click boxes (both stands) in F7/M7 + P3 Sim, coloured by own/other section, aimed, in/out of reach; done ones hidden.
// 430 clicks / 81 Hypixel runs (Dungeon Recorder, Oct 8-10): server answers any left/right click on either stand, once per
// terminal per tick, +1t (window / "already been completed" / "doesn't seem to be responsive" if other section). Never refused
// for distance (max 2.90 from eyes, 3.39 feet) -> client pick decides: crosshair on stand box within entity reach 3 from eyes,
// before any block (375 hits, max 2.998). Done/live section from P3Terminals.
object TerminalHitboxes {
    private val numbers by lazy { P3Terminals.all.map { it.label.removePrefix("T") } }
    // retained (World Overlays): boxes content-keyed (colours come from per-frame aim/reach checks; the set changes on aim/section/done),
    // tracer keyed by its target
    private val boxLayer = OverlayLayer(OverlayOwner.TERMINAL_HITBOXES, "boxes")
    private val tracerLayer = OverlayTracer(OverlayOwner.TERMINAL_HITBOXES, "tracer")

    private fun RenderExtractEvent.drawTerminals() {
        if (!P3Terminals.tracking || !P3Terminals.inFight()) return
        val level = mc.level ?: return
        val player = mc.player ?: return
        // Only Goldor first line -> core open, not P1/P2/P4.
        val live = P3Terminals.liveSection()
        if (live == 0) return
        val eye = player.getEyePosition(mc.deltaTracker.getGameTimeDeltaPartialTick(false))
        val reach = player.entityInteractionRange()
        val aimedAt = (mc.hitResult as? net.minecraft.world.phys.EntityHitResult)?.entity?.let { P3Terminals.of(it) } ?: -1
        if (TerminalSection.tracerOn) tracer(live)
        if (!TerminalSection.hitboxesOn) return
        boxLayer.drawContent(this) { batch -> boxes(batch, level, player, eye, reach, aimedAt, live) }
    }

    private fun RenderExtractEvent.boxes(
        batch: com.adm.utils.render.BoxBatch, level: net.minecraft.world.level.Level, player: Player, eye: net.minecraft.world.phys.Vec3, reach: Double, aimedAt: Int, live: Int,
    ) {
        P3Terminals.all.forEachIndexed { i, t ->
            // Skip done + earlier sections (section ended only once all done).
            if (t.section < live || P3Terminals.isDone(i)) return@forEachIndexed
            val at = t.at
            var box: net.minecraft.world.phys.AABB? = null
            for (e in P3Terminals.stands[i]) if (!e.isRemoved) box = box?.minmax(e.boundingBox) ?: e.boundingBox
            box = box ?: net.minecraft.world.phys.AABB(at.x - 0.25, at.y - 0.355, at.z - 0.25, at.x + 0.25, at.y + 1.995, at.z + 0.25)
            // Aimed = vanilla pick hits one of its stands.
            val aimed = aimedAt == i
            val near = aimed || inReach(level, player, eye, box, reach)
            val color = if (t.section == live) { if (aimed) TerminalSection.aimColor else if (near) TerminalSection.readyColor else TerminalSection.farColor }
                else { if (aimed) TerminalSection.idleAimColor else if (near) TerminalSection.idleNearColor else TerminalSection.idleColor }
            if (TerminalSection.hitboxFill) batch.filled(box, color.withAlpha(color.alphaFloat * 0.2f), depth = !TerminalSection.hitboxWalls)
            batch.outline(box, color, depth = !TerminalSection.hitboxWalls)
            if (TerminalSection.hitboxNumbers) drawText(numbers[i], net.minecraft.world.phys.Vec3((box.minX + box.maxX) / 2, box.maxY + 0.3, (box.minZ + box.maxZ) / 2), TerminalSection.hitboxNumberSize, !TerminalSection.hitboxWalls)
        }
    }

    private fun RenderExtractEvent.tracer(live: Int) {
        val clazz = TerminalSection.tracerClass.clazz ?: ClassDetect.myClass() ?: return
        val role = TerminalSection.tracerSet.set.role(clazz, live) ?: return
        val n = role.next { n -> P3Terminals.indexOf(live, n).let { it >= 0 && P3Terminals.isDone(it) } } ?: return
        val i = P3Terminals.indexOf(live, n)
        if (i < 0) return
        val at = P3Terminals.all[i].at
        tracerLayer.draw(this, at.x, at.y + 0.8, at.z, TerminalSection.tracerColor.rgba, depth = false)
    }

    // Vanilla pick: ray meets box < reach from eyes, before any block outline. Nearest point, else grid over box (stand foot is in floor block).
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

    fun install() = listen({ TerminalSection.hitboxesOn || TerminalSection.tracerOn }) {
        on<RenderExtractEvent> { com.engineerclient.EngineerClient.safely("terminal hitboxes") { drawTerminals() } }
    }
}
