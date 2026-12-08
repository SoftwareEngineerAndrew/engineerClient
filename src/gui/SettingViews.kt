package com.engineerclient.gui

import com.engineerclient.EngineerClient.mc
import com.mojang.blaze3d.platform.InputConstants
import com.adm.clickgui.HudManager
import com.adm.clickgui.settings.*
import com.adm.clickgui.settings.impl.*
import com.adm.clickgui.ui.*
import com.adm.features.impl.render.ClickGUIModule
import com.adm.utils.*
import com.adm.utils.Color.Companion.darker
import com.adm.utils.Color.Companion.hsbMax
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.render.*
import net.minecraft.client.input.KeyEvent
import net.minecraft.resources.Identifier
import kotlin.math.*

abstract class SettingView(base: RenderableSetting<*>) {
    open val setting: RenderableSetting<*> = base
    val shown = Anim(200f, base.isVisible)
    abstract fun height(): Int
    abstract fun draw(ui: Ui, x: Int, y: Int)
    open fun key(event: KeyEvent, hovered: Boolean) = false

    private val wrapped by lazy { WrappedLabel(setting.name) }
    private fun room(control: Int) = Theme.INNER - if (control > 0) control + LABEL_GAP else 0
    protected fun rowHeight(control: Int, min: Int = Theme.SETTING) = wrapped.height(room(control), min)
    protected fun label(ui: Ui, x: Int, y: Int, h: Int, control: Int = 0, color: Int = Theme.WHITE) {
        wrapped.draw(ui.g, x + Theme.PAD, y, h, room(control), color)
        ui.tooltip(x, y, x + Theme.WIDTH, y + h, setting.description)
    }

    companion object {
        fun of(s: RenderableSetting<*>): SettingView = when (s) {
            is BooleanSetting -> BooleanView(s); is NumberSetting<*> -> NumberView(s); is SelectorSetting<*> -> SelectorView(s)
            is ColorSetting -> ColorView(s); is KeybindSetting -> KeybindView(s); is StringSetting -> StringView(s)
            is ActionSetting -> ActionView(s); is DropdownSetting -> DropdownView(s); is HUDSetting -> HudView(s)
            else -> PlainView(s)
        }
        fun privateField(owner: Any, name: String): Any? = runCatching { owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) }.getOrNull()
    }
}

private const val SWITCH_W = 24; private const val SWITCH_H = 13; private const val PILL_H = 14; private const val ICON = 13
private const val RIGHT = Theme.WIDTH - Theme.PAD
private val ROUND = Corners(Theme.RADIUS); private val ROUND2 = Corners(2f); private val ROUND3 = Corners(3f)
private val SWITCH_CORNERS = Corners(SWITCH_H / 2f)
private fun tex(path: String) = Identifier.fromNamespaceAndPath("engineerclient", "textures/$path")
private fun pillWidth(text: String) = mc.font.width(text) + Theme.PAD * 2

fun Ui.switch(x: Int, y: Int, on: Boolean, anim: Anim, hoverAnim: Anim, onClick: () -> Unit) {
    val hover = hoverAnim.update(hovered(x, y, x + SWITCH_W, y + SWITCH_H)); val p = anim.update(on)
    g.roundedRectOutlined(x, y, x + SWITCH_W, y + SWITCH_H, Theme.surface.hoverTint(hover), Theme.accent.rgba, 1.2f, SWITCH_CORNERS)
    if (p > 0f) g.roundedRectClipped(x, y, x + SWITCH_W, y + SWITCH_H, x, y, x + (SWITCH_W * p).roundToInt(), y + SWITCH_H, Theme.accent.hoverTint(hover), SWITCH_CORNERS)
    g.circle(x + SWITCH_H / 2 + ((SWITCH_W - SWITCH_H) * p).roundToInt(), y + SWITCH_H / 2, SWITCH_H / 2f - 2.5f, Theme.WHITE)
    click(x - 2, y - 2, x + SWITCH_W + 2, y + SWITCH_H + 2) { onClick() }
}

fun Ui.pill(text: String, right: Int, y: Int, h: Int, color: Int = Theme.WHITE, hoverAnim: Anim): Rect {
    val x0 = right - font.width(text) - Theme.PAD * 2
    g.roundedRectOutlined(x0, y, right, y + h, Theme.surface.hoverTint(hoverAnim.update(hovered(x0, y, right, y + h)), 1.25f), Theme.accent.rgba, 1f, ROUND)
    text(text, x0 + Theme.PAD, y + (h - 8) / 2, color)
    return Rect(x0, y, right, y + h)
}

fun Ui.button(text: String, x0: Int, y0: Int, x1: Int, y1: Int, hoverAnim: Anim, onClick: () -> Unit) {
    g.roundedRectOutlined(x0, y0, x1, y1, Theme.surface.hoverTint(hoverAnim.update(hovered(x0, y0, x1, y1))), Theme.accent.rgba, 1f, ROUND)
    textCentered(text, x0, y0, x1, y1); click(x0, y0, x1, y1) { onClick() }
}

fun Ui.icon(texture: Identifier, x: Int, y: Int, size: Int, hover: Float, rotation: Float = 0f) {
    g.pose().apply { pushMatrix(); translate(x + size / 2f, y + size / 2f); scale(1f + 0.15f * hover); rotate(rotation); translate(-size / 2f, -size / 2f) }
    g.roundedTexture(0, 0, size, size, texture); g.pose().popMatrix()
}

class BooleanView(override val setting: BooleanSetting) : SettingView(setting) {
    private val anim = Anim(200f, setting.enabled); private val hover = Anim(150f)
    override fun height() = rowHeight(SWITCH_W)
    override fun draw(ui: Ui, x: Int, y: Int) {
        val h = height(); label(ui, x, y, h, SWITCH_W)
        ui.switch(x + RIGHT - SWITCH_W, y + (h - SWITCH_H) / 2, setting.enabled, anim, hover) { setting.enabled = !setting.enabled }
        ui.click(x, y, x + Theme.WIDTH, y + h) { setting.enabled = !setting.enabled }
    }
}

@Suppress("UNCHECKED_CAST")
class NumberView(override val setting: NumberSetting<*>) : SettingView(setting) {
    private val fill = Follow(setting.percent); private val knob = Anim(150f); private var dragging = false
    private val field = TextField(16, { it.isDigit() || it == '.' || it == '-' }).apply { onDone = { text.toDoubleOrNull()?.let { (setting as Setting<Any?>).value = it } } }
    private var cachedDisplay: String? = null; private var cachedDisplayW = 0
    private fun displayWidth(): Int {
        val d = setting.display; if (d !== cachedDisplay) { cachedDisplay = d; cachedDisplayW = mc.font.width(d) }; return cachedDisplayW
    }
    private val control get() = if (AdmClickGui.focus === field) 52 else displayWidth()
    override fun height() = rowHeight(control, 15) + 13

    override fun draw(ui: Ui, x: Int, y: Int) {
        val ctrl = control; val head = rowHeight(ctrl, 15); label(ui, x, y, head, ctrl)
        if (AdmClickGui.focus === field) {
            val fy = y + (head - 13) / 2; field.draw(ui, x + RIGHT - 52, fy, x + RIGHT, fy + 13, radius = 3f)
        } else {
            val textY = y + (head - 8) / 2; ui.text(setting.display, x + RIGHT - ctrl, textY)
            ui.click(x + RIGHT - ctrl - 3, textY - 3, x + RIGHT + 2, textY + 11) {
                field.set(setting.value.toString().removeSuffix(".0")); AdmClickGui.focus(field)
            }
        }
        val x0 = x + Theme.PAD; val x1 = x + RIGHT; val ty = y + head + 3
        val p = if (dragging) fill.update(setting.percent, 1000f) else fill.update(setting.percent)
        val k = knob.update(dragging || ui.hovered(x0 - 2, ty - 4, x1 + 2, ty + 8))
        ui.g.roundedRect(x0, ty, x1, ty + 6, Theme.surface.rgba, ROUND3)
        val filled = ((x1 - x0) * p).roundToInt()
        if (filled > 0) ui.g.roundedRectClipped(x0, ty, x1, ty + 6, x0, ty, x0 + filled, ty + 6, Theme.accent.rgba, ROUND3)
        ui.g.circle(x0 + filled, ty + 3, 4f + 1.5f * k, Theme.WHITE)
        val seek = { mx: Double -> setting.percent = ((mx - x0) / (x1 - x0)).toFloat().coerceIn(0f, 1f) }
        ui.hit(x0 - 4, ty - 4, x1 + 4, ty + 9) { btn, mx, _ ->
            if (btn != InputConstants.MOUSE_BUTTON_LEFT) return@hit false
            dragging = true; seek(mx); AdmClickGui.drag({ dx, _ -> seek(dx) }) { dragging = false }; true
        }
    }

    override fun key(event: KeyEvent, hovered: Boolean): Boolean {
        if (!hovered) return false
        when (event.key()) {
            InputConstants.KEY_RIGHT, InputConstants.KEY_EQUALS -> setting.nudge(1)
            InputConstants.KEY_LEFT, InputConstants.KEY_MINUS -> setting.nudge(-1)
            else -> return false
        }
        return true
    }
}

private val optionLabelCache = java.util.IdentityHashMap<Enum<*>, String>()
val Enum<*>.optionLabel: String get() = optionLabelCache.getOrPut(this) {
    toString().takeIf { it != name } ?: name.split('_').joinToString(" ") { w -> w.lowercase().replaceFirstChar { it.uppercase() } }
}

@Suppress("UNCHECKED_CAST")
class SelectorView(override val setting: SelectorSetting<*>) : SettingView(setting) {
    private var open = false; private val openAnim = Anim(220f); private val hover = Anim(150f); private var progress = 0f
    private var cachedOption: Enum<*>? = null; private var cachedControlW = 0
    private val control: Int get() = setting.value.let { v -> if (v !== cachedOption) { cachedOption = v; cachedControlW = pillWidth(v.optionLabel) }; cachedControlW }
    private val longestWord by lazy { setting.name.split(' ').maxOfOrNull { mc.font.width(it) } ?: 0 }
    private fun stacked(ctrl: Int) = Theme.INNER - ctrl - LABEL_GAP < 62 || longestWord > Theme.INNER - ctrl - LABEL_GAP
    private fun headerH(ctrl: Int) = if (stacked(ctrl)) rowHeight(0, 14) + PILL_H + 4 else rowHeight(ctrl)
    override fun height() = headerH(control) + ((setting.options.size * 16 + 5) * progress).roundToInt()

    override fun draw(ui: Ui, x: Int, y: Int) {
        progress = openAnim.update(open)
        val lbl = setting.value.optionLabel; val ctrl = pillWidth(lbl); val h = headerH(ctrl)
        val pillY = if (stacked(ctrl)) { val hd = rowHeight(0, 14); label(ui, x, y, hd, 0); y + hd + 1 } else { label(ui, x, y, h, ctrl); y + (h - PILL_H) / 2 }
        val pill = ui.pill(lbl, x + RIGHT, pillY, PILL_H, hoverAnim = hover)
        ui.click(pill.x0, pill.y0, pill.x1, pill.y1, right = { setting.cycle() }) { open = !open }
        if (progress <= 0f) return
        val top = y + h; val x0 = x + 4; val x1 = x + Theme.WIDTH - 4
        ui.clipped(x, top, x + Theme.WIDTH, top + ((setting.options.size * 16 + 5) * progress).roundToInt()) {
            ui.g.roundedRect(x0, top, x1, top + setting.options.size * 16, Theme.surface.rgba, Theme.RADIUS)
            setting.options.forEachIndexed { i, opt ->
                val oy = top + i * 16
                if (i < setting.options.lastIndex) ui.g.fill(x0 + 10, oy + 16, x1 - 10, oy + 17, Colors.MINECRAFT_DARK_GRAY.rgba)
                if (ui.hovered(x0, oy, x1, oy + 16)) ui.g.roundedOutline(x0, oy, x1, oy + 17, Theme.accent.rgba, 1.5f, Theme.RADIUS)
                ui.textCentered(opt.optionLabel, x0, oy, x1, oy + 16, if (opt == setting.value) Theme.accent.rgba else Theme.WHITE)
                ui.click(x0, oy, x1, oy + 16) { (setting as Setting<Any?>).value = opt; open = false }
            }
        }
    }
}

class ColorView(override val setting: ColorSetting) : SettingView(setting) {
    private val allowAlpha = privateField(setting, "allowAlpha") as? Boolean ?: false
    private var open = privateField(setting, "startExpanded") as? Boolean ?: false
    private val openAnim = Anim(250f, open); private var progress = 0f
    private val hex = TextField(if (allowAlpha) 8 else 6, { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) { setting.applyHex(it) }
    override fun height() = rowHeight(22) + (126 * progress).roundToInt()

    override fun draw(ui: Ui, x: Int, y: Int) {
        progress = openAnim.update(open); val color = setting.value; val h = rowHeight(22)
        label(ui, x, y, h, 22)
        val sx1 = x + RIGHT; val sx0 = sx1 - 22; val sy = y + (h - 13) / 2
        ui.g.roundedRectOutlined(sx0, sy, sx1, sy + 13, color.rgba, color.withAlpha(1f).darker().rgba, 1.5f, Theme.RADIUS)
        ui.click(sx0, sy, sx1, sy + 13) { open = !open }; ui.click(x, y, x + Theme.WIDTH, y + h) { open = !open }
        if (progress <= 0f) return
        if (AdmClickGui.focus !== hex) hex.set(color.hex(allowAlpha))
        val top = y + h
        ui.clipped(x, top, x + Theme.WIDTH, top + (126 * progress).roundToInt()) {
            val px0 = x + Theme.PAD; val svx1 = x + RIGHT - 13 * if (allowAlpha) 2 else 1; val py0 = top + 3; val py1 = py0 + 100
            ui.g.roundedGradient(px0, py0, svx1, py1, Theme.WHITE, color.hsbMax().rgba, GradientDirection.LEFT_TO_RIGHT, ROUND2)
            ui.g.roundedGradient(px0, py0, svx1, py1, Colors.TRANSPARENT.rgba, Colors.BLACK.rgba, GradientDirection.TOP_TO_BOTTOM, ROUND2)
            ui.g.circle(px0 + (color.saturation * (svx1 - px0)).roundToInt(), py0 + ((1f - color.brightness) * 100).roundToInt(), 4f, Theme.WHITE)
            dragArea(ui, px0, py0, svx1, py1) { fx, fy -> setting.value = Color(setting.value.hue, fx, 1f - fy, setting.value.alphaFloat) }

            val hx0 = svx1 + 3
            ui.g.roundedTexture(hx0, py0, hx0 + 10, py1, HUE, corners = ROUND2); marker(ui, hx0, py0, color.hue)
            dragArea(ui, hx0, py0, hx0 + 10, py1) { _, fy -> setting.value = Color(fy, setting.value.saturation, setting.value.brightness, setting.value.alphaFloat) }

            if (allowAlpha) {
                val ax0 = hx0 + 13
                ui.g.roundedGradient(ax0, py0, ax0 + 10, py1, Colors.TRANSPARENT.rgba, color.withAlpha(1f).rgba, GradientDirection.TOP_TO_BOTTOM, ROUND2)
                marker(ui, ax0, py0, color.alphaFloat)
                dragArea(ui, ax0, py0, ax0 + 10, py1) { _, fy -> setting.value = setting.value.withAlpha(fy) }
            }
            val fy0 = py1 + 3; hex.draw(ui, px0, fy0, px0 + 60, fy0 + 16, centered = true)
            for (slot in 0 until 4) {
                val fx0 = x + RIGHT - (4 - slot) * 16 - (3 - slot) * 3; val saved = ClickGUIModule.favoriteColors[slot]
                ui.g.roundedRectOutlined(fx0, fy0, fx0 + 16, fy0 + 16, saved?.rgba ?: Theme.background.withAlpha(0.4f).rgba, Theme.surface.rgba, 1f, ROUND3)
                ui.tooltip(fx0, fy0, fx0 + 16, fy0 + 16, "Left click to use, right click to save the current colour here.")
                ui.click(fx0, fy0, fx0 + 16, fy0 + 16, right = { ClickGUIModule.favoriteColors[slot] = setting.value.copy() }) {
                    ClickGUIModule.favoriteColors[slot]?.let { setting.value = it.copy() }
                }
            }
        }
    }
    private fun marker(ui: Ui, bx: Int, by: Int, p: Float) { val my = by + (p * 100).roundToInt(); ui.g.roundedRect(bx - 1, my - 2, bx + 11, my + 2, Theme.WHITE, 2f) }
    private fun dragArea(ui: Ui, x0: Int, y0: Int, x1: Int, y1: Int, onMove: (Float, Float) -> Unit) {
        val move = { mx: Double, my: Double -> onMove(((mx - x0) / (x1 - x0)).toFloat().coerceIn(0f, 1f), ((my - y0) / (y1 - y0)).toFloat().coerceIn(0f, 1f)) }
        ui.hit(x0, y0, x1, y1) { btn, mx, my -> if (btn != InputConstants.MOUSE_BUTTON_LEFT) false else { move(mx, my); AdmClickGui.drag(move); true } }
    }
    private companion object { val HUE = tex("huegradient.png") }
}

class KeybindView(override val setting: KeybindSetting) : SettingView(setting) {
    private val hover = Anim(150f); val listening get() = AdmClickGui.focus === this
    private var cachedKey: InputConstants.Key? = null; private var cachedName = ""; private var cachedW = 0
    private fun keyName() = if (listening) "..." else setting.value.let { k ->
        if (k != cachedKey) { cachedKey = k; cachedName = k.displayName.string; cachedW = pillWidth(cachedName) }; cachedName
    }
    private fun keyWidth() = if (listening) pillWidth("...") else { keyName(); cachedW }
    override fun height() = rowHeight(keyWidth())
    fun bindMouse(button: Int) { setting.value = InputConstants.Type.MOUSE.getOrCreate(button); AdmClickGui.unfocus() }
    override fun draw(ui: Ui, x: Int, y: Int) {
        val name = keyName(); val pw = keyWidth(); val h = rowHeight(pw); label(ui, x, y, h, pw)
        val pill = ui.pill(name, x + RIGHT, y + (h - PILL_H) / 2, PILL_H, if (listening) Colors.MINECRAFT_YELLOW.rgba else Theme.WHITE, hover)
        ui.hit(pill.x0, pill.y0, pill.x1, pill.y1, owner = this) { btn, _, _ ->
            when { listening -> bindMouse(btn); btn == InputConstants.MOUSE_BUTTON_LEFT -> AdmClickGui.focus(this); else -> return@hit false }; true
        }
    }
    fun bind(event: KeyEvent) {
        when (event.key()) { InputConstants.KEY_ESCAPE, InputConstants.KEY_BACKSPACE -> setting.value = InputConstants.UNKNOWN; InputConstants.KEY_RETURN -> Unit; else -> setting.value = InputConstants.getKey(event) }
        AdmClickGui.unfocus()
    }
}

class StringView(override val setting: StringSetting) : SettingView(setting) {
    private val placeholder = privateField(setting, "placeholder") as? String ?: ""
    private val field = TextField(setting.length) { setting.value = it }
    override fun height() = rowHeight(0, 14) + 23
    override fun draw(ui: Ui, x: Int, y: Int) {
        val head = rowHeight(0, 14); label(ui, x, y, head)
        if (AdmClickGui.focus !== field) field.set(setting.value)
        field.draw(ui, x + Theme.PAD, y + head, x + RIGHT, y + head + 20, placeholder)
    }
}

class ActionView(override val setting: ActionSetting) : SettingView(setting) {
    private val hover = Anim(150f); override fun height() = Theme.SETTING
    override fun draw(ui: Ui, x: Int, y: Int) {
        ui.button(setting.name, x + 3, y + 1, x + Theme.WIDTH - 3, y + Theme.SETTING - 1, hover) { setting.action() }
        ui.tooltip(x, y, x + Theme.WIDTH, y + Theme.SETTING, setting.description)
    }
}

class DropdownView(override val setting: DropdownSetting) : SettingView(setting) {
    private val turn = Anim(200f, setting.value); private val hover = Anim(150f)
    override fun height() = rowHeight(ICON, Theme.DROPDOWN)
    override fun draw(ui: Ui, x: Int, y: Int) {
        val rh = height(); label(ui, x, y, rh, ICON)
        ui.icon(CHEVRON, x + RIGHT - ICON, y + (rh - ICON) / 2, ICON, hover.update(ui.hovered(x, y, x + Theme.WIDTH, y + rh)), turn.update(setting.value) * (PI / 2).toFloat())
        val toggle = { setting.value = !setting.value }; ui.click(x, y, x + Theme.WIDTH, y + rh, right = toggle, left = toggle)
    }
    private companion object { val CHEVRON = tex("chevron.png") }
}

class HudView(override val setting: HUDSetting) : SettingView(setting) {
    private val toggleable = privateField(setting, "toggleable") as? Boolean ?: false
    private val anim = Anim(200f, setting.hud.enabled); private val switchHover = Anim(150f); private val iconHover = Anim(150f)
    private val control = ICON + if (toggleable) 6 + SWITCH_W else 0
    override fun height() = rowHeight(control)
    override fun draw(ui: Ui, x: Int, y: Int) {
        val h = height(); label(ui, x, y, h, control); val ix = x + RIGHT - ICON; val iy = y + (h - ICON) / 2
        ui.icon(MOVE, ix, iy, ICON, iconHover.update(ui.hovered(ix, iy, ix + ICON, iy + ICON)))
        ui.tooltip(ix, iy, ix + ICON, iy + ICON, "Open the HUD editor.")
        ui.click(ix, iy, ix + ICON, iy + ICON) { mc.setScreenAndShow(HudManager) }
        if (toggleable) ui.switch(ix - 6 - SWITCH_W, y + (h - SWITCH_H) / 2, setting.hud.enabled, anim, switchHover) { setting.hud.enabled = !setting.hud.enabled }
    }
    private companion object { val MOVE = tex("movementicon.png") }
}

class PlainView(setting: RenderableSetting<*>) : SettingView(setting) {
    override fun height() = rowHeight(0)
    override fun draw(ui: Ui, x: Int, y: Int) { label(ui, x, y, height(), color = Theme.muted) }
}
