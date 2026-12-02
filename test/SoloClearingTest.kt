package com.engineerclient

import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.Floor
import com.engineerclient.dungeon.soloClass
import com.engineerclient.visual.superboom
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SoloClearingTest {
    @Test fun archerInM7AndMageInF7() {
        assertEquals(DungeonClass.ARCHER, soloClass(Floor.M7, DungeonClass.MAGE))
        assertEquals(DungeonClass.MAGE, soloClass(Floor.F7, DungeonClass.ARCHER))
        assertNull(soloClass(Floor.M7, DungeonClass.ARCHER))
        assertNull(soloClass(Floor.F7, DungeonClass.MAGE))
        assertNull(soloClass(Floor.F7, DungeonClass.EMPTY))
        assertNull(soloClass(Floor.M6, DungeonClass.TANK))
    }

    @Test fun superboomIsTheBlastInABlocksMiddle() {
        for (k in 50..62) assertTrue(superboom(-12.5, 70.5, 3.5, 1f, k / 63f))
        assertFalse(superboom(-12.5, 70.5, 3.5, 1f, 1f))
        assertFalse(superboom(-12.5, 70.5, 3.5, 0.5f, 55 / 63f))
        assertFalse(superboom(-12.31, 70.0, 3.5, 1f, 55 / 63f))
    }
}
