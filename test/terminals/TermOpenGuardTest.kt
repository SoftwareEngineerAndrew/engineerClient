package com.engineerclient.terminals

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TermOpenGuardTest {

    @Test
    fun allowsFirstClickAndBlocksRepeatClicksUntilUnlockedOrTimedOut() {
        assertEquals(
            TermOpenGuard.ClickDecision.ALLOW_AND_LOCK,
            TermOpenGuard.decideClick(
                terminalIndex = 2,
                isDone = false,
                terminalSection = 1,
                liveSection = 1,
                lockedTerminal = -1,
                lockedAtMs = 0L,
                nowMs = 1000L,
                timeoutMs = 1500L,
            ),
        )

        assertEquals(
            TermOpenGuard.ClickDecision.BLOCK,
            TermOpenGuard.decideClick(
                terminalIndex = 2,
                isDone = false,
                terminalSection = 1,
                liveSection = 1,
                lockedTerminal = 2,
                lockedAtMs = 1000L,
                nowMs = 1250L,
                timeoutMs = 1500L,
            ),
        )

        assertEquals(
            TermOpenGuard.ClickDecision.ALLOW_AND_LOCK,
            TermOpenGuard.decideClick(
                terminalIndex = 2,
                isDone = false,
                terminalSection = 1,
                liveSection = 1,
                lockedTerminal = -1,
                lockedAtMs = 0L,
                nowMs = 1350L,
                timeoutMs = 1500L,
            ),
        )

        assertEquals(
            TermOpenGuard.ClickDecision.ALLOW_AND_LOCK,
            TermOpenGuard.decideClick(
                terminalIndex = 2,
                isDone = false,
                terminalSection = 1,
                liveSection = 1,
                lockedTerminal = 2,
                lockedAtMs = 1000L,
                nowMs = 2500L,
                timeoutMs = 1500L,
            ),
        )
    }

    @Test
    fun allowsClickingDifferentTerminalAndIgnoresDoneOrWrongSectionOrNonTerminal() {
        assertEquals(
            TermOpenGuard.ClickDecision.ALLOW_AND_LOCK,
            TermOpenGuard.decideClick(
                terminalIndex = 3,
                isDone = false,
                terminalSection = 1,
                liveSection = 1,
                lockedTerminal = 2,
                lockedAtMs = 1000L,
                nowMs = 1100L,
                timeoutMs = 1500L,
            ),
        )

        assertEquals(
            TermOpenGuard.ClickDecision.IGNORE,
            TermOpenGuard.decideClick(
                terminalIndex = 2,
                isDone = true,
                terminalSection = 1,
                liveSection = 1,
                lockedTerminal = -1,
                lockedAtMs = 0L,
                nowMs = 1000L,
                timeoutMs = 1500L,
            ),
        )

        assertEquals(
            TermOpenGuard.ClickDecision.IGNORE,
            TermOpenGuard.decideClick(
                terminalIndex = 5,
                isDone = false,
                terminalSection = 2,
                liveSection = 1,
                lockedTerminal = -1,
                lockedAtMs = 0L,
                nowMs = 1000L,
                timeoutMs = 1500L,
            ),
        )

        assertEquals(
            TermOpenGuard.ClickDecision.IGNORE,
            TermOpenGuard.decideClick(
                terminalIndex = -1,
                isDone = false,
                terminalSection = -1,
                liveSection = 1,
                lockedTerminal = -1,
                lockedAtMs = 0L,
                nowMs = 1000L,
                timeoutMs = 1500L,
            ),
        )

        assertEquals(
            TermOpenGuard.ClickDecision.IGNORE,
            TermOpenGuard.decideClick(
                terminalIndex = 2,
                isDone = false,
                terminalSection = 1,
                liveSection = 0,
                lockedTerminal = -1,
                lockedAtMs = 0L,
                nowMs = 1000L,
                timeoutMs = 1500L,
            ),
        )
    }
}
