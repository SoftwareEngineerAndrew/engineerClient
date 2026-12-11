package com.engineerclient.practice

import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Replays every SS device packet of 594 ADML lossless runs (feed Oct 29 - Dec 10 + local), stamped by standalone pings like SimonSaysTracker.
// Line: tick + cells "xyzK" (x 0 button / 1 lamp, y-120, z-92; K: L lit, O unlit, B button, A air, U own press; trailing e: re-sent while an own
// use on that lamp was unacked, as SimonSaysTracker marks it). Cell id = "yz". Last 5 runs: the SS player's own client, clicking lamps during shows.
// expect <gone tick> <cells>: answer at end of that round's input, from the device's next full 4-light round (round r = pattern[:r]; no timing used);
// only rounds whose lights are >=4t apart (clumped replays after a join can't be timed). ambiguous: lag step reads like a start press, not asserted.
class SimonSaysReplayTest {
    private class Run(val id: String) {
        val packets = ArrayList<Pair<Long, List<String>>>()
        val expect = HashMap<Long, List<String>>()
        val ambiguous = HashSet<Long>()
    }

    private fun runs(): List<Run> {
        val out = ArrayList<Run>()
        val text = GZIPInputStream(javaClass.getResourceAsStream("/ss/replay.txt.gz")!!).bufferedReader().readText()
        for (line in text.lines()) {
            if (line.isBlank()) continue
            val p = line.split(' ')
            when (p[0]) {
                "run" -> out += Run(p[1])
                "expect" -> out.last().expect[p[1].toLong()] = p.drop(2)
                "ambiguous" -> out.last().ambiguous += p[1].toLong()
                else -> out.last().packets += p[0].toLong() to p.drop(1)
            }
        }
        return out
    }

    // round start tick -> answer when its input ended
    private fun replay(run: Run): Map<Long, List<String>> {
        val s = SimonSaysSolver<String>()
        val buttons = HashSet<String>()
        val ends = HashMap<Long, List<String>>()
        var round = -1L
        var last = -1L
        for ((t, cells) in run.packets) {
            if (last >= 0) for (k in last until t) s.serverTick(k)
            last = t
            val changes = ArrayList<SimonSaysSolver.Change<String>>()
            val presses = ArrayList<String>()
            for (c in cells) {
                val cell = c.substring(1, 3)
                when (val k = c[3]) {
                    'U' -> presses += cell
                    else -> changes += SimonSaysSolver.Change(cell, c[0] == '1', if (c[0] == '1') k == 'L' else k == 'B' || k == 'P', c.endsWith('e'))
                }
            }
            if (changes.count { !it.lamp && !it.on } >= 8) {
                if (round >= 0) ends[round] = s.answer
                round = t
            }
            s.packet(changes, t)
            for (c in changes) if (!c.lamp) { if (c.on) buttons += c.cell else buttons -= c.cell }
            for (c in presses) if (c in buttons) s.pressed(c, t)
        }
        if (round >= 0) ends[round] = s.answer
        return ends
    }

    @Test fun everyTimedRoundMatchesTheDevice() {
        val wrong = ArrayList<String>()
        var checked = 0
        for (run in runs()) {
            val ends = replay(run)
            for ((gone, want) in run.expect) {
                checked++
                val got = ends[gone]
                if (got != want) wrong += "${run.id} round@$gone got $got want $want"
            }
        }
        assertTrue(checked > 640, "fixture lost its rounds: $checked")
        assertEquals(emptyList(), wrong, "${wrong.size}/$checked rounds wrong")
    }

    // buttons back 2t into the show, chain keeps lighting into input: one round [21,33,11], no reset to the late lights
    @Test fun buttonsBackMidShowKeepTheRound() {
        val s = SimonSaysSolver<String>()
        val all = (0..3).flatMap { y -> (0..3).map { z -> "$y$z" } }
        fun btn(on: Boolean, except: String? = null) = all.filter { it != except }.map { SimonSaysSolver.Change(it, false, on) }
        fun lamp(c: String, on: Boolean) = SimonSaysSolver.Change(c, true, on)
        s.packet(btn(true), 0)
        s.packet(btn(false) + lamp("21", true), 10)
        s.packet(btn(true, except = "21"), 12)
        assertEquals(listOf("21"), s.answer)
        s.packet(listOf(lamp("21", false), lamp("33", true)), 18)
        assertEquals(listOf("21", "33"), s.answer)
        s.packet(listOf(lamp("33", false), lamp("11", true)), 26)
        assertEquals(listOf("21", "33", "11"), s.answer)
    }

    // own click on a lit lamp mid-show: server re-sends it lit (AGAIN) before the ack; must not start a skip chain
    @Test fun ownClickEchoesAreNotASkip() {
        val s = SimonSaysSolver<String>()
        val all = (0..3).flatMap { y -> (0..3).map { z -> "$y$z" } }
        fun btn(on: Boolean) = all.map { SimonSaysSolver.Change(it, false, on) }
        fun lamp(c: String, on: Boolean, echo: Boolean = false) = SimonSaysSolver.Change(c, true, on, echo)
        s.packet(btn(false) + lamp("12", true), 0)
        s.packet(listOf(lamp("12", true, echo = true)), 2)
        s.packet(listOf(lamp("12", false), lamp("33", true)), 8)
        s.packet(listOf(lamp("33", true, echo = true)), 11)
        s.packet(listOf(lamp("12", false, echo = true)), 12)
        s.packet(listOf(lamp("33", false), lamp("30", true)), 16)
        s.packet(listOf(lamp("30", false)), 24)
        s.packet(btn(true), 34)
        assertEquals(listOf("12", "33", "30"), s.answer)
    }

    // lag: steps read 7t (pings missed); round 3 must stay [31,10,33], not the tail after a fake chain start
    @Test fun laggedStepsAreNotASkip() {
        val s = SimonSaysSolver<String>()
        val all = (0..3).flatMap { y -> (0..3).map { z -> "$y$z" } }
        fun btn(on: Boolean) = all.map { SimonSaysSolver.Change(it, false, on) }
        fun lamp(c: String, on: Boolean) = SimonSaysSolver.Change(c, true, on)
        s.packet(btn(false) + lamp("31", true), 0)
        s.packet(listOf(lamp("31", false), lamp("10", true)), 8)
        s.packet(listOf(lamp("10", false)), 16)
        s.packet(btn(true), 26)
        assertEquals(listOf("31", "10"), s.answer)
        s.packet(btn(false) + lamp("31", true), 60)
        s.packet(listOf(lamp("31", false), lamp("10", true)), 67)
        s.packet(listOf(lamp("10", false), lamp("33", true)), 74)
        s.packet(listOf(lamp("33", false)), 82)
        s.packet(btn(true), 92)
        assertEquals(listOf("31", "10", "33"), s.answer)
    }
}
