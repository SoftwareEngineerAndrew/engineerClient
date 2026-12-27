package com.engineerclient.terminals

import com.engineerclient.EngineerClient
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.terminals.sim.TermSimGUI
import adm.ec.events.EventDispatcher
import adm.ec.events.LevelEvent
import adm.ec.events.core.listen
import adm.ec.events.core.on
import adm.ec.events.core.onSend
import adm.ec.utils.ServerUtils
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.game.ClientboundBundlePacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket
import net.minecraft.sounds.SoundEvents
import kotlin.math.abs

// Hypixel rule (server ticks): click accepted while < 5 in last 10.
internal class ClickWindow {
    private val waiting = ArrayDeque<Int>()
    private val taken = ArrayDeque<Int>()
    private val trips = ArrayDeque<Int>()

    fun remainingBudget(tick: Int): Int {
        val trip = trips.minOrNull() ?: 0
        val usual = if (trips.isEmpty()) 0 else trips.sorted()[trips.size / 2]
        while (waiting.isNotEmpty() && tick - waiting.first() >= usual + UNANSWERED) waiting.removeFirst()
        return (LIMIT - (waiting.size + taken.count { tick + trip - it < TICKS })).coerceIn(0, LIMIT)
    }

    fun full(tick: Int): Boolean = remainingBudget(tick) <= 0

    fun nextRefillProgress(tick: Int, subTick: Float): Float {
        val trip = trips.minOrNull() ?: 0
        val usual = if (trips.isEmpty()) 0 else trips.sorted()[trips.size / 2]
        while (waiting.isNotEmpty() && tick - waiting.first() >= usual + UNANSWERED) waiting.removeFirst()
        var minRem = Int.MAX_VALUE
        for (t0 in taken) {
            val age = tick + trip - t0
            if (age < TICKS) {
                val rem = (TICKS - age).coerceIn(1, TICKS)
                if (rem < minRem) minRem = rem
            }
        }
        for (w0 in waiting) {
            val rem = ((w0 + TICKS) - tick).coerceIn(1, TICKS)
            if (rem < minRem) minRem = rem
        }
        if (minRem == Int.MAX_VALUE) return 1f
        val sub = subTick.coerceIn(0f, 0.99f)
        return (1f - (minRem - sub) / TICKS.toFloat()).coerceIn(0f, 1f)
    }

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

// Drops clicks Hypixel would drop. Click = taken when its pling arrives; completion lines play same pling -> each claims next pling of its tick.
object ClickLimit {
    // Line's pling arrives same tick, 0-40ms after (315/315 recorded); for servers without per-tick pings.
    private const val OWED_NO_PING = 60_000_000L
    private const val BLOCKED_CUE_NS = 260_000_000L
    private const val BLOCKED_SOUND_COOLDOWN_NS = 120_000_000L

    // All below under object lock: written from network thread (tap) + game thread.
    private val window = ClickWindow()
    private val owed = ArrayDeque<Long>()
    // Hypixel pings every tick; none since world join = not Hypixel.
    private var pinged = false
    // /termsim click times so Budget Bar works there.
    private val simClicks = ArrayDeque<Long>()
    @Volatile private var lastBlockedNs = 0L
    @Volatile private var lastBlockedSoundNs = 0L

    fun noteBlocked(nowNs: Long = System.nanoTime()) {
        lastBlockedNs = nowNs
        if (Terminals.researchClickGauge && !Terminals.mutesClicks && nowNs - lastBlockedSoundNs >= BLOCKED_SOUND_COOLDOWN_NS) {
            lastBlockedSoundNs = nowNs
            adm.ec.utils.playSoundAtPlayer(SoundEvents.NOTE_BLOCK_BASS.value(), 0.35f, 0.65f)
        }
    }

    fun blockedCueStrength(nowNs: Long = System.nanoTime()): Float {
        val at = lastBlockedNs
        if (at <= 0L) return 0f
        val age = nowNs - at
        if (age < 0L || age >= BLOCKED_CUE_NS) return 0f
        return 1f - age.toFloat() / BLOCKED_CUE_NS.toFloat()
    }

    fun noteSimClick() {
        val now = System.nanoTime()
        synchronized(this) {
            while (simClicks.isNotEmpty() && now - simClicks.first() >= 500_000_000L) simClicks.removeFirst()
            if (simClicks.size >= 5) noteBlocked(now)
            simClicks.addLast(now)
        }
    }

    private fun isTermSimScreen(): Boolean {
        val inst: net.minecraft.client.Minecraft? = net.minecraft.client.Minecraft.getInstance()
        val gui: net.minecraft.client.gui.Gui? = inst?.gui
        return gui?.screen() is TermSimGUI
    }

    fun refillProgress(nowNs: Long = System.nanoTime()): Float {
        if (isTermSimScreen()) {
            synchronized(this) {
                while (simClicks.isNotEmpty() && nowNs - simClicks.first() >= 500_000_000L) simClicks.removeFirst()
                val oldest = simClicks.firstOrNull() ?: return 1f
                return ((nowNs - oldest).toDouble() / 500_000_000.0).toFloat().coerceIn(0f, 1f)
            }
        }
        val lastNs = ServerUtils.lastServerTickNanos
        val tps = ServerUtils.averageTps.coerceIn(5f, 20f)
        val tickNs = (1_000_000_000.0 / tps).toFloat()
        val subTick = if (lastNs > 0L) ((nowNs - lastNs).coerceAtLeast(0L) / tickNs).coerceIn(0f, 0.99f) else 0f
        return synchronized(this) { window.nextRefillProgress(ServerUtils.serverTicks.toInt(), subTick) }
    }

    fun remainingBudget(): Int {
        val now = System.nanoTime()
        if (isTermSimScreen()) {
            synchronized(this) {
                while (simClicks.isNotEmpty() && now - simClicks.first() >= 500_000_000L) simClicks.removeFirst()
                return (5 - simClicks.size).coerceIn(0, 5)
            }
        }
        return synchronized(this) { window.remainingBudget(ServerUtils.serverTicks.toInt()) }
    }

    // true = block click. Game thread.
    fun blocks(): Boolean {
        if (!Terminals.enabled || !Terminals.clickLimit || isTermSimScreen()) return false
        if (!pinged && ServerUtils.serverTicks == 0L) return false
        return synchronized(this) { window.full(ServerUtils.serverTicks.toInt()) }
    }

    @JvmStatic
    fun tap(packet: Packet<*>) {
        if (!Terminals.enabled || !(Terminals.clickLimit || Terminals.researchClickGauge) || !P3Terminals.inF7Boss()) return
        EngineerClient.safely("click limit tap") { read(packet, System.nanoTime(), false) }
    }

    private fun read(p: Packet<*>, now: Long, inBundle: Boolean) {
        when (p) {
            is ClientboundBundlePacket -> p.subPackets().forEach { read(it, now, true) }
            // Bundled pings = anticheat around own entity flags, not ticks.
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
                window.pling(ServerUtils.serverTicks.toInt())
            }
            else -> {}
        }
    }

    private fun completion(s: String): Boolean {
        if (s == F7Boss.GATE || s == F7Boss.CORE_OPEN) return true
        val t = P3Progress.parse(s) ?: return false
        return t.activated == (t.kind != P3Progress.Kind.Device)
    }

    private fun reset() = synchronized(this) {
        window.clear(); owed.clear(); pinged = false; simClicks.clear()
        lastBlockedNs = 0L; lastBlockedSoundNs = 0L
    }

    fun install() = listen({ Terminals.enabled && (Terminals.clickLimit || Terminals.researchClickGauge) }, ::reset) {
        // Every outgoing click with terminal open counts, any sender.
        onSend<ServerboundContainerClickPacket> {
            if (!Terminals.enabled || !(Terminals.clickLimit || Terminals.researchClickGauge) || TerminalUtils.currentTerm == null || EngineerClient.mc.gui.screen() is TermSimGUI) return@onSend
            synchronized(this@ClickLimit) { window.sent(ServerUtils.serverTicks.toInt()) }
        }
        on<LevelEvent.Load> { reset() }
    }
}
