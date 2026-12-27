package adm.features.admmeta

import adm.kit.Settings
import adm.kit.menu.Canvas
import adm.kit.menu.Menu
import adm.kit.menu.MenuHost
import com.mojang.blaze3d.platform.InputConstants

object ImportEditor : Menu {
    override val id = "import_editor"
    override val label = "Config Import"

    private const val PANEL_W = 400
    private const val PANEL_H = 264
    private const val HDR_H = 26
    private const val FTR_H = 28
    private const val PAD = 10
    private const val SRC_ROW_H = 32
    private const val ROW_GAP = 6
    private const val BTN_W = 54
    private const val BTN_H = 18

    private var px = 0
    private var py = 0
    private var pw = 0
    private var ph = 0
    private var status = ""

    override fun open() {
        status = ""
    }

    private fun layout(w: Int, h: Int) {
        pw = minOf(PANEL_W, w - 32).coerceAtLeast(280)
        ph = minOf(PANEL_H, h - 32).coerceAtLeast(220)
        px = (w - pw) / 2
        py = (h - ph) / 2
    }

    private fun backupRowY() = py + HDR_H + 22
    private fun sourcesTopY() = backupRowY() + 26

    override fun draw(c: Canvas, w: Int, h: Int, mx: Int, my: Int) {
        layout(w, h)
        val th = MenuHost.theme

        c.fill(0, 0, w, h, th.shade)
        c.fill(px, py, px + pw, py + ph, th.bg)
        c.fill(px, py, px + pw, py + HDR_H, th.header)
        c.fill(px, py + ph - FTR_H, px + pw, py + ph, th.header)
        c.border(px, py, px + pw, py + ph, th.border)
        c.fill(px + 1, py + HDR_H, px + pw - 1, py + HDR_H + 1, th.border)
        c.fill(px + 1, py + ph - FTR_H, px + pw - 1, py + ph - FTR_H + 1, th.border)

        // Header: Back + Title
        val bx1 = px + PAD
        val bx2 = bx1 + 44
        val by1 = py + 4
        val by2 = py + HDR_H - 4
        c.fill(bx1, by1, bx2, by2, th.surface)
        c.border(bx1, by1, bx2, by2, th.border)
        if (inside(mx, my, bx1, by1, bx2, by2)) c.fill(bx1 + 1, by1 + 1, bx2 - 1, by2 - 1, th.hover)
        val backTxt = "< Back"
        c.text(backTxt, bx1 + (bx2 - bx1 - c.width(backTxt)) / 2, by1 + (by2 - by1 - c.line) / 2 + 1, th.text)

        val title = "Config Import"
        c.text(title, px + (pw - c.width(title)) / 2, py + (HDR_H - c.line) / 2 + 1, th.text)

        // Subtitle
        val sub = "Read-only import. Never modifies or disables other mods."
        c.text(fit(c, sub, pw - PAD * 2), px + PAD, py + HDR_H + 7, th.muted)

        // Backup toggle row
        val rx = px + PAD
        val rw = pw - PAD * 2
        val bRowY = backupRowY()
        val bRowH = 20
        c.fill(rx, bRowY, rx + rw, bRowY + bRowH, th.surface)
        c.border(rx, bRowY, rx + rw, bRowY + bRowH, th.border)
        if (inside(mx, my, rx, bRowY, rx + rw, bRowY + bRowH)) c.fill(rx + 1, bRowY + 1, rx + rw - 1, bRowY + bRowH - 1, th.hover)
        val chkX = rx + 8
        val chkY = bRowY + (bRowH - 8) / 2
        val backupOn = ImportFeature.keepBackup
        c.border(chkX, chkY, chkX + 8, chkY + 8, if (backupOn) th.accent else th.dim)
        if (backupOn) c.fill(chkX + 2, chkY + 2, chkX + 6, chkY + 6, th.accent)
        c.text("Backup config before import", chkX + 14, bRowY + (bRowH - c.line) / 2 + 1, if (backupOn) th.text else th.muted)

        // Source rows
        var ry = sourcesTopY()
        for (src in ImportFeature.Source.entries) {
            val found = ImportFeature.isAvailable(src)
            c.fill(rx, ry, rx + rw, ry + SRC_ROW_H, th.surface)
            c.border(rx, ry, rx + rw, ry + SRC_ROW_H, th.border)

            val btnX2 = rx + rw - 6
            val btnX1 = btnX2 - BTN_W
            val btnY1 = ry + (SRC_ROW_H - BTN_H) / 2
            val btnY2 = btnY1 + BTN_H

            val statusLabel = if (found) "Found" else "Not found"
            val statusW = c.width(statusLabel)
            val statusX = btnX1 - statusW - 8
            val textMaxW = (statusX - (rx + 8) - 6).coerceAtLeast(60)

            c.text(fit(c, src.label, textMaxW), rx + 8, ry + 6, if (found) th.text else th.muted)
            c.text(fit(c, src.hint, textMaxW), rx + 8, ry + 18, th.dim)
            c.text(statusLabel, statusX, ry + (SRC_ROW_H - c.line) / 2 + 1, if (found) th.accent else th.dim)

            c.fill(btnX1, btnY1, btnX2, btnY2, if (found) th.surfaceOn else th.header)
            c.border(btnX1, btnY1, btnX2, btnY2, if (found) th.accent else th.border)
            if (found && inside(mx, my, btnX1, btnY1, btnX2, btnY2)) {
                c.fill(btnX1 + 1, btnY1 + 1, btnX2 - 1, btnY2 - 1, th.hover)
            }
            val iTxt = "Import"
            c.text(iTxt, btnX1 + (BTN_W - c.width(iTxt)) / 2, btnY1 + (BTN_H - c.line) / 2 + 1, if (found) th.text else th.dim)

            ry += SRC_ROW_H + ROW_GAP
        }

        // Footer: Status + Config Path button
        val ftrY = py + ph - FTR_H
        val pathBtnW = 72
        val pathX2 = px + pw - PAD
        val pathX1 = pathX2 - pathBtnW
        val pathY1 = ftrY + 5
        val pathY2 = ftrY + FTR_H - 5
        c.fill(pathX1, pathY1, pathX2, pathY2, th.surface)
        c.border(pathX1, pathY1, pathX2, pathY2, th.border)
        if (inside(mx, my, pathX1, pathY1, pathX2, pathY2)) c.fill(pathX1 + 1, pathY1 + 1, pathX2 - 1, pathY2 - 1, th.hover)
        val pTxt = "Config Path"
        c.text(pTxt, pathX1 + (pathBtnW - c.width(pTxt)) / 2, pathY1 + (pathY2 - pathY1 - c.line) / 2 + 1, th.text)

        val shownStatus = if (status.isNotEmpty()) status else "Click Import next to any detected config."
        c.text(fit(c, shownStatus, pathX1 - (px + PAD) - 8), px + PAD, ftrY + (FTR_H - c.line) / 2 + 1, th.muted)
    }

    override fun click(x: Int, y: Int, right: Boolean) {
        if (right) {
            MenuHost.pop()
            return
        }
        val bx1 = px + PAD
        val bx2 = bx1 + 44
        val by1 = py + 4
        val by2 = py + HDR_H - 4
        if (inside(x, y, bx1, by1, bx2, by2)) {
            MenuHost.pop()
            return
        }

        val rx = px + PAD
        val rw = pw - PAD * 2
        val bRowY = backupRowY()
        if (inside(x, y, rx, bRowY, rx + rw, bRowY + 20)) {
            ImportFeature.settings["keepBackup"]?.load((!ImportFeature.keepBackup).toString())
            return
        }

        var ry = sourcesTopY()
        for (src in ImportFeature.Source.entries) {
            val btnX2 = rx + rw - 6
            val btnX1 = btnX2 - BTN_W
            val btnY1 = ry + (SRC_ROW_H - BTN_H) / 2
            val btnY2 = btnY1 + BTN_H
            if (inside(x, y, btnX1, btnY1, btnX2, btnY2)) {
                if (!ImportFeature.isAvailable(src)) {
                    status = "No ${src.label} config found."
                } else {
                    val n = ImportFeature.importSource(src)
                    status = if (n > 0) {
                        "Imported $n settings from ${src.label}."
                    } else {
                        "No matching settings found in ${src.label}."
                    }
                }
                return
            }
            ry += SRC_ROW_H + ROW_GAP
        }

        val ftrY = py + ph - FTR_H
        val pathBtnW = 72
        val pathX2 = px + pw - PAD
        val pathX1 = pathX2 - pathBtnW
        val pathY1 = ftrY + 5
        val pathY2 = ftrY + FTR_H - 5
        if (inside(x, y, pathX1, pathY1, pathX2, pathY2)) {
            ImportFeature.reportConfigPath()
            status = Settings.configDir.toString()
        }
    }

    override fun key(code: Int, ctrl: Boolean): Boolean {
        if (code == InputConstants.KEY_ESCAPE) {
            MenuHost.pop()
            return true
        }
        return false
    }

    private fun inside(x: Int, y: Int, x1: Int, y1: Int, x2: Int, y2: Int) = x in x1 until x2 && y in y1 until y2

    private fun fit(c: Canvas, s: String, maxW: Int): String {
        if (c.width(s) <= maxW) return s
        var t = s
        while (t.isNotEmpty() && c.width("$t..") > maxW) t = t.dropLast(1)
        return "$t.."
    }
}
