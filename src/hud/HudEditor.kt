package com.engineerclient.hud

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.engineerclient.EcConfig
import com.engineerclient.CoreHuds
import com.mojang.blaze3d.platform.InputConstants
import com.adm.clickgui.HudLayer
import com.adm.clickgui.HudManager
import com.adm.clickgui.settings.impl.HUDSetting
import com.adm.clickgui.settings.impl.HudElement
import com.adm.features.Category
import com.adm.features.ModuleManager
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sign

// only: opened from one HUD's move icon -> that HUD alone; null (Click GUI's Open HUD Editor, command) -> every HUD
class HudEditor(private val parent: Screen?, private val only: HUDSetting? = null) : Screen(Component.literal("HUD Editor")) {

    private var huds = listOf<HUDSetting>()
    private var selected: HUDSetting? = null
    private var dragging = false
    private var grabX = 0
    private var grabY = 0
    private var linking = false
    // Disabled via Backspace: kept in editor (red) so Backspace re-enables.
    private val offHere = LinkedHashSet<HUDSetting>()
    private var categoryIndex = 0
    private var swappedTime = System.currentTimeMillis()
    private var panel: PhasePanel? = null
    private var panelHud: HUDSetting? = null

    init {
        editorOpen = true
        filter = null
        focus = only
        updateHuds()
        selected = only
    }

    private fun shown(setting: HUDSetting) = setting.module.enabled && setting.hud.enabled

    private fun categories(): List<Category> {
        val used = ModuleManager.hudSettingsCache.filter(::shown).map { it.module.category }.toSet()
        return Category.categories.values.filter { it in used }
    }

    private fun updateHuds() {
        huds = if (only != null) listOf(only)
        else ModuleManager.hudSettingsCache.filter { (shown(it) || it in offHere) && (filter == null || it.module.category == filter) }
        selected = null
        swappedTime = System.currentTimeMillis()
    }

    override fun init() {
        for (setting in huds) setting.hud.clampToScreen()
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
        selected?.let { scale(it.hud, verticalAmount.sign.toFloat() * SCALE_STEP) }
        return true
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        val x = event.x().toInt()
        val y = event.y().toInt()
        val hit = huds.lastOrNull { val h = it.hud; x in h.x..h.x + boxW(it) && y in h.y..h.y + boxH(it) }
        val right = event.button() == InputConstants.MOUSE_BUTTON_RIGHT
        val p = panel
        when (PhasePanel.action(panelHud, p != null && p.contains(x, y), hit, right)) {
            PhasePanel.Action.Panel -> { p?.click(x, y); return true }
            PhasePanel.Action.Close -> { close(); return true }
            PhasePanel.Action.Open -> { open(hit ?: return true); return true }
            PhasePanel.Action.Pass -> { close(); if (right) return true }
        }
        val from = selected
        if (linking && from != null) {
            linking = false
            if (hit != null && hit !== from) from.hud.linkTo(hit.hud)
            return true
        }
        selected = hit
        selected?.let {
            dragging = true
            grabX = x - it.hud.x
            grabY = y - it.hud.y
        }
        return true
    }

    override fun mouseDragged(event: MouseButtonEvent, dragX: Double, dragY: Double): Boolean {
        val hud = selected?.hud ?: return true
        if (!dragging) return true
        hud.x = event.x().toInt() - grabX
        hud.y = event.y().toInt() - grabY
        snap(hud)
        hud.clampToScreen()
        return true
    }

    private fun snap(hud: HudElement) {
        val reach = com.adm.features.impl.render.ClickGUIModule.hudSnap
        if (reach <= 0) return
        val w = hud.scaledWidth
        val h = hud.scaledHeight
        var bestX: Int? = null
        var bestY: Int? = null
        for (other in huds) {
            val o = other.hud
            if (o === hud || o.scaledWidth == 0) continue
            for (c in intArrayOf(o.x, o.x + o.scaledWidth, o.x - w, o.x + o.scaledWidth - w))
                if (kotlin.math.abs(c - hud.x) <= reach && (bestX == null || kotlin.math.abs(c - hud.x) < kotlin.math.abs(bestX - hud.x))) bestX = c
            for (c in intArrayOf(o.y, o.y + o.scaledHeight, o.y - h, o.y + o.scaledHeight - h))
                if (kotlin.math.abs(c - hud.y) <= reach && (bestY == null || kotlin.math.abs(c - hud.y) < kotlin.math.abs(bestY - hud.y))) bestY = c
        }
        bestX?.let { hud.x = it }
        bestY?.let { hud.y = it }
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        dragging = false
        return true
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        val ctrl = event.modifiers() and InputConstants.MOD_CONTROL != 0
        val shift = event.modifiers() and InputConstants.MOD_SHIFT != 0
        val key = event.key()
        if (key == InputConstants.KEY_ESCAPE && panel != null) {
            close()
            return true
        }
        if (PhasePanel.closesOn(key, ctrl)) close()
        when {
            key == InputConstants.KEY_R && ctrl && shift -> {
                huds.forEach(CoreHuds::reset)
                huds.forEach { it.hud.clampToScreen() }
                return true
            }
            key == InputConstants.KEY_G && ctrl -> {
                EcConfig.data.hudGrid = !EcConfig.data.hudGrid
                EcConfig.save()
                return true
            }
            key == InputConstants.KEY_T && ctrl && only == null -> {
                val list = categories()
                categoryIndex = (categoryIndex + 1) % (list.size + 1)
                filter = if (categoryIndex == 0) null else list[categoryIndex - 1]
                updateHuds()
                return true
            }
            key == InputConstants.KEY_TAB -> {
                if (huds.isNotEmpty()) selected = huds[(huds.indexOf(selected) + 1) % huds.size]
                return true
            }
        }
        val setting = selected ?: return super.keyPressed(event)
        val hud = setting.hud
        val w = minecraft.window.guiScaledWidth
        val h = minecraft.window.guiScaledHeight
        when {
            key == InputConstants.KEY_BACKSPACE -> toggle(setting)
            key == InputConstants.KEY_R -> CoreHuds.reset(setting)
            key == InputConstants.KEY_L -> if (hud.link != null) hud.unlink() else linking = !linking
            key == InputConstants.KEY_H && ctrl -> hud.x = (w - hud.scaledWidth) / 2
            key == InputConstants.KEY_V && ctrl -> hud.y = (h - hud.scaledHeight) / 2
            key == InputConstants.KEY_S -> {
                hud.x = snap(hud.x, w / 2)
                hud.y = snap(hud.y, h / 2)
            }
            key == InputConstants.KEY_LEFT -> hud.x -= MOVE_STEP
            key == InputConstants.KEY_RIGHT -> hud.x += MOVE_STEP
            key == InputConstants.KEY_UP -> hud.y -= MOVE_STEP
            key == InputConstants.KEY_DOWN -> hud.y += MOVE_STEP
            key == InputConstants.KEY_EQUALS -> scale(hud, KEY_SCALE_STEP)
            key == InputConstants.KEY_MINUS -> scale(hud, -KEY_SCALE_STEP)
            else -> return super.keyPressed(event)
        }
        hud.clampToScreen()
        return true
    }

    private fun boxW(s: HUDSetting) = maxOf(s.hud.scaledWidth, if (shown(s)) 0 else MIN_OFF_W)
    private fun boxH(s: HUDSetting) = maxOf(s.hud.scaledHeight, if (shown(s)) 0 else MIN_OFF_H)

    private fun toggle(s: HUDSetting) {
        val toggleable = runCatching { HUDSetting::class.java.getDeclaredField("toggleable").apply { isAccessible = true }.getBoolean(s) }.getOrDefault(true)
        if (toggleable) s.hud.enabled = !s.hud.enabled else s.module.toggle()
        offHere += huds.filter { !shown(it) }
    }

    private fun open(s: HUDSetting) {
        selected = s
        linking = false
        val hud = s.hud
        panel = PhasePanel(font::width, { hud.phases }, { hud.phases = it })
        panelHud = s
        follow()
    }

    private fun follow() {
        val s = panelHud ?: return
        panel?.place(s.hud.x, s.hud.y, boxW(s), minecraft.window.guiScaledWidth, minecraft.window.guiScaledHeight)
    }

    private fun close() {
        panel = null
        panelHud = null
    }

    // ADM grid originates at screen centre.
    private fun snap(pos: Int, center: Int) = center + ((pos - center).toFloat() / GRID).roundToInt() * GRID

    private fun scale(hud: HudElement, amount: Float) {
        hud.scale = (hud.scale + amount).coerceIn(HudElement.MIN_SCALE, HudElement.MAX_SCALE)
        hud.clampToScreen()
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, deltaTicks: Float) {
        super.extractRenderState(graphics, mouseX, mouseY, deltaTicks)
        val width = graphics.guiWidth()
        val height = graphics.guiHeight()

        if (EcConfig.data.hudGrid) {
            val pose = graphics.pose()
            pose.pushMatrix()
            pose.translate(-0.5f, -0.5f)
            for (x in gridLines(width)) graphics.verticalLine(x, 0, height, GRID_COLOR)
            for (y in gridLines(height)) graphics.horizontalLine(0, width, y, GRID_COLOR)
            pose.popMatrix()
        }

        drawCrosshair(graphics, width / 2, height / 2)

        graphics.text(font, HudDefaultLayout.line(), 1, 1, WHITE, true)
        val longest = INFO.maxOf { font.width(it) }
        for (i in INFO.indices) {
            val y = height - (font.lineHeight + 1) * (INFO.size - i)
            graphics.text(font, INFO[i], 1, y, WHITE, true)
            graphics.text(font, KEYS[i], 7 + longest, y, WHITE, true)
        }

        for (s in huds) {
            if (shown(s) || solo != null && s !== solo) continue
            val h = s.hud
            graphics.fill(h.x, h.y, h.x + boxW(s), h.y + boxH(s), OFF_COLOR)
            graphics.text(font, s.name, h.x + 2, h.y + 2, WHITE, true)
        }

        selected?.let {
            val hud = it.hud
            graphics.fill(hud.x - MARGIN, hud.y - MARGIN, hud.x + hud.scaledWidth + MARGIN, hud.y + hud.scaledHeight + MARGIN, HIGHLIGHT)
            graphics.text(font, it.name, hud.x + (hud.scaledWidth - font.width(it.name)) / 2, hud.y - font.lineHeight - MARGIN, WHITE, true)
        }

        for (s in huds) {
            val child = s.hud
            if (solo != null) break
            val parent = child.parent() ?: continue
            drawLink(graphics, child.x + child.scaledWidth / 2, child.y + child.scaledHeight / 2, parent.x + parent.scaledWidth / 2, parent.y + parent.scaledHeight / 2)
        }

        // player suggestion: hold Shift with a HUD selected to see only that one (hides() reads solo)
        solo = if (minecraft.hasShiftDown()) selected else null
        HudLayer.render(graphics, true, mouseX, mouseY)
        // sizes are known only after a draw: keep every placed box on screen (unplaced ones are kept by their layout)
        if (!dragging) for (s in huds) s.hud.clampToScreen()

        for (s in huds) {
            if (s.hud.phases == HudPhaseRules.ALWAYS || solo != null && s !== solo) continue
            val h = s.hud
            val r = h.x + boxW(s)
            graphics.fill(r - MARK, h.y, r, h.y + MARK, MARK_COLOR)
        }

        follow()
        panel?.draw(graphics, font)

        if (linking) selected?.let {
            val text = "Click a HUD to link ${it.name} to"
            graphics.text(font, text, (width - font.width(text)) / 2, 6, LINK_COLOR, true)
        }

        val since = System.currentTimeMillis() - swappedTime
        if (since < DISPLAY_TIME) {
            val text = filter?.name ?: "all"
            val alpha = (cos(since.toDouble() / DISPLAY_TIME * Math.PI / 2) * 255).toInt().coerceIn(4, 255)
            val pose = graphics.pose()
            pose.pushMatrix()
            pose.scale(1.5f, 1.5f)
            val x = (width - font.width(text)) / 2
            val y = (height - font.lineHeight) / 2 - 20
            graphics.text(font, text, (x / 1.5f).toInt(), (y / 1.5f).toInt(), alpha shl 24 or 0xFFFFFF, true)
            pose.popMatrix()
        }
    }

    // Grid centre lines sit half a px back.
    private fun drawCrosshair(g: GuiGraphicsExtractor, cx: Int, cy: Int) {
        val pose = g.pose()
        pose.pushMatrix()
        pose.translate(-0.5f, -0.5f)
        g.fill(cx - CROSSHAIR_SIZE, cy, cx + CROSSHAIR_SIZE + 1, cy + 1, WHITE)
        g.fill(cx, cy - CROSSHAIR_SIZE, cx + 1, cy, WHITE)
        g.fill(cx, cy + 1, cx + 1, cy + CROSSHAIR_SIZE + 1, WHITE)
        pose.popMatrix()
    }

    private fun drawLink(g: GuiGraphicsExtractor, x0: Int, y0: Int, x1: Int, y1: Int) {
        val steps = maxOf(kotlin.math.abs(x1 - x0), kotlin.math.abs(y1 - y0)) / 3
        for (i in 0..steps) {
            val px = x0 + (x1 - x0) * i / maxOf(steps, 1)
            val py = y0 + (y1 - y0) * i / maxOf(steps, 1)
            g.fill(px, py, px + 1, py + 1, LINK_COLOR)
        }
    }

    private fun gridLines(size: Int): List<Int> =
        (size / 2 downTo 0 step GRID) + (size / 2 + GRID until size step GRID)

    override fun removed() {
        filter = null
        focus = null
        solo = null
        editorOpen = false
        ModuleManager.saveConfigurations()
    }

    override fun onClose() {
        minecraft.gui.setScreen(parent)
    }

    override fun isPauseScreen() = false

    companion object {
        @Volatile
        private var editorOpen = false
        // Read by HUDSetting.isEnabled during ADM HUD composition -> category switch recomposes.
        private var filter by mutableStateOf<Category?>(null)
        private var focus by mutableStateOf<HUDSetting?>(null)
        // the selected HUD while Shift is held in the editor: every other HUD is hidden
        private var solo: HUDSetting? = null

        @JvmStatic
        fun hides(setting: HUDSetting): Boolean {
            if (!editorOpen) return false
            solo?.let { return setting !== it }
            focus?.let { return setting !== it }
            val category = filter ?: return false
            return setting.module.category != category
        }

        fun edit(setting: HUDSetting) {
            val mc = Minecraft.getInstance()
            mc.gui.setScreen(HudEditor(mc.gui.screen(), setting))
        }

        @JvmStatic
        fun isOpen() = Minecraft.getInstance().gui.screen() is HudEditor

        @JvmStatic
        fun replace(screen: Screen?): Screen? = if (screen === HudManager) HudEditor(Minecraft.getInstance().gui.screen()) else screen

        private const val CROSSHAIR_SIZE = 4
        private const val GRID = 20
        private const val GRID_COLOR = 0xFF004444.toInt()
        private const val HIGHLIGHT = 0x99FFFFFF.toInt()
        private const val LINK_COLOR = 0xFF55FFFF.toInt()
        private const val OFF_COLOR = 0x99FF2020.toInt()
        private const val MIN_OFF_W = 40
        private const val MIN_OFF_H = 12
        private const val WHITE = -1
        private const val MARGIN = 2
        private const val MARK = 3
        private const val MARK_COLOR = 0xFFFFAA00.toInt()
        private const val MOVE_STEP = 2
        private const val SCALE_STEP = 0.02f
        private const val KEY_SCALE_STEP = 0.1f
        private const val DISPLAY_TIME = 1250

        private val KEYS = arrayOf("t + ctrl", "r", "r + ctrl + shift", "g + ctrl", "s", "h + ctrl", "v + ctrl", "tab", "shift", "l", "backspace", "right click", "scroll / + -")
        private val INFO = arrayOf(
            "toggle category", "reset component", "reset all editable components", "toggle grid",
            "snap to closest grid", "center selected horizontally", "center selected vertically",
            "cycle selected component", "show only selected (hold)", "link / unlink selected", "turn component on / off", "show during phases", "scale selected component",
        )
    }
}
