package com.engineerclient.terminals

import com.engineerclient.EngineerClient.mc
import com.adm.events.core.GateState
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.practice.TermInfo
import com.adm.events.EntityEvent
import com.adm.events.LevelEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.core.listen
import com.adm.events.core.on
import com.adm.utils.Colors
import com.adm.utils.addVec
import com.adm.utils.containsOneOf
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.phys.AABB
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner

object TermStatus {
    enum class Show(private val label: String, val terminals: Boolean, val devices: Boolean, val levers: Boolean) {
        All("All", true, true, true),
        TermsAndLevers("Terms & Levers", true, false, true),
        Terminals("Terminals", true, false, false),
        Devices("Devices", false, true, false),
        Levers("Levers", false, false, true);
        override fun toString() = label
    }

    enum class Look(private val label: String, val box: Boolean, val text: Boolean, val beacon: Boolean) {
        Full("Box, Text & Beacon", true, true, true),
        BoxText("Box & Text", true, true, false),
        Box("Box", true, false, false),
        Text("Text", false, true, false);
        override fun toString() = label
    }

    private enum class Kind(val label: String?) {
        Terminal("Terminal"), Device("Device"), Lever("Lever"), Other(null);

        val shown get() = when (this) {
            Terminal -> TerminalSection.waypointsFor.terminals
            Device -> TerminalSection.waypointsFor.devices
            Lever -> TerminalSection.waypointsFor.levers
            Other -> false
        }

        companion object {
            fun of(name: String): Kind? = when (name) {
                "Inactive Terminal" -> Terminal
                "Inactive" -> Device
                "Not Activated" -> Lever
                else -> if (name.containsOneOf("Inactive", "Not Activated", "CLICK HERE", ignoreCase = true)) Other else null
            }
        }
    }

    private val inactive = hashMapOf<ArmorStand, Kind>()
    private var firstInSection = false
    private var shouldRender = false
    private var lastCompleted = 0
    private var device = false
    private var terminals = 0
    private var levers = 0
    private var wasOn = false
    private var namesHidden = false

    fun drawInfo(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        if (!example && !(TerminalSection.statusOn && DungeonUtils.inBoss && shouldRender)) return 0 to 0
        val width = g.textDim("§6Levers ${if (levers == 2) "§a" else "§c"}${levers}§8/§a2", 0, 0, Colors.WHITE).first
        val needed = if (P3Progress.section == 2) 5 else 4
        g.text("§6Terms ${if (terminals == needed) "§a" else "§c"}${terminals}§8/§a$needed", 0, 9, Colors.WHITE)
        g.text("§6Device ${if (device) "§a✔" else "§c✘"}", 0, 18, Colors.WHITE)
        g.text("§6Gate ${if (P3Progress.gate) "§a✔" else "§c✘"}", 0, 27, Colors.WHITE)
        return width to 36
    }

    fun drawSection(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val n = if (example) 1 else if (!TerminalSection.statusOn) return 0 to 0 else TermInfo.sectionNumber() ?: return 0 to 0
        return g.line("§5Section: §f$n")
    }

    fun drawProgress(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val (done, total) = if (example) 3 to 7 else if (!TerminalSection.statusOn) return 0 to 0 else TermInfo.sectionProgress() ?: return 0 to 0
        if (!TerminalSection.colorProgress) return g.line("§a(§c$done§a/$total)")
        val c = when {
            done >= total -> "§6§l"
            total - done == 1 -> "§a"
            done >= 3 -> "§e"
            else -> "§c"
        }
        return g.line("§f($c$done§f/§a$total§f)")
    }

    fun infoHash(): Long {
        if (!(TerminalSection.statusOn && DungeonUtils.inBoss && shouldRender)) return 0L
        var h = 1L
        h = EngineerHudCache.mix(h, levers)
        h = EngineerHudCache.mix(h, terminals)
        h = EngineerHudCache.mix(h, if (device) 1 else 0)
        h = EngineerHudCache.mix(h, P3Progress.section)
        return EngineerHudCache.mix(h, if (P3Progress.gate) 1 else 0)
    }

    fun sectionHash(): Long = if (!TerminalSection.statusOn) 0L else TermInfo.sectionNumber()?.toLong() ?: 0L

    fun progressHash(): Long {
        if (!TerminalSection.statusOn) return 0L
        val (done, total) = TermInfo.sectionProgress() ?: return 0L
        return EngineerHudCache.mix(EngineerHudCache.mix(EngineerHudCache.mix(1L, done), total), if (TerminalSection.colorProgress) 1 else 0)
    }

    private fun GuiGraphicsExtractor.line(s: String): Pair<Int, Int> {
        text(s, 0, 0, Colors.WHITE, true)
        return mc.font.width(s) to 9
    }

    fun install() {
        // counts tracked through F7 boss even w/ Status off -> enabling mid-P3 correct
        listen({ TerminalSection.statusOn || (DungeonUtils.inBoss && DungeonUtils.floor?.floorNumber == 7) }, { shouldRender = false; resetState() }) {
            on<P3Progress.Done> {
                val completed = task.done.also { if (it == 1) firstInSection = true }
                when (task.kind) {
                    P3Progress.Kind.Lever -> levers++
                    P3Progress.Kind.Terminal -> terminals++
                    P3Progress.Kind.Device -> if (!firstInSection || lastCompleted != completed) device = true
                }
                lastCompleted = completed
            }
            on<P3Progress.SectionEnd> { if (section < 4) newSection() }
            on<P3Progress.Start> { shouldRender = true; resetState() }
            on<P3Progress.Core> { inactive.clear(); shouldRender = false; resetState() }

            on<LevelEvent.Load> { inactive.clear(); shouldRender = false; resetState() }
        }
        Live.listen({ TerminalSection.statusOn && P3Terminals.inF7Boss() }, ::off) {
            on<EntityEvent.SetData>(gate = GateState.F7) {
                val stand = entity as? ArmorStand ?: return@on
                if (DungeonUtils.getF7Phase() == M7Phases.P3) track(stand)
            }
            on<EntityEvent.Remove> { (entity as? ArmorStand)?.let { inactive.remove(it) } }

            on<RenderExtractEvent> {
                if (!wasOn) {
                    wasOn = true
                    // stands named while Status off were never tracked
                    if (DungeonUtils.getF7Phase() == M7Phases.P3) mc.level?.entitiesForRendering()?.forEach { (it as? ArmorStand)?.let(::track) }
                }
                if (inactive.isEmpty()) return@on
                val hide = TerminalSection.hideDefaultNames
                if (hide != namesHidden) {
                    namesHidden = hide
                    for (stand in inactive.keys) stand.isCustomNameVisible = !hide
                }
                if (!TerminalSection.waypoints || DungeonUtils.getF7Phase() != M7Phases.P3) return@on
                // retained waypoint boxes (World Overlays): content-keyed (inactive set, stand boxes, look settings)
                boxLayer.drawContent(this) { batch ->
                    if (TerminalSection.waypointStyle.box) inactive.forEach { (stand, kind) ->
                        if (kind.label == null || !kind.shown) return@forEach
                        val box = if (kind == Kind.Lever) AABB.unitCubeFromLowerCorner(stand.position().addVec(-0.5, z = -0.5)) else stand.boundingBox
                        batch.outline(box, TerminalSection.waypointColor, depth = !TerminalSection.waypointsThroughWalls)
                    }
                }
                inactive.forEach { (stand, kind) ->
                    val label = kind.label?.takeIf { kind.shown } ?: return@forEach
                    val look = TerminalSection.waypointStyle
                    val n = if (TerminalSection.waypointNumbers && kind == Kind.Terminal) P3Terminals.of(stand) else -1
                    if (n >= 0) {
                        val number = P3Terminals.all[n].label.removePrefix("T")
                        drawText(if (look.text) "$label $number" else number, stand.position().addVec(y = 2.0), 1.5f, !TerminalSection.waypointsThroughWalls)
                    } else if (look.text) drawText(label, stand.position().addVec(y = 2.0), 1.5f, true)
                    if (look.beacon) drawBeaconBeam(stand.blockPosition(), TerminalSection.waypointColor)
                }
            }
        }
    }

    private object Live

    private val boxLayer = OverlayLayer(OverlayOwner.TERM_STATUS, "waypoints")

    private fun off() {
        if (namesHidden || TerminalSection.hideDefaultNames) for (stand in inactive.keys) stand.isCustomNameVisible = true
        inactive.clear()
        namesHidden = false
        wasOn = false
    }

    private fun track(stand: ArmorStand) {
        val kind = Kind.of(stand.name.string) ?: return run { inactive.remove(stand) }
        inactive[stand] = kind
        if (TerminalSection.hideDefaultNames) stand.isCustomNameVisible = false
    }

    private fun resetState() {
        newSection(); lastCompleted = 0
    }

    private fun newSection() {
        firstInSection = false; device = false; terminals = 0; levers = 0
    }
}
