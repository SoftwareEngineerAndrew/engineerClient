package com.engineerclient.terminals

import com.engineerclient.EngineerClient
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.terminals.sim.TermSimGUI
import com.adm.events.EventDispatcher
import com.adm.events.LevelEvent
import com.adm.events.core.listen
import com.adm.events.core.on
import com.adm.events.core.onSend
import com.adm.utils.ServerUtils
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.game.ClientboundBundlePacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket
import net.minecraft.sounds.SoundEvents
import kotlin.math.abs

/** Hypixel's rule, in server ticks: a click is taken while fewer than 5 were in the last 10. */
internal class ClickWindow {
    /** Ticks of the clicks with no pling yet, oldest first. */
    private val waiting = ArrayDeque<Int>()
    /** Ticks of the last plings. */
    private val taken = ArrayDeque<Int>()
    /** Ticks from click to pling, for the last answered clicks. */
    private val trips = ArrayDeque<Int>()

    fun remainingBudget(tick: Int): Int {
        val trip = trips.minOrNull() ?: 0
        val usual = if (trips.isEmpty()) 0 else trips.sorted()[trips.size / 2]
        while (waiting.isNotEmpty() && tick - waiting.first() >= usual + UNANSWERED) waiting.removeFirst()
        return (LIMIT - (waiting.size + taken.count { tick + trip - it < TICKS })).coerceIn(0, LIMIT)
    }

    fun full(tick: Int): Boolean = remainingBudget(tick) <= 0

    fun sent(tick: Int) {
        waiting.addLast(tick)
        while (waiting.size > 16) waiting.removeFirst()
    }

    fun pling(tick: Int) {
        val sent = waiting.removeFirstOrNull() ?: return
        taken.addLast(tick); while (taken.size > 8) taken.removeFirst()
        trips.addLast(tick - sent); while (trips.size > 8) trips.removeFirst()
    }

    fun clear() { waiting.clear(); taken.clear(); trips.clear() }

    private companion object {
        const val LIMIT = 5
        const val TICKS = 10
        const val UNANSWERED = 3
    }
}

/**
 * Click Limit: a click Hypixel would drop isn't sent. A click counts as taken when the pling Hypixel plays for it arrives;
 * completion lines play the same pling, so each takes the next one of its tick for itself.
 */
object ClickLimit {
    /** A line's pling comes in its own tick, 0-40 ms after it (315 of 315 recorded); for servers without per-tick pings. */
    private const val OWED_NO_PING = 60_000_000L

    // All below under the object's lock: written on the network thread ([tap]) and the game thread.
    private val window = ClickWindow()
    /** Completion lines whose pling hasn't come yet. */
    private val owed = ArrayDeque<Long>()
    /** Hypixel sends a ping every tick; none since joining this world: not on Hypixel. */
    private var pinged = false
    /** Click timestamps in /termsim so the Click-Limit Budget Bar works in the simulator too. */
    private val simClicks = ArrayDeque<Long>()

    fun noteSimClick() {
        val now = System.nanoTime()
        synchronized(this) {
            simClicks.addLast(now)
            while (simClicks.isNotEmpty() && now - simClicks.first() >= 500_000_000L) simClicks.removeFirst()
        }
    }

    fun remainingBudget(): Int {
        val now = System.nanoTime()
        if (EngineerClient.mc.gui.screen() is TermSimGUI) {
            synchronized(this) {
                while (simClicks.isNotEmpty() && now - simClicks.first() >= 500_000_000L) simClicks.removeFirst()
                return (5 - simClicks.size).coerceIn(0, 5)
            }
        }
        return synchronized(this) { window.remainingBudget(ServerUtils.serverTicks) }
    }

    /** True: don't send this click. Game thread. */
    fun blocks(): Boolean {
        if (!Terminals.clickLimit || EngineerClient.mc.gui.screen() is TermSimGUI) return false
        return synchronized(this) { window.full(ServerUtils.serverTicks) }
    }

    /** Every inbound packet, first, on the network thread. Reads only. */
    @JvmStatic
    fun tap(packet: Packet<*>) {
        if (!Terminals.clickLimit) return
        EngineerClient.safely("click limit tap") { read(packet, System.nanoTime(), false) }
    }

    private fun read(p: Packet<*>, now: Long, inBundle: Boolean) {
        when (p) {
            is ClientboundBundlePacket -> p.subPackets().forEach { read(it, now, true) }
            // Pings inside a bundle are Hypixel's anticheat around your own entity's flags, not ticks.
            is ClientboundPingPacket -> if (p.id != 0 && !inBundle) synchronized(this) {
                pinged = true
                owed.clear()
            }
            is ClientboundSystemChatPacket -> if (!p.overlay() && completion(EventDispatcher.chatText(p).trim())) synchronized(this) {
                owed.addLast(now)
            }
            is ClientboundSoundPacket -> if (p.sound.value() == SoundEvents.NOTE_BLOCK_PLING.value() && p.volume >= 7.9f && abs(p.pitch - 4.047619f) < 0.01f) synchronized(this) {
                if (!pinged) while (owed.isNotEmpty() && now - owed.first() > OWED_NO_PING) owed.removeFirst()
                if (owed.isNotEmpty()) { owed.removeFirst(); return }
                window.pling(ServerUtils.serverTicks)
            }
            else -> {}
        }
    }

    private fun completion(s: String): Boolean {
        if (s == F7Boss.GATE || s == F7Boss.CORE_OPEN) return true
        val t = P3Progress.parse(s) ?: return false
        return t.activated == (t.kind != P3Progress.Kind.Device)
    }

    private fun reset() = synchronized(this) { window.clear(); owed.clear(); pinged = false; simClicks.clear() }

    fun install() = listen({ Terminals.clickLimit || Terminals.researchClickGauge }, ::reset) {
        // Every click that goes out while a terminal is open counts, whoever sent it.
        onSend<ServerboundContainerClickPacket> {
            if (!Terminals.clickLimit || TerminalUtils.currentTerm == null || EngineerClient.mc.gui.screen() is TermSimGUI) return@onSend
            synchronized(this@ClickLimit) { window.sent(ServerUtils.serverTicks) }
        }
        on<LevelEvent.Load> { reset() }
    }
}
