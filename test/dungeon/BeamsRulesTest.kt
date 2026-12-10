package com.engineerclient.dungeon

import com.adm.features.impl.dungeon.puzzlesolvers.BeamsData
import com.adm.features.impl.dungeon.puzzlesolvers.BeamsRules
import com.adm.features.impl.dungeon.puzzlesolvers.BeamsRules.Attribution
import com.adm.features.impl.dungeon.puzzlesolvers.BeamsRules.NONE
import com.adm.features.impl.dungeon.puzzlesolvers.BeamsRules.Pairing
import com.adm.features.impl.dungeon.puzzlesolvers.BeamsRules.Sound
import com.adm.features.impl.dungeon.puzzlesolvers.BeamsRules.UNKNOWN
import com.adm.features.impl.dungeon.puzzlesolvers.BeamsRules.UNLISTED
import com.adm.features.impl.dungeon.puzzlesolvers.BeamsRules.Verdict
import com.adm.features.impl.dungeon.puzzlesolvers.BeamsTracker
import com.google.gson.JsonParser
import net.minecraft.core.BlockPos
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Creeper Beams rules (BeamsRules), the selection tracker and the shipped solution list. The rules' evidence is in BeamsRules.kt.
class BeamsRulesTest {
    // A room of n lanterns: lit / prismarine-of-a-solution-beam (used) / prismarine of a beam that turns back (dormant) / gone.
    private class Room(override val size: Int) : BeamsRules.View {
        val lit = BooleanArray(size) { true }
        val used = BooleanArray(size)
        val gone = BooleanArray(size)
        val pairs = HashMap<Long, Pairing>()
        fun pair(i: Int, j: Int, p: Pairing) = apply { pairs[key(i, j)] = p; pairs[key(j, i)] = p }
        fun dormant(i: Int) = apply { lit[i] = false }
        fun formed(i: Int) = apply { lit[i] = false; used[i] = true }
        private fun key(i: Int, j: Int) = i.toLong() shl 32 or j.toLong()
        override fun present(i: Int) = !gone[i]
        override fun lit(i: Int) = !gone[i] && lit[i]
        override fun used(i: Int) = !gone[i] && used[i]
        override fun pairing(i: Int, j: Int) = pairs[key(i, j)] ?: Pairing.UNSEEN
    }

    // 0-1 a solution, 0-2 and 0-3 known wrong, 4 wrong with every other lantern
    private fun room() = Room(6).pair(0, 1, Pairing.VALID).pair(0, 2, Pairing.WRONG).pair(0, 3, Pairing.WRONG)
        .apply { for (j in 0 until 6) if (j != 4) pair(4, j, Pairing.WRONG) }

    @Test fun judgeEachVerdict() {
        val r = room()
        assertEquals(Verdict.SELECT, BeamsRules.judge(NONE, 0, r))
        assertEquals(Verdict.NOT_SOLUTION, BeamsRules.judge(NONE, 4, r), "every free lantern is known wrong with 4")
        assertEquals(Verdict.RESELECT, BeamsRules.judge(0, 0, r))
        assertEquals(Verdict.LINK, BeamsRules.judge(0, 1, r), "a solution partner")
        assertEquals(Verdict.LINK, BeamsRules.judge(0, 5, r), "an unseen pair is never refused")
        assertEquals(Verdict.WRONG_PARTNER, BeamsRules.judge(0, 2, r))
        assertEquals(Verdict.FREE, BeamsRules.judge(UNLISTED, 2, r))
        assertEquals(Verdict.FREE, BeamsRules.judge(UNKNOWN, 2, r))
        assertEquals(Verdict.FORMED, BeamsRules.judge(0, 3, room().formed(3)), "a solution beam's lantern: nothing happens")
        assertEquals(Verdict.DORMANT, BeamsRules.judge(0, 3, room().dormant(3)))
        // the selection's lantern no longer lit (a teammate's beam took it): the hit only clears it
        assertEquals(Verdict.FREE, BeamsRules.judge(0, 2, room().formed(0)))
        // 4 selected but every partner is known wrong: a dead end, the hit only clears it
        assertEquals(Verdict.FREE, BeamsRules.judge(4, 0, r))
        for (v in Verdict.entries) assertEquals(v == Verdict.NOT_SOLUTION || v == Verdict.WRONG_PARTNER, v.blocks)
    }

    @Test fun judgeAllBlocksOnlyWhenEverySelectionBlocks() {
        val r = room()
        val both = BeamsRules.judgeAll(listOf(0), 2, r)
        assertTrue(both.blocks)
        assertEquals(Verdict.WRONG_PARTNER, both.verdict)
        val split = BeamsRules.judgeAll(listOf(0, NONE), 2, r)
        assertFalse(split.blocks, "from nothing selected the hit selects 2")
        assertEquals(Verdict.SELECT, split.verdict)
        assertEquals(listOf(Verdict.WRONG_PARTNER, Verdict.SELECT), split.each)
        assertFalse(BeamsRules.judgeAll(listOf(0, UNKNOWN), 2, r).blocks)
        assertFalse(BeamsRules.judgeAll(emptyList(), 2, r).blocks)
    }

    @Test fun reachEachCase() {
        val r = room()
        assertEquals(setOf(0), BeamsRules.reach(listOf(0), intArrayOf(), r))
        assertEquals(setOf(NONE, 1), BeamsRules.reach(listOf(NONE), intArrayOf(1), r))
        assertEquals(setOf(0, NONE), BeamsRules.reach(listOf(0), intArrayOf(1), r), "a link clears it; 1 is never selected")
        assertEquals(setOf(0, NONE, 1, 2), BeamsRules.reach(listOf(0), intArrayOf(1, 2), r))
        assertEquals(setOf(0), BeamsRules.reach(listOf(0), intArrayOf(0), r))
        assertEquals(setOf(0, NONE), BeamsRules.reach(listOf(0), intArrayOf(3), room().dormant(3)), "breaking a beam: kept or cleared")
        assertEquals(setOf(0), BeamsRules.reach(listOf(0), intArrayOf(3), room().formed(3)), "a solution beam: nothing")
        assertEquals(setOf(UNLISTED, NONE), BeamsRules.reach(listOf(UNLISTED), intArrayOf(1), r))
        assertEquals(setOf(0, NONE, 2), BeamsRules.reach(listOf(0), intArrayOf(2), room().formed(0)), "from a dead selection: cleared or selected")
        assertEquals(setOf(UNKNOWN, 0), BeamsRules.reach(listOf(UNKNOWN, 0), intArrayOf(1, 2), r), "unknown absorbs")
        val many = IntArray(BeamsRules.REACH_EXACT_HITS + 1) { it % 6 }
        assertTrue(UNKNOWN in BeamsRules.reach(listOf(0), many, r), "past the exact walk: unknown, never a narrower guess")
    }

    // The walk against a brute force over every subset of the hits in every order, on random rooms.
    @Test fun reachMatchesBruteForce() {
        val rnd = Random(1234)
        repeat(400) {
            val n = 2 + rnd.nextInt(5)
            val r = Room(n)
            for (i in 0 until n) when (rnd.nextInt(5)) {
                0 -> r.dormant(i)
                1 -> r.formed(i)
                else -> {}
            }
            val starts = listOf(listOf(NONE), listOf(UNLISTED), listOf(rnd.nextInt(n)), listOf(NONE, rnd.nextInt(n))).random(rnd)
            val hits = IntArray(rnd.nextInt(5)) { rnd.nextInt(n) }
            assertEquals(brute(starts, hits, r), BeamsRules.reach(starts, hits, r), "room lit=${r.lit.toList()} used=${r.used.toList()} start=$starts hits=${hits.toList()}")
        }
    }

    private fun brute(start: List<Int>, hits: IntArray, v: BeamsRules.View): Set<Int> {
        val out = HashSet<Int>()
        fun outcomes(s: Int, h: Int): List<Int> = when {
            v.used(h) -> listOf(s)
            !v.lit(h) -> listOf(s, NONE)
            s == NONE || s == h -> listOf(h)
            s == UNLISTED || v.lit(s) -> listOf(NONE)
            else -> listOf(NONE, h)
        }
        fun go(s: Int, left: List<Int>) {
            out += s
            for (k in left.indices) {
                val rest = left.filterIndexed { idx, _ -> idx != k }
                go(s, rest)
                for (o in outcomes(s, left[k])) go(o, rest)
            }
        }
        for (s in start) go(s, hits.toList())
        return out
    }

    @Test fun unheardHitSelectsOrDoesNothing() {
        val r = room()
        assertEquals(setOf(NONE, 1), BeamsRules.unheard(listOf(NONE), 1, r))
        assertEquals(setOf(0), BeamsRules.unheard(listOf(0), 1, r), "from a lit selection it would have linked, and no beam formed")
        assertEquals(setOf(1), BeamsRules.unheard(listOf(1), 1, r))
        assertEquals(setOf(0, 1, NONE), BeamsRules.unheard(listOf(0), 1, room().formed(0)))
        assertEquals(setOf(UNLISTED), BeamsRules.unheard(listOf(UNLISTED), 1, r))
    }

    @Test fun soundEachSelectionMakes() {
        val r = room()
        assertEquals(Sound.SELECT, BeamsRules.soundOf(NONE, 1, r))
        assertEquals(Sound.SELECT, BeamsRules.soundOf(1, 1, r))
        assertEquals(Sound.LINK, BeamsRules.soundOf(0, 1, r))
        assertEquals(Sound.LINK, BeamsRules.soundOf(UNLISTED, 1, r))
        assertNull(BeamsRules.soundOf(UNKNOWN, 1, r))
        assertNull(BeamsRules.soundOf(0, 1, room().formed(0)), "a dead selection: not known")
        assertEquals(Sound.SELECT, BeamsRules.soundOf(NONE, UNLISTED, r))
        assertNull(BeamsRules.soundOf(0, UNLISTED, r))
    }

    @Test fun volleyBlocksOnlyWhenEveryLineBlocks() {
        assertNull(BeamsRules.volley(emptyList()))
        assertEquals(Verdict.WRONG_PARTNER, BeamsRules.volley(listOf(Verdict.WRONG_PARTNER, Verdict.NOT_SOLUTION)))
        assertNull(BeamsRules.volley(listOf(Verdict.WRONG_PARTNER, null)), "a line that hits no lantern")
        assertNull(BeamsRules.volley(listOf(Verdict.WRONG_PARTNER, Verdict.LINK)))
    }

    @Test fun solutionIsAMaximumMatching() {
        // path 0-1-2-3: greedy 1-2 would leave one pair; the most is 0-1 and 2-3
        val path = Room(4).pair(0, 1, Pairing.VALID).pair(1, 2, Pairing.VALID).pair(2, 3, Pairing.VALID)
        assertEquals(setOf(listOf(0, 1), listOf(2, 3)), BeamsRules.solution(path).map { it.toList() }.toSet())
        val star = Room(4).pair(0, 1, Pairing.VALID).pair(0, 2, Pairing.VALID).pair(0, 3, Pairing.VALID)
        assertEquals(1, BeamsRules.solution(star).size)
        assertEquals(1, BeamsRules.solution(Room(4).pair(0, 1, Pairing.VALID).pair(2, 3, Pairing.VALID).formed(2)).size, "a used lantern is out")
        assertEquals(0, BeamsRules.solution(Room(2).pair(0, 1, Pairing.VALID).dormant(1)).size)
        assertEquals(0, BeamsRules.solution(Room(2).pair(0, 1, Pairing.UNSEEN)).size, "only listed solutions are drawn")
    }

    @Test fun attribution() {
        assertEquals(Attribution.OURS, BeamsRules.attribute(own = true, other = false, othersInRoom = true, ownActive = true))
        assertEquals(Attribution.THEIRS, BeamsRules.attribute(own = false, other = true, othersInRoom = true, ownActive = true))
        assertEquals(Attribution.AMBIGUOUS, BeamsRules.attribute(own = true, other = true, othersInRoom = true, ownActive = true))
        assertEquals(Attribution.OURS, BeamsRules.attribute(own = false, other = false, othersInRoom = false, ownActive = false))
        assertEquals(Attribution.AMBIGUOUS, BeamsRules.attribute(own = false, other = false, othersInRoom = true, ownActive = true))
        assertEquals(Attribution.THEIRS, BeamsRules.attribute(own = false, other = false, othersInRoom = true, ownActive = false))
    }

    @Test fun soundPitches() {
        assertEquals(Sound.SELECT, BeamsRules.sound(88 / 63f))
        assertEquals(Sound.LINK, BeamsRules.sound(126 / 63f))
        assertNull(BeamsRules.sound(1f))
    }

    @Test fun dataPairingsConflictsAndLearning() {
        val a = BlockPos(1, 70, 1); val b = BlockPos(2, 70, 2); val c = BlockPos(3, 70, 3)
        val d = BeamsData(listOf(a, b, c), listOf(a to b), listOf(a to c))
        assertEquals(Pairing.VALID, d.pairing(0, 1))
        assertEquals(Pairing.VALID, d.pairing(1, 0))
        assertEquals(Pairing.WRONG, d.pairing(2, 0))
        assertEquals(Pairing.UNSEEN, d.pairing(1, 2))
        assertTrue(d.conflicts.isEmpty())
        assertFalse(d.learn(0, 2), "a pair seen turning back is never learned")
        assertFalse(d.learn(0, 1))
        assertTrue(d.learn(1, 2))
        assertEquals(Pairing.VALID, d.pairing(2, 1))
        assertEquals(1, d.learned)
        assertEquals(1, BeamsData(listOf(a, b), listOf(a to b), listOf(b to a)).conflicts.size, "listed both ways")
        assertEquals(1, BeamsData(listOf(a, b), listOf(a to c), emptyList()).conflicts.size, "a lantern the list lacks")
        assertEquals(-1, d.indexOf(BlockPos(9, 9, 9)))
    }

    @Test fun trackerCollapsesWidensAndFlagsDesync() {
        val r = room()
        val t = BeamsTracker()
        assertEquals(setOf(NONE), t.states)
        assertTrue(t.known)
        assertNull(t.own(Sound.SELECT, 0, t.states, r))
        assertEquals(setOf(0), t.states)
        assertEquals(0, t.single)
        t.widen(listOf(NONE), "test")
        assertFalse(t.known)
        assertEquals(NONE, t.single)
        assertEquals("test", t.reason)
        assertNull(t.own(Sound.LINK, 1, t.states, r), "from 0 a hit on 1 links")
        assertEquals(setOf(NONE), t.states)
        assertTrue(t.known)
        assertNull(t.own(Sound.SELECT, 2, t.states, r))
        assertNotNull(t.own(Sound.SELECT, 3, setOf(2), r), "2 selected: a hit on 3 links, a select there means we missed something")
        assertEquals(setOf(3), t.states, "the sound wins")
        t.lose("gone")
        assertTrue(UNKNOWN in t.states)
        assertFalse(t.known)
        assertNull(t.own(Sound.LINK, 1, t.states, r), "anything is possible from unknown")
        t.reset()
        assertEquals(setOf(NONE), t.states)
    }

    // The list shipped in the jar: every lantern listed, no pair both ways, Odin's old 11 solutions all in it.
    @Test fun shippedListIsWhole() {
        val json = javaClass.classLoader.getResourceAsStream("assets/engineerclient/puzzles/creeper-beams-pairs.json")!!.use { String(it.readBytes()) }
        val o = JsonParser.parseString(json).asJsonObject
        fun rows(k: String) = o.getAsJsonArray(k).map { r -> r.asJsonArray.map { it.asInt } }
        val d = BeamsData.parse(rows("lanterns"), rows("valid"), rows("wrong"))
        assertEquals(emptyList(), d.conflicts)
        assertEquals(34, d.lanterns.size)
        assertEquals(22, d.validCount)
        assertEquals(101, d.wrongCount)
        val odin = listOf(
            intArrayOf(15, 74, 15, 15, 84, 13), intArrayOf(3, 76, 18, 26, 78, 12), intArrayOf(6, 74, 5, 25, 76, 23), intArrayOf(2, 75, 16, 27, 78, 14),
            intArrayOf(4, 72, 8, 22, 80, 22), intArrayOf(5, 76, 24, 24, 77, 7), intArrayOf(9, 69, 3, 18, 81, 21), intArrayOf(9, 81, 20, 26, 70, 7),
            intArrayOf(4, 75, 9, 25, 79, 21), intArrayOf(10, 69, 27, 18, 82, 8), intArrayOf(15, 76, 27, 15, 78, 3),
        )
        for (p in odin) {
            val i = d.indexOf(BlockPos(p[0], p[1], p[2]))
            val j = d.indexOf(BlockPos(p[3], p[4], p[5]))
            assertTrue(i >= 0 && j >= 0, "lanterns of ${p.toList()}")
            assertEquals(Pairing.VALID, d.pairing(i, j), "Odin's ${p.toList()}")
        }
        // the room's starting pair is neither: it turns back when hit, and is never refused
        val decoy = o.getAsJsonArray("decoy")[0].asJsonArray.map { it.asInt }
        assertEquals(Pairing.UNSEEN, d.pairing(d.indexOf(BlockPos(decoy[0], decoy[1], decoy[2])), d.indexOf(BlockPos(decoy[3], decoy[4], decoy[5]))))
    }
}
