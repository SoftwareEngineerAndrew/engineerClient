package com.engineerclient.terminals

import com.engineerclient.EngineerClient.mc
import com.engineerclient.terminals.TerminalHandler.Companion.LEFT
import com.engineerclient.terminals.TerminalHandler.Companion.RIGHT
import com.mojang.blaze3d.platform.InputConstants
import com.adm.events.GuiEvent
import com.adm.events.ScreenEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.listen
import com.adm.events.core.on
import com.adm.utils.Color
import com.adm.utils.render.roundedRect
import com.adm.utils.render.roundedRect
import com.adm.utils.ui.widget.CustomGUIImpl
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.minecraft.client.Options
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.entity.player.Inventory

// Draws open terminal's solution; maps your clicks to terminal clicks.
object TermSolver {
    private const val CELL = 24
    private var hovered = -1

    private val term get() = TerminalUtils.currentTerm?.takeIf { Terminals.solverOn && (it.type != TerminalTypes.MELODY || Terminals.melodySolver) }

    @JvmStatic val overridesGuiScale get() = Terminals.style == Terminals.Style.VANILLA && term != null
    @JvmStatic val termSize get() = if (Terminals.vanillaScale == 6) Options.AUTO_GUI_SCALE else Terminals.vanillaScale

    internal fun color(kind: Int): Color? = when (kind) {
        TerminalHandler.PANE -> Terminals.panesColor
        TerminalHandler.SELECT -> Terminals.selectColor
        TerminalHandler.STARTS_WITH -> Terminals.startsWithColor
        TerminalHandler.RUBIX_1 -> Terminals.rubix1
        TerminalHandler.RUBIX_2 -> Terminals.rubix2
        TerminalHandler.RUBIX_M1 -> Terminals.rubixMinus1
        TerminalHandler.RUBIX_M2 -> Terminals.rubixMinus2
        TerminalHandler.NUMBER_1 -> if (Terminals.researchContrastNumbers) TermSpeedAids.contrastColor(1) else Terminals.numbers1
        TerminalHandler.NUMBER_2 -> if (Terminals.researchContrastNumbers) TermSpeedAids.contrastColor(2) else Terminals.numbers2
        TerminalHandler.NUMBER_3 -> if (Terminals.researchContrastNumbers) TermSpeedAids.contrastColor(3) else Terminals.numbers3
        TerminalHandler.NUMBER_4 -> if (Terminals.researchContrastNumbers) TermSpeedAids.contrastColor(4) else Terminals.numbers4
        TerminalHandler.MELODY_COLUMN -> Terminals.melodyColumn
        TerminalHandler.MELODY_POINTER -> Terminals.melodyPointer
        TerminalHandler.MELODY_LANE -> Terminals.melodyBackground
        else -> null
    }

    internal fun textColor(t: TerminalHandler) = if (t.type == TerminalTypes.NUMBERS) Terminals.numbersText else Terminals.rubixText

    internal fun textColorRgba(t: TerminalHandler, kind: Int): Int =
        if (t.type == TerminalTypes.NUMBERS && Terminals.researchContrastNumbers && TermSpeedAids.darkNumber(kind)) TermSpeedAids.DARK_TEXT_RGBA
        else textColor(t).rgba

    private class Grid(val x: Float, val y: Float, val scale: Float, val top: Int, val left: Int, val rows: Int, val cols: Int) {
        val step = CELL + Terminals.gap
        val w = cols * CELL + (cols - 1) * Terminals.gap
        val h = rows * CELL + (rows - 1) * Terminals.gap

        fun slotAt(mx: Double, my: Double): Int {
            val bx = (mx - x) / scale
            val by = (my - y) / scale
            if (bx < 0 || by < 0) return -1
            val c = (bx / step).toInt()
            val r = (by / step).toInt()
            if (c >= cols || r >= rows || bx - c * step >= CELL || by - r * step >= CELL) return -1
            return (top + r) * 9 + left + c
        }
    }

    private fun grid(screen: AbstractContainerScreen<*>, t: TerminalHandler): Grid {
        val scale = if (t.type == TerminalTypes.MELODY) Terminals.melodySize else Terminals.customSize
        val (top, left, rows, cols) = t.type.layout
        val w = cols * CELL + (cols - 1) * Terminals.gap
        val h = rows * CELL + (rows - 1) * Terminals.gap
        return Grid((screen.width - w * scale) / 2f, (screen.height - h * scale) / 2f, scale, top, left, rows, cols)
    }

    private fun mouseButton(button: Int) = if (button == InputConstants.MOUSE_BUTTON_RIGHT) RIGHT else LEFT

    // Ctrl + drop key held = vanilla-style Ctrl+Q slot click.
    private fun ctrlDrop(): Boolean {
        val drop = InputConstants.getKey(mc.options.keyDrop.saveString())
        return drop.type == InputConstants.Type.KEYBOARD && InputConstants.isKeyDown(drop.value) &&
            (InputConstants.isKeyDown(InputConstants.KEY_LCONTROL) || InputConstants.isKeyDown(InputConstants.KEY_RCONTROL))
    }

    private fun customActive() = Terminals.style != Terminals.Style.VANILLA && term != null && mc.gui.screen() is AbstractContainerScreen<*>

    // Terminal slot under mouse (custom grid or window); -1 none.
    fun slotUnderMouse(screen: AbstractContainerScreen<*>, t: TerminalHandler): Int =
        if (customActive()) hovered else screen.hoveredSlot?.takeIf { it.container !is Inventory }?.index?.takeIf { it < t.area } ?: -1

    fun install() {
        CustomGUIImpl.register(CustomGUIImpl.HandlerSet(::customActive,
            render = fun ScreenEvent.Render.(): Any {
                val t = term ?: return false
                val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return false
                if (Terminals.style == Terminals.Style.CUSTOM) drawCustom(guiGraphics, grid(screen, t), t, mouseX, mouseY)
                else hovered = TermStyles.draw(guiGraphics, screen, t, mouseX, mouseY)
                return true
            },
            click = fun ScreenEvent.MouseClick.(): Any {
                val t = term ?: return false
                val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return false
                val slot = if (Terminals.style == Terminals.Style.CUSTOM) grid(screen, t).slotAt(click.x(), click.y()) else TermStyles.slotAt(screen, t, click.x(), click.y())
                if (slot >= 0) t.click(slot, mouseButton(click.button()))
                return true
            },
            key = fun ScreenEvent.KeyPress.(): Any {
                if (!mc.options.keyDrop.matches(input) && mc.options.keyHotbarSlots.none { it.matches(input) }) return false
                // Ctrl+drop = right click (Ctrl+Q throws whole stack); E takes over when on.
                val ctrl = !Terminals.eRightClick && mc.options.keyDrop.matches(input) && input.hasControlDownWithQuirk()
                term?.takeIf { hovered >= 0 }?.click(hovered, if (ctrl) RIGHT else LEFT)
                return true
            },
        ))

        listen(::wanted) {
            on<TerminalEvent.Open> { if (Terminals.style == Terminals.Style.VANILLA) mc.resizeGui() }
            on<TerminalEvent.Close> { if (Terminals.style == Terminals.Style.VANILLA) mc.resizeGui() }
        }

        // per-slot/frame GUI handlers do nothing without an open terminal
        SubscribeWhile.add(Gui, null, TerminalUtils.whileOpen(Gui, ::wanted))
        Gui.run {
            on<GuiEvent.Render> {
                val t = term ?: return@on
                if (Terminals.style != Terminals.Style.VANILLA) return@on
                val screen = screen as? AbstractContainerScreen<*> ?: return@on
                if (t is MelodyHandler) t.updateMetronome()
                TermSpeedAids.drawBackgroundDim(guiGraphics, screen.width, screen.height)
                if (Terminals.hideItems) {
                    guiGraphics.fill(screen.leftPos + 7, screen.topPos + 16, screen.leftPos + screen.imageWidth - 7, screen.topPos + screen.imageHeight - 96, Terminals.backgroundColor.rgba)
                }
                if (t.ready || t.early) {
                    TermSpeedAids.drawPathOverlay(
                        guiGraphics, t,
                        centerX = { s -> screen.leftPos + screen.menu.slots[s].x + 8f },
                        centerY = { s -> screen.topPos + screen.menu.slots[s].y + 8f },
                    )
                }
                TermSpeedAids.drawClickGauge(guiGraphics, screen.leftPos + screen.imageWidth / 2f, screen.topPos + screen.imageHeight + 6f)
            }

            on<GuiEvent.RenderSlot> {
                val t = term ?: return@on
                if (Terminals.style != Terminals.Style.VANILLA || slot.index >= t.area) return@on
                val look = t.look(slot.index)
                val primary = if (Terminals.researchNextPopOut) TermSpeedAids.primaryFor(t) else -1
                val c = look?.let { color(it.kind) }
                if (c != null) {
                    val rgba = if (primary >= 0 && slot.index != primary) TermSpeedAids.dimRgba(c.rgba) else c.rgba
                    guiGraphics.fill(slot.x, slot.y, slot.x + 16, slot.y + 16, rgba)
                }
                if (t.type != TerminalTypes.MELODY && t.isPending(slot.index)) {
                    TermSpeedAids.drawPendingOutline(guiGraphics, slot.x.toFloat(), slot.y.toFloat(), 16f, 16f)
                }
                if (t is MelodyHandler && slot.index == t.button) {
                    TermSpeedAids.drawMelodyApproachBar(guiGraphics, t, slot.x.toFloat(), slot.y.toFloat(), 16f, 16f)
                }
                if (look != null && screen is AbstractContainerScreen<*> && screen.hoveredSlot === slot) {
                    TermSpeedAids.drawHoverOutline(guiGraphics, slot.x.toFloat(), slot.y.toFloat(), 16f, 16f)
                }
                look?.text?.let { guiGraphics.centeredText(screen.font, it, slot.x + 8, slot.y + 4, textColorRgba(t, look.kind)) }
                if (Terminals.hideItems || look != null) cancel()
            }

            on<GuiEvent.SlotClick> {
                val t = term ?: return@on
                if (Terminals.style != Terminals.Style.VANILLA) return@on
                t.click(slotIndex, if (ctrlDrop()) (if (Terminals.eRightClick) LEFT else RIGHT) else mouseButton(button))
                cancel()
            }

            on<GuiEvent.DrawTooltip> { if (term != null) cancel() }

            on<GuiEvent.Render> { hoverClick(screen, mouseX, mouseY) }
        }

        val doneOverlay = ScreenEvents.AfterExtract { screen, graphics, _, _, _ ->
            val t = term ?: return@AfterExtract
            if (Terminals.style != Terminals.Style.VANILLA || !TermSpeedAids.showsDoneWaiting(t)) return@AfterExtract
            val cs = screen as? AbstractContainerScreen<*> ?: return@AfterExtract
            TermSpeedAids.drawDoneWaitingOverlay(
                graphics,
                (cs.leftPos + 7).toFloat(),
                (cs.topPos + 16).toFloat(),
                (cs.imageWidth - 14).toFloat(),
                (cs.imageHeight - 112).toFloat(),
                0f,
            )
        }
        ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
            if (screen is AbstractContainerScreen<*> && wanted()) ScreenEvents.afterExtract(screen).register(doneOverlay)
        }
    }

    private object Gui

    private fun wanted() = Terminals.solverOn || Terminals.hoverTerms ||
        Terminals.researchPathLines || Terminals.researchNextPopOut || Terminals.researchHoverOutline ||
        Terminals.researchMelodyApproach || Terminals.researchContrastNumbers ||
        Terminals.researchBgDim || Terminals.researchClickGauge

    private fun drawCustom(g: GuiGraphicsExtractor, grid: Grid, t: TerminalHandler, mouseX: Int, mouseY: Int) {
        hovered = grid.slotAt(mouseX.toDouble(), mouseY.toDouble())
        val screen = mc.gui.screen()
        if (screen != null) TermSpeedAids.drawBackgroundDim(g, screen.width, screen.height)
        if (t is MelodyHandler) t.updateMetronome()
        val radius = Terminals.roundness
        g.pose().pushMatrix()
        g.pose().translate(grid.x, grid.y)
        g.pose().scale(grid.scale)
        g.roundedRect(-2, -2, grid.w + 2, grid.h + 2, Terminals.backgroundColor.rgba, radius)
        // Melody: lanes + buttons as two plain blocks; only column marks, moving pane, lined-up button drawn on them.
        if (t.type == TerminalTypes.MELODY) {
            val lanes = (if ((t as? MelodyHandler)?.firstClick() == true) Terminals.melodyFirstBackground else Terminals.melodyBackground).rgba
            g.roundedRect(0, grid.step, 5 * grid.step - Terminals.gap, 4 * grid.step - Terminals.gap, lanes, radius)
            g.roundedRect(6 * grid.step, grid.step, 6 * grid.step + CELL, 4 * grid.step - Terminals.gap, lanes, radius)
        }
        val primary = if (Terminals.researchNextPopOut && (t.ready || t.early)) TermSpeedAids.primaryFor(t) else -1
        if (t.ready || t.early) for (r in 0 until grid.rows) for (c in 0 until grid.cols) {
            val slot = (grid.top + r) * 9 + grid.left + c
            val look = t.look(slot)
            val x = c * grid.step
            val y = r * grid.step
            if (look != null) {
                color(look.kind)?.let {
                    val rgba = if (primary >= 0 && slot != primary) TermSpeedAids.dimRgba(it.rgba) else it.rgba
                    g.roundedRect(x, y, x + CELL, y + CELL, rgba, radius)
                }
            }
            if (t.type != TerminalTypes.MELODY && t.isPending(slot)) {
                TermSpeedAids.drawPendingOutline(g, x.toFloat(), y.toFloat(), CELL.toFloat(), CELL.toFloat())
            }
            if (t is MelodyHandler && slot == t.button) TermSpeedAids.drawMelodyApproachBar(g, t, x.toFloat(), y.toFloat(), CELL.toFloat(), CELL.toFloat())
            if (look != null) {
                if (slot == hovered) TermSpeedAids.drawHoverOutline(g, x.toFloat(), y.toFloat(), CELL.toFloat(), CELL.toFloat())
                look.text?.let { g.centeredText(mc.font, it, x + CELL / 2, y + (CELL - mc.font.lineHeight) / 2 + 1, textColorRgba(t, look.kind)) }
            }
        }
        if (t.ready || t.early) {
            TermSpeedAids.drawPathOverlay(
                g, t,
                centerX = { s -> (s % 9 - grid.left) * grid.step + CELL / 2f },
                centerY = { s -> (s / 9 - grid.top) * grid.step + CELL / 2f },
            )
        }
        g.pose().popMatrix()
        if (TermSpeedAids.showsDoneWaiting(t)) {
            TermSpeedAids.drawDoneWaitingOverlay(
                g,
                grid.x - 2f * grid.scale,
                grid.y - 2f * grid.scale,
                (grid.w + 4f) * grid.scale,
                (grid.h + 4f) * grid.scale,
                Terminals.roundness * grid.scale,
            )
        }
        TermSpeedAids.drawClickGauge(g, grid.x + grid.w * grid.scale / 2f, grid.y + grid.h * grid.scale + 8f)
        hoverClick(screen, mouseX, mouseY)
    }

    // Simulator Hover Terms: slot under mouse clicked as soon as it's the one to click.
    private fun hoverClick(screen: net.minecraft.client.gui.screens.Screen?, mouseX: Int, mouseY: Int) {
        if (!Terminals.hoverTerms || screen !is com.engineerclient.terminals.sim.TermSimGUI) return
        val t = TerminalUtils.currentTerm ?: return
        if (t.type == TerminalTypes.MELODY) return
        val slot = if (customActive()) hovered else {
            val acc = screen as com.engineerclient.mixin.ContainerScreenAccessor
            val mx = mouseX - acc.adrLeftPos(); val my = mouseY - acc.adrTopPos()
            screen.menu.slots.firstOrNull { mx >= it.x - 1 && mx < it.x + 17 && my >= it.y - 1 && my < it.y + 17 }?.index ?: -1
        }
        if (slot >= 0 && t.canClick(slot, LEFT)) t.click(slot, LEFT)
    }

    private val CHEST = net.minecraft.resources.Identifier.withDefaultNamespace("textures/gui/container/generic_54.png")

    // Open GUI Instantly's screen before Hypixel's window arrives: type's empty grid or empty chest.
    fun drawBlank(g: GuiGraphicsExtractor, width: Int, height: Int, type: TerminalTypes) {
        if (Terminals.solverOn && Terminals.style == Terminals.Style.CUSTOM) {
            val melody = type == TerminalTypes.MELODY
            val rows = if (melody) 5 else type.layout[2]
            val cols = if (melody) 7 else type.layout[3]
            val w = cols * CELL + (cols - 1) * Terminals.gap
            val h = rows * CELL + (rows - 1) * Terminals.gap
            val scale = if (melody) Terminals.melodySize else Terminals.customSize
            g.pose().pushMatrix()
            g.pose().translate((width - w * scale) / 2f, (height - h * scale) / 2f)
            g.pose().scale(scale)
            g.roundedRect(-2, -2, w + 2, h + 2, Terminals.backgroundColor.rgba, Terminals.roundness)
            g.pose().popMatrix()
            return
        }
        val top = type.windowSize / 9 * 18 + 17
        val x = (width - 176) / 2
        val y = (height - top - 96) / 2
        g.blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, CHEST, x, y, 0f, 0f, 176, top, 256, 256)
        g.blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, CHEST, x, y + top, 0f, 126f, 176, 96, 256, 256)
    }

}
