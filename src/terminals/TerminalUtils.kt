package com.engineerclient.terminals

import com.engineerclient.EngineerClient.mc
import com.adm.events.core.PostGuard
import com.engineerclient.terminals.sim.TermSimGUI
import com.adm.events.*
import com.adm.events.core.EventBus
import com.adm.events.core.EventPriority
import com.adm.events.core.SubscribeWhile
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

    // subscribed only while a terminal is open
    private object Open

    private val whileOpen = ArrayList<Pair<Any, () -> Boolean>>()

    // gate for SubscribeWhile.add: on only while want() and a terminal is open (no per-slot/frame events in other containers); re-synced on open/close
    fun whileOpen(subscriber: Any, want: () -> Boolean): () -> Boolean {
        val gate = { currentTerm != null && want() }
        whileOpen += subscriber to gate
        return gate
    }

    private fun syncOpen() {
        for ((subscriber, want) in whileOpen) if (want()) EventBus.subscribe(subscriber) else EventBus.unsubscribe(subscriber)
    }

    fun install() {
        SubscribeWhile.add(Open, null, whileOpen(Open) { true })
        Open.on<SetSlotEvent> {
            val term = currentTerm ?: return@on
            if (menu === screenMenu()) term.update(slots, slotIndex)
        }
        Open.on<ContainerContentsEvent> {
            val term = currentTerm ?: return@on
            if (menu === screenMenu()) term.update(menu.slots, -1)
        }
        Open.on<TickEvent.End> { currentTerm?.tick() }
        Open.on<MessageEvent.Chat>(chat = com.adm.events.core.ChatKeys.exact("Wrong number!")) {
            (currentTerm as? NumbersHandler)?.onWrongNumber()
        }
        Open.on<TickEvent.Server> {
            val term = currentTerm ?: return@on
            term.ticksOpened++
            if (Terminals.firstClickDelay > 0) mc.execute { if (currentTerm === term) term.flush() }
        }
        listen {
            on<ScreenEvent.Open>(EventPriority.HIGHEST) {
                val fromInstant = InstantGui.consumeOpenedFromInstant()
                val handler = TerminalTypes.handlerFor(screen.title.string) ?: return@on
                if (fromInstant && Terminals.instantClickBuffer && screen !is TermSimGUI) {
                    handler.instantBufferMs = InstantGui.rollSafetyBufferMs()
                }
                currentTerm?.let { if (PostGuard.wants<TerminalEvent.Close>()) TerminalEvent.Close(it).postAndCatch(); it.release() }
                currentTerm = handler
                syncOpen()
                lastTermOpened = handler
                if (PostGuard.wants<TerminalEvent.Open>()) TerminalEvent.Open(handler).postAndCatch()
            }

            on<ScreenCloseEvent> {
                val term = currentTerm ?: return@on
                currentTerm = null
                syncOpen()
                if (PostGuard.wants<TerminalEvent.Close>()) TerminalEvent.Close(term).postAndCatch()
                term.release()
            }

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
}
