package com.engineerclient.terminals

import com.adm.events.*
import com.adm.events.core.*
import com.adm.utils.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.p3sim.P3Sim
import com.engineerclient.render.Vignette
import com.engineerclient.terminals.TerminalHandler.Companion.LEFT
import com.engineerclient.terminals.TerminalHandler.Companion.RIGHT
import com.engineerclient.terminals.sim.TermSimGUI
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.game.*
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.Entity
import kotlin.math.abs

internal class ClickWindow {
    private val waiting = ArrayDeque<Int>()
    private val taken = ArrayDeque<Int>()
    private val trips = ArrayDeque<Int>()

    fun remainingBudget(tick: Int): Int {
        val trip = trips.minOrNull() ?: 0
        val usual = if (trips.isEmpty()) 0 else trips.sorted()[trips.size / 2]
        while (waiting.isNotEmpty() && tick - waiting.first() >= usual + 3) waiting.removeFirst()
        return (5 - (waiting.size + taken.count { tick + trip - it < 10 })).coerceIn(0, 5)
    }

    fun full(tick: Int) = remainingBudget(tick) <= 0
    fun sent(tick: Int) { waiting.addLast(tick); while (waiting.size > 16) waiting.removeFirst() }
    fun pling(tick: Int) {
        val sent = waiting.removeFirstOrNull() ?: return
        taken.addLast(tick); while (taken.size > 8) taken.removeFirst()
        trips.addLast(tick - sent); while (trips.size > 8) trips.removeFirst()
    }
    fun clear() { waiting.clear(); taken.clear(); trips.clear() }
}

object ClickLimit {
    private val window = ClickWindow()
    private val owed = ArrayDeque<Long>()
    private var pinged = false
    private val simClicks = ArrayDeque<Long>()

    private fun pruneSim(now: Long) { while (simClicks.isNotEmpty() && now - simClicks.first() >= 500_000_000L) simClicks.removeFirst() }
    fun noteSimClick() { val now = System.nanoTime(); synchronized(this) { simClicks.addLast(now); pruneSim(now) } }
    fun remainingBudget(): Int {
        val now = System.nanoTime()
        if (mc.gui.screen() is TermSimGUI) synchronized(this) { pruneSim(now); return (5 - simClicks.size).coerceIn(0, 5) }
        return synchronized(this) { window.remainingBudget(ServerUtils.serverTicks) }
    }
    fun blocks() = Terminals.clickLimit && mc.gui.screen() !is TermSimGUI && synchronized(this) { window.full(ServerUtils.serverTicks) }

    @JvmStatic fun tap(packet: Packet<*>) {
        if (Terminals.clickLimit) EngineerClient.safely("click limit tap") { read(packet, System.nanoTime(), false) }
    }

    private fun read(p: Packet<*>, now: Long, inBundle: Boolean) {
        when (p) {
            is ClientboundBundlePacket -> p.subPackets().forEach { read(it, now, true) }
            is ClientboundPingPacket -> if (p.id != 0 && !inBundle) synchronized(this) { pinged = true; owed.clear() }
            is ClientboundSystemChatPacket -> if (!p.overlay() && completion(EventDispatcher.chatText(p).trim())) synchronized(this) { owed.addLast(now) }
            is ClientboundSoundPacket -> if (p.sound.value() == SoundEvents.NOTE_BLOCK_PLING.value() && p.volume >= 7.9f && abs(p.pitch - 4.047619f) < 0.01f) synchronized(this) {
                if (!pinged) while (owed.isNotEmpty() && now - owed.first() > 60_000_000L) owed.removeFirst()
                if (owed.isNotEmpty()) { owed.removeFirst(); return }
                window.pling(ServerUtils.serverTicks)
            }
            else -> {}
        }
    }

    private fun completion(s: String) = s == F7Boss.GATE || s == F7Boss.CORE_OPEN || P3Progress.parse(s)?.let { it.activated == (it.kind != P3Progress.Kind.Device) } == true
    private fun reset() = synchronized(this) { window.clear(); owed.clear(); pinged = false; simClicks.clear() }

    fun install() = listen({ Terminals.clickLimit || Terminals.researchClickGauge }, ::reset) {
        onSend<ServerboundContainerClickPacket> {
            if (Terminals.clickLimit && TerminalUtils.currentTerm != null && mc.gui.screen() !is TermSimGUI) synchronized(this@ClickLimit) { window.sent(ServerUtils.serverTicks) }
        }
        on<LevelEvent.Load> { reset() }
    }
}

object TermKeys {
    private val held = HashSet<Int>()
    private fun dropKey(): Int = InputConstants.getKey(mc.options.keyDrop.saveString()).let { if (it.type == InputConstants.Type.KEYBOARD) it.value else InputConstants.UNKNOWN.value }

    fun install() = listen({ Terminals.enabled && (Terminals.eRightClick || Terminals.oneClickPerPress) }) {
        on<ScreenEvent.KeyPress>(priority = Int.MAX_VALUE) {
            val t = TerminalUtils.currentTerm ?: return@on
            val key = input.key(); val e = Terminals.eRightClick && key == InputConstants.KEY_E
            if (Terminals.oneClickPerPress && (e || key == dropKey()) && !held.add(key)) return@on cancel()
            if (!e) return@on
            (screen as? AbstractContainerScreen<*>)?.let { s -> TermSolver.slotUnderMouse(s, t).takeIf { it >= 0 }?.let { t.click(it, RIGHT) } }
            cancel()
        }
        on<ScreenEvent.KeyRelease> { held.remove(input.key()) }
        on<TickEvent.End> { if (held.isNotEmpty()) held.removeIf { !InputConstants.isKeyDown(it) } }
    }
}

object TermOpenGuard {
    enum class ClickDecision { IGNORE, ALLOW_AND_LOCK, BLOCK }
    @Volatile private var lockedTerminal = -1
    @Volatile private var lockedAtMs = 0L
    private val refused = setOf("This Terminal has already been completed!", "This Terminal doesn't seem to be responsive at the moment.")

    internal fun decideClick(terminalIndex: Int, isDone: Boolean, terminalSection: Int, liveSection: Int, lockedTerminal: Int, lockedAtMs: Long, nowMs: Long, timeoutMs: Long) = when {
        terminalIndex < 0 || liveSection <= 0 || isDone || terminalSection != liveSection -> ClickDecision.IGNORE
        lockedTerminal == terminalIndex && nowMs - lockedAtMs < timeoutMs -> ClickDecision.BLOCK
        else -> ClickDecision.ALLOW_AND_LOCK
    }

    @JvmStatic fun handleEntityClick(entity: Entity): Boolean {
        if (!Terminals.termOpenOn || P3Sim.localSim || mc.gui.screen() != null) return false
        val idx = P3Terminals.of(entity)
        val isDone = idx >= 0 && (P3Terminals.isDone(idx) || entity.customName?.string?.contains("Terminal Active") == true)
        val now = System.currentTimeMillis()
        return when (decideClick(idx, isDone, if (idx >= 0) P3Terminals.all[idx].section else -1, P3Terminals.liveSection(), lockedTerminal, lockedAtMs, now, Terminals.termOpenTimeout.toLong())) {
            ClickDecision.BLOCK -> Terminals.termOpenBlockClicks
            ClickDecision.ALLOW_AND_LOCK -> { lockedTerminal = idx; lockedAtMs = now; if (Terminals.termOpenSoundOn) playSoundSettings(Terminals.termOpenSound()); false }
            ClickDecision.IGNORE -> false
        }
    }

    fun onTerminalOpened() { lockedTerminal = -1; lockedAtMs = 0L }
    fun reset() { lockedTerminal = -1; lockedAtMs = 0L }
    fun install() = listen({ Terminals.termOpenOn }, ::reset) { on<MessageEvent.Chat> { if (message in refused) reset() }; on<LevelEvent.Load> { reset() } }
}

object TermSounds {
    private var lastPlayed = 0L; private var totalClicks = 0
    @JvmStatic val replacesClicks get() = Terminals.soundsOn && Terminals.clickSounds
    @JvmStatic val silencesClicks get() = replacesClicks || Terminals.mutesClicks
    private val replacing get() = replacesClicks && TerminalUtils.currentTerm != null

    fun install() {
        var melodyTicks = 0
        listen({ Terminals.soundsOn || Terminals.melodyAlert || Terminals.mutesClicks || Terminals.researchRisingPitch || Terminals.researchClickGauge }, { melodyTicks = 0; totalClicks = 0 }) {
            on<TickEvent.End> {
                val m = TerminalUtils.currentTerm as? MelodyHandler
                if (m == null || !Terminals.melodyAlert || !m.alerting()) { melodyTicks = 0; return@on }
                if (melodyTicks++ % Terminals.melodyRepeat == 0) playSoundSettings(Terminals.melodySound(), loud = true)
            }
            val glow = ScreenEvents.AfterExtract { _, g, _, _, _ ->
                val m = TerminalUtils.currentTerm as? MelodyHandler ?: return@AfterExtract
                if (Terminals.melodyAlert && Terminals.melodyVignette && m.alerting()) Terminals.melodyVignetteColor.let { Vignette.draw(g, it.rgba, (it.alphaFloat * 255).toInt()) }
            }
            ScreenEvents.AFTER_INIT.register { _, screen, _, _ -> if (screen is AbstractContainerScreen<*>) ScreenEvents.afterExtract(screen).register(glow) }
            on<TerminalEvent.Open> { totalClicks = 0 }
            on<TerminalEvent.Solve> { if (Terminals.soundsOn && replacing && !Terminals.completeSounds) playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 8f, 4f) }
            on<TerminalEvent.Click> {
                if (mc.gui.screen() is TermSimGUI) ClickLimit.noteSimClick()
                if (Terminals.researchRisingPitch && terminal.type != TerminalTypes.MELODY) {
                    val rem = solution.size; totalClicks = maxOf(totalClicks, rem + 1)
                    if (rem > 0) playSoundAtPlayer(if (rem == 1) SoundEvents.NOTE_BLOCK_PLING.value() else SoundEvents.EXPERIENCE_ORB_PICKUP, (if (rem == 1) 0.85f else 0.75f) * Terminals.risingPitchVolume, TermSpeedAids.risingPitch(rem, totalClicks), loud = true)
                }
                if (!Terminals.soundsOn) return@on
                val last = solution.isEmpty() || (terminal.type == TerminalTypes.MELODY && slotIndex == 34)
                if (last && Terminals.completeSounds) playSoundSettings(Terminals.completeSound())
                else if (Terminals.clickSounds && !Terminals.mutesClicks && System.currentTimeMillis() - lastPlayed > 2) { playSoundSettings(Terminals.clickSound()); lastPlayed = System.currentTimeMillis() }
            }
            onReceive<ClientboundSoundPacket> {
                if (silencesClicks && TerminalUtils.currentTerm != null && (sound.value() == SoundEvents.EXPERIENCE_ORB_PICKUP || (replacesClicks && sound.value() == SoundEvents.NOTE_BLOCK_PLING.value() && volume == 8f && pitch == 4.047619f))) it.cancel()
            }
            on<MessageEvent.Chat> { if (replacing && DungeonUtils.inDungeons && (message == F7Boss.GATE || message == F7Boss.CORE_OPEN)) playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value()) }
        }
    }
}
