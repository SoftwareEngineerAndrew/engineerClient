package com.engineerclient.hud

import com.engineerclient.splits.SplitTracker
import com.google.gson.JsonArray
import com.google.gson.JsonElement

enum class HudPhase(val label: String) {
    Clear("Clear"), Blood("Blood"), Maxor("Maxor"), Storm("Storm"),
    S1("P3 S1"), S2("S2"), S3("S3"), S4("S4"),
    Goldor("Goldor"), Necron("Necron"), Dragons("Dragons"), Other("Other bosses");

    val bit = 1 shl ordinal
}

object HudPhaseRules {
    const val ALWAYS = 0
    val CLEAR = HudPhase.Clear.bit or HudPhase.Blood.bit
    val P3 = HudPhase.S1.bit or HudPhase.S2.bit or HudPhase.S3.bit or HudPhase.S4.bit
    private val F7_BOSS = HudPhase.Maxor.bit or HudPhase.Storm.bit or P3 or HudPhase.Goldor.bit or HudPhase.Necron.bit
    val BOSS = F7_BOSS or HudPhase.Dragons.bit or HudPhase.Other.bit
    val PRESETS = listOf("Always" to ALWAYS, "Clear" to CLEAR, "Boss" to BOSS, "P3" to P3)

    private val SECTIONS = intArrayOf(HudPhase.S1.bit, HudPhase.S2.bit, HudPhase.S3.bit, HudPhase.S4.bit)

    fun possible(split: String?, section: Int?, inDungeon: Boolean, inBoss: Boolean, f7: Boolean, m7: Boolean, sim: Boolean): Int = when {
        !inDungeon && !sim -> 0
        split == SplitTracker.GOLDOR -> HudPhase.Goldor.bit
        split == SplitTracker.NECRON -> HudPhase.Necron.bit
        split == SplitTracker.DRAGONS -> HudPhase.Dragons.bit
        // section count restarts at 1 after rejoin -> exact only if Goldor's line seen here
        section != null && section in 1..4 -> if (sim || split == SplitTracker.TERMS) SECTIONS[section - 1] else P3
        split == SplitTracker.TERMS -> P3
        split == SplitTracker.MAXOR -> HudPhase.Maxor.bit
        split == SplitTracker.STORM -> HudPhase.Storm.bit
        inBoss && f7 -> if (m7) F7_BOSS or HudPhase.Dragons.bit else F7_BOSS
        inBoss -> HudPhase.Other.bit
        split == SplitTracker.BLOOD || split == SplitTracker.PORTAL -> HudPhase.Blood.bit
        else -> HudPhase.Clear.bit
    }

    // show only if rule covers every possible phase -> rejoin never shows S2-only HUD in S3
    fun shows(rule: Int, possible: Int): Boolean = possible != 0 && rule and possible == possible

    // rule shows only within limit -> "Only In Clear"/"Only In Boss" settings read on
    fun within(rule: Int, limit: Int): Boolean = rule != ALWAYS && rule and limit.inv() == 0

    inline fun visible(rule: Int, possible: () -> Int): Boolean = rule == ALWAYS || shows(rule, possible())

    const val ALWAYS_PATH = 0
    const val SHOWN = 1
    const val HIDDEN = 2

    // for HUD cache: Always HUDs take old path, never read phase
    fun gate(rule: Int, possible: Int): Int = when {
        rule == ALWAYS -> ALWAYS_PATH
        shows(rule, possible) -> SHOWN
        else -> HIDDEN
    }

    fun write(rule: Int): JsonArray? {
        if (rule == ALWAYS) return null
        return JsonArray().apply { for (p in HudPhase.entries) if (rule and p.bit != 0) add(p.name) }
    }

    fun read(e: JsonElement?): Int {
        if (e !is JsonArray) return ALWAYS
        var rule = ALWAYS
        for (v in e) {
            val name = if (v.isJsonPrimitive && v.asJsonPrimitive.isString) v.asString else continue
            HudPhase.entries.firstOrNull { it.name == name }?.let { rule = rule or it.bit }
        }
        return rule
    }
}
