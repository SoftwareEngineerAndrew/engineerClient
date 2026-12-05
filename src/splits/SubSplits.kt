package com.engineerclient.splits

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

// Boss sub-splits, both clocks: Watcher camp, Maxor, Storm, 4 terminal sections, Goldor, Necron (+M7 relics). Pure; module feeds world.
// Each step = game script (fixed) or party time, never mixed -> long fixed step = lag/missed tick; controlled step over floor =
// party loss. Step runs until next starts. Triggers: chat (most); section door barriers -> air (or last completion + "The gate
// has been destroyed!"); Maxor beacon -> bedrock, placed crystals vanish (+42t, silent hits); Storm leaves spot / reaches Yellow;
// Necron leaves/returns mid, TNT death burst; Watcher move; camp's last mob; Storm leaves 99 server ticks after lightning line.
class SubSplitTracker {

    // id -> colour bands + best (SubSplitGrades). label null = ends split, hidden.
    private class Step(val split: String, val label: String?, val id: String = "")

    private val steps = SEQUENCE
    private val starts = arrayOfNulls<Stamp>(SEQUENCE.size)

    private var current = -1

    private var ticks = 0
    private var lightning: Stamp? = null

    // 19th = last.
    private var bloodMobs = 0

    // Gate + last completion arrive in either order; section ends on second.
    private var gateBlown = false
    private var gateWaiting = false

    var watchingCore = false
        private set

    val s4Start: Stamp? get() = starts[T_S4]

    fun reset() {
        java.util.Arrays.fill(starts, null)
        current = -1; ticks = 0; lightning = null; bloodMobs = 0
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

    // ADM server tick; Storm leaves spot fixed 99 after lightning line.
    fun onServerTick() {
        ticks++
        val from = lightning ?: return
        if (current == S_OPENING && ticks >= STORM_LEAVES) {
            lightning = null
            jumpTo(S_CRUSH1, from.plus(STORM_LEAVES))
        }
    }

    fun onWatcherMoved(at: Stamp) {
        if (current == W_WAIT) jumpTo(W_CAMP, at)
    }

    fun onBloodMobSpawn(at: Stamp) {
        if (current !in W_DIALOGUE..W_CAMP) return
        if (++bloodMobs >= BLOOD_MOBS) jumpTo(W_CLEAR, at)
    }

    fun onMaxorKilled(at: Stamp) {
        if (current in M_CRYSTALS until M_ANIMATION) jumpTo(M_ANIMATION, at)
    }

    // Maxor wither gone nearby = died 54t earlier. Only if beacon unseen; before last step = just left view.
    fun onMaxorDead(at: Stamp) {
        if (current == M_KILL) jumpTo(M_ANIMATION, maxOf(at.minus(MAXOR_DESPAWN), starts[M_KILL]!!))
    }

    // Top crystals return 41t after laser hit -> detects hit whose stun line an ability suppressed. Placed ones vanishing +42 fails
    // for hit 2 (kill takes them first). Initial fresh pair precedes laser line -> counted only from Lure.
    fun onTopCrystal(at: Stamp) {
        val hit = at.minus(CRYSTALS_BACK)
        when (current) {
            M_LURE -> jumpTo(M_COOLDOWN, maxOf(hit, starts[current]!!))
            M_COOLDOWN -> if (hit.tick - starts[M_COOLDOWN]!!.tick >= MIN_HIT_GAP)
                jumpTo(M_KILL, maxOf(hit, starts[current]!!))
        }
    }

    fun onStormPosition(at: Stamp, x: Double, y: Double, z: Double) {
        when (current) {
            S_OPENING -> if (lightning != null && hypot(x - STORM_SPOT_X, z - STORM_SPOT_Z) > 0.5) {
                lightning = null
                jumpTo(S_CRUSH1, at)
            }
            S_FLIGHT -> if (hypot(x - YELLOW_X, z - YELLOW_Z) <= YELLOW_REACHED) jumpTo(S_CRUSH2, at)
        }
    }

    // Necron dist from mid (server). Put back exactly after sidestep; lock hops (off 235-244t in, back +3-18) and slow kill's
    // 2nd trip belong to lock/kill.
    fun onNecronPosition(at: Stamp, fromMid: Double) {
        when (current) {
            N_INTRO -> if (fromMid > OFF_MID) jumpTo(N_TRIP1, at)
            N_TRIP1 -> if (fromMid < ON_MID) jumpTo(N_LOCK1, at)
        }
    }

    // M7: TNT burst death (3+ in 2 server ticks), then relics until Wither King's first line. F7: fight runs to EXTRA STATS (no end animation since boss update).
    fun onNecronDeath(at: Stamp) {
        if (current in N_INTRO until N_RELICS) jumpTo(N_RELICS, at)
    }

    fun onSectionDoor(at: Stamp, section: Int) {
        val step = T_S1 + section - 1
        if (current == step) jumpTo(step + 1, at)
    }

    // P3 Sim S2-S4 start: no Goldor line -> sections 1..section started back at starts.
    fun startTerms(section: Int, starts: List<Stamp>) {
        reset()
        for (s in 1..section.coerceAtMost(4)) jumpTo(T_S1 + s - 1, starts[s - 1])
    }

    fun onEveryoneInCore(at: Stamp) {
        if (!watchingCore) return
        watchingCore = false
        if (current == G_LEAPS) jumpTo(G_KILL, at)
    }

    fun onChat(msg: String, at: Stamp) {
        when {
            // Any Watcher line starts camp (as Blood split).
            msg.startsWith(WATCHER) && current < W_DIALOGUE -> { reset(); jumpTo(W_DIALOGUE, at) }
            msg == WATCHER_HANDLE -> if (current == W_DIALOGUE) jumpTo(W_WAIT, at)
            msg == WATCHER_DONE -> if (current in W_DIALOGUE..W_CLEAR) jumpTo(W_END, at)

            // Jump, not step: missed earlier moment can't misalign rest.
            msg == MAXOR_START -> jumpTo(M_CRYSTALS, at)
            msg == STORM_START -> { lightning = null; jumpTo(S_OPENING, at) }
            msg == GOLDOR_START -> { gateBlown = false; gateWaiting = false; jumpTo(T_S1, at) }
            msg == CORE_OPEN -> if (current in T_S1..T_S4) { jumpTo(G_LEAPS, at); watchingCore = true }
            msg in NECRON_START -> { watchingCore = false; jumpTo(N_INTRO, at) }
            SplitTracker.EXTRA_STATS.matches(msg) -> if (current in N_INTRO until N_END) jumpTo(N_END, at)
            // M7 all relics placed: Necron over, Dragons begin.
            msg == SplitTracker.RELICS_PLACED -> if (current in N_INTRO until N_END) jumpTo(N_END, at)

            current < 0 -> return

            msg == LASER_CHARGING -> if (current == M_CRYSTALS) jumpTo(M_LURE, at)
            msg in MAXOR_STUN -> when (current) {
                M_CRYSTALS, M_LURE -> jumpTo(M_COOLDOWN, at)
                // Late stun line after silent hit = same hit.
                M_COOLDOWN -> if (at.tick - starts[M_COOLDOWN]!!.tick >= MIN_HIT_GAP) jumpTo(M_KILL, at)
            }

            // Storm: lightning arms leave count; crushes, pin end, death.
            msg in STORM_LIGHTNING -> if (current == S_OPENING && lightning == null) { lightning = at; ticks = 0 }
            msg in STORM_CRUSHED -> when (current) {
                S_OPENING, S_CRUSH1 -> jumpTo(S_PIN, at)
                S_CRUSH2 -> jumpTo(S_KILL, at)
                // Crushed before seen within 2.4 of Yellow (happens): Crush = 0.
                S_FLIGHT -> { jumpTo(S_CRUSH2, at); jumpTo(S_KILL, at) }
            }
            msg == STORM_ENRAGED -> if (current == S_PIN) jumpTo(S_FLIGHT, at)
            // Some deaths lack 2nd crush line: death ends whatever runs.
            msg == STORM_DEAD -> if (current in S_OPENING until S_ANIMATION) jumpTo(S_ANIMATION, at)

            // Necron: first ARGH! ends lock; second (slow kill) is part of kill.
            msg == NECRON_ARGH -> if (current in N_INTRO..N_LOCK1) jumpTo(N_KILL, at)

            msg == GATE -> if (current in T_S1..T_S3) {
                if (gateWaiting) jumpTo(current + 1, at) else gateBlown = true
            }
            else -> {
                if (current !in T_S1..T_S4) return
                if (P3Progress.parse(msg)?.last != true) return
                when {
                    current == T_S4 -> { jumpTo(G_LEAPS, at); watchingCore = true }
                    gateBlown -> jumpTo(current + 1, at)
                    else -> gateWaiting = true
                }
            }
        }
    }

    private fun jumpTo(step: Int, at: Stamp) {
        ticks = 0
        gateBlown = false
        gateWaiting = false
        current = step
        starts[step] = at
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

        // Camp always 19: 17 regulars, Giant, 1 mini-boss.
        const val BLOOD_MOBS = 19

        // Top crystals back 41-42t after hit (less vs a held-back stun line). Wither despawns 51-55t after kill (bedrock).
        const val CRYSTALS_BACK = 41
        const val MAXOR_DESPAWN = 54
        // No hit cooldown; hit 2 waits on crystals (back +41, placed, laser +27) -> hits >= 81t apart. Held-back stun line trails
        // hit by <= ~41 -> < 60 = same hit.
        const val MIN_HIT_GAP = 60

        // Parks at (102.375, 183, 52.375), leaves 99t after lightning line (98-102 most recorded runs).
        const val STORM_LEAVES = 99
        const val STORM_SPOT_X = 102.375
        const val STORM_SPOT_Z = 52.375
        // Flight -> chase ~2.4 blocks from Yellow (46, 65).
        const val YELLOW_X = 46.0
        const val YELLOW_Z = 65.0
        const val YELLOW_REACHED = 2.4

        // Leaving mid = scripted sidestep; return = teleport to exact mid.
        const val OFF_MID = 0.5
        const val ON_MID = 0.05

        // SEQUENCE indices.
        const val W_DIALOGUE = 0; const val W_WAIT = 1; const val W_CAMP = 2; const val W_CLEAR = 3; const val W_END = 4
        const val M_CRYSTALS = 5; const val M_LURE = 6; const val M_COOLDOWN = 7; const val M_KILL = 8; const val M_ANIMATION = 9
        const val S_OPENING = 10; const val S_CRUSH1 = 11; const val S_PIN = 12; const val S_FLIGHT = 13
        const val S_CRUSH2 = 14; const val S_KILL = 15; const val S_ANIMATION = 16
        const val T_S1 = 17; const val T_S4 = 20; const val T_S3 = 19
        const val G_LEAPS = 21; const val G_KILL = 22
        const val N_INTRO = 23; const val N_TRIP1 = 24; const val N_LOCK1 = 25; const val N_KILL = 26; const val N_RELICS = 27; const val N_END = 28

        // Fixed (script): Dialogue, Wait, Animation, Opening, Flight, Intro, Lock; rest party-controlled. Storm repeats a name on
        // purpose: crush 2 shows whether crush 1 was slow. Necron: intro to sidestep off mid (81-84t), trip until back, lock until
        // ARGH! (always 269-273t in), kill -> run end (F7, no end animation since Oct 2026) or TNT burst (M7); M7 relics -> Wither King.
        val SEQUENCE: List<Step> = listOf(
            Step(SplitTracker.BLOOD, "&7Dialogue", "watcher.dialogue"), Step(SplitTracker.BLOOD, "&5Wait", "watcher.wait"), Step(SplitTracker.BLOOD, "&cCamp", "watcher.camp"),
            Step(SplitTracker.BLOOD, "&aClear", "watcher.clear"), Step(SplitTracker.BLOOD, null),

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
