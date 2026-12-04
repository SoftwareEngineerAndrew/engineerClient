package com.engineerclient.terminals

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TermOpenGuardTest {

    @Test
    fun allowsFirstClickAndBlocksRepeatClicksUntilUnlockedOrTimedOut() {
        // First click on undone terminal #2 in live section 1 -> allow & lock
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

        // Spam click 250ms later on same terminal #2 while locked -> blocked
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

        // After server opens terminal (unlocked to -1) and player closes & clicks again -> allowed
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

        // After safety timeout expires without opening -> allowed again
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
        // Different active terminal #3 while #2 is locked -> allowed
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

        // Already completed terminal -> ignore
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

        // Wrong section -> ignore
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

        // Non-terminal entity -> ignore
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

        // Outside P3 -> ignore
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
