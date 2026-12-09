package com.engineerclient.terminals

import com.engineerclient.EngineerClient.mc
import com.adm.events.core.PostGuard
import com.engineerclient.terminals.sim.TermSimGUI
import com.adm.events.*
import com.adm.events.core.EventPriority
import com.adm.events.core.listen
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.events.core.onSend
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket
import net.minecraft.world.inventory.ContainerInput

object TerminalUtils {
    @JvmStatic var currentTerm: TerminalHandler? = null
        private set
    var lastTermOpened: TerminalHandler? = null
        private set

    private fun screenMenu() = (mc.gui.screen() as? AbstractContainerScreen<*>)?.menu

    fun install() = listen {
        on<ScreenEvent.Open>(EventPriority.HIGHEST) {
            val handler = TerminalTypes.handlerFor(screen.title.string) ?: return@on
            currentTerm?.let { if (PostGuard.wants<TerminalEvent.Close>()) TerminalEvent.Close(it).postAndCatch(); it.release() }
            currentTerm = handler
            lastTermOpened = handler
            if (PostGuard.wants<TerminalEvent.Open>()) TerminalEvent.Open(handler).postAndCatch()
        }

        on<ScreenCloseEvent> {
            val term = currentTerm ?: return@on
            currentTerm = null
            if (PostGuard.wants<TerminalEvent.Close>()) TerminalEvent.Close(term).postAndCatch()
            term.release()
        }

        on<SetSlotEvent> {
            val term = currentTerm ?: return@on
            if (menu === screenMenu()) term.update(slots, slotIndex)
        }

        on<ContainerContentsEvent> {
            val term = currentTerm ?: return@on
            if (menu === screenMenu()) term.update(menu.slots, -1)
        }

        on<TickEvent.End> { currentTerm?.tick() }
        on<TickEvent.Server> { currentTerm?.let { it.ticksOpened++ } }

        on<P3Progress.Done> {
            if (task.kind != P3Progress.Kind.Terminal || !task.activated || task.name != mc.player?.name?.string) return@on
            lastTermOpened?.let { if (PostGuard.wants<TerminalEvent.Solve>()) TerminalEvent.Solve(it).postAndCatch() }
        }

        // simulator = local screen: clicks never reach server; server slot updates belong to inventory
        onSend<ServerboundContainerClickPacket>(EventPriority.LOW) {
            val sim = mc.gui.screen() as? TermSimGUI ?: return@onSend
            if (containerInput != ContainerInput.PICKUP_ALL) sim.clickIndex(slotNum.toInt(), buttonNum.toInt())
            it.cancel()
        }
        onReceive<ClientboundContainerSetSlotPacket>(EventPriority.HIGH) {
            val sim = mc.gui.screen() as? TermSimGUI ?: return@onReceive
            if (slot !in 0 until sim.size) return@onReceive
            val s = slot; val id = stateId; val stack = item
            mc.execute { mc.player?.inventoryMenu?.setItem(s, id, stack) }
            it.cancel()
        }
    }
}
