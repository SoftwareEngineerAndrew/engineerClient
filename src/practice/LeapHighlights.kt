package com.engineerclient.practice

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.Category
import com.adm.features.Module
import com.adm.features.impl.dungeon.LeapMenu
import com.adm.utils.Color
import com.adm.utils.Colors
import com.adm.utils.alert
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.DungeonPlayer
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.DeadPlayers
import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.p3sim.*
import com.engineerclient.poi.*
import com.engineerclient.pov.PoseShare
import com.engineerclient.terminals.P3Progress
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.PlayerFaceExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.util.ARGB
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.decoration.Mannequin
import net.minecraft.world.entity.player.PlayerSkin
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.Locale
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

internal object LeapTeammates {
    private val CC = Regex("§.")
    fun entity(m: DungeonPlayer, level: ClientLevel): Entity? = m.entity?.takeIf { !it.isRemoved }
        ?: level.players().firstOrNull { it.gameProfile.name() == m.name }
        ?: if (!P3Sim.inSim) null else level.entitiesForRendering().firstOrNull { it is Mannequin && !it.isRemoved && it.customName?.string?.replace(CC, "") == m.name }
    fun inFlight(p: Entity): Boolean {
        val dx = p.x - p.xOld; val dy = p.y - p.yOld; val dz = p.z - p.zOld
        return dx * dx + dy * dy + dz * dz > 4.0
    }
}

private object P3Sections {
    private val BOXES = doubleArrayOf(
        113.0, 160.0, 48.0, 89.0, 100.0, 122.0,
        91.0, 160.0, 145.0, 19.0, 100.0, 121.0,
        -6.0, 160.0, 123.0, 19.0, 100.0, 50.0,
        17.0, 160.0, 27.0, 90.0, 100.0, 50.0,
    )
    fun sectionAt(x: Double, y: Double, z: Double): Int {
        for (i in 0..3) {
            val o = i * 6
            if (x in minOf(BOXES[o], BOXES[o + 3])..maxOf(BOXES[o], BOXES[o + 3]) &&
                y in minOf(BOXES[o + 1], BOXES[o + 4])..maxOf(BOXES[o + 1], BOXES[o + 4]) &&
                z in minOf(BOXES[o + 2], BOXES[o + 5])..maxOf(BOXES[o + 2], BOXES[o + 5])) return i + 1
        }
        return 0
    }
}

class LeapHighlightLook(module: Module, dropdownName: String, private val shown: () -> Boolean, there: String, previewDesc: String, color: Color) {
    private val dropdown = module.registerSetting(DropdownSetting(dropdownName, desc = "").withDependency { shown() })
    val open get() = shown() && dropdown.value
    private val previewS = module.registerSetting(BooleanSetting("Preview", false, desc = previewDesc).withDependency { open })
    private val styleS = module.registerSetting(SelectorSetting("Style", Style.EDGE_GLOW, desc = "Quadrant: the quarter of the screen with their box. Side: the whole left or right half. Top / Bottom: the whole top or bottom half. Edge Glow: a glow along that quarter's two outer edges. Corner Bracket: an L near the crosshair pointing at it. Leap Box: their leap menu box, as ADM draws it.").withDependency { open })
    private val colorS = module.registerSetting(ColorSetting("Color", color, true, desc = "The highlight's colour and opacity.").withDependency { open })
    private val fillS = module.registerSetting(SelectorSetting("Fill", Fill.SOLID, desc = "Solid, or fading out toward the crosshair (strongest at the screen's edge), or the other way round. Quadrant, Side and Top / Bottom.").withDependency { open && styleS.value.area })
    private val gapS = module.registerSetting(NumberSetting("Centre Gap", 0, 0..120, 2, desc = "Leaves this much room around the crosshair clear (ADM's boxes start 24 from the centre). Quadrant, Side, Top / Bottom, Corner Bracket.", unit = "px").withDependency { open && styleS.value != Style.LEAP_BOX && styleS.value != Style.EDGE_GLOW })
    private val glowDepthS = module.registerSetting(NumberSetting("Glow Depth", 11, 4..50, 1, desc = "How far in from the edge the Edge Glow reaches, in % of the screen.", unit = "%").withDependency { open && styleS.value == Style.EDGE_GLOW })
    private val bracketSizeS = module.registerSetting(NumberSetting("Bracket Size", 24, 6..120, 2, desc = "Length of the Corner Bracket's arms.", unit = "px").withDependency { open && styleS.value == Style.BRACKET })
    private val bracketWidthS = module.registerSetting(NumberSetting("Bracket Width", 3, 1..12, 1, desc = "Thickness of the Corner Bracket's arms.", unit = "px").withDependency { open && styleS.value == Style.BRACKET })
    private val outlineS = module.registerSetting(BooleanSetting("Outline", false, desc = "A line around the highlighted area. Quadrant, Side, Top / Bottom and Leap Box.").withDependency { open && (styleS.value.area || styleS.value == Style.LEAP_BOX) })
    private val outlineWidthS = module.registerSetting(NumberSetting("Outline Width", 2, 1..8, 1, desc = "", unit = "px").withDependency { open && outlineS.value && (styleS.value.area || styleS.value == Style.LEAP_BOX) })
    private val outlineColorS = module.registerSetting(ColorSetting("Outline Color", Color(color.rgba, 0.8f), true, desc = "").withDependency { open && outlineS.value && (styleS.value.area || styleS.value == Style.LEAP_BOX) })
    private val showNameS = module.registerSetting(BooleanSetting("Show Name", false, desc = "Their name on the highlight.").withDependency { open })
    private val showClassS = module.registerSetting(BooleanSetting("Show Class", false, desc = "Their class under the name.").withDependency { open && showNameS.value })
    private val nameAtS = module.registerSetting(SelectorSetting("Name Position", NamePos.AREA, desc = "In the middle of the highlighted area, or just off the crosshair toward it.").withDependency { open && showNameS.value })
    private val nameScaleS = module.registerSetting(NumberSetting("Name Scale", 1.5, 0.5..4.0, 0.25, desc = "", unit = "x").withDependency { open && showNameS.value })
    private val nameColorS = module.registerSetting(ColorSetting("Name Color", Color(color.rgba, 0.8f), true, desc = "").withDependency { open && showNameS.value })
    private val pulseS = module.registerSetting(BooleanSetting("Pulse", false, desc = "Breathes between the colour's opacity and a fraction of it.").withDependency { open })
    private val pulseSpeedS = module.registerSetting(NumberSetting("Pulse Speed", 1.5, 0.25..6.0, 0.25, desc = "Pulses a second.", unit = "/s").withDependency { open && pulseS.value })
    private val pulseLowS = module.registerSetting(NumberSetting("Pulse Low", 30, 0..100, 5, desc = "The faintest point of the pulse, in % of the colour's opacity.", unit = "%").withDependency { open && pulseS.value })
    private val fadeInS = module.registerSetting(NumberSetting("Fade In", 0, 0..1000, 50, desc = "Fades in over this long once $there.", unit = "ms").withDependency { open })
    private val overScreensS = module.registerSetting(BooleanSetting("Over Screens", true, desc = "Also shown while a screen is open (terminals, chat, your inventory), in the background behind it: the screen always draws over it, so it never hides or recolours a terminal. Off: only with no screen open.").withDependency { open })
    private val overLeapS = module.registerSetting(BooleanSetting("Over Leap Menu", true, desc = "Keeps showing once the leap menu is open, behind it.").withDependency { open && overScreensS.value })

    val preview get() = previewS.value
    enum class Style(private val label: String, val area: Boolean) {
        QUADRANT("Quadrant", true), SIDE("Side", true), VERTICAL("Top / Bottom", true), EDGE_GLOW("Edge Glow", false), BRACKET("Corner Bracket", false), LEAP_BOX("Leap Box", false);
        override fun toString() = label
    }
    enum class Fill(private val label: String) { SOLID("Solid"), TO_CENTRE("Fade To Crosshair"), TO_EDGE("Fade To Edge"); override fun toString() = label }
    enum class NamePos(private val label: String) { AREA("Area Middle"), CROSSHAIR("By Crosshair"); override fun toString() = label }
    class Target(val i: Int, val name: String, val clazz: String, val skin: PlayerSkin, val since: Long, val extra: String? = null)

    fun screenAllows(): Boolean {
        val screen = mc.gui.screen() ?: return true
        return (overScreensS.value || preview) && (overLeapS.value || !LeapMenu.isLeapScreen(screen))
    }

    fun draw(gfx: GuiGraphicsExtractor, targets: List<Target>) {
        var drawnMask = 0
        for (t in targets) {
            val now = System.currentTimeMillis()
            var fade = if (fadeInS.value > 0) ((now - t.since) / fadeInS.value.toFloat()).coerceIn(0f, 1f) else 1f
            if (pulseS.value) {
                val p = ((sin(now / 1000.0 * pulseSpeedS.value * 2 * PI) + 1) / 2).toFloat()
                val low = pulseLowS.value / 100f; fade *= low + (1 - low) * p
            }
            if (fade <= 0f) continue
            val c = Color(colorS.value.rgba, colorS.value.alphaFloat * fade)
            val w = mc.window.guiScaledWidth; val h = mc.window.guiScaledHeight; val cx = w / 2; val cy = h / 2
            val right = t.i % 2 == 1; val bottom = t.i / 2 == 1; val sx = if (right) 1 else -1; val sy = if (bottom) 1 else -1
            val g = gapS.value; val qx0 = if (right) cx + g else 0; val qx1 = if (right) w else cx - g
            val qy0 = if (bottom) cy + g else 0; val qy1 = if (bottom) h else cy - g
            var midX = (qx0 + qx1) / 2; var midY = (qy0 + qy1) / 2
            val style = styleS.value
            when (style) {
                Style.QUADRANT, Style.SIDE, Style.VERTICAL -> {
                    val x0 = if (style == Style.VERTICAL) 0 else qx0; val x1 = if (style == Style.VERTICAL) w else qx1
                    val y0 = if (style == Style.SIDE) 0 else qy0; val y1 = if (style == Style.SIDE) h else qy1
                    if (targets.size <= 1 || style == Style.QUADRANT) { midX = (x0 + x1) / 2; midY = (y0 + y1) / 2 }
                    val bit = 1 shl when (style) { Style.SIDE -> if (right) 1 else 0; Style.VERTICAL -> if (bottom) 2 else 0; else -> t.i }
                    if ((drawnMask and bit) == 0) {
                        drawnMask = drawnMask or bit
                        val ax = if (style == Style.VERTICAL) 0 else sx; val ay = if (style == Style.SIDE) 0 else sy
                        when (fillS.value) {
                            Fill.SOLID -> gfx.fill(x0, y0, x1, y1, c.rgba)
                            Fill.TO_CENTRE -> fadeRect(gfx, x0, y0, x1, y1, c, ax, ay)
                            Fill.TO_EDGE -> fadeRect(gfx, x0, y0, x1, y1, c, -ax, -ay)
                        }
                        if (outlineS.value) frame(gfx, x0, y0, x1, y1, outlineWidthS.value, Color(outlineColorS.value.rgba, outlineColorS.value.alphaFloat * fade).rgba)
                    }
                }
                Style.EDGE_GLOW -> {
                    val d = (minOf(w, h) * glowDepthS.value / 100f).toInt().coerceAtLeast(2)
                    val x0 = if (right) cx else 0; val x1 = if (right) w else cx; val y0 = if (bottom) cy else 0; val y1 = if (bottom) h else cy
                    if (bottom) fadeRect(gfx, x0, h - d, x1, h, c, 0, 1) else fadeRect(gfx, x0, 0, x1, d, c, 0, -1)
                    if (right) fadeRect(gfx, w - d, y0, w, y1, c, 1, 0) else fadeRect(gfx, 0, y0, d, y1, c, -1, 0)
                    midX = (x0 + x1) / 2; midY = (y0 + y1) / 2
                }
                Style.BRACKET -> {
                    val l = bracketSizeS.value; val bt = bracketWidthS.value; val px = cx + sx * (g + l); val py = cy + sy * (g + l)
                    gfx.fill(minOf(px, px - sx * l), minOf(py, py - sy * bt), maxOf(px, px - sx * l), maxOf(py, py - sy * bt), c.rgba)
                    gfx.fill(minOf(px, px - sx * bt), minOf(py - sy * bt, py - sy * l), maxOf(px, px - sx * bt), maxOf(py - sy * bt, py - sy * l), c.rgba)
                    midX = px + sx * 12; midY = py + sy * 12
                }
                Style.LEAP_BOX -> {
                    val bw = LeapMenu.BOX_WIDTH; val bh = LeapMenu.BOX_HEIGHT; val lx = if (right) 0 else -bw; val ly = if (bottom) 0 else -bh
                    val scale = com.engineerclient.misc.LeapScale.get()
                    gfx.pose().pushMatrix(); gfx.pose().translate((cx + sx * 24).toFloat(), (cy + sy * 24).toFloat()); gfx.pose().scale(scale, scale)
                    if (outlineS.value) gfx.roundedRectOutlined(lx, ly, lx + bw, ly + bh, c.rgba, Color(outlineColorS.value.rgba, outlineColorS.value.alphaFloat * fade).rgba, outlineWidthS.value.toFloat(), 9f)
                    else gfx.roundedRect(lx, ly, lx + bw, ly + bh, c.rgba, 9f)
                    val face = (bh * 0.76).toInt()
                    PlayerFaceExtractor.extractRenderState(gfx, t.skin, lx + 9, ly + 9, face, ARGB.color((64 * fade).toInt(), 255, 255, 255))
                    gfx.text(t.name, lx + 15 + face, ly + (bh / 2.5).toInt(), c, shadow = false)
                    gfx.text(t.extra?.let { "${t.clazz} · $it" } ?: t.clazz, lx + 15 + face, ly + (bh / 1.7).toInt(), c, shadow = false)
                    gfx.pose().popMatrix(); continue
                }
            }
            if (!showNameS.value) continue
            val lines = listOfNotNull(t.name, if (showClassS.value) t.clazz.replaceFirstChar { it.uppercase() } else null, t.extra)
            val s = nameScaleS.value.toFloat(); val tw = (lines.maxOf { mc.font.width(it) } * s).toInt(); val th = (lines.size * 10 * s).toInt()
            val tx = if (nameAtS.value == NamePos.AREA) midX - tw / 2 else if (right) cx + 10 else cx - 10 - tw
            val ty = if (nameAtS.value == NamePos.AREA) midY - th / 2 else if (bottom) cy + 10 else cy - 10 - th
            gfx.pose().pushMatrix(); gfx.pose().translate(tx.toFloat(), ty.toFloat()); gfx.pose().scale(s, s)
            val nc = Color(nameColorS.value.rgba, nameColorS.value.alphaFloat * fade)
            lines.forEachIndexed { n, l -> gfx.text(l, 0, n * 10, nc, shadow = false) }
            gfx.pose().popMatrix()
        }
    }

    private fun fadeRect(gfx: GuiGraphicsExtractor, x0: Int, y0: Int, x1: Int, y1: Int, color: Color, ax: Int, ay: Int) {
        if (ax == 0 && ay == 0) { gfx.fill(x0, y0, x1, y1, color.rgba); return }
        val layer = Color(color.rgba, 1f - (1.0 - color.alphaFloat).pow(1.0 / 24).toFloat()).rgba
        for (k in 0 until 24) {
            val f = (24 - k) / 24f; val rw = ((x1 - x0) * f).toInt(); val rh = ((y1 - y0) * f).toInt()
            gfx.fill(if (ax == 1) x1 - rw else x0, if (ay == 1) y1 - rh else y0, if (ax == -1) x0 + rw else x1, if (ay == -1) y0 + rh else y1, layer)
        }
    }

    private fun frame(gfx: GuiGraphicsExtractor, x0: Int, y0: Int, x1: Int, y1: Int, t: Int, rgba: Int) {
        gfx.fill(x0, y0, x1, y0 + t, rgba); gfx.fill(x0, y1 - t, x1, y1, rgba)
        gfx.fill(x0, y0 + t, x0 + t, y1 - t, rgba); gfx.fill(x1 - t, y0 + t, x1, y1 - t, rgba)
    }

    companion object { fun isLeapScreen(screen: Screen) = LeapMenu.isLeapScreen(screen) }
}

object Recore : Module("Recore", null, Category.custom("Engineer Client", 860, 10),
    "The core after S4: the Core Leap Highlight (where the teammates already in the core are in ADM's Leap Menu, so you flick there as it opens) and Paste Last In Core.") {
    val pasteLast by BooleanSetting("Paste Last In Core", true, desc = "Says in party chat who was last into the core after S4 and their time (e.g. \"Last in core: Name 1.35s\"), once all five are in. Only when every time is exact (each teammate in view just before they came in) and nobody has died.")
    private val coreLeap by BooleanSetting("Core Leap Highlight", true, desc = "Once S3 is done, the side of the screen where the first teammate inside the core will be in ADM's Leap Menu, in gold, so you flick there as the menu opens. Shown behind terminals too, never over them.")
    private val allInCore by BooleanSetting("Highlight All Players In Core", true, desc = "Highlights every teammate who made it to the core before you, each where they'll be in the leap menu, not just the first one. All of them go once you're in the core yourself (with Hide When In Core).").withDependency { coreLeap }
    private val look = LeapHighlightLook(this, "Core Leap Look", { coreLeap }, "someone is in the core", "Shows the highlight now, top right, as if someone were in the core (also over this menu), to try the looks below; with Highlight All Players In Core, bottom left too. Turn it off after.", Color(255, 170, 0, 121 / 255f))
    private val hideInCore by BooleanSetting("Hide When In Core", true, desc = "Off for the rest of the run once you've been in the core yourself (after S3), even if you step back out.").withDependency { look.open }

    @Volatile private var coreWatch = false
    private var selfBeenInCore = false
    private val inCoreSince = LinkedHashMap<String, Long>()

    @JvmStatic fun simStart(section: Int) { reset(); coreWatch = section == 4 || section == 5 }
    private fun watchingCore() = coreWatch || (P3Sim.localSim && (Fight.phase as? GoldorPhase)?.section == 4)
    private fun highlighting() = enabled && coreLeap && look.screenAllows() && (look.preview || inCoreSince.isNotEmpty() && watchingCore() && !(hideInCore && selfBeenInCore))
    private fun reset() { coreWatch = false; inCoreSince.clear(); selfBeenInCore = false }
    override fun onEnable() { reset(); super.onEnable() }

    init {
        on<LevelEvent.Load> { reset() }
        on<TickEvent.End> {
            if (!coreLeap || !watchingCore()) { inCoreSince.clear(); return@on }
            val level = mc.level ?: return@on
            if (mc.player?.let { F7Boss.inCore(it.x, it.y, it.z) && !LeapTeammates.inFlight(it) } == true) selfBeenInCore = true
            val now = System.currentTimeMillis()
            for (m in DungeonUtils.leapTeammates) {
                if (m.name == "Empty") continue
                val p = LeapTeammates.entity(m, level) ?: continue
                if (DeadPlayers.isDead(m) || !F7Boss.inCore(p.x, p.y, p.z)) inCoreSince.remove(m.name)
                else if (!LeapTeammates.inFlight(p)) inCoreSince.putIfAbsent(m.name, now)
            }
        }
        EngineerHudCache.overlay("recore", { EngineerHudCache.tickWhile(highlighting()) }) { gfx ->
            val self = mc.player ?: return@overlay
            val targets = if (look.preview) {
                val since = System.currentTimeMillis() / 3000 * 3000
                listOfNotNull(LeapHighlightLook.Target(1, "Teammate", "mage", self.skin, since), if (allInCore) LeapHighlightLook.Target(2, "Teammate", "archer", self.skin, since) else null)
            } else {
                val mates = DungeonUtils.leapTeammates; val inOrder = inCoreSince.entries.sortedBy { it.value }
                (if (allInCore) inOrder else inOrder.take(1)).mapNotNull { (n, since) ->
                    mates.indexOfFirst { it.name == n }.takeIf { it in 0..3 }?.let { i -> LeapHighlightLook.Target(i, mates[i].name, mates[i].clazz.name.lowercase(), mates[i].playerSkin ?: self.skin, since) }
                }
            }
            look.draw(gfx, targets)
        }
        on<P3Progress.Start> { reset() }
        on<P3Progress.SectionEnd> { if (section == 3) coreWatch = true }
        on<P3Progress.Core> { coreWatch = true }
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) { if (!overlay && it.chatText.startsWith("[BOSS] Necron:")) coreWatch = false }
    }
}

object EeHighlight : Module("EE Highlight", null, Category.custom("Engineer Client", 860, 10),
    "Like Recore's Core Leap Highlight, for the early enters: in S1-S3, where the teammates surely on the next section's early enter are in ADM's Leap Menu, so you flick there as it opens. Shared over Pose POV's party link.", toggled = true) {
    private val ss by BooleanSetting("SS", false, desc = "In S1: whoever's at S1's device (Simon Says).")
    private val ee2 by BooleanSetting("EE2", true, desc = "In S1: whoever's on the platform in front of S2's device (Lights).")
    private val ee3 by BooleanSetting("EE3", true, desc = "In S2: whoever's on the low walkway over the lava past S2's gate, by the S2 / S3 corner.")
    private val ee3High by BooleanSetting("EE3 High", false, desc = "In S2: whoever's on the slab ledge high on S3's east wall. A strategy some parties use, decided ahead of time: turn it on for a party that does.")
    private val ee4 by BooleanSetting("EE4", true, desc = "In S3: whoever's on the walkway up to the core door.")
    private val all by BooleanSetting("Highlight All", true, desc = "Every teammate who's on the early enter, each where they'll be in the leap menu, not just the first one there.")
    private val hideThere by BooleanSetting("Hide Once You're There", true, desc = "Off for the rest of the section once you're through to the next one yourself.")
    private val leapCount by BooleanSetting("Leap Count", true, desc = "While you stand on an early enter spot, shows how many teammates are on it with you, out of how many you expect there.")
    private val ssPlayers by NumberSetting("SS Players", 4, 1..4, 1, desc = "How many teammates you expect to leap to you at SS (not counting you), for Leap Count.").withDependency { leapCount && ss }
    private val ee2Players by NumberSetting("EE2 Players", 4, 1..4, 1, desc = "How many teammates you expect to leap to you on EE2 (not counting you), for Leap Count.").withDependency { leapCount }
    private val ee3Players by NumberSetting("EE3 Players", 3, 1..4, 1, desc = "How many teammates you expect to leap to you on EE3 and EE3 High (not counting you), for Leap Count.").withDependency { leapCount }
    private val ee4Players by NumberSetting("EE4 Players", 4, 1..4, 1, desc = "How many teammates you expect to leap to you on EE4 (not counting you), for Leap Count.").withDependency { leapCount }
    private val leapAlert by BooleanSetting("All Leaped Alert", true, desc = "A title and sound once everyone you expect has leapt to your spot.").withDependency { leapCount }
    private val leapHud by HUD("Leap Count HUD", "How many teammates have leapt to the early enter you are on.", true, 400, 280, 2f) { example ->
        val s = if (example) "§c2/4 Leaped" else { val m = leapMax; if (!enabled || !leapCount || m == 0) return@HUD 0 to 0; (if (leapNow >= m - 1) "§9" else "§c") + "$leapNow/$m Leaped" }
        text(s, 0, 0, Colors.WHITE, shadow = true); mc.font.width(s) to 9
    }.withStateHash { if (!leapCount || leapMax == 0) 0L else EngineerHudCache.mix(leapMax.toLong(), leapNow) }
    private val look = LeapHighlightLook(this, "EE Leap Look", { true }, "someone is on the early enter", "Shows the highlight now, top right, as if someone were on EE2 (also over this menu), to try the looks below; with Highlight All, bottom left too. Turn it off after.", Color(0, 200, 255, 121 / 255f))
    private val showSpots by BooleanSetting("Show Spots", false, desc = "Draws the early enter spots' boxes in the boss, through walls: where standing counts.")

    private val SPOT_COLOR = Color(0, 200, 255, 0.9f)
    private val presence = PoiPresence()
    private var section = 0; private var selfThere = false; private var leapMax = 0; private var leapNow = 0
    private val leapt = HashMap<Int, HashSet<String>>(); private val leapAlerted = HashSet<Int>()
    private var curPoi = 0; private var curSince = 0L; private var sentPoi = -1; private var sentAt = 0L; private var seq = 0
    private val lastPose = HashMap<String, Pair<Vec3, Long>>()
    private var targets = emptyList<LeapHighlightLook.Target>()
    private var framesOut = 0; private var mostDirect = 0; private var mostLinked = 0; private val heardFrom = HashMap<String, Int>()
    private var outOfOrder = 0; private val picked = LinkedHashMap<String, String>(); private val split = HashSet<String>(); private var sectionStartAt = 0L

    init {
        PoseShare.onExtra(PoiWire.KIND) { sender, b ->
            val h = PoiWire.decode(b) ?: return@onExtra
            mc.execute { EngineerClient.safely("ee highlight heard") {
                if (section in 1..3 && DungeonUtils.leapTeammates.any { it.name.equals(sender, true) }) {
                    if (!presence.shared(sender.lowercase(), h.seq, h.poi, h.heldMs, System.currentTimeMillis())) outOfOrder++
                    heardFrom.merge(sender, 1, Int::plus)
                }
            } }
        }
        ClientTickEvents.END_CLIENT_TICK.register { EngineerClient.safely("ee highlight") { tick(); targets = findTargets() } }
        EngineerHudCache.overlay("ee highlight draw", { EngineerHudCache.tickWhile(targets.isNotEmpty() && enabled && look.screenAllows()) }) { look.draw(it, targets) }
        on<RenderExtractEvent> {
            if (!showSpots || !(DungeonUtils.inBoss || P3Sim.inSim)) return@on
            for (p in PointsOfInterest.ALL) if (p !== PointsOfInterest.SS || ss) for (b in p.boxes) {
                drawWireFrameBox(AABB(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ), SPOT_COLOR, depth = false)
                drawText("${p.label} ($b)", Vec3((b.minX + b.maxX) / 2, b.maxY + 0.5, (b.minZ + b.maxZ) / 2), 1f, false)
            }
        }
    }

    private fun poiOn(p: PointsOfInterest.Poi) = when (p) { PointsOfInterest.EE2 -> ee2; PointsOfInterest.EE3 -> ee3; PointsOfInterest.EE3_HIGH -> ee3High; PointsOfInterest.EE4 -> ee4; PointsOfInterest.SS -> ss; else -> false }

    private fun tick() {
        val me = mc.player; val level = mc.level; val inBoss = DungeonUtils.inBoss || P3Sim.inSim
        val sec = if (me != null && level != null && inBoss) TermInfo.sectionNumber() ?: 0 else 0
        if (sec != section) {
            if (section != 0 && sec == 0) EngineerClient.safely("ee highlight report") {
                val heard = heardFrom.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.value} from ${it.key}" }.ifEmpty { "nothing" }
                val who = picked.entries.joinToString("; ") { "${it.key}: ${it.value}" }.ifEmpty { "nobody highlighted" }
                EngineerClient.logger.info("[ee highlight] P3: $framesOut frames out, TURN reached up to $mostDirect of up to $mostLinked linked teammates (${if (PoseShare.relayTakes(PoiWire.KIND)) "the relay takes them too" else "TURN only"}); heard $heard${if (outOfOrder > 0) " ($outOfOrder out of order, dropped)" else ""}; $who")
            }
            if (section == 0 && sec != 0) { framesOut = 0; mostDirect = 0; mostLinked = 0; heardFrom.clear(); outOfOrder = 0; picked.clear(); split.clear() }
            section = sec; sectionStartAt = System.currentTimeMillis(); selfThere = false
            if (sec == 0) { presence.clear(); lastPose.clear(); leapt.clear(); leapAlerted.clear(); curPoi = 0; sentPoi = -1; sentAt = 0L }
        }
        if (me == null || level == null || (sec !in 1..3 && !(inBoss && enabled && leapCount))) { leapMax = 0; leapNow = 0; return }
        val now = System.currentTimeMillis(); val dead = me.isSpectator || DeadPlayers.isDead(me.name.string); val moving = LeapTeammates.inFlight(me)
        val myPoi = if (dead || moving) 0 else PointsOfInterest.at(me.x, me.y, me.z)?.id ?: 0
        leapMax = 0; leapNow = 0
        if (inBoss && enabled && leapCount) {
            val self = me.name.string
            for (m in DungeonUtils.leapTeammates) {
                if (m.name == "Empty" || m.name == self || DeadPlayers.isDead(m)) continue
                val at = (LeapTeammates.entity(m, level) ?: continue).positionCodec.base
                val spot = PointsOfInterest.at(at.x, at.y, at.z) ?: continue
                if (spot !== PointsOfInterest.SS || ss) leapt.getOrPut(spot.id) { HashSet() }.add(m.name)
            }
            PointsOfInterest.byId(myPoi)?.takeIf { it !== PointsOfInterest.SS || ss }?.let { spot ->
                leapMax = when (spot) { PointsOfInterest.SS -> ssPlayers; PointsOfInterest.EE2 -> ee2Players; PointsOfInterest.EE4 -> ee4Players; else -> ee3Players }
                leapNow = leapt[spot.id]?.size ?: 0
                if (leapNow >= leapMax && leapAlerted.add(spot.id) && leapAlert) alert("§9All Leaped!")
            }
        }
        if (sec !in 1..3) return
        if (myPoi != curPoi) { curPoi = myPoi; curSince = now }
        if ((curPoi != sentPoi && now - sentAt >= 100L) || now - sentAt >= 250L) {
            sentPoi = curPoi; sentAt = now
            if (PoseShare.sharing) { framesOut++; mostDirect = maxOf(mostDirect, PoseShare.shareExtra(PoiWire.encode(seq, curPoi, now - curSince))); mostLinked = maxOf(mostLinked, PoseShare.linkedCount) }
            seq = (seq + 1) and 255
        }
        if (!enabled) return
        val opens = sec + 1
        if (!dead && !moving && ((PointsOfInterest.byId(myPoi)?.opens ?: 0) == opens || P3Sections.sectionAt(me.x, me.y, me.z) == opens)) selfThere = true
        for (m in DungeonUtils.leapTeammates) {
            if (m.name == "Empty") continue
            val key = m.name.lowercase()
            if (DeadPlayers.isDead(m)) { presence.forget(key); continue }
            val e = LeapTeammates.entity(m, level)
            if (e != null) presence.seen(key, if (LeapTeammates.inFlight(e)) 0 else PointsOfInterest.at(e.x, e.y, e.z)?.id ?: 0, now, PoiPresence.Source.SEEN)
            else PoseShare.pose(m.name, System.nanoTime())?.let { pose ->
                val p = pose.pos; val last = lastPose.put(key, p to now)
                val dragged = last != null && now - last.second < 200 && last.first.distanceToSqr(p) > (2.0 * ((now - last.second) / 50.0).coerceAtLeast(1.0)).let { it * it }
                presence.seen(key, if (dragged) 0 else PointsOfInterest.at(p.x, p.y, p.z)?.id ?: 0, now, PoiPresence.Source.POSE)
            }
            val w = presence.sureAt(key, now)
            if (w != null) {
                val poi = PointsOfInterest.byId(w.poi)?.takeIf { it.during == section && poiOn(it) } ?: continue
                val k = "S$section ${m.name}"
                if (k !in picked) {
                    val by = w.sources.joinToString("+") { it.label }; val at = "%.1f s into S$section".format(Locale.ROOT, (w.since - sectionStartAt) / 1000.0)
                    picked[k] = "${poi.label} ($by) $at"
                    EngineerClient.logger.info("[ee highlight] S$section: ${m.name} on ${poi.label}, by $by, there from $at")
                }
            } else {
                val cur = presence.current(key, now)
                if (cur.values.any { (PointsOfInterest.byId(it)?.during ?: 0) == section } && cur.values.toSet().size >= 2 && split.add("S$section ${m.name}"))
                    EngineerClient.logger.info("[ee highlight] S$section: ${m.name} not highlighted, sources disagree: ${cur.entries.joinToString(", ") { (s, p) -> "${s.label} ${PointsOfInterest.byId(p)?.label ?: "none"}" }}")
            }
        }
    }

    private fun findTargets(): List<LeapHighlightLook.Target> {
        val self = mc.player; if (!enabled || self == null) return emptyList()
        if (look.preview) {
            val since = System.currentTimeMillis() / 3000 * 3000
            return listOfNotNull(LeapHighlightLook.Target(1, "Teammate", "mage", self.skin, since, "EE2"), if (all) LeapHighlightLook.Target(2, "Teammate", "archer", self.skin, since, "EE2") else null)
        }
        if (section !in 1..3 || (hideThere && selfThere)) return emptyList()
        val now = System.currentTimeMillis()
        val on = DungeonUtils.leapTeammates.withIndex().mapNotNull { (i, m) ->
            if (i > 3 || m.name == "Empty") return@mapNotNull null
            val w = presence.sureAt(m.name.lowercase(), now) ?: return@mapNotNull null
            val poi = PointsOfInterest.byId(w.poi)?.takeIf { it.during == section && poiOn(it) } ?: return@mapNotNull null
            w.since to LeapHighlightLook.Target(i, m.name, m.clazz.name.lowercase(), m.playerSkin ?: self.skin, w.sureFrom, poi.label)
        }.sortedBy { it.first }.map { it.second }
        return if (all) on else on.take(1)
    }
}
