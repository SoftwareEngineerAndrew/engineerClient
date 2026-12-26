package adm.kit.menu

import adm.kit.Choice
import adm.kit.Colour
import adm.kit.Feature
import adm.kit.Num
import adm.kit.Setting
import adm.kit.Settings
import com.mojang.blaze3d.platform.InputConstants

class FeatureEditor(val feature: Feature) : Menu {
    override val id = "editor:${feature.id}"
    override val label = feature.id

    private val ROW_H = 18
    private val PAD = 8
    private val GAP = 3
    private var px = 0
    private var py = 0
    private var pw = 0
    private var ph = 0
    private var scroll = 0
    private var draggingNum: Num? = null
    private var dragBarX = 0
    private var dragBarW = 1

    private val COLOR_PRESETS = intArrayOf(
        0xFFFFFFFF.toInt(),
        0xFF3296DC.toInt(),
        0xFF00FF00.toInt(),
        0xFFFF5555.toInt(),
        0xFFFFFF55.toInt(),
        0xFFFFAA00.toInt(),
        0xFF55FFFF.toInt(),
        0xFFFF55FF.toInt(),
        0xFF000000.toInt(),
        0x00000000,
    )

    private fun items(): List<Setting<*>> = feature.settings.values.toList()

    override fun draw(c: Canvas, w: Int, h: Int, mx: Int, my: Int) {
        val th = MenuHost.theme
        pw = minOf(w - 40, 340)
        ph = minOf(h - 40, 300)
        px = (w - pw) / 2
        py = (h - ph) / 2

        c.fill(0, 0, w, h, th.shade)
        c.fill(px, py, px + pw, py + ph, th.bg)
        c.border(px, py, px + pw, py + ph, th.border)

        val hy = py + PAD
        val rx = px + PAD
        val rw = pw - PAD * 2
        c.fill(rx, hy, rx + rw, hy + 20, th.header)
        if (inside(mx, my, rx, hy, rx + rw, hy + 20)) c.fill(rx, hy, rx + rw, hy + 20, th.hover)
        c.text("< ${feature.id}", rx + 8, hy + (20 - c.line) / 2 + 1, th.text)

        val listTop = hy + 24
        val listBot = py + ph - PAD
        val list = items()
        val totalH = list.size * (ROW_H + GAP)
        val viewH = (listBot - listTop).coerceAtLeast(ROW_H)
        scroll = scroll.coerceIn(0, (totalH - viewH).coerceAtLeast(0))

        c.clip(rx, listTop, rx + rw, listBot) {
            var y = listTop - scroll
            for (s in list) {
                if (y + ROW_H > listTop && y < listBot) {
                    val rowRight = if (totalH > viewH) rx + rw - 6 else rx + rw
                    c.fill(rx, y, rowRight, y + ROW_H, th.surface)
                    if (inside(mx, my, rx, maxOf(y, listTop), rowRight, minOf(y + ROW_H, listBot))) {
                        c.fill(rx, y, rowRight, y + ROW_H, th.hover)
                    }
                    when (s) {
                        is Num -> {
                            val valStr = if (s.step >= 1.0) s.value.toInt().toString() else String.format("%.2f", s.value)
                            c.text(s.label, rx + 8, y + (ROW_H - c.line) / 2 + 1, th.muted)
                            val barW = 90
                            val barX = rowRight - barW - 8
                            val barY = y + ROW_H / 2 - 2
                            c.fill(barX, barY, barX + barW, barY + 4, th.border)
                            val frac = if (s.max > s.min) ((s.value - s.min) / (s.max - s.min)).coerceIn(0.0, 1.0) else 0.0
                            c.fill(barX, barY, barX + (barW * frac).toInt(), barY + 4, th.accent)
                            c.text(valStr, barX - c.width(valStr) - 6, y + (ROW_H - c.line) / 2 + 1, th.text)
                        }
                        is Colour -> {
                            c.text(s.label, rx + 8, y + (ROW_H - c.line) / 2 + 1, th.muted)
                            val hex = "#${s.write()}"
                            val sx = rowRight - 20
                            val sy = y + 3
                            c.fill(sx, sy, sx + 12, sy + 12, s.value)
                            c.border(sx, sy, sx + 12, sy + 12, th.border)
                            c.text(hex, sx - c.width(hex) - 6, y + (ROW_H - c.line) / 2 + 1, th.accent)
                        }
                        else -> if (s.default is Boolean) {
                            val v = s.value as Boolean
                            val bx = rx + 8
                            val by = y + (ROW_H - 7) / 2
                            c.border(bx, by, bx + 7, by + 7, if (v) th.accent else th.dim)
                            if (v) c.fill(bx + 2, by + 2, bx + 5, by + 5, th.accent)
                            c.text(s.label, bx + 12, y + (ROW_H - c.line) / 2 + 1, if (v) th.text else th.muted)
                        } else {
                            val v = s.value.toString()
                            c.text(s.label, rx + 8, y + (ROW_H - c.line) / 2 + 1, th.muted)
                            c.text(v, rowRight - 8 - c.width(v), y + (ROW_H - c.line) / 2 + 1, th.accent)
                        }
                    }
                }
                y += ROW_H + GAP
            }
        }
        if (totalH > viewH) {
            val trackX = rx + rw - 4
            c.fill(trackX, listTop, trackX + 3, listBot, th.header)
            val thumbH = maxOf(14, (viewH.toFloat() / totalH.toFloat() * viewH).toInt())
            val maxScroll = (totalH - viewH).coerceAtLeast(1)
            val thumbY = listTop + (scroll.toFloat() / maxScroll.toFloat() * (viewH - thumbH)).toInt()
            c.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, th.accent)
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun click(x: Int, y: Int, right: Boolean) {
        val hy = py + PAD
        val rx = px + PAD
        val rw = pw - PAD * 2
        if (inside(x, y, rx, hy, rx + rw, hy + 20)) {
            MenuHost.pop()
            return
        }
        val listTop = hy + 24
        val listBot = py + ph - PAD
        if (!inside(x, y, rx, listTop, rx + rw, listBot)) return

        var cy = listTop - scroll
        for (s in items()) {
            if (y in cy until (cy + ROW_H)) {
                when (s) {
                    is Num -> {
                        val barW = 90
                        val barX = rx + rw - barW - 8
                        if (x >= barX - 4) {
                            draggingNum = s
                            dragBarX = barX
                            dragBarW = barW
                            updateNum(s, x, barX, barW)
                        }
                    }
                    is Colour -> {
                        MenuHost.push(
                            ColorPickerMenu(
                                title = s.label,
                                allowAlpha = true,
                                defaultArgb = s.default,
                                getColor = { s.value },
                                setColor = { s.value = it },
                                onSave = { Settings.save() },
                            )
                        )
                    }
                    is Choice -> s.step(if (right) -1 else 1)
                    else -> if (s.default is Boolean) {
                        (s as Setting<Boolean>).value = !(s.value)
                    } else if (s.options.isNotEmpty()) {
                        val c = s as Setting<String>
                        val idx = s.options.indexOf(c.value).coerceAtLeast(0)
                        c.value = s.options[(idx + if (right) s.options.size - 1 else 1) % s.options.size]
                    }
                }
                return
            }
            cy += ROW_H + GAP
        }
    }

    override fun drag(x: Int, y: Int, right: Boolean) {
        val num = draggingNum ?: return
        updateNum(num, x, dragBarX, dragBarW)
    }

    override fun release(x: Int, y: Int, right: Boolean) {
        if (draggingNum != null) {
            draggingNum = null
            Settings.save()
        }
    }

    override fun scroll(x: Int, y: Int, amount: Double) {
        val rx = px + PAD
        val rw = pw - PAD * 2
        val listTop = py + PAD + 24
        val listBot = py + ph - PAD
        if (!inside(x, y, rx, listTop, rx + rw, listBot)) return
        val totalH = items().size * (ROW_H + GAP)
        val viewH = (listBot - listTop).coerceAtLeast(ROW_H)
        scroll = (scroll - (amount * 21).toInt()).coerceIn(0, (totalH - viewH).coerceAtLeast(0))
    }

    override fun key(code: Int, ctrl: Boolean): Boolean {
        if (code == InputConstants.KEY_ESCAPE) {
            MenuHost.pop()
            return true
        }
        return false
    }

    private fun updateNum(s: Num, mx: Int, barX: Int, barW: Int) {
        val frac = ((mx - barX).toDouble() / barW.toDouble()).coerceIn(0.0, 1.0)
        s.value = s.snap(s.min + frac * (s.max - s.min))
    }

    private fun inside(x: Int, y: Int, x1: Int, y1: Int, x2: Int, y2: Int) = x in x1 until x2 && y in y1 until y2
}
