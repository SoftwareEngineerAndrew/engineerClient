package adm.kit.menu

import com.mojang.blaze3d.platform.InputConstants
import kotlin.math.roundToInt

/**
 * Full HSV + Alpha + Hex + Preset swatch modal color picker pushed onto MenuHost
 * from both EcModuleEditor (EC ColorSetting) and FeatureEditor (Freshgineer Colour).
 */
class ColorPickerMenu(
    private val title: String,
    private val allowAlpha: Boolean,
    private val defaultArgb: Int,
    private val getColor: () -> Int,
    private val setColor: (Int) -> Unit,
    private val onSave: () -> Unit,
) : Menu {
    override val id = "color_picker:$title"
    override val label = title

    private var px = 0
    private var py = 0
    private var pw = 240
    private var ph = 188

    private var hue = 0f
    private var sat = 1f
    private var bri = 1f
    private var alpha = 255

    private var dragMode = 0 // 0=none, 1=sv, 2=hue, 3=alpha
    private var editingHex = false
    private var hexBuffer = ""

    private var svX = 0; private var svY = 0; private val svSize = 104
    private var hueX = 0; private var hueY = 0; private val barW = 14
    private var alpX = 0; private var alpY = 0
    private var hexX = 0; private var hexY = 0; private var hexW = 76; private val hexH = 16
    private var resetX = 0; private var resetY = 0; private val btnW = 46; private val btnH = 16
    private var doneX = 0; private var doneY = 0
    private var presetStartX = 0; private var presetY = 0; private val presetSize = 14; private val presetGap = 4

    private val PRESETS = intArrayOf(
        0xFFFFFFFF.toInt(),
        0xFF55FF55.toInt(),
        0xFFFF5555.toInt(),
        0xFFFFAA00.toInt(),
        0xFFFFFF55.toInt(),
        0xFF55FFFF.toInt(),
        0xFFFF55FF.toInt(),
        0xFF8B5CF6.toInt(),
        0xFF3623E4.toInt(),
        0xFF5555FF.toInt(),
        0xFF3296DC.toInt(),
        0xFF000000.toInt(),
    )

    override fun open() {
        syncFromArgb(getColor())
        editingHex = false
        dragMode = 0
    }

    override fun close() {
        if (editingHex) commitHex()
        dragMode = 0
        onSave()
    }

    private fun syncFromArgb(argb: Int) {
        val (h, s, v) = EditorUi.Controls.hsv(argb)
        if (s > 0f && v > 0f) hue = h
        sat = s
        bri = v
        alpha = if (allowAlpha) (argb ushr 24) and 0xFF else 0xFF
        hexBuffer = formatHex(argb)
    }

    private fun currentArgb(): Int {
        val rgb = EditorUi.Controls.rgb(hue, sat, bri) and 0x00FFFFFF
        val a = if (allowAlpha) alpha.coerceIn(0, 255) else 255
        return (a shl 24) or rgb
    }

    private fun pushColor() {
        val next = currentArgb()
        setColor(next)
        if (!editingHex) hexBuffer = formatHex(next)
    }

    private fun formatHex(argb: Int): String =
        if (allowAlpha) "#%08X".format(argb) else "#%06X".format(argb and 0x00FFFFFF)

    private fun parseHex(raw: String): Int? {
        val s = raw.trim().removePrefix("#").removePrefix("0x").removePrefix("0X")
        return when (s.length) {
            6 -> s.toLongOrNull(16)?.let { rgb ->
                val a = if (allowAlpha) alpha else 255
                ((a and 0xFF) shl 24) or rgb.toInt()
            }
            8 -> s.toLongOrNull(16)?.let { v ->
                if (allowAlpha) v.toInt() else (0xFF000000.toInt() or (v.toInt() and 0x00FFFFFF))
            }
            else -> null
        }
    }

    private fun commitHex() {
        editingHex = false
        parseHex(hexBuffer)?.let { parsed ->
            setColor(parsed)
            syncFromArgb(parsed)
            onSave()
        } ?: run {
            hexBuffer = formatHex(getColor())
        }
    }

    override fun draw(c: Canvas, w: Int, h: Int, mx: Int, my: Int) {
        val th = MenuHost.theme
        pw = if (allowAlpha) 244 else 224
        ph = 178
        px = (w - pw) / 2
        py = (h - ph) / 2

        c.fill(0, 0, w, h, th.shade)
        c.fill(px, py, px + pw, py + ph, th.bg)
        c.border(px, py, px + pw, py + ph, th.border)

        val pad = 8
        // Header
        val hy = py + pad
        c.fill(px + pad, hy, px + pw - pad, hy + 18, th.header)
        if (inside(mx, my, px + pad, hy, px + pw - pad, hy + 18)) {
            c.fill(px + pad, hy, px + pw - pad, hy + 18, th.hover)
        }
        val headerLabel = EditorUi.fit(c, "< $title", pw - pad * 2 - 14)
        c.text(headerLabel, px + pad + 6, hy + (18 - c.line) / 2 + 1, th.text)

        val topY = hy + 24
        svX = px + pad
        svY = topY

        // 2D Saturation/Value square (26x26 cells = 104x104)
        val steps = 26
        val cell = svSize / steps
        for (i in 0 until steps) {
            val s = i.toFloat() / (steps - 1)
            for (j in 0 until steps) {
                val v = 1f - j.toFloat() / (steps - 1)
                c.fill(svX + i * cell, svY + j * cell, svX + (i + 1) * cell, svY + (j + 1) * cell, EditorUi.Controls.rgb(hue, s, v))
            }
        }
        c.border(svX - 1, svY - 1, svX + svSize + 1, svY + svSize + 1, th.border)
        val kx = svX + (sat * (svSize - 1)).roundToInt()
        val ky = svY + ((1f - bri) * (svSize - 1)).roundToInt()
        c.border(kx - 3, ky - 3, kx + 4, ky + 4, 0xFF000000.toInt())
        c.border(kx - 2, ky - 2, kx + 3, ky + 3, 0xFFFFFFFF.toInt())

        // Hue vertical slider
        hueX = svX + svSize + 8
        hueY = topY
        for (j in 0 until svSize) {
            val hh = j.toFloat() / svSize.toFloat()
            c.fill(hueX, hueY + j, hueX + barW, hueY + j + 1, EditorUi.Controls.rgb(hh, 1f, 1f))
        }
        c.border(hueX - 1, hueY - 1, hueX + barW + 1, hueY + svSize + 1, th.border)
        val markerHueY = hueY + (hue * (svSize - 1)).roundToInt()
        c.fill(hueX - 2, markerHueY - 1, hueX + barW + 2, markerHueY + 2, 0xFFFFFFFF.toInt())
        c.fill(hueX - 1, markerHueY, hueX + barW + 1, markerHueY + 1, 0xFF000000.toInt())

        // Alpha vertical slider
        var rightColX = hueX + barW + 10
        if (allowAlpha) {
            alpX = rightColX
            alpY = topY
            drawChecker(c, alpX, alpY, alpX + barW, alpY + svSize)
            val baseRgb = EditorUi.Controls.rgb(hue, sat, bri) and 0x00FFFFFF
            for (j in 0 until svSize) {
                val a = 255 - (j * 255 / (svSize - 1)).coerceIn(0, 255)
                c.fill(alpX, alpY + j, alpX + barW, alpY + j + 1, (a shl 24) or baseRgb)
            }
            c.border(alpX - 1, alpY - 1, alpX + barW + 1, alpY + svSize + 1, th.border)
            val markerAY = alpY + ((255 - alpha) * (svSize - 1) / 255)
            c.fill(alpX - 2, markerAY - 1, alpX + barW + 2, markerAY + 2, 0xFFFFFFFF.toInt())
            c.fill(alpX - 1, markerAY, alpX + barW + 1, markerAY + 1, 0xFF000000.toInt())
            rightColX = alpX + barW + 10
        }

        // Right column: preview swatch, hex input, Reset, Done
        val cur = currentArgb()
        val prevSize = 36
        drawChecker(c, rightColX, topY, rightColX + prevSize, topY + prevSize)
        c.fill(rightColX, topY, rightColX + prevSize, topY + prevSize, cur)
        c.border(rightColX, topY, rightColX + prevSize, topY + prevSize, th.border)

        val hexLabelY = topY + prevSize + 6
        c.text("Hex", rightColX, hexLabelY, th.muted)
        hexX = rightColX
        hexY = hexLabelY + c.line + 2
        hexW = (px + pw - pad) - hexX
        c.fill(hexX, hexY, hexX + hexW, hexY + hexH, if (editingHex) th.header else th.surface)
        c.border(hexX, hexY, hexX + hexW, hexY + hexH, if (editingHex) th.accent else th.border)
        val shownHex = if (editingHex) hexBuffer + (if ((System.currentTimeMillis() / 500L) % 2L == 0L) "_" else "") else formatHex(cur)
        c.text(shownHex, hexX + 4, hexY + (hexH - c.line) / 2 + 1, if (editingHex) th.accent else th.text)

        resetX = rightColX
        resetY = topY + svSize - btnH
        doneX = rightColX + btnW + 6
        doneY = resetY
        val actualBtnW = ((px + pw - pad) - rightColX - 6) / 2
        val rx2 = resetX + actualBtnW
        val dx1 = rx2 + 6
        val dx2 = px + pw - pad

        c.fill(resetX, resetY, rx2, resetY + btnH, th.surface)
        c.border(resetX, resetY, rx2, resetY + btnH, th.border)
        if (inside(mx, my, resetX, resetY, rx2, resetY + btnH)) c.fill(resetX + 1, resetY + 1, rx2 - 1, resetY + btnH - 1, th.hover)
        val rt = "Reset"
        c.text(rt, resetX + (actualBtnW - c.width(rt)) / 2, resetY + (btnH - c.line) / 2 + 1, th.muted)

        c.fill(dx1, doneY, dx2, doneY + btnH, th.surfaceOn)
        c.border(dx1, doneY, dx2, doneY + btnH, th.accent)
        if (inside(mx, my, dx1, doneY, dx2, doneY + btnH)) c.fill(dx1 + 1, doneY + 1, dx2 - 1, doneY + btnH - 1, th.hover)
        val dt = "Done"
        c.text(dt, dx1 + ((dx2 - dx1) - c.width(dt)) / 2, doneY + (btnH - c.line) / 2 + 1, th.text)

        // Preset row
        presetStartX = px + pad
        presetY = topY + svSize + 10
        for ((i, p) in PRESETS.withIndex()) {
            val sx = presetStartX + i * (presetSize + presetGap)
            if (sx + presetSize > px + pw - pad) break
            c.fill(sx, presetY, sx + presetSize, presetY + presetSize, p)
            c.border(sx, presetY, sx + presetSize, presetY + presetSize, if (p == cur) th.accent else th.border)
        }
    }

    override fun click(x: Int, y: Int, right: Boolean) {
        val pad = 8
        val hy = py + pad
        if (inside(x, y, px + pad, hy, px + pw - pad, hy + 18)) {
            MenuHost.pop()
            return
        }
        // Check hex input box
        if (inside(x, y, hexX, hexY, hexX + hexW, hexY + hexH)) {
            if (!editingHex) {
                editingHex = true
                hexBuffer = formatHex(currentArgb())
            }
            return
        } else if (editingHex) {
            commitHex()
        }

        // SV square
        if (inside(x, y, svX, svY, svX + svSize, svY + svSize)) {
            dragMode = 1
            updateDrag(x, y)
            return
        }
        // Hue slider
        if (inside(x, y, hueX - 2, hueY, hueX + barW + 2, hueY + svSize)) {
            dragMode = 2
            updateDrag(x, y)
            return
        }
        // Alpha slider
        if (allowAlpha && inside(x, y, alpX - 2, alpY, alpX + barW + 2, alpY + svSize)) {
            dragMode = 3
            updateDrag(x, y)
            return
        }

        // Reset / Done buttons
        val rightColX = if (allowAlpha) alpX + barW + 10 else hueX + barW + 10
        val actualBtnW = ((px + pw - pad) - rightColX - 6) / 2
        val rx2 = resetX + actualBtnW
        val dx1 = rx2 + 6
        val dx2 = px + pw - pad
        if (inside(x, y, resetX, resetY, rx2, resetY + btnH)) {
            setColor(defaultArgb)
            syncFromArgb(defaultArgb)
            onSave()
            return
        }
        if (inside(x, y, dx1, doneY, dx2, doneY + btnH)) {
            MenuHost.pop()
            return
        }

        // Presets
        for ((i, p) in PRESETS.withIndex()) {
            val sx = presetStartX + i * (presetSize + presetGap)
            if (sx + presetSize > px + pw - pad) break
            if (inside(x, y, sx, presetY, sx + presetSize, presetY + presetSize)) {
                val target = if (allowAlpha) (alpha shl 24) or (p and 0x00FFFFFF) else p
                setColor(target)
                syncFromArgb(target)
                onSave()
                return
            }
        }
    }

    override fun drag(x: Int, y: Int, right: Boolean) {
        if (dragMode == 0) return
        updateDrag(x, y)
    }

    override fun release(x: Int, y: Int, right: Boolean) {
        if (dragMode != 0) {
            dragMode = 0
            onSave()
        }
    }

    private fun updateDrag(x: Int, y: Int) {
        when (dragMode) {
            1 -> {
                sat = ((x - svX).toFloat() / (svSize - 1).toFloat()).coerceIn(0f, 1f)
                bri = (1f - (y - svY).toFloat() / (svSize - 1).toFloat()).coerceIn(0f, 1f)
                pushColor()
            }
            2 -> {
                hue = ((y - hueY).toFloat() / (svSize - 1).toFloat()).coerceIn(0f, 0.999f)
                pushColor()
            }
            3 -> {
                alpha = (255 - ((y - alpY) * 255 / (svSize - 1))).coerceIn(0, 255)
                pushColor()
            }
        }
    }

    override fun key(code: Int, ctrl: Boolean): Boolean {
        if (editingHex) {
            when (code) {
                InputConstants.KEY_ESCAPE -> {
                    editingHex = false
                    hexBuffer = formatHex(currentArgb())
                    return true
                }
                InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> {
                    commitHex()
                    return true
                }
                InputConstants.KEY_BACKSPACE -> {
                    hexBuffer = if (ctrl) "#" else hexBuffer.dropLast(1).ifEmpty { "#" }
                    return true
                }
                else -> return true
            }
        }
        if (code == InputConstants.KEY_ESCAPE) {
            MenuHost.pop()
            return true
        }
        return false
    }

    override fun char(cp: Int): Boolean {
        if (!editingHex) return false
        val ch = cp.toChar()
        val maxLen = if (allowAlpha) 9 else 7
        if (ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' || (ch == '#' && hexBuffer.isEmpty())) {
            if (hexBuffer.length < maxLen) {
                hexBuffer += ch.uppercaseChar()
            }
            return true
        }
        return false
    }

    private fun drawChecker(c: Canvas, x1: Int, y1: Int, x2: Int, y2: Int) {
        for (x in x1 until x2 step 4) {
            for (y in y1 until y2 step 4) {
                val col = if (((x - x1) / 4 + (y - y1) / 4) % 2 == 0) 0xFF8A8A8A.toInt() else 0xFF5A5A5A.toInt()
                c.fill(x, y, minOf(x + 4, x2), minOf(y + 4, y2), col)
            }
        }
    }

    private fun inside(x: Int, y: Int, x1: Int, y1: Int, x2: Int, y2: Int) = x in x1 until x2 && y in y1 until y2
}
