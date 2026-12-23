package adm.kit.menu

import adm.kit.BossPhase
import adm.kit.HudElement
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.kit.Settings
import adm.kit.menu.EditorUi.CARD
import adm.kit.menu.EditorUi.CARD_EDGE
import adm.kit.menu.EditorUi.CHIP
import adm.kit.menu.EditorUi.CHIP_HOVER
import adm.kit.menu.EditorUi.EDGE
import adm.kit.menu.EditorUi.FAINT
import adm.kit.menu.EditorUi.GREEN
import adm.kit.menu.EditorUi.PANEL
import adm.kit.menu.EditorUi.QUIET
import adm.kit.menu.EditorUi.ROW
import adm.kit.menu.EditorUi.ROW_HOVER
import adm.kit.menu.EditorUi.SUB
import adm.kit.menu.EditorUi.TEXT
import adm.kit.menu.EditorUi.button
import adm.kit.menu.EditorUi.clearHits
import adm.kit.menu.EditorUi.clickAt
import adm.kit.menu.EditorUi.frame
import adm.kit.menu.EditorUi.held
import adm.kit.menu.EditorUi.hit
import adm.kit.menu.EditorUi.over
import com.mojang.blaze3d.platform.InputConstants
import kotlin.math.abs
import kotlin.math.roundToInt

// Moveable HUD editor with Clear / Boss / Both tabs, Boss P1-P5 sub-phase filter, magnetic snapping,
// and clean overlap-stack handling (front-only render + stack badge + fan-out + optional slot linking).
object HudEditor : Menu {
    override val id = "hud_editor"
    override val label = "HUD"

    private const val SNAP_PX = 4
    private const val GRID = 20
    private const val PICKED = 0xFF5AAEFF.toInt()
    private const val GUIDE = 0xD0FF5AE6.toInt()
    private const val TIE = 0x55FFFFFF
    private const val LINK_COL = 0xFF55FFFF.toInt()
    private const val OVERLAP_COL = 0xFFFFAA44.toInt()
    private const val GRID_COL = 0x26FFFFFF

    var tab = HudPhase.CLEAR
    var bossFilter = BossPhase.ALL
    var snapOn = true
    var gridOn = false
    var fannedSlot: String? = null

    private var selected: HudElement? = null
    private var hovered: HudElement? = null
    private val clusterFront = HashMap<String, HudElement>()

    private var dragging = false
    private var resizing = false
    private var grabId = -1
    private var grabX = 0
    private var grabY = 0
    private val dragStarts = HashMap<HudElement, Pair<Int, Int>>()
    private var guideX = -1
    private var guideY = -1
    private var sw = 960
    private var sh = 540

    private class Popover(val members: List<HudElement>, val anchorX: Int, val anchorY: Int, val anchorW: Int, val anchorH: Int, val slotKey: String?)
    private var popover: Popover? = null

    // Temporary fan-out offsets (not persisted unless user drags a fanned HUD away).
    private val fanPos = HashMap<HudElement, Pair<Int, Int>>()

    override fun open() {
        HudEngine.editing = true
        popover = null
        fannedSlot = null
        fanPos.clear()
        snapOn = Settings.ui.get("hud_snap")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: true
        gridOn = Settings.ui.get("hud_grid")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false
    }

    override fun close() {
        HudEngine.editing = false
        popover = null
        fannedSlot = null
        fanPos.clear()
        dragging = false
        resizing = false
        held = null
        Settings.ui.addProperty("hud_snap", snapOn)
        Settings.ui.addProperty("hud_grid", gridOn)
        HudEngine.invalidateAll()
        Settings.save()
    }

    private fun visibleHuds(): List<HudElement> =
        HudEngine.all.filter { it.activeInGame() && it.matchesEditorTab(tab, bossFilter) }

    // Groups overlapping or slot-linked HUDs into clusters so stacked HUDs never render as illegible text soup.
    private fun clusters(list: List<HudElement>): List<List<HudElement>> {
        val out = ArrayList<MutableList<HudElement>>()
        val used = BooleanArray(list.size)
        for (i in list.indices) {
            if (used[i]) continue
            val group = mutableListOf(list[i])
            used[i] = true
            var changed = true
            while (changed) {
                changed = false
                for (j in list.indices) {
                    if (used[j]) continue
                    val b = list[j]
                    if (group.any { a -> sameStack(a, b) }) {
                        group += b
                        used[j] = true
                        changed = true
                    }
                }
            }
            out += group
        }
        return out
    }

    private fun sameStack(a: HudElement, b: HudElement): Boolean {
        if (a.slot != null && a.slot == b.slot) return true
        val ax1 = a.x; val ay1 = a.y; val ax2 = a.x + maxOf(16, a.width); val ay2 = a.y + maxOf(10, a.height)
        val bx1 = b.x; val by1 = b.y; val bx2 = b.x + maxOf(16, b.width); val by2 = b.y + maxOf(10, b.height)
        val ox = minOf(ax2, bx2) - maxOf(ax1, bx1)
        val oy = minOf(ay2, by2) - maxOf(ay1, by1)
        if (ox <= 0 || oy <= 0) return false
        val area = ox * oy
        val smaller = minOf((ax2 - ax1) * (ay2 - ay1), (bx2 - bx1) * (by2 - by1)).coerceAtLeast(1)
        return area * 100 >= smaller * 35
    }

    private fun clusterKey(group: List<HudElement>): String =
        group.firstNotNullOfOrNull { it.slot } ?: group.map { it.key }.sorted().joinToString("|")

    private fun frontOf(group: List<HudElement>): HudElement {
        selected?.takeIf { it in group }?.let { return it }
        val k = clusterKey(group)
        clusterFront[k]?.takeIf { it in group }?.let { return it }
        return group.first()
    }

    private fun drawX(h: HudElement): Int = fanPos[h]?.first ?: h.x
    private fun drawY(h: HudElement): Int = fanPos[h]?.second ?: h.y
    private fun boxW(h: HudElement): Int = maxOf(18, h.width)
    private fun boxH(h: HudElement): Int = maxOf(10, h.height)

    private fun computeFanLayout(group: List<HudElement>) {
        fanPos.clear()
        val base = group.first()
        var cy = base.y
        for (h in group) {
            fanPos[h] = base.x to cy.coerceIn(36, maxOf(36, sh - boxH(h) - 4))
            cy += boxH(h) + 6
        }
    }

    override fun draw(c: Canvas, w: Int, h: Int, mx: Int, my: Int) {
        EditorUi.mx = mx
        EditorUi.my = my
        sw = w
        sh = h
        clearHits()

        // Light backdrop so HUDs are legible over the live world.
        c.fill(0, 0, w, h, 0x55000000)

        if (gridOn) drawGrid(c, w, h)
        drawCrosshair(c, w / 2, h / 2)

        val list = visibleHuds()
        // Measure & place every visible HUD once so bounds are exact before clustering.
        val meas = Measure(c)
        for (hud in list) {
            if (hud.w <= 0 || hud.h <= 0) {
                val (uw, uh) = hud.bake(meas, true)
                hud.w = uw
                hud.h = uh
            }
            hud.place(w, h)
        }
        if (selected != null && selected !in list) selected = null

        val groups = clusters(list)
        if (fannedSlot != null && groups.none { clusterKey(it) == fannedSlot && it.size > 1 }) {
            fannedSlot = null
            fanPos.clear()
        }

        // Empty-space click deselects & closes popover.
        hit(0, 0, w, h) {
            selected = null
            popover = null
        }
        hit(0, 0, w, h, right = true) {
            popover = null
        }

        val activeDrag = held != null && (dragging || resizing)
        if (!activeDrag) hovered = null

        // Draw HUDs (clustered so stacked HUDs show only their front member + crisp +N badge, unless fanned out).
        for (group in groups) {
            val key = clusterKey(group)
            val fanned = key == fannedSlot && group.size > 1
            if (fanned) {
                if (group.any { it !in fanPos }) computeFanLayout(group)
                // Draw subtle container frame around fanned stack + "stack" collapse button.
                val fx1 = group.minOf { drawX(it) } - 4
                val fy1 = group.minOf { drawY(it) } - 14
                val fx2 = group.maxOf { drawX(it) + boxW(it) } + 4
                val fy2 = group.maxOf { drawY(it) + boxH(it) } + 4
                c.fill(fx1, fy1, fx2, fy2, 0x70101010)
                frame(c, fx1, fy1, fx2, fy2, LINK_COL)
                button(c, "stack", false, fx1 + 2, fy1 + 1) {
                    fannedSlot = null
                    fanPos.clear()
                }
                for (hud in group) {
                    drawOneHud(c, hud, group, stacked = false, activeDrag = activeDrag, mx = mx, my = my)
                }
            } else {
                val front = frontOf(group)
                drawOneHud(c, front, group, stacked = group.size > 1, activeDrag = activeDrag, mx = mx, my = my)
            }
        }

        if (activeDrag && guideX >= 0) c.fill(guideX, 0, guideX + 1, h, GUIDE)
        if (activeDrag && guideY >= 0) c.fill(0, guideY, w, guideY + 1, GUIDE)
        if (activeDrag && dragging) selected?.let { drawTies(c, it) }

        drawTopBar(c, w, list)
        popover?.let { drawPopover(c, w, h, it) }
    }

    private fun drawOneHud(
        c: Canvas, hud: HudElement, group: List<HudElement>, stacked: Boolean,
        activeDrag: Boolean, mx: Int, my: Int,
    ) {
        val x = drawX(hud)
        val y = drawY(hud)
        c.push()
        c.move(x.toFloat(), y.toFloat())
        c.zoom(hud.scale)
        val (uw, uh) = hud.bake(c, true)
        c.pop()
        hud.w = uw
        hud.h = uh
        val bw = boxW(hud)
        val bh = boxH(hud)
        val isSel = hud === selected
        val isOver = mx in x until (x + bw) && my in y until (y + bh)
        if (isOver && !activeDrag) hovered = hud

        if (isSel || isOver) c.fill(x, y, x + bw, y + bh, if (isSel) 0x265AAEFF else 0x16FFFFFF)
        val borderCol = when {
            isSel -> PICKED
            isOver -> 0xB0FFFFFF.toInt()
            else -> 0x40FFFFFF
        }
        frame(c, x - 1, y - 1, x + bw + 1, y + bh + 1, borderCol)

        // Drag body & right-click popover
        hit(x, y, x + bw, y + bh, drag = { px, py -> onDragHud(px, py, hud, group) }) {}
        hit(x, y, x + bw, y + bh, right = true) {
            selected = hud
            clusterFront[clusterKey(group)] = hud
            popover = Popover(group, x, y, bw, bh, group.firstNotNullOfOrNull { it.slot })
        }

        // Bottom-right scale handle when selected or hovered
        if (isSel || isOver) {
            c.fill(x + bw - 3, y + bh - 3, x + bw + 2, y + bh + 2, if (isSel) PICKED else TEXT)
            hit(x + bw - 5, y + bh - 5, x + bw + 3, y + bh + 3, drag = { px, _ -> onResizeHud(px, hud, group) }) {}
        }

        // Compact label pill above selected or hovered HUD
        if (isSel || (isOver && !activeDrag)) {
            val tag = "${hud.label} ${(hud.scale * 100).roundToInt()}%"
            val tw = c.width(tag)
            val lx = x.coerceIn(2, maxOf(2, sw - tw - 6))
            val ly = if (y >= 16) y - 13 else y + bh + 3
            c.fill(lx - 2, ly - 1, lx + tw + 3, ly + 10, 0xCC121212.toInt())
            c.text(tag, lx, ly + 1, if (isSel) PICKED else TEXT)
        }

        // Stack badge (+N) on top-right when multiple HUDs occupy this slot/region
        if (stacked) {
            val linked = group.count { it.slot != null && it.slot == hud.slot } > 1
            val badge = "+${group.size - 1}"
            val nw = c.width(badge) + 6
            val bx = (x + bw + 2).coerceAtMost(sw - nw - 2)
            val by = (y - 1).coerceAtLeast(2)
            val overBadge = over(bx, by, bx + nw, by + 11)
            c.fill(bx, by, bx + nw, by + 11, if (overBadge) CHIP_HOVER else 0xE0181818.toInt())
            frame(c, bx, by, bx + nw, by + 11, if (linked) LINK_COL else OVERLAP_COL)
            c.text(badge, bx + 3, by + 2, if (linked) LINK_COL else OVERLAP_COL)
            hit(bx, by, bx + nw, by + 11) {
                selected = hud
                popover = Popover(group, x, y, bw, bh, group.firstNotNullOfOrNull { it.slot })
            }
        }
    }

    private fun drawTopBar(c: Canvas, w: Int, visible: List<HudElement>) {
        val th = MenuHost.theme
        val tabs = HudPhase.entries
        val tabW = tabs.sumOf { c.width(it.label) + 12 } + (tabs.size - 1) * 2
        val snapLbl = if (snapOn) "Snap" else "Snap off"
        val gridLbl = if (gridOn) "Grid" else "Grid off"
        val resetLbl = if (selected != null) "Reset" else "Reset all"
        val actions = listOf(snapLbl, gridLbl, resetLbl, "Done")
        val actW = actions.sumOf { c.width(it) + 8 } + (actions.size - 1) * 2
        val barW = tabW + 14 + actW + 12
        val bx0 = (w - barW) / 2
        val by0 = 4

        hit(bx0, by0, bx0 + barW, by0 + 18) {}
        c.fill(bx0, by0, bx0 + barW, by0 + 18, PANEL)
        frame(c, bx0, by0, bx0 + barW, by0 + 18, EDGE)

        var x = bx0 + 6
        for (p in tabs) {
            val tw = c.width(p.label) + 12
            val on = tab == p
            val hover = over(x, by0 + 3, x + tw, by0 + 15)
            c.fill(x, by0 + 3, x + tw, by0 + 15, if (on) th.surfaceOn else if (hover) CHIP_HOVER else CHIP)
            if (on) c.fill(x, by0 + 14, x + tw, by0 + 15, th.accent)
            c.text(p.label, x + 6, by0 + 5, if (on) TEXT else SUB)
            hit(x, by0 + 3, x + tw, by0 + 15) {
                tab = p
                popover = null
                fannedSlot = null
                fanPos.clear()
            }
            x += tw + 2
        }

        x += 12
        x += button(c, snapLbl, snapOn, x, by0 + 3) { snapOn = !snapOn } + 2
        x += button(c, gridLbl, gridOn, x, by0 + 3) { gridOn = !gridOn } + 2
        x += button(c, resetLbl, false, x, by0 + 3) {
            val s = selected
            if (s != null) {
                s.reset()
                s.place(sw, sh)
            } else {
                for (h in visible) { h.reset(); h.place(sw, sh) }
            }
            popover = null
            fannedSlot = null
            fanPos.clear()
        } + 2
        button(c, "Done", false, x, by0 + 3) {
            if (!MenuHost.pop()) close()
        }

        // Boss sub-phase filter pills (All | P1 | P2 | P3 | P4 | P5) right under top bar when on Boss tab.
        if (tab == HudPhase.BOSS) {
            val phases = BossPhase.entries
            val pw = phases.sumOf { c.width(it.label) + 10 } + (phases.size - 1) * 2 + 8
            val px0 = (w - pw) / 2
            val py0 = by0 + 20
            hit(px0, py0, px0 + pw, py0 + 15) {}
            c.fill(px0, py0, px0 + pw, py0 + 15, PANEL)
            frame(c, px0, py0, px0 + pw, py0 + 15, EDGE)
            var px = px0 + 4
            for (bp in phases) {
                val tw = c.width(bp.label) + 10
                val on = bossFilter == bp
                c.fill(px, py0 + 2, px + tw, py0 + 13, if (on) th.surfaceOn else if (over(px, py0 + 2, px + tw, py0 + 13)) CHIP_HOVER else CHIP)
                c.text(bp.label, px + 5, py0 + 4, if (on) th.accent else SUB)
                hit(px, py0 + 2, px + tw, py0 + 13) {
                    bossFilter = bp
                    popover = null
                    fannedSlot = null
                    fanPos.clear()
                }
                px += tw + 2
            }
        }
    }

    private fun drawPopover(c: Canvas, w: Int, h: Int, pop: Popover) {
        val multi = pop.members.size > 1
        val single = pop.members.first()
        val hasEditor = !multi && MenuHost.editors[single.feature.id] != null
        val rows = if (multi) pop.members.size + 1 else (if (hasEditor) 4 else 3)
        val maxName = pop.members.maxOfOrNull { c.width(it.label) } ?: 60
        val pw = maxOf(116, maxName + (if (multi) 44 else 20))
        val ph = rows * (ROW + 2) + 8
        var px = pop.anchorX + pop.anchorW + 8
        if (px + pw > w - 4) px = (pop.anchorX - pw - 8).coerceAtLeast(4)
        val py = pop.anchorY.coerceIn(40, maxOf(40, h - ph - 4))

        hit(px, py, px + pw, py + ph) {}
        c.fill(px, py, px + pw, py + ph, CARD)
        frame(c, px, py, px + pw, py + ph, CARD_EDGE)

        var cy = py + 4
        if (multi) {
            val front = frontOf(pop.members)
            val sharedSlot = pop.slotKey ?: "slot_${front.id}"
            for (hud in pop.members) {
                val isFront = hud === front
                val linked = hud.slot != null && hud.slot == sharedSlot
                if (over(px + 2, cy, px + pw - 2, cy + ROW)) c.fill(px + 2, cy, px + pw - 2, cy + ROW, ROW_HOVER)
                c.fill(px + 6, cy + 4, px + 9, cy + 7, if (isFront) GREEN else FAINT)
                c.text(hud.label, px + 13, cy + 2, if (isFront) TEXT else SUB)
                val tag = if (linked) "link" else "free"
                val tw = c.width(tag) + 6
                val tx = px + pw - tw - 4
                c.fill(tx, cy, tx + tw, cy + ROW - 1, if (over(tx, cy, tx + tw, cy + ROW - 1)) CHIP_HOVER else CHIP)
                c.text(tag, tx + 3, cy + 2, if (linked) LINK_COL else QUIET)
                hit(px + 2, cy, tx - 2, cy + ROW) {
                    selected = hud
                    clusterFront[clusterKey(pop.members)] = hud
                    popover = null
                }
                hit(tx, cy, tx + tw, cy + ROW) {
                    if (linked) {
                        hud.slot = null
                    } else {
                        hud.slot = sharedSlot
                        hud.x = front.x
                        hud.y = front.y
                        hud.scale = front.scale
                        hud.keep(sw, sh)
                    }
                    Settings.save()
                }
                cy += ROW + 2
            }
            val fx = px + 5
            val bw = button(c, "Fan out", false, fx, cy) {
                fannedSlot = clusterKey(pop.members)
                computeFanLayout(pop.members)
                popover = null
            }
            button(c, "Reset", false, fx + bw + 4, cy) {
                for (m in pop.members) { m.reset(); m.place(sw, sh) }
                popover = null
            }
        } else {
            fun item(label: String, accent: Boolean = false, fn: () -> Unit) {
                if (over(px + 2, cy, px + pw - 2, cy + ROW)) c.fill(px + 2, cy, px + pw - 2, cy + ROW, ROW_HOVER)
                c.text(label, px + 6, cy + 2, if (accent) MenuHost.theme.accent else TEXT)
                hit(px + 2, cy, px + pw - 2, cy + ROW) { fn(); popover = null }
                cy += ROW + 2
            }
            if (hasEditor) {
                item("Edit ${single.feature.id}", accent = true) {
                    MenuHost.editors[single.feature.id]?.let(MenuHost::push)
                }
            }
            item("Center X") { single.x = (sw - single.width) / 2; single.keep(sw, sh) }
            item("Center Y") { single.y = (sh - single.height) / 2; single.keep(sw, sh) }
            item("Reset") { single.reset(); single.place(sw, sh) }
        }
    }

    private fun linkedSiblings(hud: HudElement): List<HudElement> {
        val sl = hud.slot ?: return listOf(hud)
        return HudEngine.all.filter { it.slot == sl }
    }

    private fun onDragHud(px: Int, py: Int, hud: HudElement, group: List<HudElement>) {
        if (grabId != EditorUi.presses) {
            grabId = EditorUi.presses
            dragging = true
            resizing = false
            selected = hud
            popover = null
            clusterFront[clusterKey(group)] = hud
            grabX = px
            grabY = py
            guideX = -1
            guideY = -1
            dragStarts.clear()
            val fanned = clusterKey(group) == fannedSlot
            if (fanned) {
                // Dragging an individual HUD out of a fan detaches its slot so it moves independently.
                hud.x = drawX(hud)
                hud.y = drawY(hud)
                hud.slot = null
                fannedSlot = null
                fanPos.clear()
                dragStarts[hud] = hud.x to hud.y
            } else {
                for (m in linkedSiblings(hud)) dragStarts[m] = m.x to m.y
            }
            return
        }
        var dx = px - grabX
        var dy = py - grabY
        val (sx, sy) = dragStarts[hud] ?: return
        val nx = sx + dx
        val ny = sy + dy
        val bw = boxW(hud)
        val bh = boxH(hud)
        guideX = -1
        guideY = -1
        if (snapOn && !EditorUi.ctrl) {
            val others = visibleHuds().filter { it !in dragStarts }
            val xs = listOf(0, sw / 2, sw, sw / 2 - 91, sw / 2 + 91) + others.flatMap { listOf(it.x, it.x + boxW(it) / 2, it.x + boxW(it)) }
            val ys = listOf(0, sh / 2, sh, sh - 22) + others.flatMap { listOf(it.y, it.y + boxH(it) / 2, it.y + boxH(it)) }
            snap(xs, intArrayOf(nx, nx + bw / 2, nx + bw))?.let { (at, by) -> guideX = at; dx += by }
            snap(ys, intArrayOf(ny, ny + bh / 2, ny + bh))?.let { (at, by) -> guideY = at; dy += by }
        }
        for ((m, start) in dragStarts) {
            m.x = (start.first + dx).coerceIn(0, maxOf(0, sw - boxW(m)))
            m.y = (start.second + dy).coerceIn(0, maxOf(0, sh - boxH(m)))
            m.keep(sw, sh)
        }
    }

    private fun onResizeHud(px: Int, hud: HudElement, group: List<HudElement>) {
        if (grabId != EditorUi.presses) {
            grabId = EditorUi.presses
            resizing = true
            dragging = false
            selected = hud
            popover = null
            clusterFront[clusterKey(group)] = hud
        }
        if (hud.w <= 0) return
        val step = if (EditorUi.shift) 0.01f else 0.05f
        val s = (((px - drawX(hud)).toFloat() / hud.w) / step).roundToInt() * step
        val clamped = s.coerceIn(0.4f, 4f)
        val targets = if (clusterKey(group) == fannedSlot) listOf(hud) else linkedSiblings(hud)
        for (m in targets) {
            m.scale = clamped
            m.keep(sw, sh)
        }
    }

    private fun snap(lines: List<Int>, edges: IntArray): Pair<Int, Int>? {
        var best: Pair<Int, Int>? = null
        for (e in edges) for (l in lines) {
            val d = l - e
            if (abs(d) <= SNAP_PX && (best == null || abs(d) < abs(best.second))) best = l to d
        }
        return best
    }

    private fun drawGrid(c: Canvas, w: Int, h: Int) {
        var x = w / 2
        while (x >= 0) { c.fill(x, 0, x + 1, h, GRID_COL); x -= GRID }
        x = w / 2 + GRID
        while (x < w) { c.fill(x, 0, x + 1, h, GRID_COL); x += GRID }
        var y = h / 2
        while (y >= 0) { c.fill(0, y, w, y + 1, GRID_COL); y -= GRID }
        y = h / 2 + GRID
        while (y < h) { c.fill(0, y, w, y + 1, GRID_COL); y += GRID }
    }

    private fun drawCrosshair(c: Canvas, cx: Int, cy: Int) {
        c.fill(cx - 4, cy, cx + 5, cy + 1, 0xCCFFFFFF.toInt())
        c.fill(cx, cy - 4, cx + 1, cy + 5, 0xCCFFFFFF.toInt())
    }

    private fun drawTies(c: Canvas, hud: HudElement) {
        val x1 = hud.x; val y1 = hud.y; val x2 = x1 + boxW(hud); val y2 = y1 + boxH(hud)
        val cx = (x1 + x2) / 2; val cy = (y1 + y2) / 2
        when (hud.ax) {
            0 -> c.fill(0, cy, x1, cy + 1, TIE)
            2 -> c.fill(x2, cy, sw, cy + 1, TIE)
            else -> c.fill(minOf(cx, sw / 2), cy, maxOf(cx, sw / 2) + 1, cy + 1, TIE)
        }
        when (hud.ay) {
            0 -> c.fill(cx, 0, cx + 1, y1, TIE)
            2 -> c.fill(cx, y2, cx + 1, sh, TIE)
            else -> c.fill(cx, minOf(cy, sh / 2), cx + 1, maxOf(cy, sh / 2) + 1, TIE)
        }
    }

    override fun click(x: Int, y: Int, right: Boolean) {
        clickAt(x, y, right)
    }

    override fun drag(x: Int, y: Int, right: Boolean) {
        if (!right) held?.invoke(x, y)
    }

    override fun release(x: Int, y: Int, right: Boolean) {
        if (dragging || resizing) Settings.save()
        dragging = false
        resizing = false
        held = null
        guideX = -1
        guideY = -1
    }

    override fun scroll(x: Int, y: Int, amount: Double) {
        val hud = selected ?: hovered ?: return
        val step = if (EditorUi.shift) 0.01f else 0.05f
        val delta = if (amount > 0) step else -step
        val targets = if (fannedSlot != null) listOf(hud) else linkedSiblings(hud)
        for (m in targets) {
            m.scale = (m.scale + delta).coerceIn(0.4f, 4f)
            m.keep(sw, sh)
        }
        Settings.save()
    }

    override fun key(code: Int, ctrl: Boolean): Boolean {
        if (code == InputConstants.KEY_ESCAPE && (popover != null || fannedSlot != null)) {
            popover = null
            fannedSlot = null
            fanPos.clear()
            return true
        }
        val list = visibleHuds()
        if (code == InputConstants.KEY_G) {
            gridOn = !gridOn
            return true
        }
        if (code == InputConstants.KEY_TAB && list.isNotEmpty()) {
            val next = list[(list.indexOf(selected) + 1) % list.size]
            selected = next
            for (g in clusters(list)) if (next in g) clusterFront[clusterKey(g)] = next
            return true
        }
        val hud = selected ?: return false
        val step = if (EditorUi.shift) 10 else 1
        val targets = if (fannedSlot != null) listOf(hud) else linkedSiblings(hud)
        when {
            ctrl && code == InputConstants.KEY_H -> for (m in targets) { m.x = (sw - boxW(m)) / 2; m.keep(sw, sh) }
            ctrl && code == InputConstants.KEY_V -> for (m in targets) { m.y = (sh - boxH(m)) / 2; m.keep(sw, sh) }
            code == InputConstants.KEY_LEFT -> for (m in targets) { m.x = (m.x - step).coerceAtLeast(0); m.keep(sw, sh) }
            code == InputConstants.KEY_RIGHT -> for (m in targets) { m.x = (m.x + step).coerceAtMost(maxOf(0, sw - boxW(m))); m.keep(sw, sh) }
            code == InputConstants.KEY_UP -> for (m in targets) { m.y = (m.y - step).coerceAtLeast(0); m.keep(sw, sh) }
            code == InputConstants.KEY_DOWN -> for (m in targets) { m.y = (m.y + step).coerceAtMost(maxOf(0, sh - boxH(m))); m.keep(sw, sh) }
            code == InputConstants.KEY_EQUALS -> for (m in targets) { m.scale = (m.scale + 0.05f).coerceIn(0.4f, 4f); m.keep(sw, sh) }
            code == InputConstants.KEY_MINUS -> for (m in targets) { m.scale = (m.scale - 0.05f).coerceIn(0.4f, 4f); m.keep(sw, sh) }
            code == InputConstants.KEY_R -> for (m in targets) { m.reset(); m.place(sw, sh) }
            else -> return false
        }
        Settings.save()
        return true
    }

    private class Measure(private val c: Canvas) : Canvas {
        override fun fill(x1: Int, y1: Int, x2: Int, y2: Int, colour: Int) {}
        override fun text(s: String, x: Int, y: Int, colour: Int, shadow: Boolean) {}
        override fun width(s: String) = c.width(s)
        override val line get() = c.line
    }
}
