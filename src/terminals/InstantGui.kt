package com.engineerclient.terminals

import com.engineerclient.EngineerClient.mc
import com.engineerclient.p3sim.P3Sim
import com.engineerclient.practice.TerminalHitboxes
import com.adm.events.MessageEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.utils.ServerUtils
import net.fabricmc.fabric.api.event.player.AttackEntityCallback
import net.fabricmc.fabric.api.event.player.UseEntityCallback
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity

/** Open GUI Instantly: a blank screen the moment you click a terminal, so the mouse is free before Hypixel's window arrives. */
object InstantGui {
    enum class Size(private val label: String, val type: TerminalTypes) {
        PANES("Correct Panes", TerminalTypes.PANES), RUBIX("Rubix", TerminalTypes.RUBIX), NUMBERS("Numbers", TerminalTypes.NUMBERS),
        STARTS_WITH("Starts With", TerminalTypes.STARTS_WITH), SELECT("Select All", TerminalTypes.SELECT), MELODY("Melody", TerminalTypes.MELODY);
        override fun toString() = label
    }

    private const val COMPLETED = "This Terminal has already been completed!"
    private const val UNRESPONSIVE = "This Terminal doesn't seem to be responsive at the moment."
    private var openedAt = 0L
    /** The terminal the blank screen is for. */
    private var terminal = -1

    private class WaitScreen : Screen(Component.literal("")) {
        override fun isPauseScreen() = false
        override fun extractBackground(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {}
        override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) =
            TermSolver.drawBlank(graphics, width, height, Terminals.instantStyle.type)
    }

    private fun clicked(entity: Entity) {
        if (!Terminals.enabled || !Terminals.instantGui || P3Sim.localSim || mc.gui.screen() != null) return
        val i = TerminalHitboxes.terminalOf(entity)
        if (i < 0 || !opens(i)) return
        if (Terminals.instantSkips(TerminalHitboxes.sectionOf(i), TerminalHitboxes.numberOf(i))) return
        terminal = i
        openedAt = System.currentTimeMillis()
        mc.gui.setScreen(WaitScreen())
    }

    /** Hypixel opens no window for another section's terminal or a done one. */
    private fun opens(i: Int) = !TerminalHitboxes.seenDone(i) && TerminalHitboxes.sectionOf(i) == TerminalHitboxes.liveSection()

    private fun close() {
        if (mc.gui.screen() is WaitScreen) mc.gui.setScreen(null)
    }

    fun install() {
        UseEntityCallback.EVENT.register { _, level, _, entity, _ ->
            if (level.isClientSide) clicked(entity)
            InteractionResult.PASS
        }
        AttackEntityCallback.EVENT.register { _, level, _, entity, _ ->
            if (level.isClientSide) clicked(entity)
            InteractionResult.PASS
        }
        on<MessageEvent.Chat> {
            if (message != COMPLETED && message != UNRESPONSIVE || mc.gui.screen() !is WaitScreen) return@on
            if (message == COMPLETED) TerminalHitboxes.markDone(terminal)
            close()
        }
        on<TickEvent.End> {
            if (mc.gui.screen() !is WaitScreen) return@on
            if (!opens(terminal) || System.currentTimeMillis() - openedAt > 400 + ServerUtils.averagePing * 2L) close()
        }
        SubscribeWhile.add(this) { Terminals.enabled && Terminals.instantGui }
    }
}
