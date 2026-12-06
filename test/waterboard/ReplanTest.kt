package com.engineerclient.waterboard

import com.google.gson.JsonParser
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ReplanTest {
    private fun plan(solvedAt: Int, cost: Double) = Plan(listOf(Flip(10, 0)), solvedAt, cost)

    // A 1000ms job outran a 6t lead: new plans arrived with their first flips already due (swap loop at low Reaction Time).
    @Test fun newFlipsStartAfterReactionPlusPlanningTime() {
        assertEquals(6 + 20, Replan.ahead(6, 1000, untouched = false))
        assertEquals(11 + 7, Replan.ahead(11, 350, untouched = false))
    }

    @Test fun heldPrePressPlanIgnoresPlanningTime() = assertEquals(6, Replan.ahead(6, 2500, untouched = true))

    @Test fun smallGainKeepsTheShownPlan() {
        val old = plan(300, 300.0)
        assertSame(old, Replan.pick(old, plan(295, 295.0), newReachable = true))
    }

    @Test fun clearlyBetterWalkablePlanSwapsIn() {
        val new = plan(250, 250.0)
        assertSame(new, Replan.pick(plan(300, 300.0), new, newReachable = true))
    }

    // the swap that needed you to run to the next lever instantly
    @Test fun betterButUnwalkablePlanIsRefused() {
        val old = plan(300, 300.0)
        assertSame(old, Replan.pick(old, plan(200, 200.0), newReachable = false))
    }

    @Test fun brokenOrEmptyPlanIsReplaced() {
        val new = plan(400, 400.0)
        assertSame(new, Replan.pick(plan(WaterSim.NONE, 1e9), new, newReachable = false))
        assertSame(new, Replan.pick(null, new, newReachable = false))
    }

    @Test fun reachWalksFromTheLastCommittedLever() {
        val sp = Planner.Spacing()
        val r = Replan.reach(sp, 100, Flip(95, 0), null)
        for (lv in 0 until 7) assertEquals(maxOf(0, 95 + sp.between(0, lv) - 100), r[lv])
        assertEquals(30, Replan.reach(sp, 100, null, IntArray(7) { 30 })[3])
    }

    // Table plan, first press done, next flip clicked late past its window: the backup starts reaction time after the late
    // click, is walkable from that lever, solves, and the live board stepped the same way matches its base (so it's adopted).
    @Test fun lateClickBackupIsWalkableAndMatchesTheBoard() {
        val root = JsonParser.parseString(javaClass.getResourceAsStream("/assets/engineerclient/waterboard/plans.json")!!.bufferedReader().readText()).asJsonObject
        val rows = root["layouts"].asJsonArray.first { it.asJsonObject["id"].asInt == 0 }.asJsonObject["rows"].asJsonArray.map { it.asString }
        val e = root["plans"].asJsonArray.map { it.asJsonObject }.first { it["layout"].asInt == 0 && it["rotation"].asString == "NORTH" && it["objective"].asString == "FASTEST" }
        val flips = e["flips"].asJsonArray.map { val a = it.asJsonArray; Flip(a[0].asInt, a[1].asInt) }
        val window = e["window"].asJsonArray.map { val a = it.asJsonArray; a[0].asInt..a[1].asInt }
        val (geo, inn) = Geometry.parse(rows, "NORTH")
        val head = WaterSim.fresh(geo, inn, e["closed"].asInt)
        val planner = Planner(); val sp = Planner.Spacing()
        // board up to just after the first flip
        while (head.time < flips[0].tick) head.step(if (head.time + 1 == flips[0].tick) 1 shl flips[0].lever else 0)
        val todo = flips.drop(1)
        val next = todo[0]
        val late = next.tick + window[1].last + 3
        assertTrue(late in Backups.ticks(next, window[1], head.time + 1))
        val lead = 8
        val b = Backups.solve(planner, sp, head, todo, next, late, Backups.missedAt(next, window[1]), lead, Objective.FASTEST, Random(1), 400)
        assertEquals(late + lead, b.base.time)
        assertTrue(b.plan.solved, "backup solves")
        val last = b.committed.maxBy { it.tick }
        assertTrue(planner.reachable(b.plan.flips, b.base.time + 1, Replan.reach(sp, b.base.time + 1, last, null)), "walkable: ${b.plan}")
        // live: late packet lands, then the rest of the committed flips
        val live = head.copy()
        val bits = HashMap<Int, Int>()
        for (f in b.committed) bits.merge(f.tick, 1 shl f.lever) { x, y -> x xor y }
        while (live.time < b.base.time) live.step(bits[live.time + 1] ?: 0)
        assertTrue(live.sameAs(b.base))
    }
}
