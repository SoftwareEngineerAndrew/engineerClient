package adm.features.keybinds

import adm.kit.menu.Canvas
import adm.kit.menu.Menu
import adm.kit.menu.MenuHost
import com.mojang.blaze3d.platform.InputConstants

object KeybindsEditor : Menu {
    override val id = "keybinds_editor"
    override val label = "Keybinds"

    private const val PANEL_W = 420
    private const val PANEL_MAX_H = 300
    private const val HDR_H = 26
    private const val FTR_H = 30
    private const val PAD = 10
    private const val ROW_H = 22
    private const val ROW_GAP = 4
    private const val DRAG_W = 20
    private const val KEY_W = 64
    private const val DEL_W = 20
    private const val CELL_GAP = 4
    private const val COL_DEL_HOVER = 0x55E04848
    private const val COL_DEL_TEXT = 0xFFE05858.toInt()

    private var px = 0
    private var py = 0
    private var pw = 0
    private var ph = 0
    private var scroll = 0

    private var editIndex = -1
    private var caret = 0
    private var bindIndex = -1
    private var dragIndex = -1
    private var dragHoverIndex = -1
    private var dragStartY = 0
    private var dragCurY = 0

    override fun open() {
        editIndex = -1
        bindIndex = -1
        dragIndex = -1
        dragHoverIndex = -1
        scroll = 0
    }

    override fun close() {
        editIndex = -1
        bindIndex = -1
        dragIndex = -1
        Keybinds.persist()
    }

    private fun layout(w: Int, h: Int) {
        pw = minOf(PANEL_W, w - 32).coerceAtLeast(240)
        ph = minOf(PANEL_MAX_H, h - 32).coerceAtLeast(140)
        px = (w - pw) / 2
        py = (h - ph) / 2
    }

    private fun listTop() = py + HDR_H + PAD
    private fun listBot() = py + ph - FTR_H - PAD
    private fun listH() = (listBot() - listTop()).coerceAtLeast(ROW_H)
    private fun listLeft() = px + PAD
    private fun listRight() = px + pw - PAD

    private fun maxScroll(): Int {
        val total = Keybinds.commandBinds.size * (ROW_H + ROW_GAP) - ROW_GAP
        return (total - listH()).coerceAtLeast(0)
    }

    override fun draw(c: Canvas, w: Int, h: Int, mx: Int, my: Int) {
        layout(w, h)
        val th = MenuHost.theme
        scroll = scroll.coerceIn(0, maxScroll())

        c.fill(0, 0, w, h, th.shade)
        c.fill(px, py, px + pw, py + ph, th.bg)
        c.fill(px, py, px + pw, py + HDR_H, th.header)
        c.fill(px, py + ph - FTR_H, px + pw, py + ph, th.header)
        c.border(px, py, px + pw, py + ph, th.border)
        c.fill(px + 1, py + HDR_H, px + pw - 1, py + HDR_H + 1, th.border)
        c.fill(px + 1, py + ph - FTR_H, px + pw - 1, py + ph - FTR_H + 1, th.border)

        // Header: Back + Title
        val backX1 = px + PAD
        val backX2 = backX1 + 42
        val backY1 = py + 4
        val backY2 = py + HDR_H - 4
        c.fill(backX1, backY1, backX2, backY2, th.surface)
        c.border(backX1, backY1, backX2, backY2, th.border)
        if (inside(mx, my, backX1, backY1, backX2, backY2)) c.fill(backX1 + 1, backY1 + 1, backX2 - 1, backY2 - 1, th.hover)
        val backTxt = "< Back"
        c.text(backTxt, backX1 + (backX2 - backX1 - c.width(backTxt)) / 2, backY1 + (backY2 - backY1 - c.line) / 2 + 1, th.text)

        val title = "Command Keybinds"
        c.text(title, px + (pw - c.width(title)) / 2, py + (HDR_H - c.line) / 2 + 1, th.text)

        // Rows
        val lTop = listTop()
        val lBot = listBot()
        val lLeft = listLeft()
        val lRight = listRight()

        if (Keybinds.commandBinds.isEmpty()) {
            val empty = "No command keybinds"
            c.text(empty, px + (pw - c.width(empty)) / 2, lTop + (listH() - c.line) / 2, th.dim)
        } else {
            c.clip(lLeft, lTop, lRight, lBot) {
                for ((i, bind) in Keybinds.commandBinds.withIndex()) {
                    val ry = lTop + i * (ROW_H + ROW_GAP) - scroll
                    if (ry + ROW_H < lTop || ry > lBot) continue
                    drawRow(c, i, bind, lLeft, lRight, ry, mx, my, isDragging = (i == dragIndex))
                }
                if (dragIndex in Keybinds.commandBinds.indices && dragHoverIndex in Keybinds.commandBinds.indices && dragHoverIndex != dragIndex) {
                    val insY = if (dragHoverIndex > dragIndex) {
                        lTop + (dragHoverIndex + 1) * (ROW_H + ROW_GAP) - scroll - ROW_GAP / 2
                    } else {
                        lTop + dragHoverIndex * (ROW_H + ROW_GAP) - scroll - ROW_GAP / 2
                    }
                    c.fill(lLeft, insY - 1, lRight, insY + 1, th.accent)
                }
            }
        }

        // Footer: + Add
        val addW = 72
        val addH = 18
        val addX1 = px + (pw - addW) / 2
        val addY1 = py + ph - FTR_H + (FTR_H - addH) / 2
        val addX2 = addX1 + addW
        val addY2 = addY1 + addH
        c.fill(addX1, addY1, addX2, addY2, th.surfaceOn)
        c.border(addX1, addY1, addX2, addY2, th.accent)
        if (inside(mx, my, addX1, addY1, addX2, addY2)) c.fill(addX1 + 1, addY1 + 1, addX2 - 1, addY2 - 1, th.hover)
        val addTxt = "+ Add"
        c.text(addTxt, addX1 + (addW - c.width(addTxt)) / 2, addY1 + (addH - c.line) / 2 + 1, th.text)
    }

    private fun drawRow(
        c: Canvas,
        idx: Int,
        bind: CommandBind,
        left: Int,
        right: Int,
        y: Int,
        mx: Int,
        my: Int,
        isDragging: Boolean,
    ) {
        val th = MenuHost.theme
        val dragX1 = left
        val dragX2 = dragX1 + DRAG_W
        val delX2 = right
        val delX1 = delX2 - DEL_W
        val keyX2 = delX1 - CELL_GAP
        val keyX1 = keyX2 - KEY_W
        val cmdX1 = dragX2 + CELL_GAP
        val cmdX2 = keyX1 - CELL_GAP

        // 1. Far-left drag handle (3 horizontal grip bars)
        val dragHover = inside(mx, my, dragX1, y, dragX2, y + ROW_H)
        c.fill(dragX1, y, dragX2, y + ROW_H, if (isDragging) th.surfaceOn else th.surface)
        c.border(dragX1, y, dragX2, y + ROW_H, if (isDragging) th.accent else th.border)
        if (dragHover && !isDragging) c.fill(dragX1 + 1, y + 1, dragX2 - 1, y + ROW_H - 1, th.hover)
        val gx1 = dragX1 + 5
        val gx2 = dragX2 - 5
        val gripCol = if (isDragging || dragHover) th.accent else th.muted
        val midY = y + ROW_H / 2
        c.fill(gx1, midY - 4, gx2, midY - 3, gripCol)
        c.fill(gx1, midY, gx2, midY + 1, gripCol)
        c.fill(gx1, midY + 4, gx2, midY + 5, gripCol)

        // 2. Command input field (to the right of drag handle)
        val focused = editIndex == idx
        val cmdHover = inside(mx, my, cmdX1, y, cmdX2, y + ROW_H)
        c.fill(cmdX1, y, cmdX2, y + ROW_H, if (focused) th.header else th.surface)
        c.border(cmdX1, y, cmdX2, y + ROW_H, if (focused) th.accent else th.border)
        if (cmdHover && !focused) c.fill(cmdX1 + 1, y + 1, cmdX2 - 1, y + ROW_H - 1, th.hover)
        val ty = y + (ROW_H - c.line) / 2 + 1
        c.clip(cmdX1 + 4, y + 1, cmdX2 - 4, y + ROW_H - 1) {
            if (bind.command.isEmpty() && !focused) {
                c.text("/command", cmdX1 + 6, ty, th.dim)
            } else {
                val txt = bind.command
                val innerW = (cmdX2 - cmdX1 - 12).coerceAtLeast(16)
                val pos = caret.coerceIn(0, txt.length)
                val cursorW = c.width(txt.substring(0, pos))
                val shift = if (focused && cursorW > innerW) cursorW - innerW else 0
                c.text(txt, cmdX1 + 6 - shift, ty, th.text)
                if (focused && (System.currentTimeMillis() / 500L) % 2L == 0L) {
                    val cx = cmdX1 + 6 + cursorW - shift
                    c.fill(cx, y + 4, cx + 1, y + ROW_H - 4, th.accent)
                }
            }
        }

        // 3. Keybind button (to the left of the X icon)
        val capturing = bindIndex == idx
        val keyHover = inside(mx, my, keyX1, y, keyX2, y + ROW_H)
        c.fill(keyX1, y, keyX2, y + ROW_H, if (capturing) th.surfaceOn else th.surface)
        c.border(keyX1, y, keyX2, y + ROW_H, if (capturing) th.accent else th.border)
        if (keyHover && !capturing) c.fill(keyX1 + 1, y + 1, keyX2 - 1, y + ROW_H - 1, th.hover)
        val ktxt = if (capturing) "..." else Keybinds.keyLabel(bind.code, bind.mouse)
        val kcol = if (capturing) th.accent else if (bind.code == CommandBind.NONE) th.dim else th.text
        c.text(ktxt, keyX1 + (KEY_W - c.width(ktxt)) / 2, ty, kcol)

        // 4. Far-right X delete button
        val delHover = inside(mx, my, delX1, y, delX2, y + ROW_H)
        c.fill(delX1, y, delX2, y + ROW_H, if (delHover) COL_DEL_HOVER else th.surface)
        c.border(delX1, y, delX2, y + ROW_H, if (delHover) COL_DEL_TEXT else th.border)
        val xtxt = "x"
        c.text(xtxt, delX1 + (DEL_W - c.width(xtxt)) / 2, ty, if (delHover) COL_DEL_TEXT else th.muted)
    }

    override fun mouseButton(button: Int): Boolean {
        if (bindIndex in Keybinds.commandBinds.indices) {
            val b = Keybinds.commandBinds[bindIndex]
            b.code = button
            b.mouse = true
            bindIndex = -1
            Keybinds.persist()
            return true
        }
        return false
    }

    override fun click(x: Int, y: Int, right: Boolean) {
        // Back button
        if (inside(x, y, px + PAD, py + 4, px + PAD + 42, py + HDR_H - 4)) {
            MenuHost.pop()
            return
        }

        // + Add button
        val addW = 72
        val addH = 18
        val addX1 = px + (pw - addW) / 2
        val addY1 = py + ph - FTR_H + (FTR_H - addH) / 2
        if (inside(x, y, addX1, addY1, addX1 + addW, addY1 + addH)) {
            Keybinds.commandBinds.add(CommandBind("", CommandBind.NONE, false))
            editIndex = Keybinds.commandBinds.lastIndex
            caret = 0
            bindIndex = -1
            scroll = maxScroll()
            Keybinds.persist()
            return
        }

        editIndex = -1
        bindIndex = -1

        val lTop = listTop()
        val lBot = listBot()
        val lLeft = listLeft()
        val lRight = listRight()
        if (!inside(x, y, lLeft, lTop, lRight, lBot)) return

        val dragX1 = lLeft
        val dragX2 = dragX1 + DRAG_W
        val delX2 = lRight
        val delX1 = delX2 - DEL_W
        val keyX2 = delX1 - CELL_GAP
        val keyX1 = keyX2 - KEY_W
        val cmdX1 = dragX2 + CELL_GAP
        val cmdX2 = keyX1 - CELL_GAP

        for (i in Keybinds.commandBinds.indices) {
            val ry = lTop + i * (ROW_H + ROW_GAP) - scroll
            if (y !in ry until (ry + ROW_H)) continue
            when {
                x in dragX1 until dragX2 && !right -> {
                    dragIndex = i
                    dragHoverIndex = i
                    dragStartY = y
                    dragCurY = y
                }
                x in cmdX1 until cmdX2 -> {
                    editIndex = i
                    caret = Keybinds.commandBinds[i].command.length
                }
                x in keyX1 until keyX2 -> {
                    if (right) {
                        Keybinds.commandBinds[i].code = CommandBind.NONE
                        Keybinds.commandBinds[i].mouse = false
                        Keybinds.persist()
                    } else {
                        bindIndex = i
                    }
                }
                x in delX1 until delX2 -> {
                    Keybinds.commandBinds.removeAt(i)
                    Keybinds.persist()
                }
            }
            return
        }
    }

    override fun drag(x: Int, y: Int, right: Boolean) {
        if (dragIndex !in Keybinds.commandBinds.indices) return
        dragCurY = y
        val rel = (y - listTop() + scroll) / (ROW_H + ROW_GAP)
        dragHoverIndex = rel.coerceIn(0, Keybinds.commandBinds.lastIndex)
    }

    override fun release(x: Int, y: Int, right: Boolean) {
        if (dragIndex in Keybinds.commandBinds.indices && dragHoverIndex in Keybinds.commandBinds.indices && dragIndex != dragHoverIndex) {
            val item = Keybinds.commandBinds.removeAt(dragIndex)
            Keybinds.commandBinds.add(dragHoverIndex, item)
            Keybinds.persist()
        }
        dragIndex = -1
        dragHoverIndex = -1
    }

    override fun scroll(x: Int, y: Int, amount: Double) {
        scroll = (scroll - (amount * 18).toInt()).coerceIn(0, maxScroll())
    }

    override fun key(code: Int, ctrl: Boolean): Boolean {
        if (bindIndex in Keybinds.commandBinds.indices) {
            val b = Keybinds.commandBinds[bindIndex]
            if (code == InputConstants.KEY_ESCAPE) {
                b.code = CommandBind.NONE
                b.mouse = false
            } else {
                b.code = code
                b.mouse = false
            }
            bindIndex = -1
            Keybinds.persist()
            return true
        }
        if (editIndex !in Keybinds.commandBinds.indices) return false
        val b = Keybinds.commandBinds[editIndex]
        val txt = b.command
        caret = caret.coerceIn(0, txt.length)
        when (code) {
            InputConstants.KEY_ESCAPE, InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> {
                editIndex = -1
                Keybinds.persist()
                return true
            }
            InputConstants.KEY_BACKSPACE -> {
                if (caret > 0) {
                    b.command = txt.removeRange(caret - 1, caret)
                    caret--
                    Keybinds.persist()
                }
                return true
            }
            InputConstants.KEY_DELETE -> {
                if (caret < txt.length) {
                    b.command = txt.removeRange(caret, caret + 1)
                    Keybinds.persist()
                }
                return true
            }
            InputConstants.KEY_LEFT -> {
                if (caret > 0) caret--
                return true
            }
            InputConstants.KEY_RIGHT -> {
                if (caret < txt.length) caret++
                return true
            }
            InputConstants.KEY_HOME -> {
                caret = 0
                return true
            }
            InputConstants.KEY_END -> {
                caret = txt.length
                return true
            }
            InputConstants.KEY_A if ctrl -> {
                caret = txt.length
                return true
            }
            else -> return true
        }
    }

    override fun char(cp: Int): Boolean {
        if (editIndex !in Keybinds.commandBinds.indices) return false
        if (cp < 32 || cp == 127) return false
        val b = Keybinds.commandBinds[editIndex]
        val txt = b.command
        if (txt.length >= 256) return true
        val pos = caret.coerceIn(0, txt.length)
        b.command = txt.substring(0, pos) + cp.toChar() + txt.substring(pos)
        caret = pos + 1
        Keybinds.persist()
        return true
    }

    private fun inside(x: Int, y: Int, x1: Int, y1: Int, x2: Int, y2: Int) = x in x1 until x2 && y in y1 until y2
}
