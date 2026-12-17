package com.engineerclient.terminals

import com.engineerclient.EngineerClient.mc
import com.engineerclient.p3sim.P3Sim
import com.adm.events.MessageEvent
import com.adm.events.TickEvent
import com.adm.events.core.listen
import com.adm.events.core.on
import com.adm.utils.ServerUtils
import net.fabricmc.fabric.api.event.player.AttackEntityCallback
import net.fabricmc.fabric.api.event.player.UseEntityCallback
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.KeyMapping
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity

// Open GUI Instantly: blank screen on terminal click -> mouse free before Hypixel's window arrives
object InstantGui {
    enum class Size(private val label: String, val type: TerminalTypes) {
        PANES("Correct Panes", TerminalTypes.PANES), RUBIX("Rubix", TerminalTypes.RUBIX), NUMBERS("Numbers", TerminalTypes.NUMBERS),
        STARTS_WITH("Starts With", TerminalTypes.STARTS_WITH), SELECT("Select All", TerminalTypes.SELECT), MELODY("Melody", TerminalTypes.MELODY);
        override fun toString() = label
    }

    const val BUFFER_MIN_MS = 50L
    const val BUFFER_MAX_MS = 70L
    private const val COMPLETED = "This Terminal has already been completed!"
    private const val UNRESPONSIVE = "This Terminal doesn't seem to be responsive at the moment."
    private var openedAt = 0L
    private var terminal = -1
    private var waitClosedAtMs = 0L
    private var manualClose = false

    fun rollSafetyBufferMs(rng: kotlin.random.Random = kotlin.random.Random): Long =
        rng.nextLong(BUFFER_MIN_MS, BUFFER_MAX_MS + 1L)

    fun consumeOpenedFromInstant(nowMs: Long = System.currentTimeMillis()): Boolean {
        val at = waitClosedAtMs
        waitClosedAtMs = 0L
        return at > 0L && nowMs - at in 0L..100L
    }

    // holdKeys (Hold Keys Until Server Opens, read once at open): InstantGuiHoldKeysMixin skips the release of held keys for this
    // screen, and the keys' held state keeps following the physical keys and buttons while it is shown, as with no screen (vanilla
    // routes input to an open screen, so a key let go here would otherwise stay held). Hypixel's window releases them when vanilla would.
    private class WaitScreen(val holdKeys: Boolean) : Screen(Component.literal("")) {
        override fun isPauseScreen() = false
        override fun extractBackground(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {}
        override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) =
            TermSolver.drawBlank(graphics, width, height, Terminals.instantStyle.type)

        override fun keyPressed(event: KeyEvent): Boolean {
            if (holdKeys) KeyMapping.set(InputConstants.getKey(event), true)
            return super.keyPressed(event)
        }

        override fun keyReleased(event: KeyEvent): Boolean {
            if (holdKeys) KeyMapping.set(InputConstants.getKey(event), false)
            return super.keyReleased(event)
        }

        override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
            if (holdKeys) KeyMapping.set(InputConstants.Type.MOUSE.getOrCreate(event.button()), true)
            return super.mouseClicked(event, doubleClick)
        }

        override fun mouseReleased(event: MouseButtonEvent): Boolean {
            if (holdKeys) KeyMapping.set(InputConstants.Type.MOUSE.getOrCreate(event.button()), false)
            return super.mouseReleased(event)
        }

        override fun removed() {
            super.removed()
            if (!manualClose) waitClosedAtMs = System.currentTimeMillis()
            manualClose = false
        }
    }

    /** Gui.setScreen is opening the blank terminal screen with Hold Keys Until Server Opens: keep the held keys. */
    @JvmStatic
    fun holdsKeys(screen: Screen?): Boolean = screen is WaitScreen && screen.holdKeys

    private fun clicked(entity: Entity) {
        if (!Terminals.enabled || !Terminals.instantGui || P3Sim.localSim || mc.gui.screen() != null) return
        val i = P3Terminals.of(entity)
        if (i < 0 || !opens(i)) return
        if (P3Terminals.all[i].let { Terminals.instantSkips(it.section, it.label.removePrefix("T").toInt()) }) return
        terminal = i
        openedAt = System.currentTimeMillis()
        mc.gui.setScreen(WaitScreen(Terminals.instantHoldKeys))
    }

    // Hypixel opens no window for another section's or a done terminal
    private fun opens(i: Int) = !P3Terminals.isDone(i) && P3Terminals.all[i].section == P3Terminals.liveSection()

    private fun close() {
        if (mc.gui.screen() is WaitScreen) {
            manualClose = true
            mc.gui.setScreen(null)
        }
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
        listen({ Terminals.enabled && Terminals.instantGui }) {
            on<MessageEvent.Chat>(chat = com.adm.events.core.ChatKeys.exact(COMPLETED, UNRESPONSIVE)) {
                if (message != COMPLETED && message != UNRESPONSIVE || mc.gui.screen() !is WaitScreen) return@on
                if (message == COMPLETED) P3Terminals.mark(terminal)
                close()
            }
            on<TickEvent.End> {
                if (mc.gui.screen() !is WaitScreen) return@on
                if (!opens(terminal) || System.currentTimeMillis() - openedAt > 400 + ServerUtils.averagePing * 2L) close()
            }
        }
    }
}
