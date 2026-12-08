package com.engineerclient.gui

import com.engineerclient.EngineerClient.mc
import com.engineerclient.splits.SplitsLook
import com.mojang.blaze3d.platform.InputConstants
import com.adm.features.*
import com.adm.features.impl.render.ClickGUIModule
import com.adm.utils.Color.Companion.hsbMax
import com.adm.utils.render.*
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.*
import net.minecraft.network.chat.Component

object AdmClickGui : Screen(Component.literal("ADM")) {
    private var scale = 1f
    private val vw get() = (mc.window.guiScaledWidth / scale).toInt()
    private val vh get() = (mc.window.guiScaledHeight / scale).toInt()
    private val search = TextField(24)
    private val moduleViews = HashMap<Module, ModuleView>()
    private var panels = mutableListOf<Panel>(); private var full = mutableListOf<Panel>()
    private var solo: Module? = null; private var builtFor = -1
    private var hits = ArrayList<Hit>()

    var focus: Any? = null; private set
    var hoveredView: SettingView? = null
    private var dragMove: ((Double, Double) -> Unit)? = null; private var dragEnd: (() -> Unit)? = null
    private var swallowChar = false
    private var tipText: String? = null; private var tipX = 0; private var tipY = 0
    private var tipShown: String? = null; private var tipSince = 0L
    private var tipLines: List<net.minecraft.util.FormattedCharSequence> = emptyList(); private var tipW = 0

    fun focus(target: Any) { if (focus !== target) { unfocus(); focus = target } }
    fun unfocus() {
        val was = focus ?: return; focus = null
        if (was is TextField) { mc.textInputManager().stopTextInput(was); was.onDone?.invoke() }
    }
    fun drag(move: (Double, Double) -> Unit, end: () -> Unit = {}) { dragMove = move; dragEnd = end }
    fun offerTooltip(text: String, x: Int, y: Int) { tipText = text; tipX = x; tipY = y }
    fun open(module: Module) { solo = module; mc.setScreenAndShow(this) }
    private fun view(module: Module) = moduleViews.getOrPut(module) { ModuleView(module) }

    override fun init() {
        scale = ClickGUIModule.clickGuiScale / mc.window.guiScale
        if (builtFor != ModuleManager.modules.size) { full = Panel.build(::view).toMutableList(); builtFor = ModuleManager.modules.size }
        panels = solo?.let { mutableListOf(Panel(it.name, listOf(view(it).apply { expanded = true }), (vw - Theme.WIDTH) / 2, 20)) } ?: full
        panels.forEach(Panel::layout); tipShown = null; lastTextInputFocus = null; focus(search)
        runCatching { SplitsLook.refreshPlaceholders() }
    }

    private var lastTextInputFocus: Any? = null

    override fun extractRenderState(g: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        if (focus !== lastTextInputFocus) { lastTextInputFocus = focus; (focus as? TextField)?.let { mc.textInputManager().startTextInput(it) } }
        val mx = mouseX / scale.toDouble(); val my = mouseY / scale.toDouble()
        val frameHits = ArrayList<Hit>(); val ui = Ui(g, mx, my, frameHits)
        val query = search.text.trim(); val sx0 = vw / 2 - SEARCH_W / 2; val sy0 = vh - SEARCH_BOTTOM
        val overSearch = mx >= sx0 && mx < sx0 + SEARCH_W && my >= sy0 && my < sy0 + SEARCH_H
        val top = if (overSearch || dragMove != null) null else panels.lastOrNull { it.bounds.contains(mx, my) }
        hoveredView = null; tipText = null

        g.pose().pushMatrix(); g.pose().scale(scale, scale)
        val openMatches = query.isNotEmpty()
        for (i in panels.indices) {
            if (i > 0) g.nextStratum()
            val p = panels[i]; ui.hoverEnabled = p === top; p.draw(ui, vw, vh, query, openMatches)
        }
        ui.hoverEnabled = dragMove == null
        search.draw(ui, sx0, sy0, sx0 + SEARCH_W, sy0 + SEARCH_H, "Search...", centered = true, radius = 6f)
        ui.text("§lADM", 6, vh - 14, ClickGUIModule.clickGUIColor.rgba)
        drawTooltip(ui)
        g.pose().popMatrix()
        hits = frameHits
    }

    private fun drawTooltip(ui: Ui) {
        val text = tipText
        if (text != tipShown) {
            tipShown = text; tipSince = System.currentTimeMillis()
            tipLines = if (text == null) emptyList() else font.split(Component.literal(text), 200)
            tipW = (tipLines.maxOfOrNull { font.width(it) } ?: 0) + 16
        }
        if (text == null || System.currentTimeMillis() - tipSince < TOOLTIP_DELAY) return
        val h = tipLines.size * font.lineHeight + 16
        val x = (tipX + 10).coerceIn(0, (vw - tipW).coerceAtLeast(0)); val y = tipY.coerceIn(0, (vh - h).coerceAtLeast(0))
        ui.g.nextStratum()
        ui.g.roundedRectOutlined(x, y, x + tipW, y + h, Theme.surface.rgba, Theme.accent.hsbMax().rgba, 1.5f, TIP_CORNERS)
        tipLines.forEachIndexed { i, line -> ui.g.text(font, line, x + 8, y + 8 + i * font.lineHeight, Theme.WHITE, false) }
    }

    override fun mouseClicked(e: MouseButtonEvent, doubleClick: Boolean): Boolean {
        (focus as? KeybindView)?.let { if (e.button() != InputConstants.MOUSE_BUTTON_LEFT) { it.bindMouse(e.button()); return true } }
        val x = e.x() / scale; val y = e.y() / scale
        panels.lastOrNull { it.bounds.contains(x, y) }?.let { if (panels.last() !== it) { panels.remove(it); panels.add(it) } }
        val hit = hits.asReversed().firstOrNull { it.rect.contains(x, y) }
        if (focus != null && hit?.owner !== focus) unfocus()
        hit?.onPress?.invoke(e.button(), x, y)
        return true
    }

    override fun mouseDragged(e: MouseButtonEvent, dx: Double, dy: Double): Boolean { dragMove?.invoke(e.x() / scale, e.y() / scale); return true }
    override fun mouseReleased(e: MouseButtonEvent): Boolean { dragEnd?.invoke(); dragMove = null; dragEnd = null; return true }
    override fun mouseScrolled(mx: Double, my: Double, h: Double, v: Double): Boolean {
        panels.lastOrNull { it.bounds.contains(mx / scale, my / scale) }?.scrollBy(v); return true
    }

    override fun charTyped(e: CharacterEvent): Boolean {
        if (swallowChar) { swallowChar = false; return true }
        val f = focus
        if (f is TextField) return f.char(e)
        if (f == null && e.isAllowedChatCharacter && !e.codepointAsString().isBlank()) { focus(search); return search.char(e) }
        return false
    }

    override fun keyPressed(e: KeyEvent): Boolean {
        swallowChar = false
        when (val f = focus) {
            is KeybindView -> { f.bind(e); return true }
            is TextField -> if (e.key() == InputConstants.KEY_ESCAPE && f === search) return super.keyPressed(e) else if (f.key(e)) return true
        }
        if (e.key() == InputConstants.KEY_F && e.hasControlDownWithQuirk()) { focus(search); return true }
        if (hoveredView?.key(e, true) == true) { swallowChar = true; return true }
        return super.keyPressed(e)
    }

    override fun removed() { solo = null; unfocus(); dragMove = null; dragEnd = null; ModuleManager.saveConfigurations(); super.removed() }
    override fun isPauseScreen() = false

    private const val SEARCH_W = 120; private const val SEARCH_H = 20; private const val SEARCH_BOTTOM = 45; private const val TOOLTIP_DELAY = 500L
    private val TIP_CORNERS = Corners(Theme.RADIUS)
}
