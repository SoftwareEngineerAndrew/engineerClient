package com.devgineerclient.splits

import com.engineerclient.dungeon.F7Boss.CORE_OPEN
import com.engineerclient.dungeon.F7Boss.GATE
import com.engineerclient.terminals.P3Progress
import com.engineerclient.dungeon.F7Boss.GOLDOR_START
import com.engineerclient.dungeon.F7Boss.MAXOR_START
import com.engineerclient.dungeon.F7Boss.NECRON_START
import com.engineerclient.dungeon.F7Boss.STORM_CRUSHED
import com.engineerclient.dungeon.F7Boss.STORM_DEAD
import com.engineerclient.dungeon.F7Boss.STORM_ENRAGED
import com.engineerclient.dungeon.F7Boss.STORM_LIGHTNING
import com.engineerclient.dungeon.F7Boss.STORM_START
import kotlin.math.hypot

// Every step is either the game's fixed script or the party's time, never a mix: a fixed step that runs long
// points at lag, and a controlled step's time over its floor is what the party lost.
class SubSplitTracker {

    // A null label ends a split and isn't shown.
    private class Step(val split: String, val label: String?, val id: String = "")

    private val steps = SEQUENCE
    private val starts = arrayOfNulls<Stamp>(SEQUENCE.size)
    private val sources = arrayOfNulls<String>(SEQUENCE.size)

    private var current = -1

    private var ticks = 0
    private var lightning: Stamp? = null

    // The gate and last completion arrive in either order; a section ends on the second.
    private var gateBlown = false
    private var gateWaiting = false

    var watchingCore = false
        private set

    fun reset() {
        java.util.Arrays.fill(starts, null)
        java.util.Arrays.fill(sources, null)
        current = -1; ticks = 0; lightning = null
        gateBlown = false; gateWaiting = false; watchingCore = false
    }

    fun counting(split: String): Boolean {
        for (i in steps.indices.reversed()) if (starts[i] != null) return steps[i].split == split && steps[i].label != null
        return false
    }

    fun forSplit(split: String): List<Split> {
        val out = mutableListOf<Split>()
        steps.forEachIndexed { i, step ->
            if (step.split != split || step.label == null) return@forEachIndexed
            val start = starts[i] ?: return@forEachIndexed
            val stop = (i + 1 until starts.size).firstNotNullOfOrNull { starts[it] }
            out += Split(step.label, start, stop)
        }
        return out
    }

    fun idsForSplit(split: String): List<String> =
        steps.indices.filter { steps[it].split == split && steps[it].label != null && starts[it] != null }.map { steps[it].id }

    // A step can end on a later step's moment when the moments between were never seen.
    fun endSources(split: String): List<String> {
        val out = mutableListOf<String>()
        steps.forEachIndexed { i, step ->
            if (step.split != split || step.label == null || starts[i] == null) return@forEachIndexed
            val next = (i + 1 until starts.size).firstOrNull { starts[it] != null }
            out += when {
                next == null -> "running"
                next != i + 1 && steps[i + 1].split == split -> (sources[next] ?: "?") + " - the steps between were never seen"
                else -> sources[next] ?: "?"
            }
        }
        return out
    }

    // The HUDs fall back to chat events until a split has steps.
    fun started(): Boolean = current >= 0

    // Storm leaves his spot a fixed 99 server ticks after his lightning line.
    fun onServerTick() {
        ticks++
        val from = lightning ?: return
        if (current == S_OPENING && ticks >= STORM_LEAVES) {
            lightning = null
            jumpTo(S_CRUSH1, from.plus(STORM_LEAVES), "$STORM_LEAVES server ticks after the lightning line - he wasn't seen leaving, so counted")
        }
    }

    // Maxor's beacon turning to bedrock is his death.
    fun onMaxorKilled(at: Stamp) {
        if (current in M_CRYSTALS until M_ANIMATION) jumpTo(M_ANIMATION, at, "his beacon turning to bedrock")
    }

    // Fallback when the beacon wasn't seen: he died 54 ticks earlier. Before the last step a wither going is just him leaving view.
    fun onMaxorDead(at: Stamp) {
        if (current == M_KILL) jumpTo(M_ANIMATION, maxOf(at.minus(MAXOR_DESPAWN), starts[M_KILL]!!), "his wither going, $MAXOR_DESPAWN ticks after the kill - the beacon wasn't seen")
    }

    // Crystals return 41 ticks after a laser hit, which shows a hit whose stun line an ability held back.
    // The fresh pair at his start comes before the laser line, so only counts from Lure on.
    fun onTopCrystal(at: Stamp) {
        val hit = at.minus(CRYSTALS_BACK)
        when (current) {
            M_LURE -> jumpTo(M_COOLDOWN, maxOf(hit, starts[current]!!), "crystals back on top, $CRYSTALS_BACK ticks after a silent hit")
            M_COOLDOWN -> if (hit.tick - starts[M_COOLDOWN]!!.tick >= MIN_HIT_GAP)
                jumpTo(M_KILL, maxOf(hit, starts[current]!!), "crystals back on top, $CRYSTALS_BACK ticks after a silent hit")
        }
    }

    fun onStormPosition(at: Stamp, x: Double, y: Double, z: Double) {
        when (current) {
            S_OPENING -> if (lightning != null && hypot(x - STORM_SPOT_X, z - STORM_SPOT_Z) > 0.5) {
                lightning = null
                jumpTo(S_CRUSH1, at, "Storm seen leaving his spot")
            }
            S_FLIGHT -> if (hypot(x - YELLOW_X, z - YELLOW_Z) <= YELLOW_REACHED) jumpTo(S_CRUSH2, at, "Storm seen reaching Yellow")
        }
    }

    // He leaves mid for his sidestep and is put back exactly; hops during the lock and a slow kill's second trip
    // belong to the lock and the kill.
    fun onNecronPosition(at: Stamp, fromMid: Double) {
        when (current) {
            N_INTRO -> if (fromMid > OFF_MID) jumpTo(N_TRIP1, at, "Necron seen leaving mid")
            N_TRIP1 -> if (fromMid < ON_MID) jumpTo(N_LOCK1, at, "Necron seen back at mid")
        }
    }

    // M7: the burst of TNT he dies in (3+ within 2 server ticks). F7 has no end animation since Hypixel's boss
    // update, so his fight runs to the run's end.
    fun onNecronDeath(at: Stamp) {
        if (current in N_INTRO until N_RELICS) jumpTo(N_RELICS, at, "his death's TNT burst")
    }

    fun onSectionDoor(at: Stamp, section: Int) {
        val step = T_S1 + section - 1
        if (current == step) jumpTo(step + 1, at, "S$section's door opening")
    }

    // P3 Sim S2-S4 starts: no Goldor line comes, so earlier sections are started back at their starts.
    fun startTerms(section: Int, starts: List<Stamp>) {
        reset()
        for (s in 1..section.coerceAtMost(4)) jumpTo(T_S1 + s - 1, starts[s - 1], "the sim's start")
    }

    fun onEveryoneInCore(at: Stamp, how: String) {
        if (!watchingCore) return
        watchingCore = false
        if (current == G_LEAPS) jumpTo(G_KILL, at, how)
    }

    fun onChat(msg: String, at: Stamp) {
        when {
            // The Watcher: any line of his starts the camp, as it starts the Blood split.
            msg.startsWith(WATCHER) && current < W_DIALOGUE -> { reset(); jumpTo(W_DIALOGUE, at, said(msg)) }
            msg == WATCHER_HANDLE -> if (current == W_DIALOGUE) jumpTo(W_CAMP, at, said(msg))
            msg == WATCHER_DONE -> if (current in W_DIALOGUE..W_CAMP) jumpTo(W_END, at, said(msg))

            // A jump rather than a step, so a missed moment earlier cannot leave the rest misaligned.
            msg == MAXOR_START -> jumpTo(M_CRYSTALS, at, said(msg))
            msg == STORM_START -> { lightning = null; jumpTo(S_OPENING, at, said(msg)) }
            msg == GOLDOR_START -> { gateBlown = false; gateWaiting = false; jumpTo(T_S1, at, said(msg)) }
            msg == CORE_OPEN -> if (current in T_S1..T_S4) { jumpTo(G_LEAPS, at, "\"$CORE_OPEN\""); watchingCore = true }
            msg in NECRON_START -> { watchingCore = false; jumpTo(N_INTRO, at, said(msg)) }
            SplitTracker.EXTRA_STATS.matches(msg) -> if (current in N_INTRO until N_END) jumpTo(N_END, at, "the run's end (EXTRA STATS)")
            // M7: every relic placed - Necron's split is over and the Dragons begin.
            msg == SplitTracker.RELICS_PLACED -> if (current in N_INTRO until N_END) jumpTo(N_END, at, said(msg))

            current < 0 -> return

            msg == LASER_CHARGING -> if (current == M_CRYSTALS) jumpTo(M_LURE, at, "\"$LASER_CHARGING\"")
            msg in MAXOR_STUN -> when (current) {
                M_CRYSTALS, M_LURE -> jumpTo(M_COOLDOWN, at, said(msg))
                // A held-back stun line after a silent hit is the same hit, not the next one.
                M_COOLDOWN -> if (at.tick - starts[M_COOLDOWN]!!.tick >= MIN_HIT_GAP) jumpTo(M_KILL, at, said(msg))
            }

            msg in STORM_LIGHTNING -> if (current == S_OPENING && lightning == null) { lightning = at; ticks = 0 }
            msg in STORM_CRUSHED -> when (current) {
                S_OPENING, S_CRUSH1 -> jumpTo(S_PIN, at, said(msg))
                S_CRUSH2 -> jumpTo(S_KILL, at, said(msg))
                // Crushed before he was seen within 2.4 blocks of Yellow (it happens occasionally): Crush is 0.
                S_FLIGHT -> { jumpTo(S_CRUSH2, at, said(msg) + ", before he was seen reaching Yellow"); jumpTo(S_KILL, at, said(msg)) }
            }
            msg == STORM_ENRAGED -> if (current == S_PIN) jumpTo(S_FLIGHT, at, "\"$STORM_ENRAGED\"")
            // Some deaths come with no second crush line: the death still ends whatever is running.
            msg == STORM_DEAD -> if (current in S_OPENING until S_ANIMATION) jumpTo(S_ANIMATION, at, said(msg))

            // His first ARGH! ends the lock on mid; a second (a slow kill) is part of the kill.
            msg == NECRON_ARGH -> if (current in N_INTRO..N_LOCK1) jumpTo(N_KILL, at, said(msg))

            msg == GATE -> if (current in T_S1..T_S3) {
                if (gateWaiting) jumpTo(current + 1, at, "the gate destroyed, after the last completion") else gateBlown = true
            }
            else -> {
                if (current !in T_S1..T_S4) return
                val t = P3Progress.parse(msg)?.takeIf { it.last } ?: return
                val done = "the last completion (${t.total}/${t.total})"
                when {
                    current == T_S4 -> { jumpTo(G_LEAPS, at, "$done - no gate after S4"); watchingCore = true }
                    gateBlown -> jumpTo(current + 1, at, "$done, after the gate")
                    else -> gateWaiting = true
                }
            }
        }
    }

    private fun said(msg: String) = "\"" + msg.substringAfter(": ").let { if (it.length > 32) it.take(30) + "..." else it } + "\""

    private fun jumpTo(step: Int, at: Stamp, source: String) {
        ticks = 0
        gateBlown = false
        gateWaiting = false
        current = step
        starts[step] = at
        sources[step] = source
    }

    private fun Stamp.plus(n: Int) = Stamp(realMs + n * 50L, tick + n)
    private fun Stamp.minus(n: Int) = Stamp(realMs - n * 50L, tick - n)
    private fun maxOf(a: Stamp, b: Stamp) = if (a.tick >= b.tick) a else b

    private companion object {
        const val WATCHER = "[BOSS] The Watcher: "
        const val WATCHER_HANDLE = "[BOSS] The Watcher: Let's see how you can handle this."
        const val WATCHER_DONE = "[BOSS] The Watcher: You have proven yourself. You may pass."
        const val LASER_CHARGING = "The Energy Laser is charging up!"
        const val NECRON_ARGH = "[BOSS] Necron: ARGH!"

        val MAXOR_STUN = setOf("[BOSS] Maxor: YOU TRICKED ME!", "[BOSS] Maxor: THAT BEAM! IT HURTS! IT HURTS!!")

        // Crystals come back 41-42 ticks after a hit; his wither goes 51-55 ticks after the kill since the Oct 2026 boss update.
        const val CRYSTALS_BACK = 41
        const val MAXOR_DESPAWN = 54
        // No 10 s cooldown since the boss update: hits are at least ~81 ticks apart, and a held-back stun line trails
        // its hit by up to ~41, so closer than 60 is the same hit.
        const val MIN_HIT_GAP = 60

        // Storm parks at (102.375, 183, 52.375) and leaves 99 ticks after his lightning line (98-102 seen).
        const val STORM_LEAVES = 99
        const val STORM_SPOT_X = 102.375
        const val STORM_SPOT_Z = 52.375
        // He switches from flight to chasing ~2.4 blocks from Yellow's point (46, 65).
        const val YELLOW_X = 46.0
        const val YELLOW_Z = 65.0
        const val YELLOW_REACHED = 2.4

        // Leaving mid is a scripted sidestep; coming back is a teleport to exactly mid.
        const val OFF_MID = 0.5
        const val ON_MID = 0.05

        const val W_DIALOGUE = 0; const val W_CAMP = 1; const val W_END = 2
        const val M_CRYSTALS = 3; const val M_LURE = 4; const val M_COOLDOWN = 5; const val M_KILL = 6; const val M_ANIMATION = 7
        const val S_OPENING = 8; const val S_CRUSH1 = 9; const val S_PIN = 10; const val S_FLIGHT = 11
        const val S_CRUSH2 = 12; const val S_KILL = 13; const val S_ANIMATION = 14
        const val T_S1 = 15; const val T_S4 = 18; const val T_S3 = 17
        const val G_LEAPS = 19; const val G_KILL = 20
        const val N_INTRO = 21; const val N_TRIP1 = 22; const val N_LOCK1 = 23; const val N_KILL = 24; const val N_RELICS = 25; const val N_END = 26

        // Fixed steps (the game's script): Dialogue, Animation, Opening, Flight, Intro, Lock; the rest are the party's.
        // Storm repeats a name on purpose: the second crush tells you whether the first was slow.
        // Necron since the Oct 2026 update: sidestep off mid at 81-84 ticks, ARGH! at 269-273 however late he was back.
        val SEQUENCE: List<Step> = listOf(
            Step(SplitTracker.BLOOD, "&7Dialogue", "watcher.dialogue"), Step(SplitTracker.BLOOD, "&cCamp", "watcher.fight"), Step(SplitTracker.BLOOD, null),

            Step(SplitTracker.MAXOR, "&dCrystals", "maxor.crystals"), Step(SplitTracker.MAXOR, "&6Lure", "maxor.lure"), Step(SplitTracker.MAXOR, "&5Cooldown", "maxor.cooldown"),
            Step(SplitTracker.MAXOR, "&cKill", "maxor.kill"), Step(SplitTracker.MAXOR, "&dAnimation", "maxor.animation"),

            Step(SplitTracker.STORM, "&aOpening", "storm.opening"), Step(SplitTracker.STORM, "&6Crush", "storm.crush1"),
            Step(SplitTracker.STORM, "&cPin", "storm.pin"), Step(SplitTracker.STORM, "&bFlight", "storm.flight"),
            Step(SplitTracker.STORM, "&6Crush", "storm.crush2"), Step(SplitTracker.STORM, "&cKill", "storm.kill"),
            Step(SplitTracker.STORM, "&aAnimation", "storm.animation"),

            Step(SplitTracker.TERMS, "&6S1", "terms.s1"), Step(SplitTracker.TERMS, "&6S2", "terms.s2"),
            Step(SplitTracker.TERMS, "&6S3", "terms.s3"), Step(SplitTracker.TERMS, "&6S4", "terms.s4"),

            Step(SplitTracker.GOLDOR, "&5Leaps", "goldor.leaps"), Step(SplitTracker.GOLDOR, "&cKill", "goldor.kill"),

            Step(SplitTracker.NECRON, "&dIntro", "necron.intro"), Step(SplitTracker.NECRON, "&cTrip", "necron.trip1"),
            Step(SplitTracker.NECRON, "&aLock", "necron.lock1"), Step(SplitTracker.NECRON, "&cKill", "necron.kill"),
            Step(SplitTracker.NECRON, "&3Relics", "necron.relics"),
            Step(SplitTracker.NECRON, null),
        )
    }
}
