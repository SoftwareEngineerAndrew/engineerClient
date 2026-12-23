package adm.kit.menu

import adm.kit.Choice
import adm.kit.Colour
import adm.kit.Num
import adm.kit.Pick
import adm.kit.Setting
import adm.kit.Text
import adm.kit.Toggle
import adm.kit.stepped
import com.mojang.blaze3d.platform.InputConstants
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

// Shared Canvas-only editor primitives (buttons, hits, scrubbing, inline typing, color picker, setting rows).
object EditorUi {
    const val SHADE = 0xC0000000.toInt()
    const val PANEL = 0xFF151515.toInt()
    const val EDGE = 0xFF262626.toInt()
    const val CARD = 0xFF1C1C1C.toInt()
    const val CARD_EDGE = 0xFF2A2A2A.toInt()
    const val ROW_HOVER = 0xFF232323.toInt()
    const val CHIP = 0xFF2C2C2C.toInt()
    const val CHIP_HOVER = 0xFF383838.toInt()
    const val FIELD = 0xFF0E0E0E.toInt()
    const val TEXT = 0xFFEDEDED.toInt()
    const val SUB = 0xFF9A9A9A.toInt()
    const val QUIET = 0xFF7C7C7C.toInt()
    const val FAINT = 0xFF555555.toInt()
    const val GREEN = 0xFF3DFF6A.toInt()
    const val RED = 0xFFFF4040.toInt()
    const val SELECTED = 0xFF2F4F7A.toInt()
    const val ROW = 12
    const val PICKER = 64

    enum class Press { ESCAPE, ENTER, BACKSPACE, OTHER }

    fun pressOf(code: Int): Press = when (code) {
        InputConstants.KEY_ESCAPE -> Press.ESCAPE
        InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> Press.ENTER
        InputConstants.KEY_BACKSPACE -> Press.BACKSPACE
        else -> Press.OTHER
    }

    var shift = false
    var ctrl = false
    var copy: (String) -> Unit = {}

    private class Hit(
        val x1: Int, val y1: Int, val x2: Int, val y2: Int,
        val clipped: Boolean, val top: Int, val bottom: Int,
        val right: Boolean, val drag: ((Int, Int) -> Unit)?, val click: () -> Unit,
    )

    private val hits = ArrayList<Hit>()
    private var clipTop = 0
    private var clipBottom = 0
    private var clipping = false
    var mx = 0
    var my = 0
    var presses = 0
        private set
    var up: (() -> Unit)? = null
    var held: ((Int, Int) -> Unit)? = null
        set(v) {
            field = v
            if (v == null) up?.also { up = null }?.invoke()
        }

    fun clearHits() = hits.clear()

    fun hit(
        x1: Int, y1: Int, x2: Int, y2: Int, right: Boolean = false,
        drag: ((Int, Int) -> Unit)? = null, click: () -> Unit,
    ) {
        hits += Hit(x1, y1, x2, y2, clipping, clipTop, clipBottom, right, drag, click)
    }

    fun clickAt(x: Int, y: Int, right: Boolean) {
        mx = x
        my = y
        presses++
        val hit = hits.lastOrNull { inside(it, x, y) && it.right == right } ?: return
        held = hit.drag
        hit.drag?.invoke(x, y) ?: hit.click()
    }

    private fun inside(h: Hit, x: Int, y: Int) =
        x in h.x1 until h.x2 && y in h.y1 until h.y2 && (!h.clipped || y in h.top until h.bottom)

    fun clipped(c: Canvas, x1: Int, y1: Int, x2: Int, y2: Int, draw: () -> Unit) {
        val wasTop = clipTop
        val wasBottom = clipBottom
        val wasClip = clipping
        if (clipping) {
            clipTop = maxOf(y1, clipTop)
            clipBottom = minOf(y2, clipBottom)
        } else {
            clipTop = y1
            clipBottom = y2
            clipping = true
        }
        c.clip(x1, y1, x2, y2) { draw() }
        clipTop = wasTop
        clipBottom = wasBottom
        clipping = wasClip
    }

    fun over(x1: Int, y1: Int, x2: Int, y2: Int) = mx in x1 until x2 && my in y1 until y2

    fun frame(c: Canvas, x1: Int, y1: Int, x2: Int, y2: Int, colour: Int) {
        c.fill(x1, y1, x2, y1 + 1, colour)
        c.fill(x1, y2 - 1, x2, y2, colour)
        c.fill(x1, y1, x1 + 1, y2, colour)
        c.fill(x2 - 1, y1, x2, y2, colour)
    }

    fun button(c: Canvas, label: String, on: Boolean, x: Int, y: Int, click: () -> Unit): Int {
        val w = c.width(label) + 8
        c.fill(x, y, x + w, y + ROW - 1, if (over(x, y, x + w, y + ROW - 1)) CHIP_HOVER else CHIP)
        c.text(label, x + 4, y + 2, if (on) GREEN else SUB)
        hit(x, y, x + w, y + ROW, click = click)
        return w
    }

    fun options(c: Canvas, labels: List<String>, chosen: String, right: Int, y: Int, choose: (String) -> Unit): Int {
        val start = right - labels.sumOf { c.width(it) + 8 } - (labels.size - 1) * 2
        var bx = start
        for (label in labels) {
            bx += button(c, label, label == chosen, bx, y) { choose(label) } + 2
        }
        return start
    }

    fun arrow(c: Canvas, glyph: String, x: Int, y: Int, click: () -> Unit) {
        c.fill(x, y, x + 9, y + ROW - 1, if (over(x, y, x + 9, y + ROW - 1)) CHIP_HOVER else CHIP)
        c.text(glyph, x + 2, y + 2, TEXT)
        hit(x, y, x + 9, y + ROW, click = click)
    }

    fun underlined(c: Canvas, v: String, right: Int, y: Int, click: () -> Unit): Int {
        val vx = right - c.width(v) - 2
        c.text(v, vx, y + 2, TEXT)
        c.fill(vx, y + 10, vx + c.width(v) - 1, y + 11, SUB)
        hit(vx - 2, y, right + 2, y + ROW, click = click)
        return vx
    }

    fun fit(c: Canvas, s: String, w: Int): String {
        if (w <= 0) return ""
        if (c.width(s) <= w) return s
        var cut = s
        while (cut.isNotEmpty() && c.width("$cut...") > w) cut = cut.dropLast(1)
        return cut.trimEnd() + "..."
    }

    fun wrap(c: Canvas, s: String, w: Int): List<String> {
        if (s.isEmpty()) return emptyList()
        val lines = mutableListOf("")
        for (word in s.split(' ')) {
            val next = if (lines.last().isEmpty()) word else lines.last() + " " + word
            if (c.width(next) <= w || lines.last().isEmpty()) lines[lines.size - 1] = next else lines += word
        }
        return lines
    }

    fun number(v: Double) =
        if (v == v.roundToInt().toDouble()) v.roundToInt().toString() else "%.2f".format(Locale.ROOT, v).trimEnd('0')

    fun blink() = if (System.currentTimeMillis() / 500 % 2 == 0L) "_" else ""

    private var scrubbed = -1
    private var scrubX = 0
    private var scrubV = 0.0
    private var scrubMoved = false

    fun scrub(
        c: Canvas, label: String, shown: String, x1: Int, y: Int, x2: Int, rate: Double,
        get: () -> Double, set: (Double) -> Unit, type: () -> Unit, reset: () -> Unit,
    ) {
        c.fill(x1, y, x2, y + ROW - 1, if (over(x1, y, x2, y + ROW - 1)) CHIP_HOVER else FIELD)
        if (label.isNotEmpty()) c.text(label, x1 + 3, y + 2, QUIET)
        c.text(shown, x2 - 3 - c.width(shown), y + 2, TEXT)
        hit(x1, y, x2, y + ROW, drag = { px, _ ->
            if (scrubbed != presses) {
                scrubbed = presses
                scrubX = px
                scrubV = get()
                scrubMoved = false
                up = { if (!scrubMoved) type() }
            }
            if (abs(px - scrubX) > 2) scrubMoved = true
            if (scrubMoved) {
                scrubV += (px - scrubX) * rate * if (shift) 0.1 else if (ctrl) 10.0 else 1.0
                scrubX = px
                set(scrubV)
            }
        }) {}
        hit(x1, y, x2, y + ROW, right = true, click = reset)
    }

    class Edit(start: String, private val allowed: (Char) -> Boolean = { it >= ' ' }, private val max: Int = 512) {
        var text = start
            private set
        private var at = start.length
        private var anchor = 0
        private var scroll = 0
        private var place: Int? = null
        private var box = intArrayOf(0, 0, 0, 0)

        private val lo get() = minOf(at, anchor)
        private val hi get() = maxOf(at, anchor)

        fun placeAt(x: Int) { place = x }
        fun shown() = text.substring(0, at) + blink() + text.substring(at)

        fun type(s: String) {
            val add = s.filter(allowed)
            val t = text.substring(0, lo) + add + text.substring(hi)
            if (t.length > max) return
            text = t
            at = lo + add.length
            anchor = at
        }

        fun key(code: Int, press: Press): Boolean {
            when {
                press == Press.BACKSPACE -> if (lo != hi) type("") else if (at > 0) {
                    anchor = if (ctrl) word(at, -1) else at - 1
                    type("")
                }
                code == InputConstants.KEY_DELETE -> if (lo != hi) type("") else if (at < text.length) {
                    anchor = if (ctrl) word(at, 1) else at + 1
                    type("")
                }
                code == InputConstants.KEY_LEFT -> move(if (ctrl) word(at, -1) else if (lo != hi && !shift) lo else at - 1)
                code == InputConstants.KEY_RIGHT -> move(if (ctrl) word(at, 1) else if (lo != hi && !shift) hi else at + 1)
                code == InputConstants.KEY_HOME || code == InputConstants.KEY_UP -> move(0)
                code == InputConstants.KEY_END || code == InputConstants.KEY_DOWN -> move(text.length)
                ctrl && code == InputConstants.KEY_A -> { anchor = 0; at = text.length }
                ctrl && code == InputConstants.KEY_C -> if (lo != hi) copy(text.substring(lo, hi))
                ctrl && code == InputConstants.KEY_X -> if (lo != hi) { copy(text.substring(lo, hi)); type("") }
                else -> return false
            }
            return true
        }

        private fun move(to: Int) {
            at = to.coerceIn(0, text.length)
            if (!shift) anchor = at
        }

        private fun word(from: Int, dir: Int): Int {
            var i = from
            fun c(j: Int) = text[j].isLetterOrDigit()
            if (dir < 0) {
                while (i > 0 && !c(i - 1)) i--
                while (i > 0 && c(i - 1)) i--
            } else {
                while (i < text.length && !c(i)) i++
                while (i < text.length && c(i)) i++
            }
            return i
        }

        private fun index(c: Canvas, x: Int): Int {
            var best = 0
            for (i in 1..text.length) if (abs(c.width(text.take(i)) - x) <= abs(c.width(text.take(best)) - x)) best = i
            return best
        }

        fun inside(x: Int, y: Int) = x in box[0] until box[2] && y in box[1] until box[3]

        fun draw(c: Canvas, x1: Int, y: Int, x2: Int, colour: Int = TEXT) {
            box = intArrayOf(x1, y, x2, y + ROW)
            val inner = x2 - x1 - 8
            val tx = x1 + 4
            c.fill(x1, y, x2, y + ROW - 1, FIELD)
            frame(c, x1, y, x2, y + ROW - 1, CHIP_HOVER)
            place?.let {
                place = null
                at = index(c, it - tx + scroll)
                anchor = at
            }
            val cx = c.width(text.take(at))
            if (cx - scroll > inner) scroll = cx - inner
            if (cx < scroll) scroll = cx
            scroll = scroll.coerceIn(0, maxOf(0, c.width(text) - inner))
            clipped(c, x1 + 1, y, x2 - 1, y + ROW) {
                if (lo != hi) c.fill(tx - scroll + c.width(text.take(lo)), y + 1, tx - scroll + c.width(text.take(hi)), y + ROW - 2, SELECTED)
                c.text(text, tx - scroll, y + 2, colour)
                if (System.currentTimeMillis() / 500 % 2 == 0L) c.fill(tx - scroll + cx, y + 1, tx - scroll + cx + 1, y + ROW - 2, TEXT)
            }
            var first = true
            hit(x1, y, x2, y + ROW, drag = { px, _ ->
                val i = index(c, px - tx + scroll)
                if (first && !shift) anchor = i
                first = false
                at = i
            }) {}
        }
    }

    class Typing {
        var key: String? = null
            private set
        var edit: Edit? = null
            private set
        private var done: (String) -> Unit = {}

        fun start(key: String, text: String, allowed: (Char) -> Boolean = { it >= ' ' }, max: Int = 512, done: (String) -> Unit) {
            commit()
            this.key = key
            this.done = done
            edit = Edit(text, allowed, max).also { it.placeAt(mx) }
        }

        fun on(key: String) = this.key == key
        fun inside(x: Int, y: Int) = edit?.inside(x, y) == true

        fun commit() {
            val e = edit ?: return
            edit = null
            key = null
            done(e.text)
        }

        fun cancel() {
            edit = null
            key = null
        }

        fun draw(c: Canvas, key: String, x1: Int, y: Int, x2: Int, colour: Int = TEXT): Boolean {
            if (this.key != key) return false
            edit?.draw(c, x1, y, x2, colour)
            return true
        }

        fun key(code: Int, press: Press): Boolean {
            val e = edit ?: return false
            when (press) {
                Press.ESCAPE -> cancel()
                Press.ENTER -> commit()
                else -> e.key(code, press)
            }
            return true
        }

        fun type(s: String): Boolean {
            val e = edit ?: return false
            e.type(s)
            return true
        }
    }

    class Picker {
        private var get: (() -> Int)? = null
        private var set: (Int) -> Unit = {}
        private var reset = 0
        private var from = 0 to 0
        private var hue = 0f
        private var typing: String? = null
        var key: String? = null
            private set
        private var area = intArrayOf(0, 0, 0, 0)

        fun open(key: String, x: Int, y: Int, get: () -> Int, set: (Int) -> Unit, reset: Int) {
            this.key = key
            this.get = get
            this.set = set
            this.reset = reset
            from = x to y
            typing = null
        }

        fun close() {
            key = null
            get = null
            typing = null
            area = intArrayOf(0, 0, 0, 0)
        }

        fun inside(x: Int, y: Int) = x in area[0] until area[2] && y in area[1] until area[3]

        fun draw(c: Canvas, w: Int, h: Int, swatches: List<Int>) {
            val value = get?.invoke() ?: return
            val per = (WIDE - 12) / (SMALL + 2)
            val others = swatches.filter { it != value }.distinct()
            val ph = 6 + SQUARE + 6 + (if (others.isEmpty()) 0 else (others.size + per - 1) / per * (SMALL + 2) + 4)
            val x = (from.first - 4).coerceIn(2, maxOf(2, w - WIDE - 2))
            val y = (from.second + 14).let { if (it + ph > h) maxOf(2, from.second - 4 - ph) else it }
            area = intArrayOf(x, y, x + WIDE, y + ph)
            hit(x, y, x + WIDE, y + ph) {}
            c.fill(x, y, x + WIDE, y + ph, CARD)
            frame(c, x, y, x + WIDE, y + ph, CARD_EDGE)
            val (hh, sat, v) = Controls.hsv(value)
            if (sat > 0 && v > 0) hue = hh
            val alpha = value ushr 24
            fun with(a: Int, rgb: Int) = (a shl 24) or (rgb and 0xFFFFFF)
            val fx = x + 6
            val fy = y + 6
            for (i in 0 until 24) for (j in 0 until 24) c.fill(fx + i * 3, fy + j * 3, fx + i * 3 + 3, fy + j * 3 + 3, Controls.rgb(hue, i / 23f, 1 - j / 23f))
            val kx = fx + (sat * (SQUARE - 1)).roundToInt()
            val ky = fy + ((1 - v) * (SQUARE - 1)).roundToInt()
            frame(c, kx - 2, ky - 2, kx + 3, ky + 3, TEXT)
            hit(fx, fy, fx + SQUARE, fy + SQUARE, drag = { px, py ->
                set(with(alpha, Controls.rgb(hue, ((px - fx) / (SQUARE - 1f)).coerceIn(0f, 1f), 1 - ((py - fy) / (SQUARE - 1f)).coerceIn(0f, 1f))))
            }) {}
            val hx = fx + SQUARE + 6
            for (j in 0 until 24) c.fill(hx, fy + j * 3, hx + 8, fy + j * 3 + 3, Controls.rgb(j / 24f, 1f, 1f))
            val hy = fy + (hue * (SQUARE - 1)).roundToInt()
            c.fill(hx - 1, hy, hx + 9, hy + 1, TEXT)
            hit(hx, fy, hx + 8, fy + SQUARE, drag = { _, py ->
                hue = ((py - fy) / (SQUARE - 1f)).coerceIn(0f, 0.999f)
                set(with(alpha, Controls.rgb(hue, sat, v)))
            }) {}
            val lx = hx + 14
            checker(c, lx, fy, lx + 8, fy + SQUARE)
            for (j in 0 until 24) c.fill(lx, fy + j * 3, lx + 8, fy + j * 3 + 3, with(255 - j * 255 / 23, value))
            val ly = fy + (255 - alpha) * (SQUARE - 1) / 255
            c.fill(lx - 1, ly, lx + 9, ly + 1, TEXT)
            hit(lx, fy, lx + 8, fy + SQUARE, drag = { _, py -> set(with(255 - ((py - fy) * 255 / (SQUARE - 1)).coerceIn(0, 255), value)) }) {}
            val rx = lx + 14
            swatch(c, value, rx, fy, 24)
            frame(c, rx, fy, rx + 24, fy + 24, EDGE)
            val hex = typing?.let { it + blink() } ?: "#%08x".format(value)
            c.text(hex, rx, fy + 30, if (typing != null) TEXT else SUB)
            if (typing == null) c.fill(rx, fy + 39, rx + c.width(hex) - 1, fy + 40, FAINT)
            hit(rx - 2, fy + 28, x + WIDE, fy + 40) { typing = "#" }
            button(c, "reset", false, rx, fy + 46) { set(reset) }
            val by = fy + SQUARE + 6
            for ((i, o) in others.withIndex()) {
                val ox = fx + i % per * (SMALL + 2)
                val oy = by + i / per * (SMALL + 2)
                swatch(c, o, ox, oy, SMALL)
                frame(c, ox, oy, ox + SMALL, oy + SMALL, if (over(ox, oy, ox + SMALL, oy + SMALL)) SUB else EDGE)
                hit(ox, oy, ox + SMALL, oy + SMALL) { set(o) }
            }
        }

        fun commit() {
            val t = typing ?: return
            typing = null
            val s = t.removePrefix("#")
            (if (s.length == 6) "ff$s" else s).takeIf { it.length == 8 }?.toLongOrNull(16)?.let { set(it.toInt()) }
        }

        fun key(press: Press): Boolean {
            if (typing == null) return if (press == Press.ESCAPE && get != null) { close(); true } else false
            when (press) {
                Press.ESCAPE -> typing = null
                Press.ENTER -> commit()
                Press.BACKSPACE -> typing = typing!!.dropLast(1).ifEmpty { "#" }
                Press.OTHER -> {}
            }
            return true
        }

        fun type(s: String): Boolean {
            val t = typing ?: return false
            typing = (t + s.filter { it.isLetterOrDigit() }).take(9)
            return true
        }

        companion object {
            private const val SQUARE = 72
            private const val WIDE = 180
            private const val SMALL = 10

            fun swatch(c: Canvas, colour: Int, x: Int, y: Int, size: Int) {
                if (colour ushr 24 != 255) checker(c, x + 1, y + 1, x + size - 1, y + size - 1)
                c.fill(x + 1, y + 1, x + size - 1, y + size - 1, colour)
            }

            private fun checker(c: Canvas, x1: Int, y1: Int, x2: Int, y2: Int) {
                for (x in x1 until x2 step 3) for (y in y1 until y2 step 3) {
                    c.fill(x, y, minOf(x + 3, x2), minOf(y + 3, y2), if ((x - x1 + y - y1) / 3 % 2 == 0) 0xFF8A8A8A.toInt() else 0xFF5A5A5A.toInt())
                }
            }
        }
    }

    object Controls {
        private val PRESETS = listOf(0xFFFFFF, 0xFF5555, 0xFFAA00, 0xFFFF55, 0x55FF55, 0x55FFFF, 0x5555FF, 0xFF55FF, 0xAAAAAA, 0x000000).map { it or (0xFF shl 24) }

        var editing: Setting<*>? = null
            private set
        var picking: Colour? = null
            private set
        private var typed: Edit? = null
        var left = -1
        private var hue = 0f

        fun rowHeight(s: Setting<*>) = ROW + if (s == picking) PICKER + 4 else 0

        fun row(c: Canvas, s: Setting<*>, x: Int, y: Int, right: Int) {
            if (over(x - 2, y, right + 2, y + ROW)) c.fill(x - 2, y, right + 2, y + ROW, ROW_HOVER)
            if (s is Toggle) hit(x - 2, y, right + 2, y + ROW) { s.value = !s.value }
            left = x + c.width(s.text) + 6
            if (s !is Toggle) control(c, s, right, y)
            left = -1
            c.text(s.text, x, y + 2, if (s is Toggle) (if (s.value) GREEN else RED) else SUB)
        }

        fun control(c: Canvas, s: Setting<*>, right: Int, y: Int): Int = when (s) {
            is Toggle -> (right - c.width(s.text) - 8).also { button(c, s.text, s.value, it, y) { s.value = !s.value } }
            is Choice -> options(c, s.options, s.value, right, y) { s.pick(it) }
            is Pick -> {
                val mine = s.value !in s.numOptions
                val r = if (s.step > 0) own(c, s, mine, number(s.value), right, y) - 2 else right
                options(c, s.numOptions.map(::number), number(s.value), r, y) { s.value = it.toDouble() }
            }
            is Num -> if ("scrub" in s.hints) {
                scrubNum(c, s, "", right - 50, y, right)
                right - 50
            } else if ("slider" in s.hints) {
                val end = minOf(right - 36, underlined(c, value(s), right, y) { edit(s, number(s.value)) } - 6)
                slider(c, s, end - 80, end, y)
                end - 80
            } else {
                var vx = right
                if (s.step > 0) {
                    vx -= 22
                    arrow(c, ">", vx + 12, y) { s.value = s.snap(s.value + s.step) }
                    arrow(c, "<", vx + 1, y) { s.value = s.snap(s.value - s.step) }
                }
                underlined(c, value(s), vx, y) { edit(s, number(s.value)) }
            }
            is Colour -> {
                val v = value(s)
                val vx = right - c.width(v)
                c.fill(vx - 12, y + 2, vx - 4, y + 10, s.value)
                frame(c, vx - 12, y + 2, vx - 4, y + 10, EDGE)
                c.text(v, vx, y + 2, if (s == picking) TEXT else QUIET)
                hit(vx - 14, y, right + 2, y + ROW) { picking = if (picking == s) null else s }
                if (s == picking) picker(c, s, y + ROW + 2, right)
                vx - 14
            }
            is Text -> {
                val from = if (left >= 0) left else right - 200
                if (s == editing) {
                    typed?.draw(c, from, y, right)
                    return from
                }
                val v = fit(c, value(s), right - from - 8)
                val fx = right - maxOf(60, c.width(v) + 8)
                c.fill(fx, y, right, y + ROW - 1, FIELD)
                c.text(v, fx + 4, y + 2, TEXT)
                hit(fx, y, right, y + ROW) { edit(s, s.value) }
                fx
            }
            else -> right
        }

        private fun scrubNum(c: Canvas, n: Num, label: String, x1: Int, y: Int, x2: Int) {
            if (n == editing) {
                typed?.draw(c, x1, y, x2)
                return
            }
            scrub(c, label, number(n.value), x1, y, x2, (n.barMax - n.barMin) / 1000, { n.value }, { n.value = n.snap(it) },
                { edit(n, number(n.value), false) }, { n.value = n.default })
        }

        private fun slider(c: Canvas, n: Num, x1: Int, x2: Int, y: Int) {
            val span = n.barMax - n.barMin
            val kx = x1 + ((n.value - n.barMin) / span).coerceIn(0.0, 1.0).times(x2 - x1 - 4).roundToInt()
            c.fill(x1, y + 5, x2, y + 7, CHIP)
            c.fill(x1, y + 5, kx, y + 7, QUIET)
            c.fill(kx, y + 1, kx + 4, y + 11, if (over(x1, y, x2, y + ROW) || held != null) TEXT else SUB)
            hit(x1, y, x2, y + ROW, drag = { px, _ ->
                val v = (n.barMin + (px - x1 - 2).toDouble() / (x2 - x1 - 4) * span).coerceIn(n.barMin, n.barMax)
                n.value = n.snap(if (n.barStep > 0) stepped(v, n.barMin, n.barStep) else v)
            }) {}
        }

        private fun own(c: Canvas, s: Setting<*>, mine: Boolean, shown: String, right: Int, y: Int): Int {
            val v = if (s == editing) value(s) else if (mine) fit(c, shown, 120) else "custom"
            val fx = right - maxOf(40, c.width(v) + 8)
            c.fill(fx, y, right, y + ROW - 1, FIELD)
            c.text(v, fx + 4, y + 2, if (s == editing) TEXT else if (mine) GREEN else FAINT)
            hit(fx, y, right, y + ROW) { edit(s, if (mine) shown else "") }
            return fx
        }

        fun value(s: Setting<*>): String = when {
            s == editing -> typed?.shown() ?: ""
            s is Num -> number(s.value)
            s is Pick -> number(s.value)
            s is Colour -> "#" + s.write()
            else -> s.value.toString()
        }

        private fun picker(c: Canvas, s: Colour, y: Int, right: Int) {
            val x = right - PICKER
            val (h, sat, v) = hsv(s.value)
            if (sat > 0 && v > 0) hue = h
            val alpha = s.value ushr 24
            fun set(rgb: Int, a: Int = alpha) { s.value = (a shl 24) or (rgb and 0xFFFFFF) }
            val cell = PICKER / 32
            for (i in 0 until 32) for (j in 0 until 32) {
                c.fill(x + i * cell, y + j * cell, x + (i + 1) * cell, y + (j + 1) * cell, rgb(hue, i / 31f, 1 - j / 31f))
            }
            val sx = x + (sat * (PICKER - 1)).roundToInt()
            val sy = y + ((1 - v) * (PICKER - 1)).roundToInt()
            frame(c, sx - 2, sy - 2, sx + 3, sy + 3, TEXT)
            hit(x, y, x + PICKER, y + PICKER, drag = { px, py ->
                set(rgb(hue, ((px - x) / (PICKER - 1f)).coerceIn(0f, 1f), 1 - ((py - y) / (PICKER - 1f)).coerceIn(0f, 1f)))
            }) {}
            val hx = x - 14
            for (j in 0 until 32) c.fill(hx, y + j * cell, hx + 8, y + (j + 1) * cell, rgb(j / 32f, 1f, 1f))
            val hy = y + (hue * (PICKER - 1)).roundToInt()
            c.fill(hx - 1, hy, hx + 9, hy + 1, TEXT)
            hit(hx, y, hx + 8, y + PICKER, drag = { _, py ->
                hue = ((py - y) / (PICKER - 1f)).coerceIn(0f, 0.999f)
                set(rgb(hue, sat, v))
            }) {}
            val ax = hx - 14
            for (j in 0 until PICKER / 4) for (i in 0 until 2) {
                c.fill(ax + i * 4, y + j * 4, ax + i * 4 + 4, y + j * 4 + 4, if ((i + j) % 2 == 0) 0xFF8A8A8A.toInt() else 0xFF5A5A5A.toInt())
            }
            for (j in 0 until 32) c.fill(ax, y + j * cell, ax + 8, y + (j + 1) * cell, ((255 - j * 255 / 31) shl 24) or (s.value and 0xFFFFFF))
            val ay = y + ((255 - alpha) * (PICKER - 1) / 255)
            c.fill(ax - 1, ay, ax + 9, ay + 1, TEXT)
            hit(ax, y, ax + 8, y + PICKER, drag = { _, py ->
                set(s.value, 255 - (((py - y) * 255) / (PICKER - 1)).coerceIn(0, 255))
            }) {}
            val px = ax - 32
            c.fill(px, y, px + 24, y + 24, s.value)
            frame(c, px, y, px + 24, y + 24, EDGE)
            underlined(c, value(s), px - 6, y + 8) { edit(s, s.write()) }
            for ((i, preset) in PRESETS.withIndex()) {
                val bx = px + 24 - (PRESETS.size - i) * 12 + 2
                c.fill(bx, y + 32, bx + 10, y + 42, preset)
                hit(bx, y + 32, bx + 10, y + 42) { set(preset) }
            }
        }

        fun rgb(h: Float, s: Float, v: Float): Int {
            val i = (h * 6).toInt() % 6
            val f = h * 6 - (h * 6).toInt()
            val p = v * (1 - s)
            val q = v * (1 - f * s)
            val t = v * (1 - (1 - f) * s)
            val (r, g, b) = when (i) {
                0 -> Triple(v, t, p)
                1 -> Triple(q, v, p)
                2 -> Triple(p, v, t)
                3 -> Triple(p, q, v)
                4 -> Triple(t, p, v)
                else -> Triple(v, p, q)
            }
            return (0xFF shl 24) or ((r * 255).roundToInt() shl 16) or ((g * 255).roundToInt() shl 8) or (b * 255).roundToInt()
        }

        fun hsv(argb: Int): Triple<Float, Float, Float> {
            val r = (argb shr 16 and 0xFF) / 255f
            val g = (argb shr 8 and 0xFF) / 255f
            val b = (argb and 0xFF) / 255f
            val max = maxOf(r, g, b)
            val d = max - minOf(r, g, b)
            val h = when {
                d == 0f -> 0f
                max == r -> ((g - b) / d).mod(6f) / 6
                max == g -> ((b - r) / d + 2) / 6
                else -> ((r - g) / d + 4) / 6
            }
            return Triple(h, if (max == 0f) 0f else d / max, max)
        }

        private fun edit(s: Setting<*>, start: String, placed: Boolean = true) {
            editing = s
            typed = Edit(start).also { if (placed) it.placeAt(mx) }
        }

        fun commit() {
            typed?.let { editing?.load(it.text.removePrefix("#")) }
            editing = null
            typed = null
            picking = null
        }

        fun inside(x: Int, y: Int) = typed?.inside(x, y) == true

        fun key(press: Press, code: Int = 0) {
            when (press) {
                Press.ESCAPE -> { editing = null; typed = null }
                Press.ENTER -> commit()
                else -> typed?.key(code, press)
            }
        }

        fun type(s: String): Boolean {
            if (editing == null) return false
            typed?.type(s)
            return true
        }
    }
}
