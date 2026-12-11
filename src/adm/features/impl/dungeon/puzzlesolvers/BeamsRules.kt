package com.adm.features.impl.dungeon.puzzlesolvers

import net.minecraft.core.BlockPos

// Creeper Beams server rules, read from the lossless captures (every packet of 113 dungeons with the room, 10 of them solo) and
// 1,477 multi-player runs (the room's block changes, some reverts missing: 17.8% of links that can't be solutions show no revert):
// - a lantern hit (main arrow, side arrow or punch) with nothing selected selects it: elder_guardian.hurt, pitch 88/63, volume 0.6,
//   at the lantern's corner, sent twice. Hitting the selected lantern again selects it again (8cbe5a)
// - hitting any other lit lantern links the two: pitch 126/63, volume 1.0, at the hit lantern, and the selection is gone. A guardian
//   spawns on one end and both lanterns turn to prismarine (hit lantern in the sound's tick or the next, the other in the next:
//   76 of 76). A solution pair stays; any other pair turns back to sea lanterns 24 ticks later (d3a46a 39623 -> 39647), also after
//   the puzzle is done (11 of 14 reverts seen after it, the rest the recorder's misses)
// - which pairs are solutions is a fixed list, not the beam's distance to the creeper: no point near the creeper is closer to every
//   solution beam than to every wrong one (best margin -0.79 blocks). The list (creeper-beams-pairs.json) is every pair seen
//   staying, Odin's old table had 11 of its 22. A lantern can have several solution partners
// - a room has some of the lantern positions (8cbe5a: 4 solution pairs, d9fc31: 6 of the old table's plus others); any 4 solution
//   beams finish it (tab "Completed" 30-48 ticks after the 4th in every room; links up to then still form)
// - hitting a solution beam's lantern does nothing: no sound ever played at prismarine (0 of 176), no solution beam ever turned back
//   (0 of ~6,000). Hitting a beam that turns back breaks it at once with no sound: the room's starting pair (5,73,24)-(8,80,8) went
//   back the tick an arrow reached it (fe27c6 360277), its lanterns then used like any other
// - the sounds reach players within 16 blocks of the lantern (vanilla's range; farthest heard 16.9 from the client's position):
//   a hit across the room plays to nobody near us, so a select there is silent
// - the selection is per player: right after our select of a lantern, a teammate's hit on it played a link there (their own
//   selection), not a re-select (408abb n=13162/13164). Its sounds reach every player in range (a teammate's select heard 13.1
//   blocks away, 408abb n=13142), so a sound is only ours when our arrow or punch made it
// - whether every arrow of one volley counts is not settled: one click's late arrows re-selected 9 ticks after its first hit
//   (e5d51b 95102/95111), and no player's sounds came closer than 7 ticks apart. A hit is therefore never assumed to have counted
//   until its sound says so
internal object BeamsRules {
    enum class Pairing { VALID, WRONG, UNSEEN }

    enum class Verdict(val blocks: Boolean) {
        // nothing selected, a lantern with a partner still free: selects it
        SELECT(false),
        // the selected lantern again: selects it again, nothing lost
        RESELECT(false),
        // a partner of the selected lantern that is not known wrong: forms the beam
        LINK(false),
        // the selection is a dead end (its lantern is gone or no partner is free), or one we can't place: a hit only clears it
        FREE(false),
        // prismarine of a beam that turns back (the starting pair, a wrong link): the hit breaks it
        DORMANT(false),
        // a solution beam's lantern: nothing happens
        FORMED(false),
        // nothing selected, a lantern every free lantern is known wrong with
        NOT_SOLUTION(true),
        // a lantern the selected one is known wrong with: a wrong link, the selection lost
        WRONG_PARTNER(true),
    }

    // The room's lanterns as the judge sees them: index = position in the pair list.
    interface View {
        val size: Int
        // a lantern (sea lantern or prismarine) stands at this position in this room
        fun present(i: Int): Boolean
        fun lit(i: Int): Boolean
        // an end of a solution beam that is up
        fun used(i: Int): Boolean
        fun pairing(i: Int, j: Int): Pairing
        // chance the pair is not a solution, from the data (0 = proven, 1 = refuted or never seen)
        fun risk(i: Int, j: Int): Double = if (pairing(i, j) == Pairing.VALID) 0.0 else 1.0
    }

    // selection states: a lantern index, or
    const val NONE = -1
    // a lantern outside the list is selected (our select sound came from one): any hit from it links to a pair nobody listed
    const val UNLISTED = -2
    // the selection could be anything: nothing is blocked while this is possible
    const val UNKNOWN = -3

    // only a pair seen turning back is refused: an unseen pair may be a solution nobody tried
    private fun ok(v: View, i: Int, j: Int) = v.pairing(i, j) != Pairing.WRONG

    // a lantern that can still be part of a beam: lit, or prismarine of a beam that turns back
    private fun free(v: View, i: Int) = v.present(i) && !v.used(i)

    private fun hasPartner(v: View, i: Int): Boolean {
        for (j in 0 until v.size) if (j != i && free(v, j) && ok(v, i, j)) return true
        return false
    }

    fun judge(sel: Int, hit: Int, v: View): Verdict {
        if (v.used(hit)) return Verdict.FORMED
        if (!v.lit(hit)) return Verdict.DORMANT
        if (sel == UNLISTED || sel == UNKNOWN) return Verdict.FREE
        if (sel == NONE) return if (hasPartner(v, hit)) Verdict.SELECT else Verdict.NOT_SOLUTION
        if (hit == sel) return Verdict.RESELECT
        if (!v.lit(sel) || !hasPartner(v, sel)) return Verdict.FREE
        return if (ok(v, sel, hit)) Verdict.LINK else Verdict.WRONG_PARTNER
    }

    // more untold hits than this: the walk below would cost (size + 3) * 2^hits; past it the selection is taken as UNKNOWN
    // (exact up to here, a superset beyond: never a wrong block either way)
    const val REACH_EXACT_HITS = 10

    // Every selection the server may hold once hits of ours it has not told us about are in: each may or may not have counted,
    // in any order (their order on the server is not known to the tick). A walk over (selection, hits left), each pair once.
    // What one counted hit on lantern h does from selection s:
    // - a solution beam's lantern: nothing. Prismarine of a beam that turns back: breaks it, the selection kept or cleared
    //   (no sound ever played there, so never a select)
    // - nothing selected or h selected: selects h. A lit lantern or an unlisted one selected: links, the selection cleared
    // - a selected lantern that is no longer lit (a teammate's beam took it): not known, cleared or h selected
    fun reach(start: Collection<Int>, hits: IntArray, v: View): Set<Int> {
        val out = LinkedHashSet(start)
        if (hits.isEmpty() || UNKNOWN in out) return out
        if (hits.size > REACH_EXACT_HITS) {
            out += UNKNOWN
            return out
        }
        val k = hits.size
        val seen = BooleanArray((v.size + 3) shl k)
        fun visit(sel: Int, left: Int) {
            val key = ((sel + 3) shl k) or left
            if (seen[key]) return
            seen[key] = true
            out += sel
            var m = left
            while (m != 0) {
                val b = Integer.numberOfTrailingZeros(m)
                m = m and (m - 1)
                val rest = left and (1 shl b).inv()
                visit(sel, rest)
                val h = hits[b]
                when {
                    v.used(h) -> {}
                    !v.lit(h) -> visit(NONE, rest)
                    sel == NONE || sel == h -> visit(h, rest)
                    sel == UNLISTED || v.lit(sel) -> visit(NONE, rest)
                    else -> {
                        visit(NONE, rest)
                        visit(h, rest)
                    }
                }
            }
        }
        for (s in start) visit(s, (1 shl k) - 1)
        return out
    }

    // A hit of ours on lit lantern h that we could not hear, and no beam formed there: it selected h or did nothing (a link
    // turns both lanterns, seen from anywhere). From a selection no longer lit the server's answer is not known: h or nothing.
    fun unheard(states: Collection<Int>, h: Int, v: View): Set<Int> {
        val out = LinkedHashSet(states)
        for (s in states) {
            if (s == NONE || s == h) out += h
            else if (s >= 0 && !v.lit(s)) {
                out += h
                out += NONE
            }
        }
        return out
    }

    // The sound a counted hit on lantern i (UNLISTED: one outside the list) plays from selection s; null = either can.
    fun soundOf(s: Int, i: Int, v: View): Sound? = when {
        s == UNKNOWN -> null
        s == NONE -> Sound.SELECT
        i < 0 -> null
        s == i -> Sound.SELECT
        s == UNLISTED || v.lit(s) -> Sound.LINK
        else -> null
    }

    // A hit judged from every selection the server may hold: it blocks only when it blocks from each of them.
    class Judgement(val verdict: Verdict, val each: List<Verdict>) {
        val blocks get() = verdict.blocks
    }

    fun judgeAll(states: Collection<Int>, hit: Int, v: View): Judgement {
        val each = states.map { judge(it, hit, v) }
        val verdict = if (each.isNotEmpty() && each.all { it.blocks }) each[0] else each.firstOrNull { !it.blocks } ?: Verdict.FREE
        return Judgement(verdict, each)
    }

    // A volley is blocked only when every spread variant blocks: a variant that hits no lantern, or a harmless one, lets it through.
    // null entries = that variant hits no lantern. Returns the blocking verdict of the center line (first entry) when all block.
    fun volley(verdicts: List<Verdict?>): Verdict? {
        if (verdicts.isEmpty()) return null
        for (v in verdicts) if (v == null || !v.blocks) return null
        return verdicts[0]
    }

    // The beams drawn: the most pairs that can still go up at once among lit lanterns whose pair is not refuted and whose risk is
    // within maxRisk (a maximum matching), and among those the set least likely to hold a wrong pair (least sum of -ln(1 - risk)).
    // A thinly evidenced pair is drawn only when no better-proven set of the same size exists. Each entry is (i, j), i < j.
    // Small graph (a room has ~20 lanterns, ~10 drawable pairs among them), exact search.
    fun solution(v: View, maxRisk: Double = 0.0): List<IntArray> {
        val n = v.size
        val adj = Array(n) { IntArray(0) }
        val cost = HashMap<Int, Double>()
        for (i in 0 until n) {
            if (!v.present(i) || !v.lit(i) || v.used(i)) continue
            val nb = ArrayList<Int>()
            for (j in 0 until n) {
                if (j == i || !v.present(j) || !v.lit(j) || v.used(j) || v.pairing(i, j) == Pairing.WRONG) continue
                val r = v.risk(i, j)
                if (r > maxRisk || r >= 1.0) continue
                nb += j
                cost[i * n + j] = -Math.log1p(-r)
            }
            adj[i] = nb.toIntArray()
        }
        val mate = IntArray(n) { -1 }
        var best: List<IntArray> = emptyList()
        var bestCost = Double.MAX_VALUE
        val cur = ArrayList<IntArray>()
        fun search(i: Int, curCost: Double) {
            if (i == n) {
                if (cur.size > best.size || (cur.size == best.size && curCost < bestCost)) {
                    best = cur.map { it.copyOf() }
                    bestCost = curCost
                }
                return
            }
            // bound: every unmatched vertex left could still pair; a set of equal size only wins with less risk
            var left = 0
            for (k in i until n) if (mate[k] < 0 && adj[k].isNotEmpty()) left++
            val most = cur.size + left / 2
            if (most < best.size || (most == best.size && curCost >= bestCost)) return
            if (mate[i] >= 0 || adj[i].isEmpty()) return search(i + 1, curCost)
            for (j in adj[i]) {
                if (j < i || mate[j] >= 0) continue
                mate[i] = j; mate[j] = i; cur += intArrayOf(i, j)
                search(i + 1, curCost + cost.getValue(i * n + j))
                cur.removeAt(cur.size - 1); mate[i] = -1; mate[j] = -1
            }
            search(i + 1, curCost)
        }
        search(0, 0.0)
        return best
    }

    enum class Attribution { OURS, THEIRS, AMBIGUOUS }

    // own / other: an arrow of that side landing on the lantern at the sound, or a punch on it. othersInRoom: another player could
    // have done it. ownActive: we have an arrow in the air or a fresh punch that could have done it without being seen.
    fun attribute(own: Boolean, other: Boolean, othersInRoom: Boolean, ownActive: Boolean): Attribution = when {
        own && !other -> Attribution.OURS
        other && !own -> Attribution.THEIRS
        own -> Attribution.AMBIGUOUS
        !othersInRoom -> Attribution.OURS
        ownActive -> Attribution.AMBIGUOUS
        else -> Attribution.THEIRS
    }

    enum class Sound { SELECT, LINK }

    // Hypixel sends the pitch as n/63 (vanilla 1.8 packet byte): 88 = select, 126 = link. Anything else is another sound.
    fun sound(pitch: Float): Sound? = when (Math.round(pitch * 63f)) {
        88 -> Sound.SELECT
        126 -> Sound.LINK
        else -> null
    }
}

// The solution list (creeper-beams-pairs.json), room coordinates: every lantern position, and per pair of them whether it was seen
// staying (VALID), seen turning back (WRONG) or neither / too rarely (UNSEEN, never refused). A pair seen staying in play that the
// list doesn't call a solution is learned for the session (learn) and logged for the list. Loaded once, shared by every room.
// risk: per pair the data's chance it is not a solution (rows' pWrong); a listed solution without one is 0, a pair seen turning
// back 1, an unseen pair without one 1 (never drawn). maybe: unseen pairs that carry a risk (seen staying too few times).
internal class BeamsData(
    val lanterns: List<BlockPos>, valid: List<Pair<BlockPos, BlockPos>>, wrong: List<Pair<BlockPos, BlockPos>>,
    risk: Map<Pair<BlockPos, BlockPos>, Double> = emptyMap(), maybe: List<Pair<BlockPos, BlockPos>> = emptyList(),
) {
    private val index = HashMap<BlockPos, Int>().apply { lanterns.forEachIndexed { i, p -> put(p, i) } }
    private val pairs = Array(lanterns.size * lanterns.size) { BeamsRules.Pairing.UNSEEN }
    private val risks = DoubleArray(lanterns.size * lanterns.size) { 1.0 }
    val validCount: Int
    val wrongCount: Int
    var learned = 0
        private set
    // a pair listed both ways, or a lantern missing from the list: the list is broken and nothing is blocked from it
    val conflicts = ArrayList<String>()

    init {
        var nv = 0
        var nw = 0
        for ((a, b) in valid) if (mark(a, b, BeamsRules.Pairing.VALID)) nv++
        for ((a, b) in wrong) if (mark(a, b, BeamsRules.Pairing.WRONG)) nw++
        validCount = nv
        wrongCount = nw
        for ((a, b) in valid) setRisk(a, b, risk[a to b] ?: risk[b to a] ?: 0.0)
        for ((a, b) in maybe) setRisk(a, b, risk[a to b] ?: risk[b to a] ?: 1.0)
        for ((a, b) in wrong) setRisk(a, b, 1.0)
    }

    private fun setRisk(a: BlockPos, b: BlockPos, r: Double) {
        val i = index[a] ?: return
        val j = index[b] ?: return
        if (i == j || (r < 1.0 && pairs[i * lanterns.size + j] == BeamsRules.Pairing.WRONG)) return
        risks[i * lanterns.size + j] = r
        risks[j * lanterns.size + i] = r
    }

    fun risk(i: Int, j: Int): Double = risks[i * lanterns.size + j]

    private fun mark(a: BlockPos, b: BlockPos, p: BeamsRules.Pairing): Boolean {
        val i = index[a] ?: return false.also { conflicts += "unlisted lantern ${a.toShortString()}" }
        val j = index[b] ?: return false.also { conflicts += "unlisted lantern ${b.toShortString()}" }
        if (i == j) return false.also { conflicts += "pair of one lantern ${a.toShortString()}" }
        val was = pairs[i * lanterns.size + j]
        if (was != BeamsRules.Pairing.UNSEEN && was != p) conflicts += "${a.toShortString()}-${b.toShortString()} $was and $p"
        pairs[i * lanterns.size + j] = p
        pairs[j * lanterns.size + i] = p
        return was == BeamsRules.Pairing.UNSEEN
    }

    fun indexOf(rel: BlockPos): Int = index[rel] ?: -1

    fun pairing(i: Int, j: Int): BeamsRules.Pairing = pairs[i * lanterns.size + j]

    // An unseen pair that stayed in play: a solution the list lacks. A pair the list calls wrong is never changed here.
    fun learn(i: Int, j: Int): Boolean {
        if (pairing(i, j) != BeamsRules.Pairing.UNSEEN) return false
        pairs[i * lanterns.size + j] = BeamsRules.Pairing.VALID
        pairs[j * lanterns.size + i] = BeamsRules.Pairing.VALID
        risks[i * lanterns.size + j] = 0.0
        risks[j * lanterns.size + i] = 0.0
        learned++
        return true
    }

    companion object {
        // The creeper's middle in room coordinates: it stands on the room's center block (15,76,15), 1.7 tall (d9fc31 add at
        // (-24.5,76.0,-184.5) = rel (15.5,76,15.5)). For the logs only: no rule is read off this distance.
        private const val CREEPER_X = 15.5
        private const val CREEPER_Y = 76.85
        private const val CREEPER_Z = 15.5

        // Closest the beam between two lantern centers passes to the creeper's middle.
        fun creeperDistance(a: BlockPos, b: BlockPos): Double {
            val ax = a.x + 0.5; val ay = a.y + 0.5; val az = a.z + 0.5
            val dx = b.x - a.x.toDouble(); val dy = b.y - a.y.toDouble(); val dz = b.z - a.z.toDouble()
            val len = dx * dx + dy * dy + dz * dz
            val t = if (len == 0.0) 0.0 else (((CREEPER_X - ax) * dx + (CREEPER_Y - ay) * dy + (CREEPER_Z - az) * dz) / len).coerceIn(0.0, 1.0)
            val qx = ax + t * dx - CREEPER_X; val qy = ay + t * dy - CREEPER_Y; val qz = az + t * dz - CREEPER_Z
            return Math.sqrt(qx * qx + qy * qy + qz * qz)
        }

        // the column of a row's pWrong (beams_derive.py: x,y,z,x,y,z,keptBefore,revBefore,llKeptBefore,llRevBefore,keptAfter,revAfter,pWrong)
        const val RISK_COLUMN = 12

        // {"lanterns": [[x,y,z],...], "valid"/"wrong"/"maybe": [[x,y,z,x,y,z,...evidence, pWrong],...]}
        fun parse(lanterns: List<List<Number>>, valid: List<List<Number>>, wrong: List<List<Number>>, maybe: List<List<Number>> = emptyList()): BeamsData {
            fun pos(l: List<Number>, o: Int) = BlockPos(l[o].toInt(), l[o + 1].toInt(), l[o + 2].toInt())
            val risk = HashMap<Pair<BlockPos, BlockPos>, Double>()
            for (r in valid + maybe) if (r.size > RISK_COLUMN) risk[pos(r, 0) to pos(r, 3)] = r[RISK_COLUMN].toDouble()
            return BeamsData(lanterns.map { pos(it, 0) }, valid.map { pos(it, 0) to pos(it, 3) }, wrong.map { pos(it, 0) to pos(it, 3) },
                risk, maybe.map { pos(it, 0) to pos(it, 3) })
        }
    }
}

// Every selection the server may hold for us (lantern indexes, BeamsRules.NONE / UNLISTED / UNKNOWN), as of the hits it has
// told us about. A sound proven ours collapses it to the one selection that sound leaves; a hit of ours whose effect we could
// not see widens it; the blocker judges from every selection in it, so it never blocks on a guess. Hits still untold (in the
// air, or waiting for their sound) are added on top by BeamsRules.reach when a hit is judged.
internal class BeamsTracker {
    private val held = LinkedHashSet<Int>()
    val states: Set<Int> get() = held
    // why the set holds more than one selection (the last widening), for the logs and the debug HUD
    var reason = "none"
        private set
    // bumps on every change: the debug HUD's redraw key
    var version = 0L
        private set

    init {
        reset()
    }

    // one selection, and not "anything"
    val known get() = held.size == 1 && BeamsRules.UNKNOWN !in held

    // the selected lantern when known, else NONE
    val single: Int get() = if (known) held.first() else BeamsRules.NONE

    // A new dungeon: nothing selected.
    fun reset() {
        held.clear()
        held += BeamsRules.NONE
        reason = "none"
        version++
    }

    // A select/link of ours at lantern i (UNLISTED: outside the list): the selection after it, whatever came before. projected =
    // every selection we held possible when the sound came, untold hits included. Returns a description when that sound could
    // not come from any of them (our model of the server missed something), else null.
    fun own(kind: BeamsRules.Sound, i: Int, projected: Set<Int>, v: BeamsRules.View): String? {
        val explained = projected.any { BeamsRules.soundOf(it, i, v).let { s -> s == null || s == kind } }
        held.clear()
        held += if (kind == BeamsRules.Sound.SELECT) i else BeamsRules.NONE
        reason = "none"
        version++
        return if (explained) null else "held=$projected heard=$kind"
    }

    // Selections that became possible without a proof (a sound that may be ours, a hit of ours we could not hear).
    fun widen(extra: Collection<Int>, why: String) {
        if (held.addAll(extra)) {
            reason = why
            version++
        }
    }

    fun lose(why: String) = widen(listOf(BeamsRules.UNKNOWN), why)
}
