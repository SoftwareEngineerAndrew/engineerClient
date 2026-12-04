package com.engineerclient.terminals

import com.adm.events.LevelEvent
import com.adm.events.MessageEvent
import com.adm.events.core.listen
import com.adm.events.core.on
import com.adm.utils.playSoundSettings
import com.engineerclient.EngineerClient.mc
import com.engineerclient.p3sim.P3Sim
import net.minecraft.world.entity.Entity

/**
 * Plays a customizable sound on a click that will open an active P3 terminal and blocks repeat
 * clicks on that same terminal until the server opens it (or a safety timeout/refusal fires),
 * preventing high-ping spam from reopening the GUI multiple times.
 */
object TermOpenGuard {
    enum class ClickDecision { IGNORE, ALLOW_AND_LOCK, BLOCK }

    @Volatile private var lockedTerminal = -1
    @Volatile private var lockedAtMs = 0L

    private val refused = setOf(
        "This Terminal has already been completed!",
        "This Terminal doesn't seem to be responsive at the moment.",
    )

    internal fun decideClick(
        terminalIndex: Int,
        isDone: Boolean,
        terminalSection: Int,
        liveSection: Int,
        lockedTerminal: Int,
        lockedAtMs: Long,
        nowMs: Long,
        timeoutMs: Long,
    ): ClickDecision {
        if (terminalIndex < 0 || liveSection <= 0) return ClickDecision.IGNORE
        if (isDone || terminalSection != liveSection) return ClickDecision.IGNORE
        if (lockedTerminal == terminalIndex && nowMs - lockedAtMs < timeoutMs) return ClickDecision.BLOCK
        return ClickDecision.ALLOW_AND_LOCK
    }

    /** Returns true to cancel the click before any attack/interact/swing packet is sent. */
    @JvmStatic
    fun handleEntityClick(entity: Entity): Boolean {
        if (!Terminals.termOpenOn || P3Sim.localSim || mc.gui.screen() != null) return false
        val idx = P3Terminals.of(entity)
        val isDone = if (idx >= 0) P3Terminals.isDone(idx) || entity.customName?.string?.contains("Terminal Active") == true else false
        val termSec = if (idx >= 0) P3Terminals.all[idx].section else -1
        val now = System.currentTimeMillis()
        return when (
            decideClick(
                terminalIndex = idx,
                isDone = isDone,
                terminalSection = termSec,
                liveSection = P3Terminals.liveSection(),
                lockedTerminal = lockedTerminal,
                lockedAtMs = lockedAtMs,
                nowMs = now,
                timeoutMs = Terminals.termOpenTimeout.toLong(),
            )
        ) {
            ClickDecision.BLOCK -> Terminals.termOpenBlockClicks
            ClickDecision.ALLOW_AND_LOCK -> {
                lockedTerminal = idx
                lockedAtMs = now
                if (Terminals.termOpenSoundOn) playSoundSettings(Terminals.termOpenSound())
                false
            }
            ClickDecision.IGNORE -> false
        }
    }

    fun onTerminalOpened() {
        lockedTerminal = -1
        lockedAtMs = 0L
    }

    fun reset() {
        lockedTerminal = -1
        lockedAtMs = 0L
    }

    fun install() = listen({ Terminals.termOpenOn }, ::reset) {
        on<MessageEvent.Chat> { if (message in refused) reset() }
        on<LevelEvent.Load> { reset() }
    }
}
