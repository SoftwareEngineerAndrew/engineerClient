package com.engineerclient.gui

import adm.ec.AdmMod.mc
import com.mojang.blaze3d.platform.InputConstants
import adm.ec.settings.RenderableSetting
import adm.ec.settings.Setting
import adm.ec.settings.impl.*
import adm.ec.features.impl.render.ClickGUIModule
import adm.ec.utils.Color
import adm.ec.utils.Color.Companion.darker
import adm.ec.utils.Color.Companion.hsbMax
import adm.ec.utils.Color.Companion.withAlpha
import adm.ec.utils.Colors
import adm.ec.utils.render.*
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import kotlin.math.PI
import kotlin.math.roundToInt

private const val LABEL_GAP = 4

private class WrappedLabel(private val text: String) {
    private var cachedRoom = -1
    private var lines: List<net.minecraft.util.FormattedCharSequence> = emptyList()

    private fun ensure(room: Int) {
        val w = room.coerceAtLeast(1)
        if (w == cachedRoom) return
        cachedRoom = w
        lines = mc.font.split(Component.literal(text), w)
    }

    fun height(room: Int, min: Int): Int {
        ensure(room)
        return maxOf(min, lines.size * mc.font.lineHeight + 4)
    }

    fun draw(g: GuiGraphicsExtractor, x: Int, y: Int, h: Int, room: Int, color: Int) {
        ensure(room)
        val lh = mc.font.lineHeight
        val startY = y + (h - lines.size * lh) / 2
        for (i in lines.indices) {
            g.text(mc.font, lines[i], x, startY + i * lh, color, false)
        }
    }
}

private enum class GradientDirection {
    LEFT_TO_RIGHT,
    TOP_TO_BOTTOM,
}

private fun NumberSetting<*>.nudge(dir: Int) {
    val step = if (increment > 0.0) increment else (max - min) / 40.0
    setFromDouble(valueDouble + dir * step)
}

private fun GuiGraphicsExtractor.roundedRectClipped(
    x1: Int, y1: Int, x2: Int, y2: Int,
    cx1: Int, cy1: Int, cx2: Int, cy2: Int,
    color: Int, corners: Corners,
) {
    if (cx2 <= cx1 || cy2 <= cy1) return
    pushScissor(cx1, cy1, cx2, cy2) {
        roundedRect(x1, y1, x2, y2, color, corners)
    }
}

private fun GuiGraphicsExtractor.circle(cx: Int, cy: Int, r: Float, color: Int) {
    val ri = r.roundToInt().coerceAtLeast(1)
    fill(cx - ri, cy - ri, cx + ri, cy + ri, color)
}

private fun GuiGraphicsExtractor.roundedTexture(
    x1: Int, y1: Int, x2: Int, y2: Int,
    texture: Identifier, corners: Corners = Corners(0f),
) {
    val w = x2 - x1
    val h = y2 - y1
    if (w <= 0 || h <= 0) return
    blit(RenderPipelines.GUI_TEXTURED, texture, x1, y1, 0f, 0f, w, h, w, h)
}

private fun GuiGraphicsExtractor.roundedGradient(
    x1: Int, y1: Int, x2: Int, y2: Int,
    startColor: Int, endColor: Int,
    direction: GradientDirection, corners: Corners,
) {
    val w = x2 - x1
    val h = y2 - y1
    if (w <= 0 || h <= 0) return
    when (direction) {
        GradientDirection.LEFT_TO_RIGHT -> {
            val steps = w.coerceAtMost(24)
            for (i in 0 until steps) {
                val sx0 = x1 + i * w / steps
                val sx1 = x1 + (i + 1) * w / steps
                val t = if (steps <= 1) 0f else i.toFloat() / (steps - 1)
                fill(sx0, y1, sx1, y2, blend(startColor, endColor, t))
            }
        }
        GradientDirection.TOP_TO_BOTTOM -> {
            val steps = h.coerceAtMost(24)
            for (i in 0 until steps) {
                val sy0 = y1 + i * h / steps
                val sy1 = y1 + (i + 1) * h / steps
                val t = if (steps <= 1) 0f else i.toFloat() / (steps - 1)
                fill(x1, sy0, x2, sy1, blend(startColor, endColor, t))
            }
        }
    }
}

abstract class SettingView(base: RenderableSetting<*>) {
    open val setting: RenderableSetting<*> = base
    // subclasses override `setting`; still null during this ctor
    val shown = Anim(200f, base.isVisible)
    abstract fun height(): Int
    abstract fun draw(ui: Ui, x: Int, y: Int)

    open fun key(event: KeyEvent, hovered: Boolean): Boolean = false

    private val wrapped by lazy { WrappedLabel(setting.name) }

    private fun room(control: Int) = Theme.INNER - if (control > 0) control + LABEL_GAP else 0

    protected fun rowHeight(control: Int, min: Int = Theme.SETTING) = wrapped.height(room(control), min)

    // every view draws its name through here, so a red setting is red whatever its type; an explicit colour (muted) wins
    protected fun label(ui: Ui, x: Int, y: Int, h: Int, control: Int = 0, color: Int = setting.labelColor ?: Theme.WHITE) {
        wrapped.draw(ui.g, x + Theme.PAD, y, h, room(control), color)
        ui.tooltip(x, y, x + Theme.WIDTH, y + h, setting.description)
    }

    companion object {
        fun of(s: RenderableSetting<*>): SettingView = when (s) {
            is BooleanSetting -> BooleanView(s)
            is NumberSetting<*> -> NumberView(s)
            is SelectorSetting<*> -> SelectorView(s)
            is StringSelectorSetting -> StringSelectorView(s)
            is ColorSetting -> ColorView(s)
            is KeybindSetting -> KeybindView(s)
            is StringSetting -> StringView(s)
            is ActionSetting -> ActionView(s)
            is DropdownSetting -> DropdownView(s)
            is HUDSetting -> HudView(s)
            else -> PlainView(s)
        }

        fun privateField(owner: Any, name: String): Any? = runCatching {
            owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)
        }.getOrNull()
    }
}

private const val SWITCH_W = 24
private const val SWITCH_H = 13
private const val PILL_H = 14
private const val ICON = 13
private val ROUND = Corners(Theme.RADIUS)
private val ROUND2 = Corners(2f)
private val ROUND3 = Corners(3f)
private val SWITCH_CORNERS = Corners(SWITCH_H / 2f)

fun Ui.switch(x: Int, y: Int, on: Boolean, anim: Anim, hoverAnim: Anim, onClick: () -> Unit) {
    val w = SWITCH_W
    val h = SWITCH_H
    val hover = hoverAnim.update(hovered(x, y, x + w, y + h))
    val p = anim.update(on)
    val corners = SWITCH_CORNERS
    g.roundedRectOutlined(x, y, x + w, y + h, Theme.surface.hoverTint(hover), Theme.accent.rgba, 1.2f, corners)
    if (p > 0f) g.roundedRectClipped(x, y, x + w, y + h, x, y, x + (w * p).roundToInt(), y + h, Theme.accent.hoverTint(hover), corners)
    g.circle(x + h / 2 + ((w - h) * p).roundToInt(), y + h / 2, h / 2f - 2.5f, Theme.WHITE)
    click(x - 2, y - 2, x + w + 2, y + h + 2) { onClick() }
}

private fun pillWidth(text: String) = mc.font.width(text) + Theme.PAD * 2

fun Ui.pill(text: String, right: Int, y: Int, h: Int, color: Int = Theme.WHITE, hoverAnim: Anim): Rect {
    val w = font.width(text) + Theme.PAD * 2
    val x0 = right - w
    val hover = hoverAnim.update(hovered(x0, y, right, y + h))
    g.roundedRectOutlined(x0, y, right, y + h, Theme.surface.hoverTint(hover, 1.25f), Theme.accent.rgba, 1f, ROUND)
    text(text, x0 + Theme.PAD, y + (h - 8) / 2, color)
    return Rect(x0, y, right, y + h)
}

fun Ui.button(text: String, x0: Int, y0: Int, x1: Int, y1: Int, hoverAnim: Anim, onClick: () -> Unit) {
    val hover = hoverAnim.update(hovered(x0, y0, x1, y1))
    g.roundedRectOutlined(x0, y0, x1, y1, Theme.surface.hoverTint(hover), Theme.accent.rgba, 1f, ROUND)
    textCentered(text, x0, y0, x1, y1)
    click(x0, y0, x1, y1) { onClick() }
}

fun Ui.icon(texture: Identifier, x: Int, y: Int, size: Int, hover: Float, rotation: Float = 0f) {
    val pose = g.pose()
    pose.pushMatrix()
    pose.translate(x + size / 2f, y + size / 2f)
    pose.scale(1f + 0.15f * hover)
    pose.rotate(rotation)
    pose.translate(-size / 2f, -size / 2f)
    g.roundedTexture(0, 0, size, size, texture)
    pose.popMatrix()
}

private val RIGHT = Theme.WIDTH - Theme.PAD

class BooleanView(override val setting: BooleanSetting) : SettingView(setting) {
    private val anim = Anim(200f, setting.enabled)
    private val hover = Anim(150f)
    override fun height() = rowHeight(SWITCH_W)
    override fun draw(ui: Ui, x: Int, y: Int) {
        val h = height()
        label(ui, x, y, h, SWITCH_W)
        ui.switch(x + RIGHT - SWITCH_W, y + (h - SWITCH_H) / 2, setting.enabled, anim, hover) { setting.enabled = !setting.enabled }
        ui.click(x, y, x + Theme.WIDTH, y + h) { setting.enabled = !setting.enabled }
    }
}

@Suppress("UNCHECKED_CAST")
class NumberView(override val setting: NumberSetting<*>) : SettingView(setting) {
    private val fill = Follow(setting.percent.toFloat())
    private val knob = Anim(150f)
    private var dragging = false
    private val field = TextField(16, { it.isDigit() || it == '.' || it == '-' })

    init {
        field.onDone = {
            field.text.toDoubleOrNull()?.let { setting.setFromDouble(it) }
        }
    }

    private val control get() = if (AdmClickGui.focus === field) FIELD_W else mc.font.width(setting.display)
    private val head get() = rowHeight(control, HEAD)

    override fun height() = head + 13

    override fun draw(ui: Ui, x: Int, y: Int) {
        val head = head
        label(ui, x, y, head, control)
        if (AdmClickGui.focus === field) {
            val fy = y + (head - 13) / 2
            field.draw(ui, x + RIGHT - FIELD_W, fy, x + RIGHT, fy + 13, radius = 3f)
        } else {
            val w = ui.font.width(setting.display)
            val textY = y + (head - 8) / 2
            ui.text(setting.display, x + RIGHT - w, textY)
            ui.click(x + RIGHT - w - 3, textY - 3, x + RIGHT + 2, textY + 11) {
                field.set(setting.value.toString().removeSuffix(".0"))
                AdmClickGui.focus(field)
            }
        }

        val x0 = x + Theme.PAD
        val x1 = x + RIGHT
        val ty = y + head + 3
        val hovered = ui.hovered(x0 - 2, ty - 4, x1 + 2, ty + 8)
        val p = if (dragging) fill.update(setting.percent.toFloat(), 1000f) else fill.update(setting.percent.toFloat())
        val k = knob.update(dragging || hovered)
        val track = ROUND3
        ui.g.roundedRect(x0, ty, x1, ty + 6, Theme.surface.rgba, track)
        val filled = ((x1 - x0) * p).roundToInt()
        if (filled > 0) ui.g.roundedRectClipped(x0, ty, x1, ty + 6, x0, ty, x0 + filled, ty + 6, Theme.accent.rgba, track)
        ui.g.circle(x0 + filled, ty + 3, 4f + 1.5f * k, Theme.WHITE)

        val seek = { mx: Double ->
            val f = ((mx - x0) / (x1 - x0)).coerceIn(0.0, 1.0)
            setting.setFromDouble(setting.min + f * (setting.max - setting.min))
        }
        ui.hit(x0 - 4, ty - 4, x1 + 4, ty + 9) { button, mx, _ ->
            if (button != InputConstants.MOUSE_BUTTON_LEFT) return@hit false
            dragging = true
            seek(mx)
            AdmClickGui.drag({ dx, _ -> seek(dx) }) { dragging = false }
            true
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

    private companion object {
        const val HEAD = 15
        const val FIELD_W = 52
    }
}

private val OPTION_LABEL_CACHE = java.util.IdentityHashMap<Enum<*>, String>()

val Enum<*>.optionLabel: String
    get() = OPTION_LABEL_CACHE.getOrPut(this) {
        toString().takeIf { it != name } ?: name.split('_').joinToString(" ") { w -> w.lowercase().replaceFirstChar { it.uppercase() } }
    }

@Suppress("UNCHECKED_CAST")
class SelectorView(override val setting: SelectorSetting<*>) : SettingView(setting) {
    private var open = false
    private val openAnim = Anim(220f)
    private val hover = Anim(150f)
    private var progress = 0f
    private val listHeight get() = setting.options.size * OPTION + 5

    private var cachedOption: Enum<*>? = null
    private var cachedControlW = 0

    private val control: Int
        get() {
            val v = setting.value
            if (v !== cachedOption) {
                cachedOption = v
                cachedControlW = pillWidth(v.optionLabel)
            }
            return cachedControlW
        }

    private val longestWordWidth by lazy {
        setting.name.split(' ').maxOfOrNull { mc.font.width(it) } ?: 0
    }

    private fun isStacked(ctrl: Int): Boolean {
        val avail = Theme.INNER - ctrl - LABEL_GAP
        return avail < MIN_SIDE_LABEL || longestWordWidth > avail
    }

    private fun headerHeight(ctrl: Int): Int =
        if (isStacked(ctrl)) rowHeight(0, STACK_HEAD) + PILL_H + 4 else rowHeight(ctrl)

    override fun height() = headerHeight(control) + (listHeight * progress).roundToInt()

    override fun draw(ui: Ui, x: Int, y: Int) {
        progress = openAnim.update(open)
        val ctrl = control
        val h = headerHeight(ctrl)
        val pillY: Int
        if (isStacked(ctrl)) {
            val head = rowHeight(0, STACK_HEAD)
            label(ui, x, y, head, 0)
            pillY = y + head + 1
        } else {
            label(ui, x, y, h, ctrl)
            pillY = y + (h - PILL_H) / 2
        }
        val pill = ui.pill(setting.value.optionLabel, x + RIGHT, pillY, PILL_H, hoverAnim = hover)
        ui.click(pill.x0, pill.y0, pill.x1, pill.y1, right = { setting.step(1) }) { open = !open }
        if (progress <= 0f) return
        val top = y + h
        val x0 = x + 4
        val x1 = x + Theme.WIDTH - 4
        ui.clipped(x, top, x + Theme.WIDTH, top + (listHeight * progress).roundToInt()) {
            ui.g.roundedRect(x0, top, x1, top + setting.options.size * OPTION, Theme.surface.rgba, Theme.RADIUS)
            setting.options.forEachIndexed { i, option ->
                val oy = top + i * OPTION
                if (i < setting.options.lastIndex) ui.g.fill(x0 + 10, oy + OPTION, x1 - 10, oy + OPTION + 1, Colors.MINECRAFT_DARK_GRAY.rgba)
                if (ui.hovered(x0, oy, x1, oy + OPTION)) ui.g.roundedOutline(x0, oy, x1, oy + OPTION + 1, Theme.accent.rgba, 1.5f, Theme.RADIUS)
                ui.textCentered(option.optionLabel, x0, oy, x1, oy + OPTION, if (option == setting.value) Theme.accent.rgba else Theme.WHITE)
                ui.click(x0, oy, x1, oy + OPTION) {
                    (setting as Setting<Any?>).value = option
                    open = false
                }
            }
        }
    }

    private companion object {
        const val OPTION = 16
        const val MIN_SIDE_LABEL = 62
        const val STACK_HEAD = 14
    }
}

class StringSelectorView(override val setting: StringSelectorSetting) : SettingView(setting) {
    private var open = false
    private val openAnim = Anim(220f)
    private val hover = Anim(150f)
    private var progress = 0f
    private val listHeight get() = setting.options.size * OPTION + 5

    private val longestWordWidth by lazy {
        setting.name.split(' ').maxOfOrNull { mc.font.width(it) } ?: 0
    }

    private fun isStacked(ctrl: Int): Boolean {
        val avail = Theme.INNER - ctrl - LABEL_GAP
        return avail < MIN_SIDE_LABEL || longestWordWidth > avail
    }

    private fun headerHeight(ctrl: Int): Int =
        if (isStacked(ctrl)) rowHeight(0, STACK_HEAD) + PILL_H + 4 else rowHeight(ctrl)

    override fun height() = headerHeight(pillWidth(setting.value)) + (listHeight * progress).roundToInt()

    override fun draw(ui: Ui, x: Int, y: Int) {
        progress = openAnim.update(open)
        val ctrl = pillWidth(setting.value)
        val h = headerHeight(ctrl)
        val pillY: Int
        if (isStacked(ctrl)) {
            val head = rowHeight(0, STACK_HEAD)
            label(ui, x, y, head, 0)
            pillY = y + head + 1
        } else {
            label(ui, x, y, h, ctrl)
            pillY = y + (h - PILL_H) / 2
        }
        val pill = ui.pill(setting.value, x + RIGHT, pillY, PILL_H, hoverAnim = hover)
        ui.click(pill.x0, pill.y0, pill.x1, pill.y1, right = { setting.step(1) }) { open = !open }
        if (progress <= 0f) return
        val top = y + h
        val x0 = x + 4
        val x1 = x + Theme.WIDTH - 4
        ui.clipped(x, top, x + Theme.WIDTH, top + (listHeight * progress).roundToInt()) {
            ui.g.roundedRect(x0, top, x1, top + setting.options.size * OPTION, Theme.surface.rgba, Theme.RADIUS)
            setting.options.forEachIndexed { i, option ->
                val oy = top + i * OPTION
                if (i < setting.options.lastIndex) ui.g.fill(x0 + 10, oy + OPTION, x1 - 10, oy + OPTION + 1, Colors.MINECRAFT_DARK_GRAY.rgba)
                if (ui.hovered(x0, oy, x1, oy + OPTION)) ui.g.roundedOutline(x0, oy, x1, oy + OPTION + 1, Theme.accent.rgba, 1.5f, Theme.RADIUS)
                ui.textCentered(option, x0, oy, x1, oy + OPTION, if (option == setting.value) Theme.accent.rgba else Theme.WHITE)
                ui.click(x0, oy, x1, oy + OPTION) {
                    setting.value = option
                    open = false
                }
            }
        }
    }

    private companion object {
        const val OPTION = 16
        const val MIN_SIDE_LABEL = 62
        const val STACK_HEAD = 14
    }
}

class ColorView(override val setting: ColorSetting) : SettingView(setting) {
    private val allowAlpha = setting.allowAlpha
    private var open = false
    private val openAnim = Anim(250f, open)
    private var progress = 0f
    private var cachedHue = setting.value.hue
    private val hex = TextField(if (allowAlpha) 8 else 6, { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
        if (it.length == 6 || it.length == 8) setting.value = Color(it)
    }

    override fun height() = rowHeight(SWATCH) + (PICKER_TOTAL * progress).roundToInt()

    override fun draw(ui: Ui, x: Int, y: Int) {
        progress = openAnim.update(open)
        val color = setting.value
        if (color.saturation > 0f && color.brightness > 0f) cachedHue = color.hue
        val h = rowHeight(SWATCH)
        label(ui, x, y, h, SWATCH)
        val sx1 = x + RIGHT
        val sx0 = sx1 - SWATCH
        val sy = y + (h - 13) / 2
        ui.g.roundedRectOutlined(sx0, sy, sx1, sy + 13, color.rgba, color.withAlpha(1f).darker().rgba, 1.5f, Theme.RADIUS)
        ui.click(sx0, sy, sx1, sy + 13) { open = !open }
        ui.click(x, y, x + Theme.WIDTH, y + h) { open = !open }
        if (progress <= 0f) return
        if (AdmClickGui.focus !== hex) hex.set(if (allowAlpha) color.hex else color.hex.takeLast(6))

        val top = y + h
        ui.clipped(x, top, x + Theme.WIDTH, top + (PICKER_TOTAL * progress).roundToInt()) {
            val px0 = x + Theme.PAD
            val bars = if (allowAlpha) 2 else 1
            val svx1 = x + RIGHT - (BAR + GAP) * bars
            val py0 = top + GAP
            val py1 = py0 + PICKER_H

            val maxHueColor = Color.fromHSB(cachedHue, 1f, 1f, 1f)
            ui.g.roundedGradient(px0, py0, svx1, py1, Theme.WHITE, maxHueColor.rgba, GradientDirection.LEFT_TO_RIGHT, ROUND2)
            ui.g.roundedGradient(px0, py0, svx1, py1, Colors.TRANSPARENT.rgba, Colors.BLACK.rgba, GradientDirection.TOP_TO_BOTTOM, ROUND2)
            ui.g.circle(px0 + (color.saturation * (svx1 - px0)).roundToInt(), py0 + ((1f - color.brightness) * PICKER_H).roundToInt(), 4f, Theme.WHITE)
            dragArea(ui, px0, py0, svx1, py1) { fx, fy -> setting.value = Color.fromHSB(cachedHue, fx, 1f - fy, setting.value.alphaFloat) }

            val hx0 = svx1 + GAP
            ui.g.roundedTexture(hx0, py0, hx0 + BAR, py1, HUE, corners = ROUND2)
            marker(ui, hx0, py0, cachedHue)
            dragArea(ui, hx0, py0, hx0 + BAR, py1) { _, fy ->
                cachedHue = fy
                setting.value = Color.fromHSB(fy, setting.value.saturation, setting.value.brightness, setting.value.alphaFloat)
            }

            if (allowAlpha) {
                val ax0 = hx0 + BAR + GAP
                for (cx in ax0 until (ax0 + BAR) step 4) {
                    for (cy in py0 until py1 step 4) {
                        val col = if (((cx - ax0) / 4 + (cy - py0) / 4) % 2 == 0) 0xFF8A8A8A.toInt() else 0xFF5A5A5A.toInt()
                        ui.g.fill(cx, cy, minOf(cx + 4, ax0 + BAR), minOf(cy + 4, py1), col)
                    }
                }
                ui.g.roundedGradient(ax0, py0, ax0 + BAR, py1, Colors.TRANSPARENT.rgba, color.withAlpha(1f).rgba, GradientDirection.TOP_TO_BOTTOM, ROUND2)
                marker(ui, ax0, py0, color.alphaFloat)
                dragArea(ui, ax0, py0, ax0 + BAR, py1) { _, fy -> setting.value = setting.value.withAlpha(fy) }
            }

            val fy0 = py1 + GAP
            hex.draw(ui, px0, fy0, px0 + 60, fy0 + FIELD, centered = true)
            for (slot in 0 until 4) {
                val fx0 = x + RIGHT - (4 - slot) * FIELD - (3 - slot) * GAP
                val saved = ClickGUIModule.favoriteColors[slot]
                ui.g.roundedRectOutlined(fx0, fy0, fx0 + FIELD, fy0 + FIELD, saved?.rgba ?: Theme.background.withAlpha(0.4f).rgba, Theme.surface.rgba, 1f, ROUND3)
                ui.tooltip(fx0, fy0, fx0 + FIELD, fy0 + FIELD, "Left click to use, right click to save the current colour here.")
                ui.click(fx0, fy0, fx0 + FIELD, fy0 + FIELD, right = { ClickGUIModule.favoriteColors[slot] = setting.value.copy() }) {
                    ClickGUIModule.favoriteColors[slot]?.let { setting.value = it.copy() }
                }
            }
        }
    }

    private fun marker(ui: Ui, bx: Int, by: Int, p: Float) {
        val my = by + (p * PICKER_H).roundToInt()
        ui.g.roundedRect(bx - 1, my - 2, bx + BAR + 1, my + 2, Theme.WHITE, 2f)
    }

    private fun dragArea(ui: Ui, x0: Int, y0: Int, x1: Int, y1: Int, onMove: (Float, Float) -> Unit) {
        val move = { mx: Double, my: Double ->
            onMove(((mx - x0) / (x1 - x0)).toFloat().coerceIn(0f, 1f), ((my - y0) / (y1 - y0)).toFloat().coerceIn(0f, 1f))
        }
        ui.hit(x0, y0, x1, y1) { button, mx, my ->
            if (button != InputConstants.MOUSE_BUTTON_LEFT) return@hit false
            move(mx, my)
            AdmClickGui.drag(move)
            true
        }
    }

    private companion object {
        val HUE: Identifier = Identifier.fromNamespaceAndPath("engineerclient", "textures/huegradient.png")
        const val SWATCH = 22
        const val GAP = 3
        const val BAR = 10
        const val PICKER_H = 100
        const val FIELD = 16
        const val PICKER_TOTAL = GAP + PICKER_H + GAP + FIELD + 4
    }
}

class KeybindView(override val setting: KeybindSetting) : SettingView(setting) {
    private val hover = Anim(150f)
    val listening get() = AdmClickGui.focus === this

    private val shownName get() = if (listening) "..." else setting.value.displayName.string

    override fun height() = rowHeight(pillWidth(shownName))

    fun bindMouse(button: Int) {
        setting.value = InputConstants.Type.MOUSE.getOrCreate(button)
        AdmClickGui.unfocus()
    }

    override fun draw(ui: Ui, x: Int, y: Int) {
        val name = shownName
        val h = rowHeight(pillWidth(name))
        label(ui, x, y, h, pillWidth(name))
        val pill = ui.pill(name, x + RIGHT, y + (h - PILL_H) / 2, PILL_H, if (listening) Colors.MINECRAFT_YELLOW.rgba else Theme.WHITE, hover)
        ui.hit(pill.x0, pill.y0, pill.x1, pill.y1, owner = this) { button, _, _ ->
            when {
                listening -> bindMouse(button)
                button == InputConstants.MOUSE_BUTTON_LEFT -> AdmClickGui.focus(this)
                else -> return@hit false
            }
            true
        }
    }

    fun bind(event: KeyEvent) {
        when (event.key()) {
            InputConstants.KEY_ESCAPE, InputConstants.KEY_BACKSPACE -> setting.value = InputConstants.UNKNOWN
            InputConstants.KEY_RETURN -> Unit
            else -> setting.value = InputConstants.getKey(event)
        }
        AdmClickGui.unfocus()
    }
}

class StringView(override val setting: StringSetting) : SettingView(setting) {
    private val placeholder = setting.placeholder
    private val field = TextField(setting.length) { setting.value = it }

    override fun height() = rowHeight(0, HEAD) + 20 + 3

    override fun draw(ui: Ui, x: Int, y: Int) {
        val head = rowHeight(0, HEAD)
        label(ui, x, y, head)
        if (AdmClickGui.focus !== field) field.set(setting.value)
        field.draw(ui, x + Theme.PAD, y + head, x + RIGHT, y + head + 20, placeholder)
    }

    private companion object {
        const val HEAD = 14
    }
}

class ActionView(override val setting: ActionSetting) : SettingView(setting) {
    private val hover = Anim(150f)
    override fun height() = Theme.SETTING
    override fun draw(ui: Ui, x: Int, y: Int) {
        ui.button(setting.name, x + 3, y + 1, x + Theme.WIDTH - 3, y + Theme.SETTING - 1, hover) { setting.invoke() }
        ui.tooltip(x, y, x + Theme.WIDTH, y + Theme.SETTING, setting.description)
    }
}

class DropdownView(override val setting: DropdownSetting) : SettingView(setting) {
    private val turn = Anim(200f, setting.value)
    private val hover = Anim(150f)
    override fun height() = rowHeight(ICON, Theme.DROPDOWN)
    override fun draw(ui: Ui, x: Int, y: Int) {
        val rh = height()
        label(ui, x, y, rh, ICON)
        val h = hover.update(ui.hovered(x, y, x + Theme.WIDTH, y + rh))
        ui.icon(CHEVRON, x + RIGHT - ICON, y + (rh - ICON) / 2, ICON, h, turn.update(setting.value) * (PI / 2).toFloat())
        val toggle = { setting.value = !setting.value }
        ui.click(x, y, x + Theme.WIDTH, y + rh, right = toggle, left = toggle)
    }

    private companion object {
        val CHEVRON: Identifier = Identifier.fromNamespaceAndPath("engineerclient", "textures/chevron.png")
    }
}

class HudView(override val setting: HUDSetting) : SettingView(setting) {
    private val toggleable = setting.toggleable
    private val anim = Anim(200f, setting.hud.enabled)
    private val switchHover = Anim(150f)
    private val iconHover = Anim(150f)

    private val control = ICON + if (toggleable) 6 + SWITCH_W else 0

    override fun height() = rowHeight(control)

    override fun draw(ui: Ui, x: Int, y: Int) {
        val h = height()
        label(ui, x, y, h, control)
        val ix = x + RIGHT - ICON
        val iy = y + (h - ICON) / 2
        ui.icon(MOVE, ix, iy, ICON, iconHover.update(ui.hovered(ix, iy, ix + ICON, iy + ICON)))
        ui.tooltip(ix, iy, ix + ICON, iy + ICON, "Move this HUD.")
        ui.click(ix, iy, ix + ICON, iy + ICON) { AdmClickGui.openKitEditor(adm.kit.menu.HudEditor) }
        if (toggleable) ui.switch(ix - 6 - SWITCH_W, y + (h - SWITCH_H) / 2, setting.hud.enabled, anim, switchHover) { setting.hud.enabled = !setting.hud.enabled }
    }

    private companion object {
        val MOVE: Identifier = Identifier.fromNamespaceAndPath("engineerclient", "textures/movementicon.png")
    }
}

class PlainView(setting: RenderableSetting<*>) : SettingView(setting) {
    override fun height() = rowHeight(0)
    override fun draw(ui: Ui, x: Int, y: Int) {
        label(ui, x, y, height(), color = Theme.muted)
    }
}
