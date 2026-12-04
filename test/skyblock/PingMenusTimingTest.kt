package com.engineerclient.skyblock

import net.minecraft.world.inventory.ContainerInput
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PingMenusTimingTest {

    @Test
    fun defaultModeFirstClickWaitsForRealGuiAndEnforces50msMinimum() {
        // Real server GUI hasn't arrived yet: MUST block regardless of 50ms elapsing.
        assertEquals(
            Long.MAX_VALUE,
            PingMenus.computeFirstClickDispatchAt(
                menuRequestedAt = 1000L,
                realGuiArrivedAt = -1L,
                preSendWarning = false,
            ),
        )

        // High ping (150ms) -> waits until server GUI arrives at 1150L.
        assertEquals(
            1150L,
            PingMenus.computeFirstClickDispatchAt(
                menuRequestedAt = 1000L,
                realGuiArrivedAt = 1150L,
                preSendWarning = false,
            ),
        )

        // Low ping (30ms) -> holds until 50ms after menu open request (1050L).
        assertEquals(
            1050L,
            PingMenus.computeFirstClickDispatchAt(
                menuRequestedAt = 1000L,
                realGuiArrivedAt = 1030L,
                preSendWarning = false,
            ),
        )
    }

    @Test
    fun defaultModeSubsequentClicksWaitForServerResponseAnd100msMinimum() {
        // Awaiting server response to previous click -> MUST block.
        assertEquals(
            Long.MAX_VALUE,
            PingMenus.computeNextClickDispatchAt(
                prevClickSentAt = 2000L,
                lastResponseArrivedAt = -1L,
                preSendWarning = false,
            ),
        )

        // Slow server response (+140ms) -> waits for server response (2140L > 2100L).
        assertEquals(
            2140L,
            PingMenus.computeNextClickDispatchAt(
                prevClickSentAt = 2000L,
                lastResponseArrivedAt = 2140L,
                preSendWarning = false,
            ),
        )

        // Fast server response (+40ms) -> holds until 100ms after previous click (2100L).
        assertEquals(
            2100L,
            PingMenus.computeNextClickDispatchAt(
                prevClickSentAt = 2000L,
                lastResponseArrivedAt = 2040L,
                preSendWarning = false,
            ),
        )
    }

    @Test
    fun warningModePreSendsOn50msAnd100msScheduleWithoutWaitingForLoad() {
        // First click fires at +50ms even before server GUI arrives.
        assertEquals(
            1050L,
            PingMenus.computeFirstClickDispatchAt(
                menuRequestedAt = 1000L,
                realGuiArrivedAt = -1L,
                preSendWarning = true,
            ),
        )

        // Subsequent clicks fire at +100ms even before server click response arrives.
        assertEquals(
            2100L,
            PingMenus.computeNextClickDispatchAt(
                prevClickSentAt = 2000L,
                lastResponseArrivedAt = -1L,
                preSendWarning = true,
            ),
        )
    }

    @Test
    fun nextContainerIdWrapsCorrectlyAcrossVanillaWindowRange() {
        assertEquals(1, PingMenus.nextContainerId(0))
        assertEquals(2, PingMenus.nextContainerId(1))
        assertEquals(100, PingMenus.nextContainerId(99))
        assertEquals(1, PingMenus.nextContainerId(100))
    }

    @Test
    fun petGridSlotIdentifiesOnlyInteriorPetSlots() {
        assertTrue(PingMenus.isPetGridSlot(10, 6))
        assertTrue(PingMenus.isPetGridSlot(22, 6))
        assertTrue(PingMenus.isPetGridSlot(43, 6))

        // Top/side borders and bottom utility row (Next/Prev/Close/Sort) are not pet-equip clicks.
        assertFalse(PingMenus.isPetGridSlot(0, 6))
        assertFalse(PingMenus.isPetGridSlot(9, 6))
        assertFalse(PingMenus.isPetGridSlot(17, 6))
        assertFalse(PingMenus.isPetGridSlot(18, 6))
        assertFalse(PingMenus.isPetGridSlot(44, 6))
        assertFalse(PingMenus.isPetGridSlot(45, 6))
        assertFalse(PingMenus.isPetGridSlot(49, 6))
        assertFalse(PingMenus.isPetGridSlot(53, 6))
    }

    @Test
    fun closeActionDropsQueueByDefaultAndHoldsOnlyWhenQueueCloseEnabled() {
        // Default (queueClose = false): always close immediately and drop remaining queued clicks.
        assertEquals(
            PingMenus.CloseAction.CLOSE_NOW_DROP_QUEUE,
            PingMenus.decideCloseAction(queueCloseEnabled = false, hasQueuedClicks = true, alreadyHoldingClose = false),
        )

        // With queueClose = true and queued clicks waiting: hold open until drained.
        assertEquals(
            PingMenus.CloseAction.HOLD_OPEN_UNTIL_DRAINED,
            PingMenus.decideCloseAction(queueCloseEnabled = true, hasQueuedClicks = true, alreadyHoldingClose = false),
        )

        // Second Esc/Close while already holding close: force-abort immediately.
        assertEquals(
            PingMenus.CloseAction.CLOSE_NOW_DROP_QUEUE,
            PingMenus.decideCloseAction(queueCloseEnabled = true, hasQueuedClicks = true, alreadyHoldingClose = true),
        )

        // No queued clicks: always close immediately.
        assertEquals(
            PingMenus.CloseAction.CLOSE_NOW_DROP_QUEUE,
            PingMenus.decideCloseAction(queueCloseEnabled = true, hasQueuedClicks = false, alreadyHoldingClose = false),
        )
    }

    @Test
    fun statsUsesDedicatedHigherCooldownWhileOtherMenusStayAt100ms() {
        assertEquals(350L, PingMenus.nextClickDelayMs(PingMenus.Kind.STATS, statsDelayMs = 350L))
        assertEquals(100L, PingMenus.nextClickDelayMs(PingMenus.Kind.LOADOUTS, statsDelayMs = 350L))
        assertEquals(100L, PingMenus.nextClickDelayMs(PingMenus.Kind.WARDROBE, statsDelayMs = 350L))
        assertEquals(100L, PingMenus.nextClickDelayMs(PingMenus.Kind.PETS, statsDelayMs = 350L))
    }

    @Test
    fun statsReopenFloorRespectsPostReopenCooldown() {
        assertEquals(-1L, PingMenus.computeStatsReopenFloor(lastReopenArrivedAt = -1L, statsDelayMs = 350L))
        assertEquals(1275L, PingMenus.computeStatsReopenFloor(lastReopenArrivedAt = 1000L, statsDelayMs = 350L))
        assertEquals(1000L, PingMenus.computeStatsReopenFloor(lastReopenArrivedAt = 1000L, statsDelayMs = 50L))
    }

    @Test
    fun throttleUntilPushesBackSubsequentClickDispatch() {
        assertEquals(
            2600L,
            PingMenus.computeNextClickDispatchAt(
                prevClickSentAt = 2000L,
                lastResponseArrivedAt = 2040L,
                preSendWarning = false,
                nextClickDelayMs = 100L,
                throttleUntil = 2600L,
            ),
        )
        assertEquals(
            2600L,
            PingMenus.computeNextClickDispatchAt(
                prevClickSentAt = 2000L,
                lastResponseArrivedAt = -1L,
                preSendWarning = true,
                nextClickDelayMs = 100L,
                throttleUntil = 2600L,
            ),
        )
    }

    @Test
    fun perSlotSyncDetectsCompletionAtLastChestSlotAndBeyond() {
        assertFalse(PingMenus.isPerSlotSyncComplete(slot = 52, expectedChestSlots = 54))
        assertTrue(PingMenus.isPerSlotSyncComplete(slot = 53, expectedChestSlots = 54))
        assertTrue(PingMenus.isPerSlotSyncComplete(slot = 54, expectedChestSlots = 54))
        assertFalse(PingMenus.isPerSlotSyncComplete(slot = 25, expectedChestSlots = 27))
        assertTrue(PingMenus.isPerSlotSyncComplete(slot = 26, expectedChestSlots = 27))
    }

    @Test
    fun noOpResponseCeilingIsBoundedByDelayRttAndLimits() {
        assertEquals(250L, PingMenus.computeNoOpResponseCeilingMs(clickDelayMs = 100L, openRttMs = 50L))
        assertEquals(400L, PingMenus.computeNoOpResponseCeilingMs(clickDelayMs = 100L, openRttMs = 300L))
        assertEquals(500L, PingMenus.computeNoOpResponseCeilingMs(clickDelayMs = 500L, openRttMs = 50L))
        assertEquals(1000L, PingMenus.computeNoOpResponseCeilingMs(clickDelayMs = 1500L, openRttMs = 50L))
    }

    @Test
    fun trackedSlotsAndClickInputPreserveInventoryAndRightClicks() {
        assertTrue(PingMenus.isTrackedSlot(PingMenus.Kind.STATS, slot = 54, rows = 6))
        assertTrue(PingMenus.isTrackedSlot(PingMenus.Kind.STATS, slot = 89, rows = 6))
        assertFalse(PingMenus.isTrackedSlot(PingMenus.Kind.STATS, slot = 90, rows = 6))
        assertFalse(PingMenus.isTrackedSlot(PingMenus.Kind.LOADOUTS, slot = 54, rows = 6))
        assertTrue(PingMenus.isTrackedSlot(PingMenus.Kind.LOADOUTS, slot = 53, rows = 6))

        assertEquals(2 to ContainerInput.CLONE, PingMenus.resolveClickInput(10, 6, 0, ContainerInput.PICKUP))
        assertEquals(1 to ContainerInput.PICKUP, PingMenus.resolveClickInput(10, 6, 1, ContainerInput.PICKUP))
        assertEquals(0 to ContainerInput.QUICK_MOVE, PingMenus.resolveClickInput(10, 6, 0, ContainerInput.QUICK_MOVE))
        assertEquals(0 to ContainerInput.PICKUP, PingMenus.resolveClickInput(54, 6, 0, ContainerInput.PICKUP))
    }

    @Test
    fun loadoutsAndWardrobeRegexesMatchPagedAndUnpagedTitles() {
        assertTrue(PingMenus.Kind.LOADOUTS.match.matches("Loadouts"))
        assertTrue(PingMenus.Kind.LOADOUTS.match.matches("(1/3) Loadouts"))
        assertTrue(PingMenus.Kind.WARDROBE.match.matches("Armor Sets"))
        assertTrue(PingMenus.Kind.WARDROBE.match.matches("(1/2) Armor Sets"))
        assertTrue(PingMenus.Kind.STATS.match.matches("Stats & Equipment"))
        assertTrue(PingMenus.Kind.STATS.match.matches("Your Equipment and Stats"))
        assertFalse(PingMenus.Kind.LOADOUTS.match.matches("SkyBlock Menu"))
    }

    @Test
    fun throttleAndMenuResponseChatDetectorsMatchHypixelMessages() {
        assertTrue(PingMenus.isThrottleMessage("Whow! Slow down there!"))
        assertTrue(PingMenus.isThrottleMessage("§cWoah! Slow down there!"))
        assertTrue(PingMenus.isThrottleMessage("Woah slow down, you're doing that too fast!"))
        assertFalse(PingMenus.isThrottleMessage("You equipped spring!"))

        assertTrue(PingMenus.isMenuResponseChat(PingMenus.Kind.LOADOUTS, "§aYou equipped spring!"))
        assertTrue(PingMenus.isMenuResponseChat(PingMenus.Kind.LOADOUTS, "§cmage is already equipped!"))
        assertFalse(PingMenus.isMenuResponseChat(PingMenus.Kind.STATS, "You equipped spring!"))
    }

    @Test
    fun statsDefaultDelayIs250msAndEmptyInitialLoadIsHiddenUntilContentArrives() {
        assertEquals(250L, PingMenus.nextClickDelayMs(PingMenus.Kind.STATS))

        // Uncached first open waiting for items: hide empty chest render.
        assertTrue(
            PingMenus.shouldHideInitialEmptyScreen(
                awaitingOpen = false,
                contentReady = false,
                hasFakeScreen = false,
                staleDisplayId = -1,
                realId = 12,
                screenContainerId = 12,
            ),
        )
        // Once items arrive, show immediately.
        assertFalse(
            PingMenus.shouldHideInitialEmptyScreen(
                awaitingOpen = false,
                contentReady = true,
                hasFakeScreen = false,
                staleDisplayId = -1,
                realId = 12,
                screenContainerId = 12,
            ),
        )
        // Stale display (previous populated menu) stays visible while realId loads in background.
        assertFalse(
            PingMenus.shouldHideInitialEmptyScreen(
                awaitingOpen = false,
                contentReady = false,
                hasFakeScreen = false,
                staleDisplayId = 11,
                realId = 12,
                screenContainerId = 11,
            ),
        )
    }
}
