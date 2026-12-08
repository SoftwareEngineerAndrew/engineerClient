package com.engineerclient.hud

import androidx.compose.runtime.*; import com.adm.clickgui.*; import com.adm.clickgui.settings.impl.*; import com.adm.features.*; import com.engineerclient.*
import com.mojang.blaze3d.platform.InputConstants; import net.minecraft.client.Minecraft; import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen; import net.minecraft.client.input.*; import net.minecraft.network.chat.Component; import kotlin.math.*

class HudEditor(private val parent: Screen?) : Screen(Component.literal("HUD Editor")) {
    private var huds = listOf<HUDSetting>(); private var selected: HUDSetting? = null; private var dragging = false
    private var grabX = 0; private var grabY = 0; private var linking = false; private val offHere = LinkedHashSet<HUDSetting>()
    private var categoryIndex = 0; private var swappedTime = System.currentTimeMillis(); private var panel: PhasePanel? = null; private var panelHud: HUDSetting? = null

    init { editorOpen = true; filter = null; updateHuds() }
    private fun shown(s: HUDSetting) = s.module.enabled && s.hud.enabled
    private fun boxW(s: HUDSetting) = maxOf(s.hud.scaledWidth, if (shown(s)) 0 else MIN_OFF_W)
    private fun boxH(s: HUDSetting) = maxOf(s.hud.scaledHeight, if (shown(s)) 0 else MIN_OFF_H)
    private fun updateHuds() { huds = ModuleManager.hudSettingsCache.filter { (shown(it) || it in offHere) && (filter == null || it.module.category == filter) }; selected = null; swappedTime = System.currentTimeMillis() }

    override fun init() { huds.forEach { it.hud.clampToScreen() } }
    override fun mouseScrolled(mouseX: Double, mouseY: Double, h: Double, v: Double) = true.also { selected?.let { scale(it.hud, v.sign.toFloat() * SCALE_STEP) } }
    override fun mouseReleased(event: MouseButtonEvent) = true.also { dragging = false }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        val x = event.x().toInt(); val y = event.y().toInt(); val hit = huds.lastOrNull { val h = it.hud; x in h.x..h.x + boxW(it) && y in h.y..h.y + boxH(it) }
        val right = event.button() == InputConstants.MOUSE_BUTTON_RIGHT; val p = panel
        when (PhasePanel.action(panelHud, p != null && p.contains(x, y), hit, right)) {
            PhasePanel.Action.Panel -> { p?.click(x, y); return true }; PhasePanel.Action.Close -> { close(); return true }
            PhasePanel.Action.Open -> { open(hit ?: return true); return true }; PhasePanel.Action.Pass -> { close(); if (right) return true }
        }
        val from = selected; if (linking && from != null) { linking = false; if (hit != null && hit !== from) from.hud.linkTo(hit.hud); return true }
        selected = hit; selected?.let { dragging = true; grabX = x - it.hud.x; grabY = y - it.hud.y }; return true
    }

    override fun mouseDragged(event: MouseButtonEvent, dx: Double, dy: Double): Boolean {
        val hud = selected?.hud ?: return true; if (!dragging) return true
        hud.x = event.x().toInt() - grabX; hud.y = event.y().toInt() - grabY
        val reach = com.adm.features.impl.render.ClickGUIModule.hudSnap
        if (reach > 0) { hud.x = snapAxis(hud.x, hud.scaledWidth, hud, reach, { it.x }, { it.scaledWidth }); hud.y = snapAxis(hud.y, hud.scaledHeight, hud, reach, { it.y }, { it.scaledHeight }) }
        hud.clampToScreen(); return true
    }

    private inline fun snapAxis(pos: Int, size: Int, self: HudElement, reach: Int, coord: (HudElement) -> Int, extent: (HudElement) -> Int): Int {
        var best = pos; var bestDist = reach + 1
        for (other in huds) {
            val o = other.hud; if (o === self || o.scaledWidth == 0) continue; val oPos = coord(o); val oExt = extent(o)
            for (c in intArrayOf(oPos, oPos + oExt, oPos - size, oPos + oExt - size)) { val d = abs(c - pos); if (d < bestDist) { bestDist = d; best = c } }
        }
        return best
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        val ctrl = event.modifiers() and InputConstants.MOD_CONTROL != 0; val shift = event.modifiers() and InputConstants.MOD_SHIFT != 0; val key = event.key()
        if (key == InputConstants.KEY_ESCAPE && panel != null) { close(); return true }; if (PhasePanel.closesOn(key, ctrl)) close()
        when {
            key == InputConstants.KEY_R && ctrl && shift -> { huds.forEach { CoreHuds.reset(it); it.hud.clampToScreen() }; return true }
            key == InputConstants.KEY_G && ctrl -> { EcConfig.data.hudGrid = !EcConfig.data.hudGrid; EcConfig.save(); return true }
            key == InputConstants.KEY_T && ctrl -> {
                val used = ModuleManager.hudSettingsCache.filter(::shown).mapTo(HashSet()) { it.module.category }; val list = Category.categories.values.filter { it in used }
                categoryIndex = (categoryIndex + 1) % (list.size + 1); filter = if (categoryIndex == 0) null else list[categoryIndex - 1]; updateHuds(); return true
            }
            key == InputConstants.KEY_TAB -> { if (huds.isNotEmpty()) selected = huds[(huds.indexOf(selected) + 1) % huds.size]; return true }
        }
        val setting = selected ?: return super.keyPressed(event); val hud = setting.hud; val w = minecraft.window.guiScaledWidth; val h = minecraft.window.guiScaledHeight
        when {
            key == InputConstants.KEY_BACKSPACE -> {
                if (runCatching { HUDSetting::class.java.getDeclaredField("toggleable").apply { isAccessible = true }.getBoolean(setting) }.getOrDefault(true)) hud.enabled = !hud.enabled else setting.module.toggle()
                offHere += huds.filter { !shown(it) }
            }
            key == InputConstants.KEY_R -> CoreHuds.reset(setting); key == InputConstants.KEY_L -> if (hud.link != null) hud.unlink() else linking = !linking
            key == InputConstants.KEY_H && ctrl -> hud.x = (w - hud.scaledWidth) / 2; key == InputConstants.KEY_V && ctrl -> hud.y = (h - hud.scaledHeight) / 2
            key == InputConstants.KEY_S -> { hud.x = w / 2 + ((hud.x - w / 2).toFloat() / GRID).roundToInt() * GRID; hud.y = h / 2 + ((hud.y - h / 2).toFloat() / GRID).roundToInt() * GRID }
            key == InputConstants.KEY_LEFT -> hud.x -= MOVE_STEP; key == InputConstants.KEY_RIGHT -> hud.x += MOVE_STEP; key == InputConstants.KEY_UP -> hud.y -= MOVE_STEP; key == InputConstants.KEY_DOWN -> hud.y += MOVE_STEP
            key == InputConstants.KEY_EQUALS -> scale(hud, KEY_SCALE_STEP); key == InputConstants.KEY_MINUS -> scale(hud, -KEY_SCALE_STEP); else -> return super.keyPressed(event)
        }
        hud.clampToScreen(); return true
    }

    private fun open(s: HUDSetting) { selected = s; linking = false; panel = PhasePanel(font::width, { s.hud.phases }, { s.hud.phases = it }); panelHud = s; follow() }
    private fun follow() { val s = panelHud ?: return; panel?.place(s.hud.x, s.hud.y, boxW(s), minecraft.window.guiScaledWidth, minecraft.window.guiScaledHeight) }
    private fun close() { panel = null; panelHud = null }
    private fun scale(hud: HudElement, amount: Float) { hud.scale = (hud.scale + amount).coerceIn(HudElement.MIN_SCALE, HudElement.MAX_SCALE); hud.clampToScreen() }

    override fun extractRenderState(g: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, deltaTicks: Float) {
        super.extractRenderState(g, mouseX, mouseY, deltaTicks); val w = g.guiWidth(); val h = g.guiHeight(); val pose = g.pose()
        pose.pushMatrix(); pose.translate(-0.5f, -0.5f)
        if (EcConfig.data.hudGrid) { for (x in gridLines(w)) g.verticalLine(x, 0, h, GRID_COLOR); for (y in gridLines(h)) g.horizontalLine(0, w, y, GRID_COLOR) }
        val cx = w / 2; val cy = h / 2
        g.fill(cx - CROSSHAIR_SIZE, cy, cx + CROSSHAIR_SIZE + 1, cy + 1, WHITE); g.fill(cx, cy - CROSSHAIR_SIZE, cx + 1, cy, WHITE); g.fill(cx, cy + 1, cx + 1, cy + CROSSHAIR_SIZE + 1, WHITE); pose.popMatrix()
        val longest = HELP.maxOf { font.width(it.second) }
        for (i in HELP.indices) { val y = h - (font.lineHeight + 1) * (HELP.size - i); g.text(font, HELP[i].second, 1, y, WHITE, true); g.text(font, HELP[i].first, 7 + longest, y, WHITE, true) }
        for (s in huds) {
            val he = s.hud; if (!shown(s)) { g.fill(he.x, he.y, he.x + boxW(s), he.y + boxH(s), OFF_COLOR); g.text(font, s.name, he.x + 2, he.y + 2, WHITE, true) }
            val p = he.parent() ?: continue; val x0 = he.x + he.scaledWidth / 2; val y0 = he.y + he.scaledHeight / 2; val x1 = p.x + p.scaledWidth / 2; val y1 = p.y + p.scaledHeight / 2
            val steps = maxOf(abs(x1 - x0), abs(y1 - y0)) / 3; val denom = maxOf(steps, 1)
            for (i in 0..steps) { val px = x0 + (x1 - x0) * i / denom; val py = y0 + (y1 - y0) * i / denom; g.fill(px, py, px + 1, py + 1, LINK_COLOR) }
        }
        selected?.let { val he = it.hud; g.fill(he.x - MARGIN, he.y - MARGIN, he.x + he.scaledWidth + MARGIN, he.y + he.scaledHeight + MARGIN, HIGHLIGHT); g.text(font, it.name, he.x + (he.scaledWidth - font.width(it.name)) / 2, he.y - font.lineHeight - MARGIN, WHITE, true) }
        HudLayer.render(g, true, mouseX, mouseY)
        for (s in huds) if (s.hud.phases != HudPhaseRules.ALWAYS) { val r = s.hud.x + boxW(s); g.fill(r - MARK, s.hud.y, r, s.hud.y + MARK, MARK_COLOR) }
        follow(); panel?.draw(g, font)
        if (linking) selected?.let { val t = "Click a HUD to link ${it.name} to"; g.text(font, t, (w - font.width(t)) / 2, 6, LINK_COLOR, true) }
        val since = System.currentTimeMillis() - swappedTime
        if (since < DISPLAY_TIME) {
            val text = filter?.name ?: "all"; val alpha = (cos(since.toDouble() / DISPLAY_TIME * Math.PI / 2) * 255).toInt().coerceIn(4, 255)
            pose.pushMatrix(); pose.scale(1.5f, 1.5f); g.text(font, text, ((w - font.width(text)) / 3), ((h - font.lineHeight) / 2 - 20) * 2 / 3, alpha shl 24 or 0xFFFFFF, true); pose.popMatrix()
        }
    }

    private fun gridLines(size: Int) = (size / 2 downTo 0 step GRID) + (size / 2 + GRID until size step GRID)
    override fun removed() { filter = null; editorOpen = false; ModuleManager.saveConfigurations() }
    override fun onClose() { minecraft.gui.setScreen(parent) }; override fun isPauseScreen() = false

    companion object {
        @Volatile private var editorOpen = false; private var filter by mutableStateOf<Category?>(null)
        @JvmStatic fun hides(setting: HUDSetting) = editorOpen && filter != null && setting.module.category != filter
        @JvmStatic fun isOpen() = Minecraft.getInstance().gui.screen() is HudEditor
        @JvmStatic fun replace(screen: Screen?): Screen? = if (screen === HudManager) HudEditor(Minecraft.getInstance().gui.screen()) else screen
        private const val CROSSHAIR_SIZE = 4; private const val GRID = 20; private const val GRID_COLOR = 0xFF004444.toInt(); private const val HIGHLIGHT = 0x99FFFFFF.toInt()
        private const val LINK_COLOR = 0xFF55FFFF.toInt(); private const val OFF_COLOR = 0x99FF2020.toInt(); private const val MIN_OFF_W = 40; private const val MIN_OFF_H = 12
        private const val WHITE = -1; private const val MARGIN = 2; private const val MARK = 3; private const val MARK_COLOR = 0xFFFFAA00.toInt()
        private const val MOVE_STEP = 2; private const val SCALE_STEP = 0.02f; private const val KEY_SCALE_STEP = 0.1f; private const val DISPLAY_TIME = 1250
        private val HELP = arrayOf("t + ctrl" to "toggle category", "r" to "reset component", "r + ctrl + shift" to "reset all editable components", "g + ctrl" to "toggle grid", "s" to "snap to closest grid", "h + ctrl" to "center selected horizontally", "v + ctrl" to "center selected vertically", "tab" to "cycle selected component", "l" to "link / unlink selected", "backspace" to "turn component on / off", "right click" to "show during phases", "scroll / + -" to "scale selected component")
    }
}