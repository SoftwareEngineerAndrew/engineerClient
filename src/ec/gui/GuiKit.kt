package com.engineerclient.gui

import adm.ec.AdmMod.mc
import com.mojang.blaze3d.platform.InputConstants
import adm.ec.utils.Color
import adm.ec.utils.Color.Companion.brighter
import adm.ec.utils.Colors
import adm.ec.utils.render.Corners
import adm.ec.utils.render.roundedRectOutlined
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.util.ARGB
import kotlin.math.max
import kotlin.math.min

enum class Easing {
    LINEAR {
        override fun at(t: Float): Float = t.coerceIn(0f, 1f)
    },
    EASE_IN_OUT {
        override fun at(t: Float): Float {
            val c = t.coerceIn(0f, 1f)
            return if (c < 0.5f) 4f * c * c * c else 1f - (-2f * c + 2f) * (-2f * c + 2f) * (-2f * c + 2f) / 2f
        }
    };
    abstract fun at(t: Float): Float
}

object Theme {
    const val WIDTH = 138
    const val ROW = 21
    const val SETTING = 19
    const val MODULE = 19
    const val DROPDOWN = 17
    const val PAD = 6
    const val RADIUS = 5f
    const val CAP = 5
    const val INNER = WIDTH - PAD * 2

    const val clickGuiScale = 2f

    val background: Color get() = Colors.gray26
    val surface: Color get() = Colors.gray38
    val accent: Color get() = adm.ec.clickgui.GuiTheme.accent
    val shadow = Color(0, 0, 0, 0.4f).rgba
    val muted = Colors.MINECRAFT_GRAY.rgba
    const val WHITE = -1
    // name colour of a red toggle (RenderableSetting.red: knowingly changes what Hypixel sees; AGENTS.md server invisibility 5)
    val red = Colors.MINECRAFT_RED.rgba
}

fun blend(from: Int, to: Int, t: Float): Int = if (t <= 0f) from else if (t >= 1f) to else ARGB.srgbLerp(t, from, to)
fun Color.hoverTint(t: Float, factor: Float = 1.3f): Int = if (t <= 0f) rgba else blend(rgba, brighter(factor).rgba, t)

class Anim(private val ms: Float, start: Boolean = false, private val easing: Easing = Easing.EASE_IN_OUT) {
    private var raw = if (start) 1f else 0f
    private var last = System.nanoTime()

    fun update(target: Boolean): Float {
        val now = System.nanoTime()
        val step = (now - last) / 1_000_000f / ms
        last = now
        raw = if (target) min(1f, raw + step) else max(0f, raw - step)
        return easing.at(raw)
    }

    fun snap(target: Boolean) {
        raw = if (target) 1f else 0f
        last = System.nanoTime()
    }
}

class Follow(var value: Float) {
    private var last = System.nanoTime()
    fun update(target: Float, rate: Float = 18f): Float {
        val now = System.nanoTime()
        val dt = ((now - last) / 1e9f).coerceAtMost(0.1f)
        last = now
        value += (target - value) * min(1f, dt * rate)
        if (kotlin.math.abs(target - value) < 0.05f) value = target
        return value
    }
}

class Rect(val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
    fun contains(x: Double, y: Double) = x >= x0 && x < x1 && y >= y0 && y < y1
    fun intersect(o: Rect) = Rect(max(x0, o.x0), max(y0, o.y0), min(x1, o.x1), min(y1, o.y1))
}

// screen checks newest first
class Hit(val rect: Rect, val owner: Any?, val onPress: (button: Int, x: Double, y: Double) -> Boolean)

class Ui(val g: GuiGraphicsExtractor, val mouseX: Double, val mouseY: Double, val hits: MutableList<Hit>) {
    private val clips = ArrayDeque<Rect>()
    var hoverEnabled = true
    val font get() = mc.font

    val clip: Rect? get() = clips.lastOrNull()

    fun pushClip(x0: Int, y0: Int, x1: Int, y1: Int) {
        val r = Rect(x0, y0, x1, y1).let { r -> clip?.intersect(r) ?: r }
        clips.addLast(r)
        g.enableScissor(r.x0, r.y0, max(r.x0, r.x1), max(r.y0, r.y1))
    }

    fun popClip() {
        clips.removeLast()
        g.disableScissor()
    }

    inline fun clipped(x0: Int, y0: Int, x1: Int, y1: Int, block: () -> Unit) {
        pushClip(x0, y0, x1, y1)
        try { block() } finally { popClip() }
    }

    fun hovered(x0: Int, y0: Int, x1: Int, y1: Int): Boolean =
        hoverEnabled && Rect(x0, y0, x1, y1).contains(mouseX, mouseY) && clip?.contains(mouseX, mouseY) != false

    fun hit(x0: Int, y0: Int, x1: Int, y1: Int, owner: Any? = null, onPress: (button: Int, x: Double, y: Double) -> Boolean) {
        val r = Rect(x0, y0, x1, y1).let { r -> clip?.intersect(r) ?: r }
        if (r.x1 > r.x0 && r.y1 > r.y0) hits += Hit(r, owner, onPress)
    }

    fun click(x0: Int, y0: Int, x1: Int, y1: Int, owner: Any? = null, right: (() -> Unit)? = null, left: (() -> Unit)? = null) =
        hit(x0, y0, x1, y1, owner) { button, _, _ ->
            when (button) {
                InputConstants.MOUSE_BUTTON_LEFT -> left?.invoke() != null
                InputConstants.MOUSE_BUTTON_RIGHT -> right?.invoke() != null
                else -> false
            }
        }

    fun text(s: String, x: Int, y: Int, color: Int = Theme.WHITE) = g.text(font, s, x, y, color, false)

    fun textCentered(s: String, x0: Int, y0: Int, x1: Int, y1: Int, color: Int = Theme.WHITE) =
        g.text(font, s, x0 + (x1 - x0 - font.width(s)) / 2, y0 + (y1 - y0 - 8) / 2, color, false)

    fun tooltip(x0: Int, y0: Int, x1: Int, y1: Int, text: String) {
        if (text.isNotBlank() && hovered(x0, y0, x1, y1)) AdmClickGui.offerTooltip(text, x1, y0)
    }
}

class TextField(
    var maxLength: Int,
    private val allowed: (Char) -> Boolean = { true },
    private val onChange: (String) -> Unit = {},
) {
    var text = ""
        private set
    var onDone: (() -> Unit)? = null
    // Ctrl+A: the whole text is selected; the next typed text, Backspace/Delete, paste or cut replaces / removes it
    var allSelected = false
        private set

    fun set(value: String) {
        text = value.filter(allowed).take(maxLength)
        allSelected = false
    }

    // focus gained or lost: a selection never outlives the edit it was made in
    fun deselect() {
        allSelected = false
    }

    private fun base(): String = if (allSelected) "" else text

    private fun edit(value: String) {
        allSelected = false
        val v = value.filter(allowed).take(maxLength)
        if (v == text) return
        text = v
        onChange(v)
    }

    fun char(event: CharacterEvent): Boolean {
        val s = event.codepointAsString()
        if (!event.isAllowedChatCharacter()) return false
        edit(base() + s)
        return true
    }

    fun key(event: KeyEvent): Boolean {
        when {
            event.key() == InputConstants.KEY_BACKSPACE ->
                edit(if (allSelected || event.hasControlDownWithQuirk()) "" else text.dropLast(1))
            event.key() == InputConstants.KEY_DELETE -> { if (allSelected) edit("") }
            event.isPaste -> edit(base() + mc.keyboardHandler.clipboard.replace("\n", ""))
            event.isCopy -> mc.keyboardHandler.clipboard = text
            event.isCut -> { mc.keyboardHandler.clipboard = text; edit("") }
            event.isSelectAll -> allSelected = text.isNotEmpty()
            event.key() == InputConstants.KEY_RETURN || event.key() == InputConstants.KEY_ESCAPE -> {
                AdmClickGui.unfocus()
            }
            // the cursor lives at the end: arrows / Home / End just drop the selection, like a text box's collapse
            event.isLeft || event.isRight || event.key() == InputConstants.KEY_HOME || event.key() == InputConstants.KEY_END -> allSelected = false
            else -> return false
        }
        return true
    }

    // fit re-measured only when text or box changes
    private var fitFor: String? = null
    private var fitRoom = -1
    private var fitText = ""
    private var fitW = 0
    private var corners = Corners(Theme.RADIUS)

    fun draw(ui: Ui, x0: Int, y0: Int, x1: Int, y1: Int, placeholder: String = "", centered: Boolean = false, radius: Float = Theme.RADIUS) {
        val focused = AdmClickGui.focus === this
        val hover = ui.hovered(x0, y0, x1, y1)
        if (corners.topLeft != radius) corners = Corners(radius)
        ui.g.roundedRectOutlined(x0, y0, x1, y1, Theme.surface.hoverTint(if (hover) 0.4f else 0f), if (focused) Theme.accent.brighter(1.3f).rgba else Theme.accent.rgba, 1f, corners)
        val shown = if (text.isEmpty() && !focused) placeholder else text
        val color = if (text.isEmpty() && !focused) Theme.muted else Theme.WHITE
        val room = x1 - x0 - 8
        if (shown != fitFor || room != fitRoom) {
            var v = shown
            while (ui.font.width(v) > room && v.isNotEmpty()) v = v.drop(1)
            fitFor = shown; fitRoom = room; fitText = v; fitW = ui.font.width(v)
        }
        val visible = fitText
        val tx = if (centered) x0 + (x1 - x0 - fitW) / 2 else x0 + 4
        val ty = y0 + (y1 - y0 - 8) / 2
        ui.clipped(x0 + 2, y0, x1 - 2, y1) {
            if (focused && allSelected) ui.g.fill(tx, ty - 1, tx + fitW, ty + 9, Theme.accent.rgba)
            ui.text(visible, tx, ty, color)
            if (focused && (System.currentTimeMillis() / 500) % 2 == 0L) {
                val cx = tx + if (text.isEmpty()) 0 else fitW
                ui.g.fill(cx, ty - 1, cx + 1, ty + 9, Theme.WHITE)
            }
        }
        ui.click(x0, y0, x1, y1, owner = this) { if (!focused) AdmClickGui.focus(this) }
    }
}
