package com.engineerclient.terminals

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClickRouteTest {
    private val grid = (1..4).flatMap { r -> (1..7).map { c -> r * 9 + c } }

    private fun brute(targets: List<Int>, from: Int): Float {
        var best = Float.MAX_VALUE
        fun go(at: Int, left: List<Int>, sum: Float) {
            if (sum >= best) return
            if (left.isEmpty()) { best = sum; return }
            for (s in left) go(s, left - s, sum + if (at >= 0) ClickRoute.cost(at, s) else 0f)
        }
        go(from, targets, 0f)
        return best
    }

    @Test fun exactMatchesBruteForce() {
        val rng = Random(7)
        repeat(300) {
            val targets = grid.shuffled(rng).take(rng.nextInt(2, 9))
            val from = if (rng.nextBoolean()) -1 else grid.random(rng)
            val route = ClickRoute.plan(targets, from)
            assertEquals(targets.toSet(), route.toSet())
            assertEquals(targets.size, route.size)
            val rest = if (from in targets) targets - from else targets
            assertEquals(brute(rest, from), ClickRoute.length(route, from), 1e-4f)
        }
    }

    @Test fun startsOnTheClickedTargetWhileItStillNeedsClicks() {
        assertEquals(20, ClickRoute.plan(listOf(11, 20, 34), 20).first())
    }

    @Test fun plansTheWholeWindowNotTheNextFew() {
        val targets = listOf(11, 12, 10, 28, 30, 38)
        val route = ClickRoute.plan(targets, 11)
        val greedy = listOf(11, 12, 10, 28, 38, 30)
        assertTrue(ClickRoute.length(route, 11) <= ClickRoute.length(greedy, 11))
        assertEquals(brute(targets - 11, 11), ClickRoute.length(route, 11), 1e-4f)
    }

    @Test fun sixteenTargetsPlanFast() {
        val targets = grid.shuffled(Random(3)).take(ClickRoute.EXACT_MAX)
        repeat(5) { ClickRoute.plan(targets, -1) }
        val t = System.nanoTime()
        ClickRoute.plan(targets, 22)
        val ms = (System.nanoTime() - t) / 1e6
        println("16 targets: $ms ms")
        assertTrue(ms < 50)
    }

    @Test fun overTheExactLimitStillCoversEveryTarget() {
        val targets = grid.shuffled(Random(5)).take(22)
        val route = ClickRoute.plan(targets, -1)
        assertEquals(targets.toSet(), route.toSet())
        assertEquals(targets.size, route.size)
    }
}
