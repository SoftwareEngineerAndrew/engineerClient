package com.engineerclient.dungeon

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MiniWarningTest {
    @Test fun healthFromTheTag() {
        assertEquals(2_600_000.0, miniHealth("  ✯ Lost Adventurer 2.6M❤"))
        assertEquals(469_000.0, miniHealth(" Frozen Adventurer 469k❤")!!, 0.1)
        assertEquals(0.0, miniHealth(" ✯ Angry Archaeologist 0❤"))
        assertNull(miniHealth(" ✯ Zombie Lord 1.2M❤"))
    }

    @Test fun numbersByColour() {
        assertEquals(Damage.FIRE to 632_885.0, damageNumber("§6632,885"))
        assertEquals(Damage.VENOM to 167_208.0, damageNumber("§2167,208"))
        assertEquals(Damage.HIT to 2_436_214.0, damageNumber("§72,436,214"))
        assertEquals(Damage.HIT to 4_496_262.0, damageNumber("§f✧4§r§e,§r§64§r§c96§r§f,2§r§e6§r§62§r§c✧"))
        assertNull(damageNumber("§aDAMAGE 12s"))
    }

    // Recorded F7 beams: the hit, its fire number and the health it left.
    @Test fun fireFinishesIt() {
        val burn = Burn().apply { beam(100, 4_996_286.0, 0, false); fire(100, 632_885.0) }
        assertTrue(burn.left(102) >= 469_000)
    }

    @Test fun fireDoesNotFinishIt() {
        val burn = Burn().apply { beam(100, 7_860_438.0, 0, false); fire(100, 903_810.0) }
        assertTrue(burn.left(102) < 4_800_000)
    }

    @Test fun fireTicksThreeTimesMore() {
        val burn = Burn().apply { fire(99, 100.0); beam(100, 1000.0, 0, false) }
        assertEquals(300.0, burn.left(101))
        burn.fire(120, 100.0)
        assertEquals(200.0, burn.left(121))
        burn.fire(160, 100.0)
        assertEquals(0.0, burn.left(161))
    }

    @Test fun nothingLeftOnceTheTicksStop() {
        val burn = Burn().apply { beam(100, 1000.0, 0, true); fire(100, 100.0) }
        assertEquals(0.0, burn.left(130))
    }

    @Test fun venomIsGuessedUntilItShows() {
        val burn = Burn().apply { beam(100, 1_000_000.0, 0, true) }
        assertEquals(300_000.0, burn.left(102), 0.1)
        burn.venom(110, 90_000.0)
        assertEquals(360_000.0, burn.left(111), 0.1)
    }

    @Test fun fireIsWorkedOutUntilItShows() {
        val burn = Burn().apply { beam(100, 1_000_000.0, 3, false) }
        assertEquals(270_000.0, burn.left(100), 0.1)
        burn.fire(100, 120_000.0)
        assertEquals(360_000.0, burn.left(100), 0.1)
    }

    @Test fun aBeamInAnOldFireKeepsItsNumber() {
        val burn = Burn().apply { beam(100, 1_000_000.0, 3, false); fire(100, 120_000.0); beam(105, 500_000.0, 3, false) }
        assertEquals(360_000.0, burn.left(105), 0.1)
    }

    @Test fun healthBeforeTheTagCatchesUp() {
        assertEquals(469_000.0, healthAfter(6_100_000.0, 469_000.0, 5_629_171.0))
        assertEquals(470_829.0, healthAfter(6_100_000.0, 6_100_000.0, 5_629_171.0))
    }
}
