package com.engineerclient.splits

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

// finished() replaced lines() + grade callback in per-tick bests: must report exactly the splits lines() grades as over.
class FinishedTest {
    private val names = listOf("§2Blood Open", "§bBlood Clear", "§dPortal Entry", "§5Maxor", "§bStorm", "§6Terminals", "§eGoldor", "§cNecron", "§4Cleared", "§1Total")

    private fun viaLines(rows: List<EngineerLook.Row>, opts: EngineerLook.Options, master: Boolean): List<Triple<String, Long, Long>> {
        val out = ArrayList<Triple<String, Long, Long>>()
        EngineerLook.lines(rows, opts, EngineerLook.Place.FLOOR7, master, null, { n, ms, t, over -> if (over) out += Triple(n, ms, t); null })
        return out
    }

    private fun viaFinished(rows: List<EngineerLook.Row>, master: Boolean): List<Triple<String, Long, Long>> {
        val out = ArrayList<Triple<String, Long, Long>>()
        EngineerLook.finished(rows, EngineerLook.Place.FLOOR7, master) { n, ms, t -> out += Triple(n, ms, t) }
        return out
    }

    @Test fun matchesLinesGrading() {
        val rnd = Random(7)
        repeat(4000) {
            val size = rnd.nextInt(0, names.size + 1)
            val done = rnd.nextInt(-1, size + 1)
            val rows = (0 until size).map { i ->
                val ms = if (i < done || rnd.nextInt(5) == 0) rnd.nextLong(0, 3) * rnd.nextLong(0, 60_000) else 0L
                EngineerLook.Row(names[i], ms, ms / 50, i == done)
            }
            val master = rnd.nextBoolean()
            for (show0 in listOf(false, true)) for (after in listOf(false, true)) {
                val opts = EngineerLook.Options(bossEntry = true, show0 = show0, showTicks = rnd.nextBoolean(), enterAfterEntry = after)
                assertEquals(viaLines(rows, opts, master), viaFinished(rows, master), "rows=$rows master=$master show0=$show0 after=$after")
            }
        }
    }
}
