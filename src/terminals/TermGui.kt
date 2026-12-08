package com.engineerclient.terminals

import com.adm.events.*
import com.adm.events.core.*
import com.adm.utils.*
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.render.roundedRect
import com.adm.utils.ui.widget.CustomGUIImpl
import com.engineerclient.EngineerClient.mc
import com.engineerclient.mixin.ContainerScreenAccessor
import com.engineerclient.p3sim.P3Sim
import com.engineerclient.terminals.TerminalHandler.Companion.LEFT
import com.engineerclient.terminals.TerminalHandler.Companion.RIGHT
import com.engineerclient.terminals.sim.*
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.event.player.*
import net.minecraft.client.Options
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Inventory
import kotlin.math.*

private fun rect(g: GuiGraphicsExtractor, x: Float, y: Float, w: Float, h: Float, rgba: Int) {
    g.pose().pushMatrix(); g.pose().translate(x, y); g.pose().scale(w, h); g.fill(0, 0, 1, 1, rgba); g.pose().popMatrix()
}
private fun border(g: GuiGraphicsExtractor, x: Float, y: Float, w: Float, h: Float, rgba: Int, t: Float = 1f) {
    rect(g, x, y, w, t, rgba); rect(g, x, y + h - t, w, t, rgba); rect(g, x, y + t, t, h - t * 2f, rgba); rect(g, x + w - t, y + t, t, h - t * 2f, rgba)
}

object TermSimulator {
    private val randomPool = arrayOf(TerminalTypes.PANES, TerminalTypes.RUBIX, TerminalTypes.NUMBERS, TerminalTypes.STARTS_WITH, TerminalTypes.SELECT)
    fun open() = mc.execute { if (mc.player != null) StartGUI.open(Terminals.simPing.toLong()) }
    fun openRandomTerminal(ping: Long = 0L) = randomPool.random().simulator().open(ping)
}

object InstantGui {
    enum class Size(private val label: String, val type: TerminalTypes) {
        PANES("Correct Panes", TerminalTypes.PANES), RUBIX("Rubix", TerminalTypes.RUBIX), NUMBERS("Numbers", TerminalTypes.NUMBERS),
        STARTS_WITH("Starts With", TerminalTypes.STARTS_WITH), SELECT("Select All", TerminalTypes.SELECT), MELODY("Melody", TerminalTypes.MELODY);
        override fun toString() = label
    }
    private var openedAt = 0L; private var terminal = -1
    private class WaitScreen : Screen(Component.literal("")) {
        override fun isPauseScreen() = false
        override fun extractBackground(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {}
        override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) = TermSolver.drawBlank(graphics, width, height, Terminals.instantStyle.type)
    }
    private fun clicked(entity: Entity) {
        if (!Terminals.enabled || !Terminals.instantGui || P3Sim.localSim || mc.gui.screen() != null) return
        val i = P3Terminals.of(entity).takeIf { it >= 0 && opens(it) } ?: return
        if (P3Terminals.all[i].let { Terminals.instantSkips(it.section, it.label.removePrefix("T").toInt()) }) return
        terminal = i; openedAt = System.currentTimeMillis(); mc.gui.setScreen(WaitScreen())
    }
    private fun opens(i: Int) = !P3Terminals.isDone(i) && P3Terminals.all[i].section == P3Terminals.liveSection()
    private fun close() { if (mc.gui.screen() is WaitScreen) mc.gui.setScreen(null) }
    fun install() {
        UseEntityCallback.EVENT.register { _, level, _, entity, _ -> if (level.isClientSide) clicked(entity); InteractionResult.PASS }
        AttackEntityCallback.EVENT.register { _, level, _, entity, _ -> if (level.isClientSide) clicked(entity); InteractionResult.PASS }
        listen({ Terminals.enabled && Terminals.instantGui }) {
            on<MessageEvent.Chat> {
                if ((message == "This Terminal has already been completed!" || message == "This Terminal doesn't seem to be responsive at the moment.") && mc.gui.screen() is WaitScreen) {
                    if (message.startsWith("This Terminal has")) P3Terminals.mark(terminal); close()
                }
            }
            on<TickEvent.End> { if (mc.gui.screen() is WaitScreen && (!opens(terminal) || System.currentTimeMillis() - openedAt > 400 + ServerUtils.averagePing * 2L)) close() }
        }
    }
}

object TermSpeedAids {
    val CONTRAST_N1 = Color(0xFF, 0xEE, 0x33, 1f); val CONTRAST_N2 = Color(0x22, 0xE5, 0xFF, 1f)
    val CONTRAST_N3 = Color(0x4D, 0x88, 0xFF, 1f); val CONTRAST_N4 = Color(0x7A, 0x52, 0xCC, 0.67f)
    val DARK_TEXT_RGBA = 0xFF111111.toInt()

    fun contrastColor(n: Int): Color? = if (Terminals.threeNumberColors) when (n) { 1 -> Terminals.contrast1; 2 -> Terminals.contrast2; 3 -> Terminals.contrast3; else -> null }
    else when (n) { 1 -> CONTRAST_N1; 2 -> CONTRAST_N2; 3 -> CONTRAST_N3; 4 -> CONTRAST_N4; else -> null }

    fun darkNumber(kind: Int) = if (!Terminals.threeNumberColors) kind == TerminalHandler.NUMBER_1 else contrastColor(kind - TerminalHandler.NUMBER_1 + 1)?.let { darkReadsBetter(it.rgba) } == true
    internal fun darkReadsBetter(rgba: Int) = (luminance(rgba) + 0.05).let { it * it > 1.05 * (luminance(DARK_TEXT_RGBA) + 0.05) }
    private fun luminance(rgba: Int): Double {
        fun lin(shift: Int) = (((rgba ushr shift) and 0xFF) / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * lin(16) + 0.7152 * lin(8) + 0.0722 * lin(0)
    }

    private fun order(t: TerminalHandler): List<Int> = if (t.type == TerminalTypes.NUMBERS) t.solution else t.route

    fun primaryFor(t: TerminalHandler, numbers: Boolean = Terminals.popOutNumbers): Int {
        if (t.type == TerminalTypes.MELODY || (t.type == TerminalTypes.NUMBERS && !numbers)) return -1
        return order(t).firstOrNull() ?: -1
    }

    internal fun melodyStepsUntilAligned(pointerCol: Int, direction: Int, targetCol: Int): Int {
        if (pointerCol !in 1..5 || targetCol !in 1..5) return -1
        var p = pointerCol; var d = if (direction >= 0) 1 else -1; var steps = 0
        while (p != targetCol && steps < 16) { p += d; if (p == 1 || p == 5) d = -d; steps++ }
        return if (p == targetCol) steps else -1
    }

    internal fun dimRgba(rgba: Int) = ((((rgba ushr 24) and 0xFF) * 0.70f).toInt().coerceIn(0, 255) shl 24) or
        ((((rgba ushr 16) and 0xFF) * 0.45f).toInt().coerceIn(0, 255) shl 16) or
        ((((rgba ushr 8) and 0xFF) * 0.45f).toInt().coerceIn(0, 255) shl 8) or
        ((rgba and 0xFF) * 0.45f).toInt().coerceIn(0, 255)

    internal fun risingPitch(remainingAfterClick: Int, totalClicks: Int) =
        if (remainingAfterClick == 1) 1.9f else 0.85f + 0.70f * if (totalClicks > 1) ((totalClicks - remainingAfterClick).coerceAtLeast(0).toFloat() / (totalClicks - 1)).coerceIn(0f, 1f) else 1f

    fun drawBackgroundDim(g: GuiGraphicsExtractor, width: Int, height: Int) { if (Terminals.researchBgDim) g.fill(0, 0, width, height, 0xA6000000.toInt()) }

    private fun drawLine(g: GuiGraphicsExtractor, x1: Float, y1: Float, x2: Float, y2: Float, thickness: Float, rgba: Int) {
        val dx = x2 - x1; val dy = y2 - y1; val len = hypot(dx.toDouble(), dy.toDouble()).toFloat(); if (len < 0.5f) return
        g.pose().pushMatrix(); g.pose().translate(x1, y1); g.pose().rotate(atan2(dy.toDouble(), dx.toDouble()).toFloat())
        g.pose().translate(0f, -thickness / 2f); g.pose().scale(len, thickness); g.fill(0, 0, 1, 1, rgba); g.pose().popMatrix()
    }

    fun drawPathOverlay(g: GuiGraphicsExtractor, t: TerminalHandler, centerX: (Int) -> Float, centerY: (Int) -> Float) {
        if (!Terminals.researchPathLines || t.type == TerminalTypes.MELODY) return
        val path = order(t)
        if (path.size < 2) return
        if (path.size >= 3) drawLine(g, centerX(path[1]), centerY(path[1]), centerX(path[2]), centerY(path[2]), Terminals.pathLineWidth * 2f / 3f, Terminals.pathLineColor2.rgba)
        drawLine(g, centerX(path[0]), centerY(path[0]), centerX(path[1]), centerY(path[1]), Terminals.pathLineWidth, Terminals.pathLineColor.rgba)
    }

    fun drawHoverOutline(g: GuiGraphicsExtractor, x: Float, y: Float, w: Float, h: Float, thickness: Float = 1.5f) {
        if (Terminals.researchHoverOutline) border(g, x, y, w, h, Terminals.hoverOutlineColor.rgba, thickness)
    }

    fun drawMelodyApproachBar(g: GuiGraphicsExtractor, m: MelodyHandler, x: Float, y: Float, w: Float, h: Float) {
        if (!Terminals.researchMelodyApproach) return
        val steps = m.stepsUntilAligned().takeIf { it >= 0 } ?: return
        rect(g, x, y + h - 3f, w, 3f, 0x80000000.toInt())
        rect(g, x, y + h - 3f, w * ((4 - steps).coerceIn(0, 4) / 4f), 3f, if (steps == 0) -1 else 0xFF55FF55.toInt())
    }

    fun drawClickGauge(g: GuiGraphicsExtractor, centerX: Float, topY: Float) {
        if (!Terminals.researchClickGauge) return
        val budget = ClickLimit.remainingBudget(); val totalW = 78f; val startX = centerX - totalW / 2f
        rect(g, startX - 3f, topY - 2f, totalW + 6f, 8f, 0x99000000.toInt())
        val activeColor = when { budget >= 3 -> 0xFF55FF55.toInt(); budget == 2 -> 0xFFFFFF55.toInt(); else -> 0xFFFF5555.toInt() }
        for (i in 0 until 5) rect(g, startX + i * 16f, topY, 14f, 4f, if (i < budget) activeColor else 0x55444444)
    }
}

object TermSolver {
    private const val CELL = 24
    private var hovered = -1
    private val term get() = TerminalUtils.currentTerm?.takeIf { Terminals.solverOn && (it.type != TerminalTypes.MELODY || Terminals.melodySolver) }
    private val CHEST = Identifier.withDefaultNamespace("textures/gui/container/generic_54.png")

    @JvmStatic val overridesGuiScale get() = Terminals.style == Terminals.Style.VANILLA && term != null
    @JvmStatic val termSize get() = if (Terminals.vanillaScale == 6) Options.AUTO_GUI_SCALE else Terminals.vanillaScale

    internal fun color(kind: Int): Color? = when (kind) {
        TerminalHandler.PANE -> Terminals.panesColor; TerminalHandler.SELECT -> Terminals.selectColor; TerminalHandler.STARTS_WITH -> Terminals.startsWithColor
        TerminalHandler.RUBIX_1 -> Terminals.rubix1; TerminalHandler.RUBIX_2 -> Terminals.rubix2; TerminalHandler.RUBIX_M1 -> Terminals.rubixMinus1; TerminalHandler.RUBIX_M2 -> Terminals.rubixMinus2
        TerminalHandler.NUMBER_1 -> if (Terminals.researchContrastNumbers) TermSpeedAids.contrastColor(1) else Terminals.numbers1
        TerminalHandler.NUMBER_2 -> if (Terminals.researchContrastNumbers) TermSpeedAids.contrastColor(2) else Terminals.numbers2
        TerminalHandler.NUMBER_3 -> if (Terminals.researchContrastNumbers) TermSpeedAids.contrastColor(3) else Terminals.numbers3
        TerminalHandler.NUMBER_4 -> if (Terminals.researchContrastNumbers) TermSpeedAids.contrastColor(4) else Terminals.numbers4
        TerminalHandler.MELODY_COLUMN -> Terminals.melodyColumn; TerminalHandler.MELODY_POINTER -> Terminals.melodyPointer; TerminalHandler.MELODY_LANE -> Terminals.melodyBackground
        else -> null
    }

    internal fun textColorRgba(t: TerminalHandler, kind: Int) =
        if (t.type == TerminalTypes.NUMBERS && Terminals.researchContrastNumbers && TermSpeedAids.darkNumber(kind)) TermSpeedAids.DARK_TEXT_RGBA
        else (if (t.type == TerminalTypes.NUMBERS) Terminals.numbersText else Terminals.rubixText).rgba

    private class Grid(val x: Float, val y: Float, val scale: Float, val top: Int, val left: Int, val rows: Int, val cols: Int) {
        val step = CELL + Terminals.gap; val w = cols * CELL + (cols - 1) * Terminals.gap; val h = rows * CELL + (rows - 1) * Terminals.gap
        fun slotAt(mx: Double, my: Double): Int {
            val bx = (mx - x) / scale; val by = (my - y) / scale; if (bx < 0 || by < 0) return -1
            val c = (bx / step).toInt(); val r = (by / step).toInt()
            return if (c >= cols || r >= rows || bx - c * step >= CELL || by - r * step >= CELL) -1 else (top + r) * 9 + left + c
        }
    }

    private fun grid(screen: AbstractContainerScreen<*>, t: TerminalHandler): Grid {
        val scale = if (t.type == TerminalTypes.MELODY) Terminals.melodySize else Terminals.customSize
        val (top, left, rows, cols) = t.type.layout
        val w = cols * CELL + (cols - 1) * Terminals.gap; val h = rows * CELL + (rows - 1) * Terminals.gap
        return Grid((screen.width - w * scale) / 2f, (screen.height - h * scale) / 2f, scale, top, left, rows, cols)
    }

    private fun mouseButton(button: Int) = if (button == InputConstants.MOUSE_BUTTON_RIGHT) RIGHT else LEFT
    private fun ctrlDrop() = InputConstants.getKey(mc.options.keyDrop.saveString()).let {
        it.type == InputConstants.Type.KEYBOARD && InputConstants.isKeyDown(it.value) && (InputConstants.isKeyDown(InputConstants.KEY_LCONTROL) || InputConstants.isKeyDown(InputConstants.KEY_RCONTROL))
    }
    private fun customActive() = Terminals.style != Terminals.Style.VANILLA && term != null && mc.gui.screen() is AbstractContainerScreen<*>

    fun slotUnderMouse(screen: AbstractContainerScreen<*>, t: TerminalHandler) =
        if (customActive()) hovered
        else screen.hoveredSlot?.takeIf { it.container !is Inventory && it.index < t.area }?.index ?: -1

    fun install() {
        CustomGUIImpl.register(CustomGUIImpl.HandlerSet(::customActive,
            render = fun ScreenEvent.Render.(): Any {
                val t = term ?: return false; val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return false
                if (Terminals.style == Terminals.Style.CUSTOM) drawCustom(guiGraphics, grid(screen, t), t, mouseX, mouseY)
                else hovered = TermStyles.draw(guiGraphics, screen, t, mouseX, mouseY)
                return true
            },
            click = fun ScreenEvent.MouseClick.(): Any {
                val t = term ?: return false; val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return false
                val slot = if (Terminals.style == Terminals.Style.CUSTOM) grid(screen, t).slotAt(click.x(), click.y()) else TermStyles.slotAt(screen, t, click.x(), click.y())
                if (slot >= 0) t.click(slot, mouseButton(click.button()))
                return true
            },
            key = fun ScreenEvent.KeyPress.(): Any {
                if (!mc.options.keyDrop.matches(input) && mc.options.keyHotbarSlots.none { it.matches(input) }) return false
                val ctrl = !Terminals.eRightClick && mc.options.keyDrop.matches(input) && input.hasControlDownWithQuirk()
                term?.takeIf { hovered >= 0 }?.click(hovered, if (ctrl) RIGHT else LEFT); return true
            },
        ))

        listen({
            Terminals.solverOn || Terminals.hoverTerms || Terminals.researchPathLines || Terminals.researchNextPopOut ||
                Terminals.researchHoverOutline || Terminals.researchMelodyApproach || Terminals.researchContrastNumbers || Terminals.researchBgDim || Terminals.researchClickGauge
        }) {
            on<GuiEvent.Render> {
                val t = term ?: return@on; if (Terminals.style != Terminals.Style.VANILLA) return@on
                val screen = screen as? AbstractContainerScreen<*> ?: return@on
                TermSpeedAids.drawBackgroundDim(guiGraphics, screen.width, screen.height)
                if (Terminals.hideItems) guiGraphics.fill(screen.leftPos + 7, screen.topPos + 16, screen.leftPos + screen.imageWidth - 7, screen.topPos + screen.imageHeight - 96, Terminals.backgroundColor.rgba)
                if (t.ready || t.early) {
                    TermSpeedAids.drawPathOverlay(guiGraphics, t, { s -> screen.leftPos + screen.menu.slots[s].x + 8f }, { s -> screen.topPos + screen.menu.slots[s].y + 8f })
                }
                TermSpeedAids.drawClickGauge(guiGraphics, screen.leftPos + screen.imageWidth / 2f, screen.topPos + screen.imageHeight + 6f)
            }
            on<GuiEvent.RenderSlot> {
                val t = term ?: return@on; if (Terminals.style != Terminals.Style.VANILLA || slot.index >= t.area) return@on
                val look = t.look(slot.index)
                val primary = if (Terminals.researchNextPopOut) TermSpeedAids.primaryFor(t) else -1
                look?.let { color(it.kind) }?.let { c -> guiGraphics.fill(slot.x, slot.y, slot.x + 16, slot.y + 16, if (primary >= 0 && slot.index != primary) TermSpeedAids.dimRgba(c.rgba) else c.rgba) }
                if (t is MelodyHandler && slot.index == t.button) TermSpeedAids.drawMelodyApproachBar(guiGraphics, t, slot.x.toFloat(), slot.y.toFloat(), 16f, 16f)
                if (look != null && screen is AbstractContainerScreen<*> && screen.hoveredSlot === slot) TermSpeedAids.drawHoverOutline(guiGraphics, slot.x.toFloat(), slot.y.toFloat(), 16f, 16f)
                look?.text?.let { guiGraphics.centeredText(screen.font, it, slot.x + 8, slot.y + 4, textColorRgba(t, look.kind)) }
                if (Terminals.hideItems || look != null) cancel()
            }
            on<GuiEvent.SlotClick> {
                val t = term ?: return@on; if (Terminals.style != Terminals.Style.VANILLA) return@on
                t.click(slotIndex, if (ctrlDrop()) (if (Terminals.eRightClick) LEFT else RIGHT) else mouseButton(button)); cancel()
            }
            on<GuiEvent.DrawTooltip> { if (term != null) cancel() }
            on<TerminalEvent.Open> { if (Terminals.style == Terminals.Style.VANILLA) mc.resizeGui() }
            on<TerminalEvent.Close> { if (Terminals.style == Terminals.Style.VANILLA) mc.resizeGui() }
            on<GuiEvent.Render> { hoverClick(screen, mouseX, mouseY) }
        }
    }

    private fun drawCustom(g: GuiGraphicsExtractor, grid: Grid, t: TerminalHandler, mouseX: Int, mouseY: Int) {
        hovered = grid.slotAt(mouseX.toDouble(), mouseY.toDouble())
        val screen = mc.gui.screen()?.also { TermSpeedAids.drawBackgroundDim(g, it.width, it.height) }
        val radius = Terminals.roundness
        g.pose().pushMatrix(); g.pose().translate(grid.x, grid.y); g.pose().scale(grid.scale)
        g.roundedRect(-2, -2, grid.w + 2, grid.h + 2, Terminals.backgroundColor.rgba, radius)
        if (t.type == TerminalTypes.MELODY) {
            val lanes = (if ((t as? MelodyHandler)?.firstClick() == true) Terminals.melodyFirstBackground else Terminals.melodyBackground).rgba
            g.roundedRect(0, grid.step, 5 * grid.step - Terminals.gap, 4 * grid.step - Terminals.gap, lanes, radius)
            g.roundedRect(6 * grid.step, grid.step, 6 * grid.step + CELL, 4 * grid.step - Terminals.gap, lanes, radius)
        }
        if (t.ready || t.early) {
            val primary = if (Terminals.researchNextPopOut) TermSpeedAids.primaryFor(t) else -1
            for (r in 0 until grid.rows) for (c in 0 until grid.cols) {
                val slot = (grid.top + r) * 9 + grid.left + c; val look = t.look(slot) ?: continue
                val x = c * grid.step; val y = r * grid.step
                color(look.kind)?.let { g.roundedRect(x, y, x + CELL, y + CELL, if (primary >= 0 && slot != primary) TermSpeedAids.dimRgba(it.rgba) else it.rgba, radius) }
                if (t is MelodyHandler && slot == t.button) TermSpeedAids.drawMelodyApproachBar(g, t, x.toFloat(), y.toFloat(), CELL.toFloat(), CELL.toFloat())
                if (slot == hovered) TermSpeedAids.drawHoverOutline(g, x.toFloat(), y.toFloat(), CELL.toFloat(), CELL.toFloat())
                look.text?.let { g.centeredText(mc.font, it, x + CELL / 2, y + (CELL - mc.font.lineHeight) / 2 + 1, textColorRgba(t, look.kind)) }
            }
            TermSpeedAids.drawPathOverlay(g, t, { s -> (s % 9 - grid.left) * grid.step + CELL / 2f }, { s -> (s / 9 - grid.top) * grid.step + CELL / 2f })
        }
        g.pose().popMatrix()
        TermSpeedAids.drawClickGauge(g, grid.x + grid.w * grid.scale / 2f, grid.y + grid.h * grid.scale + 8f)
        hoverClick(screen, mouseX, mouseY)
    }

    private fun hoverClick(screen: Screen?, mouseX: Int, mouseY: Int) {
        if (!Terminals.hoverTerms || screen !is TermSimGUI) return
        val t = TerminalUtils.currentTerm?.takeIf { it.type != TerminalTypes.MELODY } ?: return
        val slot = if (customActive()) hovered else {
            val acc = screen as com.engineerclient.mixin.ContainerScreenAccessor
            val mx = mouseX - acc.adrLeftPos(); val my = mouseY - acc.adrTopPos()
            screen.menu.slots.firstOrNull { mx >= it.x - 1 && mx < it.x + 17 && my >= it.y - 1 && my < it.y + 17 }?.index ?: -1
        }
        if (slot >= 0 && t.canClick(slot, LEFT)) t.click(slot, LEFT)
    }

    fun drawBlank(g: GuiGraphicsExtractor, width: Int, height: Int, type: TerminalTypes) {
        if (Terminals.solverOn && Terminals.style == Terminals.Style.CUSTOM) {
            val melody = type == TerminalTypes.MELODY
            val rows = if (melody) 5 else type.layout[2]; val cols = if (melody) 7 else type.layout[3]
            val w = cols * CELL + (cols - 1) * Terminals.gap; val h = rows * CELL + (rows - 1) * Terminals.gap
            val scale = if (melody) Terminals.melodySize else Terminals.customSize
            g.pose().pushMatrix(); g.pose().translate((width - w * scale) / 2f, (height - h * scale) / 2f); g.pose().scale(scale)
            g.roundedRect(-2, -2, w + 2, h + 2, Terminals.backgroundColor.rgba, Terminals.roundness); g.pose().popMatrix(); return
        }
        val top = type.windowSize / 9 * 18 + 17; val x = (width - 176) / 2; val y = (height - top - 96) / 2
        g.blit(RenderPipelines.GUI_TEXTURED, CHEST, x, y, 0f, 0f, 176, top, 256, 256)
        g.blit(RenderPipelines.GUI_TEXTURED, CHEST, x, y + top, 0f, 126f, 176, 96, 256, 256)
    }
}

internal object TermStyles {
    private const val SLOT = 16f
    private fun name(type: TerminalTypes) = when (type) {
        TerminalTypes.PANES -> "Red Green"; TerminalTypes.RUBIX -> "Rubix"; TerminalTypes.NUMBERS -> "Numbers"
        TerminalTypes.STARTS_WITH -> "Starts With"; TerminalTypes.SELECT -> "Colors"; TerminalTypes.MELODY -> "Melody"
    }
    private fun bounds(t: TerminalHandler) = if (t.type == TerminalTypes.MELODY) intArrayOf(1, 1, 3, 7) else t.type.layout

    private class Grid(val x: Float, val y: Float, val scale: Float, val pitch: Float, val b: IntArray) {
        val w get() = b[3] * pitch - (pitch - SLOT); val h get() = b[2] * pitch - (pitch - SLOT)
        fun slotX(slot: Int) = (slot % 9 - b[1]) * pitch; fun slotY(slot: Int) = (slot / 9 - b[0]) * pitch
        fun slotAt(mx: Double, my: Double): Int {
            val bx = (mx - x) / scale; val by = (my - y) / scale; if (bx < 0 || by < 0) return -1
            val c = floor(bx / pitch).toInt(); val r = floor(by / pitch).toInt()
            return if (c >= b[3] || r >= b[2]) -1 else (b[0] + r) * 9 + b[1] + c
        }
    }

    private fun grid(screen: Screen, t: TerminalHandler): Grid {
        val b = bounds(t)
        return if (Terminals.style == Terminals.Style.NOAMM) {
            val scale = min(screen.width / 960f, screen.height / 540f) * 3f * Terminals.noammScale; val pitch = SLOT + Terminals.noammGap
            Grid((screen.width - (b[3] * pitch - Terminals.noammGap) * scale) / 2f, (screen.height - (b[2] * pitch - Terminals.noammGap) * scale) / 2f, scale, pitch, b)
        } else {
            val scale = Terminals.soshimeeScale
            Grid((screen.width - (b[3] * 18f - 2f) * scale) / 2f, (screen.height - (b[2] * 18f - 2f) * scale) / 2f, scale, 18f, b)
        }
    }

    fun slotAt(screen: Screen, t: TerminalHandler, mx: Double, my: Double) = grid(screen, t).slotAt(mx, my)

    fun draw(g: GuiGraphicsExtractor, screen: Screen, t: TerminalHandler, mouseX: Int, mouseY: Int): Int {
        val grid = grid(screen, t); val hoveredNow = grid.slotAt(mouseX.toDouble(), mouseY.toDouble())
        TermSpeedAids.drawBackgroundDim(g, screen.width, screen.height)
        val noamm = Terminals.style == Terminals.Style.NOAMM
        g.pose().pushMatrix(); g.pose().translate(grid.x, grid.y); g.pose().scale(grid.scale)
        if (noamm) {
            val pad = Terminals.noammPadding
            if (Terminals.noammTitle.alpha > 0) centered(g, name(t.type), grid.w / 2f, -15f - pad, Terminals.noammTitle.rgba, 1.2f)
            rect(g, -pad, -pad, grid.w + pad * 2, grid.h + pad * 2, Terminals.backgroundColor.rgba)
            if (Terminals.noammBorder.alpha > 0) border(g, -pad, -pad, grid.w + pad * 2, grid.h + pad * 2, Terminals.noammBorder.rgba)
        } else {
            rect(g, -2f, -2f, grid.w + 4f, grid.h + 4f, Terminals.backgroundColor.rgba)
            if (Terminals.soshimeeTitle) g.text(mc.font, "§8[§bADM§8] §a${name(t.type)}", 0, -mc.font.lineHeight - 3, -1, true)
        }
        if (t.ready || t.early) {
            if (t is MelodyHandler) melody(g, grid, t, noamm, hoveredNow)
            else {
                val primary = if (Terminals.researchNextPopOut) TermSpeedAids.primaryFor(t) else -1
                for (r in 0 until grid.b[2]) for (c in 0 until grid.b[3]) {
                    val slot = (grid.b[0] + r) * 9 + grid.b[1] + c; val look = t.look(slot) ?: continue
                    val x = grid.slotX(slot); val y = grid.slotY(slot)
                    TermSolver.color(look.kind)?.let {
                        val drawColor = if (primary >= 0 && slot != primary) TermSpeedAids.dimRgba(it.rgba).let { d -> Color((d ushr 16) and 255, (d ushr 8) and 255, d and 255, ((d ushr 24) and 255) / 255f) } else it
                        slot(g, x, y, SLOT, SLOT, drawColor, noamm)
                    }
                    if (slot == hoveredNow) TermSpeedAids.drawHoverOutline(g, x, y, SLOT, SLOT)
                    look.text?.let { centered(g, it, x + 8f, y + 8f - mc.font.lineHeight / 2f + if (noamm) 0f else 0.5f, TermSolver.textColorRgba(t, look.kind)) }
                }
                TermSpeedAids.drawPathOverlay(g, t, { s -> grid.slotX(s) + SLOT / 2f }, { s -> grid.slotY(s) + SLOT / 2f })
            }
        }
        g.pose().popMatrix(); TermSpeedAids.drawClickGauge(g, grid.x + grid.w * grid.scale / 2f, grid.y + grid.h * grid.scale + 8f)
        return hoveredNow
    }

    private fun melody(g: GuiGraphicsExtractor, grid: Grid, t: MelodyHandler, noamm: Boolean, hoveredNow: Int) {
        if (t.column >= 0) slot(g, grid.slotX(9 + t.column % 9), 0f, SLOT, grid.h, Terminals.melodyColumn, noamm)
        if (t.pointer >= 0) slot(g, grid.slotX(t.pointer), grid.slotY(t.pointer), SLOT, SLOT, Terminals.melodyPointer, noamm)
        val lane = t.pointer / 9
        for (b in MelodyHandler.BUTTONS) {
            val on = b == t.button || (t.button < 0 && b / 9 == lane); val bx = grid.slotX(b); val by = grid.slotY(b)
            slot(g, bx, by, SLOT, SLOT, if (on) Terminals.melodyPointer else Terminals.melodyWrong, noamm)
            if (b == t.button) TermSpeedAids.drawMelodyApproachBar(g, t, bx, by, SLOT, SLOT)
            if (on && b == hoveredNow) TermSpeedAids.drawHoverOutline(g, bx, by, SLOT, SLOT)
        }
    }

    private fun slot(g: GuiGraphicsExtractor, x: Float, y: Float, w: Float, h: Float, color: Color, noamm: Boolean) {
        if (!noamm) return rect(g, x, y, w, h, color.rgba)
        when (Terminals.noammSlots) {
            Terminals.NoammSlot.RECT -> rect(g, x, y, w, h, color.rgba)
            Terminals.NoammSlot.BORDERED -> { rect(g, x, y, w, h, color.withAlpha(40 / 255f).rgba); border(g, x, y, w, h, color.rgba) }
            Terminals.NoammSlot.BUTTON -> floating(g, x.toInt(), y.toInt(), w.toInt(), h.toInt(), darker(color.rgba))
        }
    }

    private fun floating(g: GuiGraphicsExtractor, x: Int, y: Int, w: Int, h: Int, base: Int) {
        val light = brighter(base); val dark = darker(base)
        g.fill(x, y, x + 1, y + h, light); g.fill(x + 1, y, x + w, y + 1, light)
        g.fill(x + w - 1, y + 1, x + w, y + h, dark); g.fill(x + 1, y + h - 1, x + w - 1, y + h, dark)
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, base)
    }

    private fun centered(g: GuiGraphicsExtractor, s: String, x: Float, y: Float, rgba: Int, scale: Float = 1f) {
        g.pose().pushMatrix(); g.pose().translate(x - mc.font.width(s) * scale / 2f, y)
        if (scale != 1f) g.pose().scale(scale); g.text(mc.font, s, 0, 0, rgba, true); g.pose().popMatrix()
    }

    private fun darker(c: Int) = (c and 0xFF000000.toInt()) or (((c shr 16 and 255) * 0.7).toInt() shl 16) or (((c shr 8 and 255) * 0.7).toInt() shl 8) or ((c and 255) * 0.7).toInt()
    private fun brighter(c: Int): Int {
        var r = c shr 16 and 255; var gr = c shr 8 and 255; var b = c and 255
        if (r == 0 && gr == 0 && b == 0) return (c and 0xFF000000.toInt()) or (3 shl 16) or (3 shl 8) or 3
        if (r in 1..2) r = 3; if (gr in 1..2) gr = 3; if (b in 1..2) b = 3
        return (c and 0xFF000000.toInt()) or (min((r / 0.7).toInt(), 255) shl 16) or (min((gr / 0.7).toInt(), 255) shl 8) or min((b / 0.7).toInt(), 255)
    }
}
