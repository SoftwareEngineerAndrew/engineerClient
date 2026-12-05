package com.engineerclient.terminals

import com.adm.utils.skyblock.dungeon.DungeonClass
import com.engineerclient.terminals.roles.RoleSets
import com.engineerclient.terminals.roles.Rule
import kotlin.test.Test
import kotlin.test.assertEquals

class RoleSetTest {
    private val pf = RoleSets.PF

    @Test fun pfHealS2() {
        val r = pf.role(DungeonClass.HEALER, 2)!!
        assertEquals(listOf(1), r.terminals)
        assertEquals(listOf(Rule("3", 5), Rule("rl", 4)), r.rules)
    }

    @Test fun pfBersS2Order() = assertEquals(listOf(5, 3), pf.role(DungeonClass.BERSERK, 2)!!.terminals)

    @Test fun pfTankS2NoTerminals() {
        val r = pf.role(DungeonClass.TANK, 2)!!
        assertEquals(emptyList(), r.terminals)
        assertEquals("ll ee3", r.tasks)
    }

    @Test fun pfTankS3Rule() = assertEquals(listOf(Rule("bl", 4)), pf.role(DungeonClass.TANK, 3)!!.rules)

    @Test fun pfArchS4Note() {
        val r = pf.role(DungeonClass.ARCHER, 4)!!
        assertEquals(listOf(2), r.terminals)
        assertEquals(emptyList(), r.rules)
    }

    @Test fun pfArchS1() = assertEquals(listOf(4, 3), pf.role(DungeonClass.ARCHER, 1)!!.terminals)

    @Test fun pfMageS3() = assertEquals("core", pf.role(DungeonClass.MAGE, 3)!!.tasks)

    @Test fun allFiveClasses() = assertEquals(5, pf.roles.size)

    @Test fun badLinesSkipped() {
        val s = RoleSets.parse("x", "nonsense\nWizard: 1 / 2 / 3 / 4\nHeal: 1 / 2 (stack 3 if 9 is melody) / 3")
        assertEquals(setOf(DungeonClass.HEALER), s.roles.keys)
        assertEquals(null, s.role(DungeonClass.HEALER, 4))
        assertEquals(emptyList(), s.role(DungeonClass.HEALER, 2)!!.rules)
    }
}
