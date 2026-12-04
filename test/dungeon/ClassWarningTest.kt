package com.engineerclient.dungeon

import com.adm.utils.skyblock.dungeon.DungeonClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClassWarningTest {
    @Test fun classesFromTheGreenRoom() {
        val lines = listOf(" The Catacombs (M7)", "[H] One [Lv50]", "[M] Two_2 [Lv50", "[B] Three [Lv43]", "[A] Four [Lv", "[T] Five [Lv9]", "Starting in: 0:04")
        assertEquals(
            mapOf("One" to DungeonClass.HEALER, "Two_2" to DungeonClass.MAGE, "Three" to DungeonClass.BERSERK, "Four" to DungeonClass.ARCHER, "Five" to DungeonClass.TANK),
            greenRoomClasses(lines),
        )
    }

    @Test fun nothingOnceTheRunStarts() =
        assertTrue(greenRoomClasses(listOf("[M] One 12,345❤", "[M] Two DEAD", "[A] Three 9,000")).isEmpty())

    @Test fun whoSharesAClass() {
        val classes = greenRoomClasses(listOf("[M] One [Lv50]", "[A] Two [Lv50]", "[M] Three [Lv50]"))
        assertEquals(mapOf(DungeonClass.MAGE to listOf("One", "Three")), duplicates(classes))
        assertTrue(duplicates(classes - "Three").isEmpty())
    }

    @Test fun remindedAsTheCountdownStarts() {
        val mages = mapOf(DungeonClass.MAGE to listOf("One", "Three"))
        val r = DuplicateReminder()
        assertEquals(mages, r.due(mages, false))
        assertTrue(r.due(mages, false).isEmpty())
        assertEquals(mages, r.due(mages, true))
        assertTrue(r.due(mages, true).isEmpty())
        // Someone unreadied and the countdown starts over.
        assertTrue(r.due(mages, false).isEmpty())
        assertEquals(mages, r.due(mages, true))
    }

    @Test fun noReminderOnceItsFixed() {
        val r = DuplicateReminder()
        r.due(mapOf(DungeonClass.MAGE to listOf("One", "Three")), false)
        assertTrue(r.due(emptyMap(), true).isEmpty())
    }
}
