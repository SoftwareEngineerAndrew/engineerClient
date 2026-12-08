package com.engineerclient.splits

import com.engineerclient.dungeon.F7Boss.CORE_OPEN
import com.engineerclient.dungeon.F7Boss.GATE
import com.engineerclient.dungeon.F7Boss.GOLDOR_DEAD
import com.engineerclient.dungeon.F7Boss.GOLDOR_START
import com.engineerclient.dungeon.F7Boss.MAXOR_START
import com.engineerclient.dungeon.F7Boss.NECRON_START
import com.engineerclient.dungeon.F7Boss.RUN_END
import com.engineerclient.dungeon.F7Boss.STORM_CRUSHED
import com.engineerclient.dungeon.F7Boss.STORM_DEAD
import com.engineerclient.dungeon.F7Boss.STORM_ENRAGED
import com.engineerclient.dungeon.F7Boss.STORM_LIGHTNING
import com.engineerclient.dungeon.F7Boss.STORM_START
import com.engineerclient.terminals.P3Progress
import kotlin.math.hypot

class SubSplitTracker(private val trackSources: Boolean = false, private val detailedBlood: Boolean = true) {
    private class Step(val split: String, val label: String?, val id: String = "")
    private val steps = if (detailedBlood) SEQUENCE else DEV_BLOOD + SEQUENCE.subList(5, SEQUENCE.size)
    private val sh = if (detailedBlood) 0 else 2
    private val wCamp = if (detailedBlood) 2 else 1; private val wEnd = if (detailedBlood) 4 else 2
    private val starts = arrayOfNulls<Stamp>(steps.size); private val sources = if (trackSources) arrayOfNulls<String>(steps.size) else null
    private var current = -1; private var ticks = 0; private var lightning: Stamp? = null; private var bloodMobs = 0; private var gateBlown = false; private var gateWaiting = false
    var watchingCore = false; private set
    val s4Start: Stamp? get() = starts[20 - sh]

    fun reset() { starts.fill(null); sources?.fill(null); current = -1; ticks = 0; lightning = null; bloodMobs = 0; gateBlown = false; gateWaiting = false; watchingCore = false }
    fun counting(split: String): Boolean { for (i in steps.indices.reversed()) if (starts[i] != null) return steps[i].split == split && steps[i].label != null; return false }
    fun forSplit(split: String) = steps.indices.mapNotNull { i -> steps[i].takeIf { it.split == split && it.label != null }?.let { s -> starts[i]?.let { Split(s.label!!, it, (i + 1 until starts.size).firstNotNullOfOrNull { k -> starts[k] }) } } }
    fun idsForSplit(split: String) = steps.indices.filter { steps[it].split == split && steps[it].label != null && starts[it] != null }.map { steps[it].id }
    fun endSources(split: String) = steps.indices.mapNotNull { i ->
        val s = steps[i]; if (s.split != split || s.label == null || starts[i] == null) return@mapNotNull null
        val next = (i + 1 until starts.size).firstOrNull { starts[it] != null }
        when { next == null -> "running"; next != i + 1 && steps[i + 1].split == split -> (sources?.get(next) ?: "?") + " - the steps between were never seen"; else -> sources?.get(next) ?: "?" }
    }

    fun onServerTick() { ticks++; val from = lightning ?: return; if (current == 10 - sh && ticks >= 99) { lightning = null; jumpTo(11 - sh, Stamp(from.realMs + 4950L, from.tick + 99), src { "99 server ticks after the lightning line - he wasn't seen leaving, so counted" }) } }
    fun onWatcherMoved(at: Stamp) { if (detailedBlood && current == 1) jumpTo(wCamp, at) }
    fun onBloodMobSpawn(at: Stamp) { if (detailedBlood && current in 0..wCamp && ++bloodMobs >= 19) jumpTo(3, at) }
    fun onMaxorKilled(at: Stamp) { if (current in (5 - sh) until (9 - sh)) jumpTo(9 - sh, at, src { "his beacon turning to bedrock" }) }
    fun onMaxorDead(at: Stamp) { val k = 8 - sh; if (current == k) jumpTo(9 - sh, maxOf(at.minus(54), starts[k]!!), src { "his wither going, 54 ticks after the kill - the beacon wasn't seen" }) }
    fun onTopCrystal(at: Stamp) {
        val hit = at.minus(41); val cd = 7 - sh; val s = src { "crystals back on top, 41 ticks after a silent hit" }
        when (current) { 6 - sh -> jumpTo(cd, maxOf(hit, starts[current]!!), s); cd -> if (hit.tick - starts[cd]!!.tick >= 60) jumpTo(8 - sh, maxOf(hit, starts[current]!!), s) }
    }
    fun onStormPosition(at: Stamp, x: Double, y: Double, z: Double) {
        when (current) {
            10 - sh -> if (lightning != null && hypot(x - 102.375, z - 52.375) > 0.5) { lightning = null; jumpTo(11 - sh, at, src { "Storm seen leaving his spot" }) }
            13 - sh -> if (hypot(x - 46.0, z - 65.0) <= 2.4) jumpTo(14 - sh, at, src { "Storm seen reaching Yellow" })
        }
    }
    fun onNecronPosition(at: Stamp, fromMid: Double) {
        when (current) { 23 - sh -> if (fromMid > 0.5) jumpTo(24 - sh, at, src { "Necron seen leaving mid" }); 24 - sh -> if (fromMid < 0.05) jumpTo(25 - sh, at, src { "Necron seen back at mid" }) }
    }
    fun onNecronDeath(at: Stamp) { if (current in (23 - sh) until (27 - sh)) jumpTo(27 - sh, at, src { "his death's TNT burst" }) }
    fun onSectionDoor(at: Stamp, section: Int) { val step = 17 - sh + section - 1; if (current == step) jumpTo(step + 1, at, src { "S$section's door opening" }) }
    fun startTerms(section: Int, starts: List<Stamp>) { reset(); for (s in 1..section.coerceAtMost(4)) jumpTo(17 - sh + s - 1, starts[s - 1], src { "the sim's start" }) }
    fun onEveryoneInCore(at: Stamp, how: String = "") { if (watchingCore) { watchingCore = false; if (current == 21 - sh) jumpTo(22 - sh, at, if (trackSources) how else null) } }

    fun onChat(msg: String, at: Stamp) {
        val s1 = 17 - sh; val s3 = 19 - sh; val s4 = 20 - sh
        when {
            msg.startsWith("[BOSS] The Watcher: ") && current < 0 -> { reset(); jumpTo(0, at, src { said(msg) }) }
            msg == WATCHER_HANDLE -> if (current == 0) jumpTo(if (detailedBlood) 1 else wCamp, at, src { said(msg) })
            msg == WATCHER_DONE -> if (current in 0 until wEnd) jumpTo(wEnd, at, src { said(msg) })
            msg == MAXOR_START -> jumpTo(5 - sh, at, src { said(msg) })
            msg == STORM_START -> { lightning = null; jumpTo(10 - sh, at, src { said(msg) }) }
            msg == GOLDOR_START -> { gateBlown = false; gateWaiting = false; jumpTo(s1, at, src { said(msg) }) }
            msg == CORE_OPEN -> if (current in s1..s4) { jumpTo(21 - sh, at, src { "\"$CORE_OPEN\"" }); watchingCore = true }
            msg in NECRON_START -> { watchingCore = false; jumpTo(23 - sh, at, src { said(msg) }) }
            SplitTracker.EXTRA_STATS.matches(msg) -> if (current in (23 - sh) until (28 - sh)) jumpTo(28 - sh, at, src { "the run's end (EXTRA STATS)" })
            msg == SplitTracker.RELICS_PLACED -> if (current in (23 - sh) until (28 - sh)) jumpTo(28 - sh, at, src { said(msg) })
            current < 0 -> return
            msg == "The Energy Laser is charging up!" -> if (current == 5 - sh) jumpTo(6 - sh, at, src { "\"$msg\"" })
            msg in MAXOR_STUN -> when (current) { 5 - sh, 6 - sh -> jumpTo(7 - sh, at, src { said(msg) }); 7 - sh -> if (at.tick - starts[7 - sh]!!.tick >= 60) jumpTo(8 - sh, at, src { said(msg) }) }
            msg in STORM_LIGHTNING -> if (current == 10 - sh && lightning == null) { lightning = at; ticks = 0 }
            msg in STORM_CRUSHED -> when (current) {
                10 - sh, 11 - sh -> jumpTo(12 - sh, at, src { said(msg) }); 14 - sh -> jumpTo(15 - sh, at, src { said(msg) })
                13 - sh -> { jumpTo(14 - sh, at, src { said(msg) + ", before he was seen reaching Yellow" }); jumpTo(15 - sh, at, src { said(msg) }) }
            }
            msg == STORM_ENRAGED -> if (current == 12 - sh) jumpTo(13 - sh, at, src { "\"$STORM_ENRAGED\"" })
            msg == STORM_DEAD -> if (current in (10 - sh) until (16 - sh)) jumpTo(16 - sh, at, src { said(msg) })
            msg == "[BOSS] Necron: ARGH!" -> if (current in (23 - sh)..(25 - sh)) jumpTo(26 - sh, at, src { said(msg) })
            msg == GATE -> if (current in s1..s3) { if (gateWaiting) jumpTo(current + 1, at, src { "the gate destroyed, after the last completion" }) else gateBlown = true }
            else -> {
                if (current !in s1..s4) return
                val t = P3Progress.parse(msg)?.takeIf { it.last } ?: return; val done = src { "the last completion (${t.total}/${t.total})" }
                when { current == s4 -> { jumpTo(21 - sh, at, src { "$done - no gate after S4" }); watchingCore = true }; gateBlown -> jumpTo(current + 1, at, src { "$done, after the gate" }); else -> gateWaiting = true }
            }
        }
    }

    private inline fun src(f: () -> String) = if (trackSources) f() else null
    private fun said(msg: String) = "\"${msg.substringAfter(": ").let { if (it.length > 32) it.take(30) + "..." else it }}\""
    private fun jumpTo(step: Int, at: Stamp, source: String? = null) { ticks = 0; gateBlown = false; gateWaiting = false; current = step; starts[step] = at; if (sources != null) sources[step] = source }
    private fun Stamp.minus(n: Int) = Stamp(realMs - n * 50L, tick - n)
    private fun maxOf(a: Stamp, b: Stamp) = if (a.tick >= b.tick) a else b

    private companion object {
        const val WATCHER_HANDLE = "[BOSS] The Watcher: Let's see how you can handle this."
        const val WATCHER_DONE = "[BOSS] The Watcher: You have proven yourself. You may pass."
        val MAXOR_STUN = setOf("[BOSS] Maxor: YOU TRICKED ME!", "[BOSS] Maxor: THAT BEAM! IT HURTS! IT HURTS!!")
        val DEV_BLOOD = listOf(Step(SplitTracker.BLOOD, "&7Dialogue", "watcher.dialogue"), Step(SplitTracker.BLOOD, "&cCamp", "watcher.fight"), Step(SplitTracker.BLOOD, null))
        val SEQUENCE = listOf(
            Step(SplitTracker.BLOOD, "&7Dialogue", "watcher.dialogue"), Step(SplitTracker.BLOOD, "&5Wait", "watcher.wait"), Step(SplitTracker.BLOOD, "&cCamp", "watcher.camp"), Step(SplitTracker.BLOOD, "&aClear", "watcher.clear"), Step(SplitTracker.BLOOD, null),
            Step(SplitTracker.MAXOR, "&dCrystals", "maxor.crystals"), Step(SplitTracker.MAXOR, "&6Lure", "maxor.lure"), Step(SplitTracker.MAXOR, "&5Cooldown", "maxor.cooldown"), Step(SplitTracker.MAXOR, "&cKill", "maxor.kill"), Step(SplitTracker.MAXOR, "&dAnimation", "maxor.animation"),
            Step(SplitTracker.STORM, "&aOpening", "storm.opening"), Step(SplitTracker.STORM, "&6Crush", "storm.crush1"), Step(SplitTracker.STORM, "&cPin", "storm.pin"), Step(SplitTracker.STORM, "&bFlight", "storm.flight"), Step(SplitTracker.STORM, "&6Crush", "storm.crush2"), Step(SplitTracker.STORM, "&cKill", "storm.kill"), Step(SplitTracker.STORM, "&aAnimation", "storm.animation"),
            Step(SplitTracker.TERMS, "&6S1", "terms.s1"), Step(SplitTracker.TERMS, "&6S2", "terms.s2"), Step(SplitTracker.TERMS, "&6S3", "terms.s3"), Step(SplitTracker.TERMS, "&6S4", "terms.s4"),
            Step(SplitTracker.GOLDOR, "&5Leaps", "goldor.leaps"), Step(SplitTracker.GOLDOR, "&cKill", "goldor.kill"),
            Step(SplitTracker.NECRON, "&dIntro", "necron.intro"), Step(SplitTracker.NECRON, "&cTrip", "necron.trip1"), Step(SplitTracker.NECRON, "&aLock", "necron.lock1"), Step(SplitTracker.NECRON, "&cKill", "necron.kill"), Step(SplitTracker.NECRON, "&3Relics", "necron.relics"), Step(SplitTracker.NECRON, null),
        )
    }
}
