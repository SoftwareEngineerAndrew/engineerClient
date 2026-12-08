package com.devgineerclient.splits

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
import com.engineerclient.splits.SplitFormat
import com.engineerclient.splits.SplitTracker
import com.engineerclient.splits.Stamp
import com.engineerclient.terminals.P3Progress
import java.util.Locale

class SplitDetail {
    data class Entry(val label: String, val at: Stamp, val who: String = "", val step: Boolean = false, val note: String = "")
    private val entries = linkedMapOf<String, MutableList<Entry>>()
    fun reset() = entries.clear()
    fun add(split: String, at: Stamp, label: String, who: String = "", step: Boolean = false, note: String = "") = add(split, Entry(label, at, who, step, note))
    fun add(split: String, e: Entry) { entries.getOrPut(split) { mutableListOf() } += e }
    fun replace(split: String, old: Entry, new: Entry) { entries[split]?.let { l -> l.indexOfFirst { it === old }.takeIf { it >= 0 }?.let { l[it] = new } } }
    fun lines(split: String) = entries[split].orEmpty()
}

class BossDetail(private val detail: SplitDetail) {
    private val pickedAt = HashMap<String, Stamp>(); private var necronHit = false; private var goldorHits: SplitDetail.Entry? = null; private var goldorHitCount = 0
    fun reset() { pickedAt.clear(); necronHit = false; goldorHits = null; goldorHitCount = 0 }

    fun onChat(msg: String, at: Stamp) {
        when {
            WATCHER_TAUNT.matches(msg) -> detail.add(SplitTracker.BLOOD, at, "§7" + msg.removePrefix("[BOSS] The Watcher: ").trimEnd('.'), step = true, note = "chat")
            msg == "[BOSS] The Watcher: You have proven yourself. You may pass." -> detail.add(SplitTracker.PORTAL, at, "§dopen", step = true, note = "chat")
            msg == MAXOR_START -> detail.add(SplitTracker.PORTAL, at, "§dentered", step = true, note = "chat")
            msg in STORM_LIGHTNING -> detail.add(SplitTracker.STORM, at, "§elightning", note = "chat")
            msg == "⚠ Storm is enraged! ⚠" -> detail.add(SplitTracker.STORM, at, "§bbroke free", note = "chat")
            msg == "[BOSS] Goldor: ...." -> detail.add(SplitTracker.GOLDOR, at, "§ckilled", note = "chat")
            msg == GATE -> detail.add(SplitTracker.TERMS, at, "§cgate destroyed", note = "chat")
            CRYSTALS_ACTIVE.matches(msg) -> detail.add(SplitTracker.MAXOR, at, "§d" + msg.removeSuffix("!").lowercase(), note = "chat - says 1/2 for both crystals")
            else -> {
                P3Progress.parse(msg)?.let { t -> detail.add(SplitTracker.TERMS, at, "${when (t.kind) { P3Progress.Kind.Terminal -> "§6term"; P3Progress.Kind.Lever -> "§6lever"; P3Progress.Kind.Device -> "§6device" }} ${t.done}/${t.total}", t.name, note = "chat"); return }
                CRYSTAL_PICKUP.find(msg)?.let { m -> pickedAt[m.groupValues[1]] = at; detail.add(SplitTracker.MAXOR, at, "§dcrystal picked up", m.groupValues[1], note = "chat") }
            }
        }
    }

    fun onCrystal(at: Stamp, placed: Boolean, placer: String?) {
        if (!placed) return; val who = placer.orEmpty()
        detail.add(SplitTracker.MAXOR, at, "§dcrystal placed", who, note = "seen appear on a lower platform; placer = nearest player, a guess")
        pickedAt.remove(who)?.let { detail.add(SplitTracker.MAXOR, at, "§dcrystal took §f${SplitFormat.seconds(at.realMs - it.realMs)}", who, note = "their pickup line to the placed crystal") }
    }

    fun onSimonPress(at: Stamp, who: String?) = detail.add(SplitTracker.TERMS, at, "§ass button", who.orEmpty(), note = "button seen powering; presser = nearest player, a guess")

    fun onBossHit(split: String, at: Stamp) {
        if (split == SplitTracker.GOLDOR) {
            val first = goldorHits; goldorHitCount++
            if (first == null) { goldorHits = SplitDetail.Entry("§ehit", at, note = "damage packet - only while he is in view; no attacker sent").also { detail.add(split, it) }; return }
            val next = first.copy(label = "§ehit x$goldorHitCount", note = "damage packets - only while he is in view; no attacker sent; last ${SplitFormat.seconds(at.realMs - first.at.realMs)} after the first")
            detail.replace(split, first, next); goldorHits = next
        } else if (split == SplitTracker.NECRON && !necronHit) { necronHit = true; detail.add(split, at, "§cfirst hit", note = "damage packet - only while he is in view") }
    }

    fun onMobSpawn(at: Stamp, name: String, d: Double) = detail.add(SplitTracker.BLOOD, at, "§fspawn $name", note = "seen ${blocks(d)} away - ones out of view are missed")
    fun onMobGone(at: Stamp, name: String, lifeMs: Long, d: Double) = detail.add(SplitTracker.BLOOD, at, "§fkilled $name §7(${SplitFormat.seconds(lifeMs)})", note = "gone ${blocks(d)} away${if (d > 32) " - maybe out of view, not killed" else ""}")
    fun extra(split: String, at: Stamp, label: String, note: String, who: String = "") = detail.add(split, at, label, who, note = note)

    companion object {
        fun blocks(d: Double) = String.format(Locale.ROOT, "%.0f blocks", d)
        private val WATCHER_TAUNT = Regex("^\\[BOSS] The Watcher: (?:Not bad\\.|Aw, I liked that one\\.|You'll do\\.|That one was weak anyway\\.|I'm impressed\\.|Go, fight!|Go and live again!|Hmmm\\.\\.\\. this one!|Very nice\\.|This guy looks like a fighter\\.)$")
        private val CRYSTAL_PICKUP = Regex("""^(\w+) picked up an Energy Crystal!$""")
        private val CRYSTALS_ACTIVE = Regex("""^\d+/\d+ Energy Crystals are now active!$""")
    }
}
