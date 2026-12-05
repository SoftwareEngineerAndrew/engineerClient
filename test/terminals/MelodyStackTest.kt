package com.engineerclient.terminals

import com.adm.utils.skyblock.dungeon.DungeonClass
import com.engineerclient.terminals.roles.MelodyStack
import com.engineerclient.terminals.roles.RoleSets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MelodyStackTest {
    private fun role(c: DungeonClass, s: Int) = RoleSets.PF.role(c, s)
    private val none = com.engineerclient.terminals.roles.StackTracker.Done { false }

    @Test fun linkWins() = assertEquals(2, MelodyStack.melodyTerminal(2, role(DungeonClass.BERSERK, 2), none))
    @Test fun bersFiveFirst() = assertEquals(5, MelodyStack.melodyTerminal(null, role(DungeonClass.BERSERK, 2), none))
    @Test fun bersFiveDoneIsThree() = assertEquals(3, MelodyStack.melodyTerminal(null, role(DungeonClass.BERSERK, 2)) { it == 5 })
    @Test fun allDoneUnknown() = assertNull(MelodyStack.melodyTerminal(null, role(DungeonClass.BERSERK, 2)) { true })
    @Test fun noTerminalNoAlert() {
        assertNull(MelodyStack.melodyTerminal(null, role(DungeonClass.TANK, 2), none))
        assertNull(MelodyStack.melodyTerminal(null, null, none))
    }

    @Test fun healStacksThree() = assertEquals("3", MelodyStack.stackFor(role(DungeonClass.HEALER, 2), 5))
    @Test fun healStacksRlOnFour() = assertEquals("rl", MelodyStack.stackFor(role(DungeonClass.HEALER, 2), 4))
    @Test fun healNothingOnThree() = assertNull(MelodyStack.stackFor(role(DungeonClass.HEALER, 2), 3))
    @Test fun archHasNone() = assertNull(MelodyStack.stackFor(role(DungeonClass.ARCHER, 4), 2))
    @Test fun unknownMelodyNone() = assertNull(MelodyStack.stackFor(role(DungeonClass.HEALER, 2), null))


    @Test fun linkIsStrong() = assertEquals(MelodyStack.Found(5, true), MelodyStack.pick(5, 3, 4))
    @Test fun socketOrPercentIsStrong() = assertEquals(MelodyStack.Found(3, true), MelodyStack.pick(null, 3, 4))
    @Test fun bareCallIsWeak() = assertEquals(MelodyStack.Found(4, false), MelodyStack.pick(null, null, 4))
    @Test fun nothingKnown() = assertNull(MelodyStack.pick(null, null, null))

    private val classes = MelodyStack.ClassOf { mapOf("bers" to DungeonClass.BERSERK, "me" to DungeonClass.BERSERK)[it.lowercase()] }

    @Test fun selfSkipped() = assertNull(MelodyStack.byRole(listOf("Me"), "me", classes, RoleSets.PF, 2) { false })
    @Test fun otherFound() = assertEquals(5, MelodyStack.byRole(listOf("Me", "Bers"), "me", classes, RoleSets.PF, 2) { false })
    @Test fun unknownClassSkipped() = assertNull(MelodyStack.byRole(listOf("Nobody"), "me", classes, RoleSets.PF, 2) { false })
    @Test fun labelNumbers() {
        assertEquals(5, MelodyStack.numberOf("T5"))
        assertNull(MelodyStack.numberOf("SS"))
        assertNull(MelodyStack.numberOf("low lever"))
    }
}
