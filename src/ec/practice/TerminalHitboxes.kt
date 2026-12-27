package com.engineerclient.practice

import com.engineerclient.EngineerClient.mc
import adm.ec.events.EntityEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.listen
import adm.ec.events.core.on
import com.engineerclient.terminals.P3Progress
import com.engineerclient.terminals.P3Terminals
import com.engineerclient.terminals.TerminalSection
import adm.ec.skyblock.DungeonClass
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.render.drawText
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.engineerclient.render.overlay.OverlayTracer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

// P3 terminal click boxes (both stands) in F7/M7 + P3 Sim, coloured by own/other section, aimed, in/out of reach; done ones hidden.
// 430 clicks / 81 Hypixel runs (Dungeon Recorder, Oct 8-10): server answers any left/right click on either stand, once per
// terminal per tick, +1t (window / "already been completed" / "doesn't seem to be responsive" if other section). Never refused
// for distance (max 2.90 from eyes, 3.39 feet) -> client pick decides: crosshair on stand box within entity reach 3 from eyes,
// before any block (375 hits, max 2.998). Done/live section from P3Terminals.
// Reach needs no look direction, only eyes + box + blocks -> worked out per tick (after P3Terminals' scan) and on stand load / done / section events; frames only draw.
object TerminalHitboxes {
    private const val COUNT = 17
    private val numbers by lazy { P3Terminals.all.map { it.label.removePrefix("T") } }
    // retained (World Overlays): boxes content-keyed (colours follow aim per frame, reach per tick, the click flash fades), tracer
    // keyed by its target
    private val boxLayer = OverlayLayer(OverlayOwner.TERMINAL_HITBOXES, "boxes")
    private val tracerLayer = OverlayTracer(OverlayOwner.TERMINAL_HITBOXES, "tracer")

    private var live = 0
    private val boxes = arrayOfNulls<AABB>(COUNT)
    private val labels = arrayOfNulls<Vec3>(COUNT)
    private val near = BooleanArray(COUNT)
    private var tracerTo: Vec3? = null

    private var aimedEntity: Entity? = null
    private var aimed = -1

    private var flashed = -1
    private var flashAt = 0L

    private fun clear() {
        live = 0
        boxes.fill(null)
        labels.fill(null)
        tracerTo = null
        aimedEntity = null
        aimed = -1
        flashed = -1
    }

    private fun refresh() {
        val level = mc.level
        val player = mc.player
        live = if (level == null || player == null || !P3Terminals.tracking || !P3Terminals.inFight()) 0 else P3Terminals.liveSection()
        if (live == 0) { clear(); return }
        tracerTo = if (TerminalSection.tracerOn) tracerTarget(live) else null
        if (!TerminalSection.hitboxesOn) { boxes.fill(null); labels.fill(null); return }
        val eye = player!!.eyePosition
        val reach = player.entityInteractionRange()
        for (i in 0 until COUNT) {
            val t = P3Terminals.all[i]
            // Skip done, earlier sections, and future sections unless Show Other Sections is on.
            if (t.section < live || (!TerminalSection.showOtherSections && t.section > live) || P3Terminals.isDone(i)) { boxes[i] = null; labels[i] = null; continue }
            var box: AABB? = null
            for (e in P3Terminals.stands[i]) if (!e.isRemoved) box = box?.minmax(e.boundingBox) ?: e.boundingBox
            val at = t.at
            box = box ?: AABB(at.x - 0.25, at.y - 0.355, at.z - 0.25, at.x + 0.25, at.y + 1.995, at.z + 0.25)
            if (box != boxes[i]) {
                boxes[i] = box
                labels[i] = Vec3((box.minX + box.maxX) / 2, box.maxY + 0.3, (box.minZ + box.maxZ) / 2)
            }
            near[i] = inReach(level!!, player, eye, box, reach)
        }
    }

    private fun tracerTarget(live: Int): Vec3? {
        // ClassDetect missing on adm.ec.core bridge; fall back to DungeonUtils.currentDungeonPlayer.clazz
        val clazz = TerminalSection.tracerClass.clazz ?: DungeonUtils.currentDungeonPlayer.clazz.takeIf { it != DungeonClass.UNKNOWN && it != DungeonClass.EMPTY } ?: return null
        val role = TerminalSection.tracerSet.set.role(clazz, live) ?: return null
        val n = role.next { n -> P3Terminals.indexOf(live, n).let { it >= 0 && P3Terminals.isDone(it) } } ?: return null
        val i = P3Terminals.indexOf(live, n)
        if (i < 0) return null
        val at = P3Terminals.all[i].at
        return Vec3(at.x, at.y + 0.8, at.z)
    }

    private fun RenderExtractEvent.draw() {
        if (live == 0) return
        tracerTo?.let { tracerLayer.draw(this, it.x, it.y, it.z, TerminalSection.tracerColor.rgba, depth = false) }
        if (!TerminalSection.hitboxesOn) return
        // Aimed = vanilla pick hits one of its stands.
        val hit = (mc.hitResult as? net.minecraft.world.phys.EntityHitResult)?.entity
        if (hit !== aimedEntity) { aimedEntity = hit; aimed = hit?.let { P3Terminals.of(it) } ?: -1 }
        val flash = flashLeft()
        val depth = !TerminalSection.hitboxWalls
        boxLayer.drawContent(this) { batch ->
            for (i in 0 until COUNT) {
                val box = boxes[i] ?: continue
                val own = P3Terminals.all[i].section == live
                val color = if (own) { if (aimed == i) TerminalSection.aimColor else if (near[i]) TerminalSection.readyColor else TerminalSection.farColor }
                    else { if (aimed == i) TerminalSection.idleAimColor else if (near[i]) TerminalSection.idleNearColor else TerminalSection.idleColor }
                if (TerminalSection.hitboxFill) batch.filled(box, color.multiplyAlpha(0.2f), depth)
                if (flashed == i && flash > 0f) batch.filled(box, TerminalSection.clickFlashColor.multiplyAlpha(flash), depth)
                batch.outline(box, color, depth = depth)
            }
        }
        if (TerminalSection.hitboxNumbers) for (i in 0 until COUNT) if (boxes[i] != null) drawText(numbers[i], labels[i]!!, TerminalSection.hitboxNumberSize, depth)
    }

    // 1 at the click down to 0 at Click Flash Duration
    private fun flashLeft(): Float {
        if (flashed < 0) return 0f
        val left = 1f - (System.nanoTime() - flashAt) / 1e6f / TerminalSection.clickFlashTime
        if (left <= 0f) flashed = -1
        return left
    }

    // Vanilla pick: ray meets box < reach from eyes, before any block outline. Nearest point, else grid over box (stand foot is in floor block).
    private fun inReach(level: Level, player: Player, eye: Vec3, box: AABB, reach: Double): Boolean {
        if (box.contains(eye)) return true
        val r2 = reach * reach
        val near = Vec3(eye.x.coerceIn(box.minX, box.maxX), eye.y.coerceIn(box.minY, box.maxY), eye.z.coerceIn(box.minZ, box.maxZ))
        if (near.distanceToSqr(eye) >= r2) return false
        fun clear(p: Vec3): Boolean {
            val hit = level.clip(ClipContext(eye, p, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
            return hit.type == HitResult.Type.MISS || hit.location.distanceToSqr(eye) >= p.distanceToSqr(eye) - 1e-6
        }
        if (clear(near)) return true
        val e = 1e-3
        for (i in 0..2) for (j in 0..8) for (k in 0..2) {
            val p = Vec3(
                box.minX + e + (box.maxX - box.minX - 2 * e) * i / 2, box.minY + e + (box.maxY - box.minY - 2 * e) * j / 8, box.minZ + e + (box.maxZ - box.minZ - 2 * e) * k / 2)
            if (p.distanceToSqr(eye) < r2 && clear(p)) return true
        }
        return false
    }

    fun install() = listen({ (TerminalSection.hitboxesOn || TerminalSection.tracerOn) && P3Terminals.inF7Boss() }, ::clear) {
        // After P3Terminals' stand scan (priority 0) and its stand-load pickup.
        on<TickEvent.End>(priority = -1) { com.engineerclient.EngineerClient.safely("terminal hitboxes") { refresh() } }
        on<EntityEvent.Add>(priority = -1) { if (P3Terminals.of(entity) >= 0) com.engineerclient.EngineerClient.safely("terminal hitboxes") { refresh() } }
        // After TermInfo/P3Terminals (priority 0) take in the same event.
        on<P3Terminals.Changed>(priority = -1) { com.engineerclient.EngineerClient.safely("terminal hitboxes") { refresh() } }
        on<P3Progress.Start>(priority = -1) { com.engineerclient.EngineerClient.safely("terminal hitboxes") { refresh() } }
        on<P3Progress.SectionEnd>(priority = -1) { com.engineerclient.EngineerClient.safely("terminal hitboxes") { refresh() } }
        on<P3Progress.Core>(priority = -1) { com.engineerclient.EngineerClient.safely("terminal hitboxes") { refresh() } }
        on<P3Terminals.Clicked> { if (TerminalSection.clickFlash) { flashed = terminal; flashAt = System.nanoTime() } }
        on<RenderExtractEvent> { com.engineerclient.EngineerClient.safely("terminal hitboxes") { draw() } }
    }
}
