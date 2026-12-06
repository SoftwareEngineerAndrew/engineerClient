package com.engineerclient.dungeon

import com.adm.features.impl.boss.ArrowFlight
import com.adm.features.impl.boss.StackPlan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

// P5 floor y 5, arrow start 5 + 1.52, dragon feet y 14.
class StackPlanTest {
    private val dy = 14 - 6.52

    private fun plan(attr: Double) = StackPlan().apply { build(dy, 8.0, attr) }

    @Test fun shotFromThirtyBlocksSitsInTheBoxTicksNineToFifteen() {
        val p = plan(0.45)
        assertEquals(9, p.tinAt(30.0))
        assertEquals(15, p.toutAt(30.0))
    }

    @Test fun lowArcReachesTheBoxMiddle() {
        val pitch = assertNotNull(ArrowFlight.pitchTo(30.0, dy + 4))
        assertTrue(pitch in -26f..-22f, "pitch $pitch")
    }

    @Test fun runningStacksAboutTwiceStanding() {
        val p = plan(0.45)
        val ticks = 40
        val start = p.plan(ticks, 30.0, 0, true)
        val running = p.stacked
        var standing = 0
        for (f in 0..ticks) if (p.inBox(30.0, ticks - f)) standing++
        assertTrue(running >= standing * 3 / 2, "running $running standing $standing")
        // ADR: best starts 1-5 ticks before the shot that leaves the box on the spawn tick
        val exitStart = ticks - p.toutAt(30.0)
        assertTrue(start in exitStart - 5..exitStart, "start $start exit start $exitStart")
    }

    @Test fun fiveHundredSpeedAddsAtMostATick() {
        val slow = plan(0.45).also { it.plan(40, 30.0, 0, true) }.stacked
        val fast = plan(0.5).also { it.plan(40, 30.0, 0, true) }.stacked
        assertTrue(fast - slow in 0..1, "450 $slow 500 $fast")
    }

    // ADR: short Last Breath draws (~0.9 a tick) are lobbed from just under the spawn (standing ~y 9); not from 30 out
    @Test fun shortDrawReachesFromUnderTheSpawnOnly() {
        val lb = StackPlan().apply { build(14 - 10.52, 8.0, 0.45, 0.9) }
        assertTrue(lb.tinAt(2.0) > 0, "under the spawn")
        assertTrue(lb.toutAt(2.0) - lb.tinAt(2.0) >= 5, "hangs in the box")
        assertEquals(0, lb.tinAt(30.0))
    }

    // Aim target = this pitch; it must glide as you run in, not hop (old per-tick search jumped ~10° a tick).
    @Test fun boxAimMovesSmoothlyWithDistance() {
        var last: Float? = null
        var d = 4.0
        while (d <= 45.0) {
            val p = assertNotNull(ArrowFlight.boxPitch(d, dy), "no aim at $d")
            last?.let { assertTrue(kotlin.math.abs(p - it) < 2f, "jump ${it} -> $p at $d") }
            last = p
            d += StackPlan.STEP
        }
    }

    // Plan timings come from the same aim the target shows.
    @Test fun planUsesTheBoxAim() = assertEquals(ArrowFlight.boxPitch(30.0, dy), ArrowFlight.pitchTo(30.0, dy + 4))
}
