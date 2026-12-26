package com.engineerclient.gui

import adm.ec.AdmMod.mc
import adm.ec.features.Module
import adm.ec.features.ModuleManager
import adm.ec.features.impl.render.ClickGUIModule
import adm.ec.utils.Color.Companion.hsbMax
import adm.ec.utils.render.Corners
import adm.ec.utils.render.roundedRectOutlined
import adm.kit.Settings
import adm.kit.menu.ClassicMenu
import adm.kit.menu.Menu
import adm.kit.menu.MenuHost
import adm.kit.menu.MenuScreen
import com.engineerclient.splits.SplitsLook
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component

object AdmClickGui : Screen(Component.literal("ADM")) {

    private var scale = 1f
    private val vw get() = (mc.window.guiScaledWidth / scale).toInt()
    private val vh get() = (mc.window.guiScaledHeight / scale).toInt()

    private val search = TextField(24)
    private val moduleViews = HashMap<Module, ModuleView>()
    private val featureViews = HashMap<adm.kit.Feature, ModuleView>()
    private var panels = mutableListOf<Panel>()
    private var full = mutableListOf<Panel>()
    private var solo: Module? = null
    private var builtSignature = 0
    private var hits = ArrayList<Hit>(256)
    private var backHits = ArrayList<Hit>(256)
    private var swX = 0
    private var swY = 0
    private var swW = 0

    var focus: Any? = null
        private set
    var hoveredView: SettingView? = null
    private var dragMove: ((Double, Double) -> Unit)? = null
    private var dragEnd: (() -> Unit)? = null
    private var swallowChar = false

    private var tipText: String? = null
    private var tipX = 0
    private var tipY = 0
    private var tipShown: String? = null
    private var tipSince = 0L
    private var tipLines: List<net.minecraft.util.FormattedCharSequence> = emptyList()
    private var tipW = 0

    fun focus(target: Any) {
        if (focus === target) return
        unfocus()
        focus = target
        (target as? TextField)?.deselect()
    }

    fun unfocus() {
        val was = focus ?: return
        focus = null
        if (was is TextField) {
            was.deselect()
            was.onDone?.invoke()
        }
    }

    fun drag(move: (Double, Double) -> Unit, end: () -> Unit = {}) {
        dragMove = move
        dragEnd = end
    }

    fun offerTooltip(text: String, x: Int, y: Int) {
        tipText = text
        tipX = x
        tipY = y
    }

    fun open(module: Module) {
        solo = module
        mc.gui.setScreen(this)
    }

    fun openKitEditor(menu: Menu) {
        unfocus()
        mc.gui.setScreen(MenuScreen(menu))
    }

    private fun view(module: Module) = moduleViews.getOrPut(module) { ModuleView(module) }

    private fun viewFeature(displayName: String, feature: adm.kit.Feature) =
        featureViews.getOrPut(feature) { ModuleView.forFeature(displayName, feature) }

    private fun computeSignature(): Int {
        var h = ModuleManager.modules.size
        val tabs = MenuHost.tabs
        h = h * 31 + tabs.size
        for (t in tabs) {
            h = h * 31 + t.name.hashCode()
            h = h * 31 + t.entries.size
        }
        return h
    }

    private fun overChrome(mx: Double, my: Double): Boolean {
        val sx0 = vw / 2 - SEARCH_W / 2
        val sy0 = vh - SEARCH_BOTTOM
        val bx0 = sx0 + SEARCH_W + HUD_BUTTON_GAP
        val overSearch = mx >= sx0 && mx < bx0 + HUD_BUTTON_W && my >= sy0 && my < sy0 + SEARCH_H
        val overSwitcher = swW > 0 && mx >= swX && mx < swX + swW && my >= swY && my < swY + SWITCH_H
        return overSearch || overSwitcher
    }

    /**
     * N02: every ModuleView / SettingView and the panels' text layout, built once after game load (ColdStart, client tick, title
     * screen) instead of inside the first open's frame (12.6 / 10.5 ms in 151716 / 154018). Nothing here reads the window or the
     * world: views depend on modules and settings only, layout on the font. A view built here behaves exactly like one kept from
     * an earlier open (views always persisted across opens).
     */
    fun prebuild() {
        val sig = computeSignature()
        if (builtSignature == sig && full.isNotEmpty()) return
        val t0 = System.nanoTime()
        full = Panel.buildFromTabs(MenuHost.tabs, vw = 960, moduleView = ::view, featureView = ::viewFeature).toMutableList()
        builtSignature = sig
        for (p in full) p.layout()
        prebuildMs = (System.nanoTime() - t0) / 1e6
        com.engineerclient.EngineerClient.logger.info(
            "[GUI][PREBUILD] panels={} modules={} views={} ms={}",
            full.size, ModuleManager.modules.size,
            moduleViews.values.sumOf { it.views.size } + featureViews.values.sumOf { it.views.size },
            prebuildMs,
        )
    }

    var prebuildMs = -1.0
        private set
    private var opens = 0

    override fun init() {
        val t0 = System.nanoTime()
        scale = Theme.clickGuiScale / mc.window.guiScale.coerceAtLeast(1)
        val sig = computeSignature()
        val rebuilt = builtSignature != sig || full.isEmpty()
        if (rebuilt) {
            full = Panel.buildFromTabs(MenuHost.tabs, vw = vw, moduleView = ::view, featureView = ::viewFeature).toMutableList()
            builtSignature = sig
        }
        val one = solo
        panels = if (one == null) full
        else mutableListOf(Panel(one.name, listOf(view(one).also { it.expanded = true }), (vw - Theme.WIDTH) / 2, 26, dataKey = "solo:${one.name}"))
        for (p in panels) p.layout()
        tipShown = null
        focus(search)
        runCatching { SplitsLook.refreshPlaceholders() }
        if (opens++ == 0 || rebuilt) {
            com.engineerclient.EngineerClient.logger.info("[GUI][OPEN] open={} rebuilt={} prebuildMs={} initMs={}", opens, rebuilt, prebuildMs, (System.nanoTime() - t0) / 1e6)
        }
    }

    override fun extractBackground(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        if (mc.level != null) {
            graphics.fill(0, 0, width, height, 0x55000000)
        } else {
            super.extractBackground(graphics, mouseX, mouseY, partialTick)
        }
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        val mx = mouseX / scale.toDouble()
        val my = mouseY / scale.toDouble()
        val frameHits = backHits
        frameHits.clear()
        val ui = Ui(graphics, mx, my, frameHits)
        val query = search.text.trim()
        val sx0 = vw / 2 - SEARCH_W / 2
        val sy0 = vh - SEARCH_BOTTOM
        val bx0 = sx0 + SEARCH_W + HUD_BUTTON_GAP
        // the search bar, Move HUDs button, and UI switcher sit over the panels: hovering them hovers no panel
        val top = if (overChrome(mx, my) || dragMove != null) null else panels.lastOrNull { it.bounds.contains(mx, my) }
        hoveredView = null
        tipText = null

        graphics.pose().pushMatrix()
        graphics.pose().scale(scale, scale)
        val openMatches = query.isNotEmpty()
        for (i in panels.indices) {
            if (i > 0) graphics.nextStratum()
            val panel = panels[i]
            ui.hoverEnabled = panel === top
            panel.draw(ui, vw, vh, query, openMatches)
        }
        graphics.nextStratum()
        ui.hoverEnabled = dragMove == null
        search.draw(ui, sx0, sy0, sx0 + SEARCH_W, sy0 + SEARCH_H, "Search...", centered = true, radius = 6f)
        drawHudButton(ui, bx0, sy0)
        drawUiSwitcher(ui)
        ui.text("§lADM", 6, vh - 14, Theme.accent.rgba)
        drawTooltip(ui)
        graphics.pose().popMatrix()
        backHits = hits
        hits = frameHits
    }

    // player suggestion: open the HUD editor (every HUD) straight from here, not via a setting's arrows; Escape comes back here
    private fun drawHudButton(ui: Ui, x0: Int, y0: Int) {
        val x1 = x0 + HUD_BUTTON_W
        val y1 = y0 + SEARCH_H
        val hover = ui.hovered(x0, y0, x1, y1)
        ui.g.roundedRectOutlined(x0, y0, x1, y1, Theme.surface.hoverTint(if (hover) 0.4f else 0f), Theme.accent.rgba, 1f, hudButtonCorners)
        ui.textCentered("Move HUDs", x0, y0, x1, y1)
        ui.click(x0, y0, x1, y1, owner = hudButtonCorners) {
            openKitEditor(adm.kit.menu.HudEditor)
        }
    }

    private fun drawUiSwitcher(ui: Ui) {
        val txt = "UI: ${ClassicMenu.label}"
        swW = ui.font.width(txt) + 12
        swX = vw - swW - 6
        swY = 6
        val x1 = swX + swW
        val y1 = swY + SWITCH_H
        val hover = ui.hovered(swX, swY, x1, y1)
        ui.g.roundedRectOutlined(swX, swY, x1, y1, Theme.surface.hoverTint(if (hover) 0.4f else 0f), Theme.accent.rgba, 1f, switcherCorners)
        ui.textCentered(txt, swX, swY, x1, y1, Theme.muted)
        ui.click(swX, swY, x1, y1, owner = switcherCorners) {
            unfocus()
            MenuHost.cycle()
            mc.gui.setScreen(MenuScreen())
        }
    }

    private val hudButtonCorners = Corners(6f)
    private val switcherCorners = Corners(4f)

    private fun drawTooltip(ui: Ui) {
        val text = tipText
        if (text != tipShown) {
            tipShown = text
            tipSince = System.currentTimeMillis()
            tipLines = if (text == null) emptyList() else font.split(Component.literal(text), 200)
            tipW = (tipLines.maxOfOrNull { font.width(it) } ?: 0) + 16
        }
        if (text == null || System.currentTimeMillis() - tipSince < TOOLTIP_DELAY) return
        val lines = tipLines
        val w = tipW
        val h = lines.size * font.lineHeight + 16
        val x = (tipX + 10).coerceIn(0, (vw - w).coerceAtLeast(0))
        val y = tipY.coerceIn(0, (vh - h).coerceAtLeast(0))
        ui.g.nextStratum()
        ui.g.roundedRectOutlined(x, y, x + w, y + h, Theme.surface.rgba, Theme.accent.hsbMax().rgba, 1.5f, TIP_CORNERS)
        lines.forEachIndexed { i, line -> ui.g.text(font, line, x + 8, y + 8 + i * font.lineHeight, Theme.WHITE, false) }
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        // keybind awaiting key takes any mouse button anywhere
        (focus as? KeybindView)?.let { if (event.button() != InputConstants.MOUSE_BUTTON_LEFT) { it.bindMouse(event.button()); return true } }
        val x = event.x() / scale
        val y = event.y() / scale
        if (!overChrome(x, y)) {
            panels.lastOrNull { it.bounds.contains(x, y) }?.let { if (panels.last() !== it) { panels.remove(it); panels.add(it) } }
        }
        val hit = hits.asReversed().firstOrNull { it.rect.contains(x, y) }
        if (focus != null && hit?.owner !== focus) unfocus()
        val wasClassic = MenuHost.active === ClassicMenu
        hit?.onPress?.invoke(event.button(), x, y)
        if (solo == null && wasClassic && MenuHost.active !== ClassicMenu) {
            unfocus()
            mc.gui.setScreen(MenuScreen())
        }
        return true
    }

    override fun mouseDragged(event: MouseButtonEvent, dragX: Double, dragY: Double): Boolean {
        dragMove?.invoke(event.x() / scale, event.y() / scale)
        return true
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        dragEnd?.invoke()
        dragMove = null
        dragEnd = null
        return true
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
        panels.lastOrNull { it.bounds.contains(mouseX / scale, mouseY / scale) }?.scrollBy(verticalAmount)
        return true
    }

    override fun charTyped(event: CharacterEvent): Boolean {
        if (swallowChar) {
            swallowChar = false
            return true
        }
        val f = focus
        if (f is TextField) return f.char(event)
        if (f == null && event.isAllowedChatCharacter && !event.codepointAsString().isBlank()) {
            focus(search)
            return search.char(event)
        }
        return false
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        swallowChar = false
        when (val f = focus) {
            is KeybindView -> {
                f.bind(event)
                return true
            }
            is TextField -> {
                if (event.key() == InputConstants.KEY_ESCAPE && f === search) return super.keyPressed(event)
                if (f.key(event)) return true
            }
        }
        if (event.key() == InputConstants.KEY_F && event.hasControlDownWithQuirk()) {
            focus(search)
            return true
        }
        if (hoveredView?.key(event, true) == true) {
            // same press also sends char event; must not reach search box
            swallowChar = true
            return true
        }
        return super.keyPressed(event)
    }

    override fun tick() {
        if (focus is KeybindView) mc.textInputManager().stopTextInput(this)
        else mc.textInputManager().startTextInput(this)
    }

    override fun isInputCaptured(): Boolean = true

    override fun removed() {
        mc.textInputManager().stopTextInput(this)
        solo = null
        unfocus()
        dragMove = null
        dragEnd = null
        Panel.savePositions()
        ModuleManager.saveConfigurations()
        Settings.save()
        super.removed()
    }

    override fun isPauseScreen(): Boolean = false

    private const val SEARCH_W = 120
    private const val SEARCH_H = 20
    private const val SEARCH_BOTTOM = 45
    private const val HUD_BUTTON_W = 60
    private const val HUD_BUTTON_GAP = 6
    private const val SWITCH_H = 16
    private const val TOOLTIP_DELAY = 500L
    private val TIP_CORNERS = Corners(Theme.RADIUS)
}
