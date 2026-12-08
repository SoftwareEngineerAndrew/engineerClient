package com.engineerclient.dungeon

import com.adm.AdmMod.mc
import com.engineerclient.dungeon.BossWaypoints.Waypoint
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.network.chat.Component
import net.minecraft.sounds.SoundEvents
import kotlin.math.max
import kotlin.math.min

class BossWaypointScreen(private val previous: Screen?) : Screen(Component.literal("Boss Waypoints")) {
    private val list get() = BossWaypoints.list
    private var scroll = 0
    private var scrollLeft = 0.0

    private val winW get() = min(600, width - 20)
    private val winH get() = min(300, height - 20)
    private val winX get() = (width - winW) / 2
    private val winY get() = (height - winH) / 2
    private val listX get() = winX + 10
    private val listY get() = winY + 38
    private val listW get() = winW - 30
    private val listH get() = winH - 74
    private val visible get() = max(1, listH / ROW_H)
    private val labelW get() = listW - POS_W - FLOOR_W - PHASE_W - COLOR_W - ON_W - DEL_W - GAP * 8

    override fun init() {
        scroll = scroll.coerceIn(0, max(0, list.size - visible))
        for (i in scroll until min(list.size, scroll + visible)) {
            val w = list[i]
            val y = listY + (i - scroll) * ROW_H + 4
            var x = listX + GAP + POS_W + GAP
            fun box(bw: Int, value: String, hint: String, max: Int, valid: (String) -> Boolean, set: (String) -> Unit) {
                val b = EditBox(font, x, y, bw, 16, Component.literal(hint))
                b.setMaxLength(max)
                b.value = value
                b.setHint(Component.literal("§8$hint"))
                b.setTextColor(if (valid(value)) -1 else BAD)
                b.setResponder { t -> val ok = valid(t); b.setTextColor(if (ok) -1 else BAD); if (ok) set(t) }
                addRenderableWidget(b)
                x += bw + GAP
            }
            box(labelW, w.label ?: "", "Label", 128, { true }) { w.label = it.ifEmpty { null } }
            box(FLOOR_W, w.floor?.toString() ?: "", "any", 1, { it.isEmpty() || it.toIntOrNull() in 0..7 }) { w.floor = it.toIntOrNull() }
            box(PHASE_W, w.phase ?: "", "any", 2, { it.isEmpty() || it.uppercase() in BossWaypoints.PHASES }) { w.phase = it.uppercase().ifEmpty { null } }
            box(COLOR_W, w.color, "RRGGBBAA", 9, { BossWaypoints.validColor(hex(it)) }) { w.recolor(hex(it)) }
        }
    }

    // # optional; 6 digits = opaque
    private fun hex(t: String): String = t.removePrefix("#").uppercase().let { if (it.length == 6) it + "FF" else it }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, a: Float) {
        val x = winX
        val y = winY
        val w = winW
        val h = winH
        graphics.fill(x, y, x + w, y + h, 0xF0141414.toInt())
        graphics.fill(x, y, x + w, y + 2, ACCENT)
        graphics.centeredText(font, "§lBoss Waypoints", x + w / 2, y + 8, -1)

        var hx = listX + GAP
        for ((label, cw) in listOf("Position" to POS_W, "Label" to labelW, "Floor" to FLOOR_W, "Phase" to PHASE_W, "Color" to COLOR_W)) {
            graphics.text(font, label, hx + 2, listY - 11, 0xFF808080.toInt())
            hx += cw + GAP
        }

        if (list.isEmpty()) graphics.centeredText(font, "§7No boss waypoints. Place them with edit mode or /adm waypoint add.", x + w / 2, listY + listH / 2 - 4, -1)
        for (i in scroll until min(list.size, scroll + visible)) {
            val wp = list[i]
            val ry = listY + (i - scroll) * ROW_H
            if (mouseX in listX..listX + listW && mouseY in ry until ry + ROW_H) graphics.fill(listX, ry, listX + listW, ry + ROW_H, 0x0FFFFFFF)
            graphics.text(font, (if (wp.off) "§8" else "§7") + posText(wp), listX + GAP + 2, ry + 8, -1)
            if (BossWaypoints.validColor(wp.color)) graphics.fill(onX - GAP - 7, ry + 8, onX - GAP - 1, ry + 14, wp.color().rgba)
            button(graphics, if (wp.off) "§cOff" else "§aOn", onX, ry + 4, ON_W, mouseX, mouseY)
            button(graphics, "§cX", delX, ry + 4, DEL_W, mouseX, mouseY)
        }

        if (list.size > visible) {
            val barX = x + w - 14
            val thumbH = max(20, listH * visible / list.size)
            val thumbY = listY + (listH - thumbH) * scroll / (list.size - visible)
            graphics.fill(barX, listY, barX + 5, listY + listH, 0x18FFFFFF)
            graphics.fill(barX, thumbY, barX + 5, thumbY + thumbH, ACCENT)
        }

        button(graphics, "Export", exportX, bottomY, IO_W, mouseX, mouseY)
        button(graphics, "Import", importX, bottomY, IO_W, mouseX, mouseY)
        graphics.text(font, "§8Clipboard · /adm waypoint list, toggle, add, edit", listX, bottomY + 4, -1)

        super.extractRenderState(graphics, mouseX, mouseY, a)
    }

    private val onX get() = listX + listW - DEL_W - GAP - ON_W
    private val delX get() = onX + ON_W + GAP
    private val bottomY get() = winY + winH - 26
    private val importX get() = winX + winW - 14 - IO_W
    private val exportX get() = importX - GAP - IO_W

    private fun button(graphics: GuiGraphicsExtractor, label: String, bx: Int, by: Int, bw: Int, mouseX: Int, mouseY: Int) {
        val over = mouseX in bx..bx + bw && mouseY in by..by + 16
        graphics.fill(bx, by, bx + bw, by + 16, if (over) 0x6455AAFF else 0x12FFFFFF)
        graphics.centeredText(font, label, bx + bw / 2, by + 4, if (over) -1 else 0xFFC0C0C0.toInt())
    }

    private fun hit(mx: Int, my: Int, bx: Int, by: Int, bw: Int) = mx in bx..bx + bw && my in by..by + 16

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (event.button() != InputConstants.MOUSE_BUTTON_LEFT) return super.mouseClicked(event, doubleClick)
        val mx = event.x().toInt()
        val my = event.y().toInt()
        if (hit(mx, my, exportX, bottomY, IO_W)) { BossWaypoints.changed(); BossWaypoints.export(); click(); return true }
        if (hit(mx, my, importX, bottomY, IO_W)) { BossWaypoints.importText(mc.keyboardHandler.clipboard); click(); rebuildWidgets(); return true }
        for (i in scroll until min(list.size, scroll + visible)) {
            val ry = listY + (i - scroll) * ROW_H + 4
            if (hit(mx, my, delX, ry, DEL_W)) {
                list.removeAt(i)
                BossWaypoints.changed(); click(); rebuildWidgets()
                return true
            }
            if (hit(mx, my, onX, ry, ON_W)) {
                list[i].off = !list[i].off
                BossWaypoints.changed(); click()
                return true
            }
        }
        return super.mouseClicked(event, doubleClick)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontal: Double, vertical: Double): Boolean {
        // touchpads/smooth wheels send fractional rows: accumulate
        scrollLeft += vertical
        val steps = scrollLeft.toInt()
        scrollLeft -= steps
        val to = (scroll - steps).coerceIn(0, max(0, list.size - visible))
        if (to != scroll) { scroll = to; rebuildWidgets() }
        return true
    }

    private fun click() = mc.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1f))

    override fun isPauseScreen() = false

    override fun onClose() {
        BossWaypoints.changed()
        mc.gui.setScreen(previous)
    }

    companion object {
        private const val ROW_H = 24
        private const val GAP = 4
        private const val POS_W = 110
        private const val FLOOR_W = 34
        private const val PHASE_W = 34
        private const val COLOR_W = 70
        private const val ON_W = 28
        private const val DEL_W = 16
        private const val IO_W = 60
        private const val ACCENT = 0xFF55AAFF.toInt()
        private const val BAD = 0xFFFF5555.toInt()

        private fun posText(w: Waypoint) = BossWaypoints.num(w.x) + " " + BossWaypoints.num(w.y) + " " + BossWaypoints.num(w.z)
    }
}
