package com.engineerclient.practice

import com.engineerclient.EngineerClient.mc
import com.adm.events.RenderExtractEvent
import com.adm.events.core.on
import com.engineerclient.party.TermProgress
import com.engineerclient.terminals.Terminals
import com.adm.utils.ServerUtils
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.render.drawFilledBox
import com.adm.utils.render.drawWireFrameBox
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.player.Player

/** Hypixel closing your terminal's window as a terminal is activated: the one you had open is done, whoever did it. */
internal class TermWindow {
    private var open = -1
    private var closedAt = NEVER
    private var lineAt = NEVER

    fun opened(id: Int) { open = id; closedAt = NEVER }

    /** True if that made it done; so does [line]. They come in either order, at most a tick apart. */
    fun closed(id: Int, tick: Int): Boolean {
        if (id != open) return false
        open = -1
        closedAt = tick
        return done()
    }

    fun line(tick: Int): Boolean {
        lineAt = tick
        return done()
    }

    private fun done(): Boolean {
        if (closedAt == NEVER || lineAt == NEVER || kotlin.math.abs(closedAt - lineAt) > 1) return false
        closedAt = NEVER
        return true
    }

    private companion object { const val NEVER = Int.MIN_VALUE }
}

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
 * The live section is [TermInfo]'s count (chat read off the wire, so other mods' Terminal Timestamps can't hide it),
 * backed by the world: a terminal is only ever done in the live section, and the section doors open as sections end.
 */
object TerminalHitboxes {
    /** A block in the bottom row of each section door's barrier wall: S1→S2, S2→S3, S3→S4. */
    private val DOOR_PROBES = listOf(BlockPos(100, 115, 122), BlockPos(18, 115, 132), BlockPos(8, 115, 50))

    /**
     * The 17 terminals, as the P3 Sim places them (Hypixel's stand spots): Hypixel's "Inactive Terminal" stand spawns on
     * [com.engineerclient.p3sim.Station.at] and settles 0.02 above it, its "CLICK HERE" stand 0.355 below it.
     */
    private val TERMINALS by lazy { com.engineerclient.p3sim.Station.all().filter { it.kind == com.engineerclient.p3sim.Station.Kind.TERMINAL } }
    /** Terminals seen done this run (Hypixel): their stands can go out of tracking range, a done one stays done. */
    private val doneSeen = BooleanArray(17)
    /** The terminal you last clicked (index in [TERMINALS]). */
    @Volatile private var lastClicked = -1
    /** The terminal whose window last opened for you (the one clicked then): your own "activated a terminal!" is that one. */
    @Volatile private var openedTerm = -1
    /** Hypixel's terminal windows. */
    private val TERM_TITLE = Regex("^(Click in order!|Select all the .+ items!|What starts with: '.+'\\?|Correct all the panes!|Change all to same color!|Click the button on time!)$")

    fun seenDone(i: Int) = doneSeen[i]

    /** A new P3 or world: nothing done, nothing clicked. From [TermInfo]. */
    fun reset() {
        doneSeen.fill(false); lastClicked = -1; openedTerm = -1
    }

    fun markDone(i: Int) { if (i in doneSeen.indices) doneSeen[i] = true }

    private val window = TermWindow()

    /** A terminal window opening ([title]) is the last terminal you clicked. From [TermInfo], network thread. */
    fun opened(title: String, id: Int) {
        if (!TERM_TITLE.matches(title)) return
        window.opened(id)
        mc.execute { openedTerm = lastClicked }
    }

    fun windowClosed(id: Int) {
        if (window.closed(id, ServerUtils.serverTicks)) mc.execute { markDone(openedTerm) }
    }

    fun activatedLine() {
        if (window.line(ServerUtils.serverTicks)) mc.execute { markDone(openedTerm) }
    }

    /** "[name] activated a terminal!", on the game thread: the one you opened, or the one a linked teammate had open. */
    fun terminalActivated(name: String) =
        markDone(if (name == mc.player?.name?.string) openedTerm else TermProgress.lastTerminalOf(name.lowercase()) ?: -1)

    /**
     * The live section by the doors, without chat: Hypixel takes a door's 152 barriers away in one tick (two at most)
     * once its section is over (last task and gate both in), in all 225 section ends of 72 recorded runs, 0-3 ticks after
     * the chat says so. 1 + the doors open, in order. Not barrier rather than air (a head was once placed in an open
     * one), and only loaded (an unloaded chunk reads as air).
     */
    private fun doorSection(level: net.minecraft.world.level.Level): Int {
        var s = 1
        for (p in DOOR_PROBES) {
            if (!level.isLoaded(p) || level.getBlockState(p).`is`(net.minecraft.world.level.block.Blocks.BARRIER)) break
            s++
        }
        return s
    }

    /**
     * The section whose terminals open now, 0 while terminals don't run. On Hypixel the chat count is backed by the world,
     * so a missed line or a world reload mid-P3 can't hold it back.
     */
    fun liveSection(): Int {
        val chat = TermInfo.liveSection()
        if (com.engineerclient.p3sim.P3Sim.localSim) return chat
        val level = mc.level ?: return 0
        var doneBound = 0
        for (i in TERMINALS.indices) if (doneSeen[i]) doneBound = maxOf(doneBound, TERMINALS[i].section)
        return if (TermInfo.coreOpened || chat == 0 && doneBound == 0) 0 else maxOf(chat, doneBound, doorSection(level))
    }

    fun sectionOf(i: Int) = TERMINALS[i].section
    fun numberOf(i: Int) = TERMINALS[i].label.removePrefix("T").toInt()

    /** The terminal whose stand [e] is, as an index in [TERMINALS], or -1. */
    fun terminalOf(e: net.minecraft.world.entity.Entity): Int {
        if (e !is net.minecraft.world.entity.decoration.ArmorStand) return -1
        return TERMINALS.indexOfFirst { kotlin.math.abs(e.x - it.at.x) < 0.01 && kotlin.math.abs(e.z - it.at.z) < 0.01 && e.y > it.at.y - 0.5 && e.y < it.at.y + 0.1 }
    }

    private val STANDS = net.minecraft.world.level.entity.EntityTypeTest.forClass<net.minecraft.world.entity.Entity, net.minecraft.world.entity.decoration.ArmorStand>(net.minecraft.world.entity.decoration.ArmorStand::class.java)
    private val SEARCH by lazy { TERMINALS.map { net.minecraft.world.phys.AABB(it.at.x - 0.1, it.at.y - 0.5, it.at.z - 0.1, it.at.x + 0.1, it.at.y + 0.1, it.at.z + 0.1) } }
    /** Each terminal's stands, found once a tick; read every frame (removed ones skipped). */
    private val stands = Array(17) { ArrayList<net.minecraft.world.entity.decoration.ArmorStand>(2) }
    private val done = BooleanArray(17)
    /** Whether the frames have anything to draw: in the boss or the sim, and in P3 unless the chat already says so. */
    private var tracking = false

    private fun inFight() = com.engineerclient.p3sim.P3Sim.inSim || DungeonUtils.inBoss && DungeonUtils.floor?.floorNumber == 7

    private fun findStands() {
        val level = mc.level
        tracking = level != null && inFight() && (com.engineerclient.p3sim.P3Sim.inSim ||
            !TermInfo.coreOpened && (TermInfo.liveSection() != 0 || DungeonUtils.getF7Phase() == com.adm.utils.skyblock.dungeon.M7Phases.P3))
        if (!tracking) { for (s in stands) s.clear(); return }
        for (i in TERMINALS.indices) {
            stands[i].clear()
            level!!.getEntities(STANDS, SEARCH[i], { terminalOf(it) == i }, stands[i])
            if (!com.engineerclient.p3sim.P3Sim.localSim && readsDone(stands[i])) doneSeen[i] = true
        }
    }

    /**
     * Hypixel's stands come and go with tracking range, so a done one is remembered. Done: the top stand drops 0.375 onto
     * the bottom one's height (at any distance, unlike the names), or reads "Terminal Active". Both can come seconds late.
     */
    private fun readsDone(stands: List<net.minecraft.world.entity.decoration.ArmorStand>): Boolean {
        if (stands.any { it.customName?.string?.contains("Terminal Active") == true }) return true
        return stands.size >= 2 && stands.maxOf { it.y } - stands.minOf { it.y } < 0.1
    }

    private fun RenderExtractEvent.drawTerminals() {
        // Your own sim: its state. Someone else's (a party): the world and chat, as on Hypixel.
        val sim = com.engineerclient.p3sim.P3Sim.localSim
        if (!Terminals.hitboxesOn || !tracking || !inFight()) return
        val level = mc.level ?: return
        val player = mc.player ?: return
        val simStations = if (sim) (com.engineerclient.p3sim.Fight.phase as? com.engineerclient.p3sim.GoldorPhase)?.stations else null
        for (i in TERMINALS.indices) {
            val t = TERMINALS[i]
            done[i] = if (sim) simStations?.firstOrNull { it.kind == t.kind && it.section == t.section && it.label == t.label }?.done == true
            else doneSeen[i]
        }
        // Only while terminals run (Goldor's first line to the core opening), not over P1, P2 or P4.
        val live = liveSection()
        if (live == 0) return
        val eye = player.getEyePosition(mc.deltaTracker.getGameTimeDeltaPartialTick(false))
        val reach = player.entityInteractionRange()
        val aimedAt = (mc.hitResult as? net.minecraft.world.phys.EntityHitResult)?.entity?.let { terminalOf(it) } ?: -1
        TERMINALS.forEachIndexed { i, t ->
            // Done ones, and any of an earlier section (it only ended once all its terminals were done).
            if (done[i] || t.section < live) return@forEachIndexed
            val at = t.at
            var box: net.minecraft.world.phys.AABB? = null
            for (e in stands[i]) if (!e.isRemoved) box = box?.minmax(e.boundingBox) ?: e.boundingBox
            box = box ?: net.minecraft.world.phys.AABB(at.x - 0.25, at.y - 0.355, at.z - 0.25, at.x + 0.25, at.y + 1.995, at.z + 0.25)
            // Aiming: the game's own pick (what a click goes to) is one of its stands.
            val aimed = aimedAt == i
            val near = aimed || inReach(level, player, eye, box, reach)
            val color = if (t.section == live) { if (aimed) Terminals.aimColor else if (near) Terminals.readyColor else Terminals.farColor }
                else { if (aimed) Terminals.idleAimColor else if (near) Terminals.idleNearColor else Terminals.idleColor }
            if (Terminals.hitboxFill) drawFilledBox(box, color.withAlpha(color.alphaFloat * 0.2f), depth = !Terminals.hitboxWalls)
            drawWireFrameBox(box, color, depth = !Terminals.hitboxWalls)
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

    fun install() {
        on<com.adm.events.TickEvent.End> { com.engineerclient.EngineerClient.safely("terminal hitboxes") { findStands() } }
        on<RenderExtractEvent> { com.engineerclient.EngineerClient.safely("terminal hitboxes") { drawTerminals() } }
        // The terminal your clicks go to, so your own "activated a terminal!" marks it done at once.
        net.fabricmc.fabric.api.event.player.UseEntityCallback.EVENT.register { _, level, _, entity, _ ->
            if (level.isClientSide) terminalOf(entity).let { if (it >= 0) lastClicked = it }
            net.minecraft.world.InteractionResult.PASS
        }
        net.fabricmc.fabric.api.event.player.AttackEntityCallback.EVENT.register { _, level, _, entity, _ ->
            if (level.isClientSide) terminalOf(entity).let { if (it >= 0) lastClicked = it }
            net.minecraft.world.InteractionResult.PASS
        }
        com.adm.events.core.SubscribeWhile.add(this, { tracking = false; for (s in stands) s.clear() }) { Terminals.hitboxesOn || Terminals.enabled && Terminals.instantGui }
    }
}
