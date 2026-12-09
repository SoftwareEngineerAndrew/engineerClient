package com.engineerclient.dungeon

import com.adm.features.impl.boss.DamageBoard
import com.adm.features.impl.boss.DamageLedger
import com.adm.features.impl.boss.HitSizes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DragonDamageTest {
    private fun ledger(sizes: HitSizes = HitSizes()) = DamageLedger(sizes).apply { start(1_000.0) }

    @Test fun aLoneHitterGetsTheWholeDrop() {
        val l = ledger()
        l.hit(10, "A"); l.health(10, 900.0)
        l.resolve(20)
        assertEquals(100.0, l.damage["A"])
        assertEquals(100.0, l.total)
        assertEquals(0.0, l.unknown)
    }

    @Test fun theFirstHitCountsFromFullHealth() {
        val l = ledger()
        l.hit(5, "A"); l.health(5, 400.0)
        l.resolve(5, force = true)
        assertEquals(600.0, l.damage["A"])
    }

    @Test fun aHitSeenATickAfterItsDropStillCounts() {
        val l = ledger()
        l.health(10, 900.0); l.hit(11, "A")
        l.resolve(20)
        assertEquals(100.0, l.damage["A"])
    }

    @Test fun aDropWithNoHitIsUnknown() {
        val l = ledger()
        l.health(10, 700.0)
        l.resolve(20)
        assertEquals(300.0, l.unknown)
        assertTrue(l.damage.isEmpty())
    }

    @Test fun sharedDropsSplitByUsualHitSize() {
        val sizes = HitSizes()
        val l = DamageLedger(sizes).apply { start(10_000.0) }
        // A hits for 300, B for 100, each alone first
        l.hit(1, "A"); l.health(1, 9_700.0)
        l.hit(10, "B"); l.health(10, 9_600.0)
        // then both in one tick: 400 -> 300 / 100
        l.hit(20, "A"); l.hit(20, "B"); l.health(20, 9_200.0)
        l.resolve(30)
        assertEquals(600.0, l.damage["A"]!!, 1e-9)
        assertEquals(200.0, l.damage["B"]!!, 1e-9)
    }

    @Test fun meleeGoesToTheDropAPingLater() {
        val l = ledger()
        // own swing at 10 with 3 ticks of ping; someone's arrow lands at 11
        l.hit(10, "Me", delay = 3, slack = DamageLedger.MELEE_SLACK)
        l.hit(11, "B"); l.health(11, 950.0)
        l.health(13, 750.0)
        l.resolve(30)
        assertEquals(50.0, l.damage["B"])
        assertEquals(200.0, l.damage["Me"])
    }

    @Test fun oneSilentTeammateGetsWhatIsLeft() {
        val (rows, left) = DamageBoard.rows(1_000.0, mapOf("A" to 500.0, "B" to 200.0), listOf("A", "B", "C"))
        assertEquals(0, left)
        val c = rows.first { it.name == "C" }
        assertTrue(c.inferred)
        assertEquals(300.0, c.damage)
        assertEquals(listOf("A", "C", "B"), rows.map { it.name })
    }

    @Test fun twoSilentTeammatesAreLeftOut() {
        val (rows, left) = DamageBoard.rows(1_000.0, mapOf("A" to 500.0), listOf("A", "B", "C"))
        assertEquals(listOf("A"), rows.map { it.name })
        assertEquals(2, left)
    }

    @Test fun reportsMatchTheirTeammateWhateverTheCase() {
        val (rows, left) = DamageBoard.rows(1_000.0, mapOf("alice" to 1_000.0), listOf("Alice"))
        assertEquals(0, left)
        assertEquals(listOf("alice"), rows.map { it.name })
    }

    @Test fun shortNumbers() {
        assertEquals("1.25B", DamageBoard.short(1_250_000_000.0))
        assertEquals("412.3M", DamageBoard.short(412_300_000.0))
        assertEquals("12.5k", DamageBoard.short(12_500.0))
    }
}
