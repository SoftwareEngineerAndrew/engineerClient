package com.engineerclient.gui

import com.engineerclient.EngineerClient.mc
import com.mojang.blaze3d.platform.InputConstants
import com.adm.features.impl.render.ClickGUIModule
import com.adm.utils.*
import com.adm.utils.Color.Companion.brighter
import com.adm.utils.render.*
import com.adm.utils.ui.animations.Easing
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.input.*
import net.minecraft.util.ARGB
import kotlin.math.*

object Theme {
    const val WIDTH = 140; const val ROW = 21; const val SETTING = 19; const val MODULE = 19
    const val DROPDOWN = 17; const val PAD = 6; const val RADIUS = 5f; const val CAP = 5; const val INNER = WIDTH - PAD * 2
    val background: Color get() = Colors.gray26
    val surface: Color get() = Colors.gray38
    val accent: Color get() = ClickGUIModule.clickGUIColor
    val shadow = Color(0, 0, 0, 0.4f).rgba
    val muted = Colors.MINECRAFT_GRAY.rgba
    const val WHITE = -1
}

fun blend(from: Int, to: Int, t: Float) = if (t <= 0f) from else if (t >= 1f) to else ARGB.srgbLerp(t, from, to)
fun Color.hoverTint(t: Float, factor: Float = 1.3f) = if (t <= 0f) rgba else blend(rgba, brighter(factor).rgba, t)

class Anim(private val ms: Float, start: Boolean = false, private val easing: Easing = Easing.EASE_IN_OUT) {
    private var raw = if (start) 1f else 0f
    private var last = System.nanoTime()
    fun update(target: Boolean): Float {
        val now = System.nanoTime(); val step = (now - last) / 1_000_000f / ms; last = now
        raw = if (target) min(1f, raw + step) else max(0f, raw - step)
        return easing.at(raw)
    }
    fun snap(target: Boolean) { raw = if (target) 1f else 0f; last = System.nanoTime() }
}

class Follow(var value: Float) {
    private var last = System.nanoTime()
    fun update(target: Float, rate: Float = 18f): Float {
        val now = System.nanoTime(); val dt = ((now - last) / 1e9f).coerceAtMost(0.1f); last = now
        value += (target - value) * min(1f, dt * rate)
        if (abs(target - value) < 0.05f) value = target
        return value
    }
}

class Rect(val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
    fun contains(x: Double, y: Double) = x >= x0 && x < x1 && y >= y0 && y < y1
    fun intersect(o: Rect) = Rect(max(x0, o.x0), max(y0, o.y0), min(x1, o.x1), min(y1, o.y1))
}

class Hit(val rect: Rect, val owner: Any?, val onPress: (button: Int, x: Double, y: Double) -> Boolean)

class Ui(val g: GuiGraphicsExtractor, val mouseX: Double, val mouseY: Double, val hits: MutableList<Hit>) {
    private val clips = ArrayDeque<Rect>()
    var hoverEnabled = true
    val font get() = mc.font
    val clip: Rect? get() = clips.lastOrNull()

    fun pushClip(x0: Int, y0: Int, x1: Int, y1: Int) {
        val r = Rect(x0, y0, x1, y1).let { clip?.intersect(it) ?: it }
        clips.addLast(r); g.pushScissor(r.x0, r.y0, max(r.x0, r.x1), max(r.y0, r.y1))
    }
    fun popClip() { clips.removeLast(); g.disableScissor() }
    inline fun clipped(x0: Int, y0: Int, x1: Int, y1: Int, block: () -> Unit) {
        pushClip(x0, y0, x1, y1); try { block() } finally { popClip() }
    }
    fun hovered(x0: Int, y0: Int, x1: Int, y1: Int) = hoverEnabled && Rect(x0, y0, x1, y1).contains(mouseX, mouseY) && clip?.contains(mouseX, mouseY) != false
    fun hit(x0: Int, y0: Int, x1: Int, y1: Int, owner: Any? = null, onPress: (button: Int, x: Double, y: Double) -> Boolean) {
        val r = Rect(x0, y0, x1, y1).let { clip?.intersect(it) ?: it }
        if (r.x1 > r.x0 && r.y1 > r.y0) hits += Hit(r, owner, onPress)
    }
    fun click(x0: Int, y0: Int, x1: Int, y1: Int, owner: Any? = null, right: (() -> Unit)? = null, left: (() -> Unit)? = null) =
        hit(x0, y0, x1, y1, owner) { btn, _, _ ->
            when (btn) { InputConstants.MOUSE_BUTTON_LEFT -> left?.invoke() != null; InputConstants.MOUSE_BUTTON_RIGHT -> right?.invoke() != null; else -> false }
        }
    fun text(s: String, x: Int, y: Int, color: Int = Theme.WHITE) = g.text(font, s, x, y, color, false)
    fun textCentered(s: String, x0: Int, y0: Int, x1: Int, y1: Int, color: Int = Theme.WHITE) =
        g.text(font, s, x0 + (x1 - x0 - font.width(s)) / 2, y0 + (y1 - y0 - 8) / 2, color, false)
    fun tooltip(x0: Int, y0: Int, x1: Int, y1: Int, text: String) {
        if (text.isNotBlank() && hovered(x0, y0, x1, y1)) AdmClickGui.offerTooltip(text, x1, y0)
    }
}

class TextField(var maxLength: Int, private val allowed: (Char) -> Boolean = { true }, private val onChange: (String) -> Unit = {}) {
    var text = ""; private set
    var onDone: (() -> Unit)? = null
    private var fitFor: String? = null; private var fitRoom = -1; private var fitText = ""; private var fitW = 0
    private var corners = Corners(Theme.RADIUS)

    fun set(value: String) { text = value.filter(allowed).take(maxLength) }
    private fun edit(value: String) { val v = value.filter(allowed).take(maxLength); if (v != text) { text = v; onChange(v) } }
    fun char(e: CharacterEvent) = if (e.isAllowedChatCharacter()) { edit(text + e.codepointAsString()); true } else false
    fun key(e: KeyEvent): Boolean {
        when {
            e.key() == InputConstants.KEY_BACKSPACE -> edit(if (e.hasControlDownWithQuirk()) "" else text.dropLast(1))
            e.isPaste -> edit(text + mc.keyboardHandler.clipboard.replace("\n", ""))
            e.isCopy -> mc.keyboardHandler.clipboard = text
            e.isSelectAll -> Unit
            e.key() == InputConstants.KEY_RETURN || e.key() == InputConstants.KEY_ESCAPE -> AdmClickGui.unfocus()
            else -> return false
        }
        return true
    }

    fun draw(ui: Ui, x0: Int, y0: Int, x1: Int, y1: Int, placeholder: String = "", centered: Boolean = false, radius: Float = Theme.RADIUS) {
        val focused = AdmClickGui.focus === this
        val hover = ui.hovered(x0, y0, x1, y1)
        if (corners.topLeft != radius) corners = Corners(radius)
        ui.g.roundedRectOutlined(x0, y0, x1, y1, Theme.surface.hoverTint(if (hover) 0.4f else 0f), if (focused) Theme.accent.brighter(1.3f).rgba else Theme.accent.rgba, 1f, corners)
        val shown = if (text.isEmpty() && !focused) placeholder else text
        val room = x1 - x0 - 8
        if (shown != fitFor || room != fitRoom) {
            var v = shown; while (ui.font.width(v) > room && v.isNotEmpty()) v = v.drop(1)
            fitFor = shown; fitRoom = room; fitText = v; fitW = ui.font.width(v)
        }
        val tx = if (centered) x0 + (x1 - x0 - fitW) / 2 else x0 + 4; val ty = y0 + (y1 - y0 - 8) / 2
        ui.clipped(x0 + 2, y0, x1 - 2, y1) {
            ui.text(fitText, tx, ty, if (text.isEmpty() && !focused) Theme.muted else Theme.WHITE)
            if (focused && (System.currentTimeMillis() / 500) % 2 == 0L) ui.g.fill(tx + if (text.isEmpty()) 0 else fitW, ty - 1, tx + (if (text.isEmpty()) 0 else fitW) + 1, ty + 9, Theme.WHITE)
        }
        ui.click(x0, y0, x1, y1, owner = this) { if (!focused) AdmClickGui.focus(this) }
    }
}
