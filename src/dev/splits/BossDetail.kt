package com.devgineerclient.splits

import com.engineerclient.dungeon.F7Boss.GATE
import com.engineerclient.dungeon.F7Boss.MAXOR_START
import com.engineerclient.dungeon.F7Boss.STORM_LIGHTNING
import com.engineerclient.terminals.P3Progress

// Watcher/Portal/boss split detail beyond named steps, filed under split it occurs in.
// Maxor crystals: 2 spawn upper platforms (y238) at start, "X picked up an Energy Crystal!", reappear placed on lower (y224). Chat "1/2 Energy Crystals are now active!" says 1/2 for both -> placed crystal appearing counts; nearest player placed it.
// Goldor dies on "[BOSS] Goldor: ...."; "Necron, forgive me." 50-54t later (since Oct 2026 boss update) ends death anim. Simon Says presses = buttons going powered; nearest player pressed.
// Impossible: who hit Goldor/Necron (hits have no attacker), Storm crushers (silent block moves). Hit times recorded uncredited.
class BossDetail(private val detail: SplitDetail) {

    private val pickedAt = HashMap<String, Stamp>()
    private var necronHit = false
    private var goldorHits: SplitDetail.Entry? = null
    private var goldorHitCount = 0

    fun reset() {
        pickedAt.clear(); necronHit = false; goldorHits = null; goldorHitCount = 0
    }

    fun onChat(msg: String, at: Stamp) {
        when {
            WATCHER_TAUNT.matches(msg) -> detail.add(SplitTracker.BLOOD, at, "§7" + msg.removePrefix(WATCHER).trimEnd('.'), step = true, note = CHAT)
            msg == WATCHER_DONE -> detail.add(SplitTracker.PORTAL, at, "§dopen", step = true, note = CHAT)
            msg == MAXOR_START -> detail.add(SplitTracker.PORTAL, at, "§dentered", step = true, note = CHAT)
            msg in STORM_LIGHTNING -> detail.add(SplitTracker.STORM, at, "§elightning", note = CHAT)
            msg in STORM_FREE -> detail.add(SplitTracker.STORM, at, "§bbroke free", note = CHAT)
            msg == GOLDOR_DEAD -> detail.add(SplitTracker.GOLDOR, at, "§ckilled", note = CHAT)
            msg == GATE -> detail.add(SplitTracker.TERMS, at, "§cgate destroyed", note = CHAT)
            CRYSTALS_ACTIVE.matches(msg) -> detail.add(SplitTracker.MAXOR, at, "§d" + msg.removeSuffix("!").lowercase(), note = "chat - says 1/2 for both crystals")
            else -> {
                P3Progress.parse(msg)?.let { t ->
                    val what = when (t.kind) { P3Progress.Kind.Terminal -> "§6term"; P3Progress.Kind.Lever -> "§6lever"; P3Progress.Kind.Device -> "§6device" }
                    detail.add(SplitTracker.TERMS, at, what + " " + t.done + "/" + t.total, t.name, note = CHAT)
                    return
                }
                CRYSTAL_PICKUP.find(msg)?.let { m ->
                    pickedAt[m.groupValues[1]] = at
                    detail.add(SplitTracker.MAXOR, at, "§dcrystal picked up", m.groupValues[1], note = CHAT)
                }
            }
        }
    }

    fun onCrystal(at: Stamp, placed: Boolean, placer: String?) {
        if (!placed) return
        val who = placer.orEmpty()
        detail.add(SplitTracker.MAXOR, at, "§dcrystal placed", who, note = "seen appear on a lower platform; placer = nearest player, a guess")
        val picked = pickedAt.remove(who) ?: return
        detail.add(SplitTracker.MAXOR, at, "§dcrystal took §f" + SplitFormat.seconds(at.realMs - picked.realMs), who, note = "their pickup line to the placed crystal")
    }

    fun onSimonPress(at: Stamp, who: String?) =
        detail.add(SplitTracker.TERMS, at, "§ass button", who.orEmpty(), note = "button seen powering; presser = nearest player, a guess")

    fun onBossHit(split: String, at: Stamp) {
        when (split) {
            SplitTracker.GOLDOR -> {
                val first = goldorHits
                goldorHitCount++
                if (first == null) {
                    goldorHits = SplitDetail.Entry("§ehit", at, note = "damage packet - only while he is in view; no attacker sent").also { detail.add(split, it) }
                    return
                }
                val next = first.copy(label = "§ehit x$goldorHitCount", note = "damage packets - only while he is in view; no attacker sent; last " +
                    SplitFormat.seconds(at.realMs - first.at.realMs) + " after the first")
                detail.replace(split, first, next)
                goldorHits = next
            }
            SplitTracker.NECRON -> if (!necronHit) { necronHit = true; detail.add(split, at, "§cfirst hit", note = "damage packet - only while he is in view") }
        }
    }

    fun onMobSpawn(at: Stamp, name: String, distance: Double) =
        detail.add(SplitTracker.BLOOD, at, "§fspawn $name", note = "seen " + blocks(distance) + " away - ones out of view are missed")

    // Hypixel sends no death, only mob leaving; also leaves by walking out of view -> far gone != dead
    fun onMobGone(at: Stamp, name: String, lifeMs: Long, distance: Double) =
        detail.add(SplitTracker.BLOOD, at, "§fkilled $name §7(" + SplitFormat.seconds(lifeMs) + ")",
            note = "gone " + blocks(distance) + " away" + if (distance > 32) " - maybe out of view, not killed" else "")

    fun extra(split: String, at: Stamp, label: String, note: String, who: String = "") = detail.add(split, at, label, who, note = note)

    companion object {
        const val CHAT = "chat"

        fun blocks(d: Double) = String.format(java.util.Locale.ROOT, "%.0f blocks", d)

        private const val WATCHER = "[BOSS] The Watcher: "
        private const val WATCHER_DONE = "[BOSS] The Watcher: You have proven yourself. You may pass."
        private const val GOLDOR_DEAD = "[BOSS] Goldor: ...."

        private val WATCHER_TAUNT = Regex(
            "^\\[BOSS] The Watcher: (?:Not bad\\.|Aw, I liked that one\\.|You'll do\\.|" +
                "That one was weak anyway\\.|I'm impressed\\.|Go, fight!|Go and live again!|" +
                "Hmmm\\.\\.\\. this one!|Very nice\\.|This guy looks like a fighter\\.)$"
        )

        private val CRYSTAL_PICKUP = Regex("""^(\w+) picked up an Energy Crystal!$""")
        private val CRYSTALS_ACTIVE = Regex("""^\d+/\d+ Energy Crystals are now active!$""")
        // Storm breaking pin. "Slowing me down..." is a random taunt, not this
        private val STORM_FREE = setOf("⚠ Storm is enraged! ⚠")
    }
}
