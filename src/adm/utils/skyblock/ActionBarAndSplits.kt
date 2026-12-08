package com.adm.utils.skyblock

import com.adm.AdmMod.mc; import com.adm.events.*; import com.adm.events.core.on; import com.adm.features.impl.skyblock.Splits
import com.adm.utils.*; import com.adm.utils.handlers.schedule; import com.adm.utils.skyblock.dungeon.DungeonListener; import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.hud.EngineerHudCache; import net.minecraft.world.entity.ai.attributes.Attributes; import kotlin.math.floor

object ActionBarListener {
    enum class Stat(val title: String) {
        HEALTH("Health"), DEFENSE("Defense"), MANA("Mana"), VITALITY("Vitality"), SECRETS("Secrets"), TRUE_DEFENSE("True Defense"),
        ARMOR_STACKS("Armor Stacks"), TERMINATOR("Terminator Stage"), SKILL_XP("Skill XP"), MANA_USE("Mana Use"), ESSENCE("Essence"),
        ABILITY("Ability Status"), DRILL_FUEL("Drill Fuel"), RIFT_TIME("Rift Time"), WATER("Water"), GECKO_COMBO("Gecko Combo"),
        AURORA_RUNE("Aurora Rune"), INVULNERABLE("Invulnerable"), COOKIE_BITS("Cookie Bits"), ZONE("Zone"),
    }

    private val SECRETS_REGEX = Regex("(\\d+)/(\\d+) Secrets"); private val STATS = Stat.entries
    var currentHealth = 0; private set; var maxHealth = 0; private set; var currentMana = 0; private set; var maxMana = 0; private set
    var currentSpeed = 0; private set; var currentDefense = 0; private set; var overflowMana = 0; private set; var effectiveHP = 0; private set
    var currentVitality = 0; private set; var maxVitality = 0; private set; var isVitalityShown = false; private set; var trueDefense = 0; private set
    var armorStacks = 0; private set; var terminatorStage = 0; private set; var secretsFound = 0; private set; var secretsTotal = 0; private set

    private val texts = arrayOfNulls<String>(STATS.size); private val seenAt = LongArray(STATS.size)
    private var present = 0; private var lastBar: String? = null; private var pieceCount = 0
    private val pieceStart = IntArray(24); private val pieceEnd = IntArray(24); private val pieceStat = IntArray(24)
    private var skipNextSecrets = false; private var lastSecretsMax: Int? = null

    fun text(stat: Stat): String? = texts[stat.ordinal]
    fun shown(stat: Stat): Boolean = texts[stat.ordinal] != null && System.currentTimeMillis() - seenAt[stat.ordinal] < 3000L

    fun secrets(message: String) {
        if (message.indexOf(" Secrets") < 0) return; val (found, max) = SECRETS_REGEX.find(message)?.destructured ?: return
        val maxSecrets = max.toIntOrNull() ?: return; val sameMax = maxSecrets == lastSecretsMax; lastSecretsMax = maxSecrets
        if (skipNextSecrets && sameMax) { skipNextSecrets = false; return }; skipNextSecrets = false
        val room = DungeonUtils.currentRoom ?: return; val updated = found.toIntOrNull() ?: return
        if (room.data?.maxSecrets != maxSecrets || (room.foundSecrets ?: -1) >= updated) return
        room.foundSecrets = updated; SecretsUpdateEvent(room, updated).postAndCatch()
    }

    internal fun without(bar: String, hidden: Int): String = if (bar != lastBar || hidden and present == 0) bar else buildString(bar.length) {
        for (i in 0 until pieceCount) { val s = pieceStat[i]; if (s < 0 || hidden and (1 shl s) == 0) append(bar, pieceStart[i], pieceEnd[i]) }
    }

    private fun parse(bar: String) {
        if (bar != lastBar) { lastBar = bar; present = 0; pieceCount = 0; split(bar); isVitalityShown = present and (1 shl Stat.VITALITY.ordinal) != 0 }
        val now = System.currentTimeMillis(); var m = present; while (m != 0) { seenAt[Integer.numberOfTrailingZeros(m)] = now; m = m and (m - 1) }
    }

    private fun split(bar: String) {
        var start = 0; var i = 0; val n = bar.length
        while (i < n) {
            if (bar[i] == ' ' && i + 1 < n && bar[i + 1] == ' ') {
                var cut = i; while (cut >= start + 2 && bar[cut - 2] == '§') cut -= 2; piece(bar, start, cut); start = cut; i += 2; while (i < n && bar[i] == ' ') i++
            } else i++
        }
        piece(bar, start, n)
    }

    private fun piece(bar: String, start: Int, end: Int) {
        if (start >= end || pieceCount == 24) return
        val raw = bar.substring(start, end); val plain = raw.noControlCodes.trim(); val stat = if (plain.isEmpty()) null else classify(plain)
        pieceStart[pieceCount] = start; pieceEnd[pieceCount] = end; pieceStat[pieceCount] = stat?.ordinal ?: -1; pieceCount++
        if (stat == null) return; present = present or (1 shl stat.ordinal); texts[stat.ordinal] = display(raw); store(stat, plain)
    }

    private fun classify(p: String): Stat? = p.last().let { last ->
        when {
            p.indexOf('') >= 0 -> Stat.HEALTH; p.indexOf('') >= 0 || p.indexOf('') >= 0 -> Stat.MANA; p.indexOf('') >= 0 -> Stat.DEFENSE; p.indexOf('') >= 0 -> Stat.VITALITY
            p.indexOf('') >= 0 || last == '❂' -> Stat.TRUE_DEFENSE; p.endsWith(" Secrets") -> Stat.SECRETS; "⁑ᝐ⚶Ѫ҉".indexOf(last) >= 0 -> Stat.ARMOR_STACKS
            p == "T1" || p == "T2" || p == "T3!" -> Stat.TERMINATOR; p.startsWith("CASTING") || p == "CANCELLED" || p.startsWith("NOT ENOUGH ") -> Stat.ABILITY
            p[0] == '+' && p.endsWith(" Essence") -> Stat.ESSENCE; p.endsWith(" Bits from Cookie Buff!") -> Stat.COOKIE_BITS; p[0] == '-' && last == ')' && p.contains(" Mana (") -> Stat.MANA_USE
            p[0] == '+' && last == ')' -> Stat.SKILL_XP; p.endsWith(" Drill Fuel") -> Stat.DRILL_FUEL; p.endsWith(" Left") -> Stat.RIFT_TIME; p.endsWith(" Water") -> Stat.WATER
            p[0] == '[' && last == ']' -> Stat.GECKO_COMBO; p == "Defender" || p == "Virtuoso" || p == "Mediator" -> Stat.AURORA_RUNE
            p.endsWith("INVULNERABLE") -> Stat.INVULNERABLE; p[0] == '' || p[0] == '⏣' -> Stat.ZONE; else -> null
        }
    }

    private fun store(stat: Stat, p: String) = when (stat) {
        Stat.HEALTH -> number(p, p.indexOf('/') + 1).let { if (it >= 0) maxHealth = it }
        Stat.MANA -> {
            if (p.indexOf('') >= 0) { number(p, 0).let { if (it >= 0) currentMana = it }; number(p, p.indexOf('/') + 1).let { if (it >= 0) maxMana = it } }
            overflowMana = p.indexOf('').let { ov -> if (ov < 0) 0 else number(p, p.lastIndexOf(' ', ov) + 1).coerceAtLeast(0) }
        }
        Stat.DEFENSE -> number(p, 0).let { if (it >= 0) currentDefense = it }
        Stat.VITALITY -> { number(p, 0).let { if (it >= 0) currentVitality = it }; number(p, p.indexOf('/') + 1).let { if (it >= 0) maxVitality = it } }
        Stat.SECRETS -> { secretsFound = number(p, 0).coerceAtLeast(0); secretsTotal = number(p, p.indexOf('/') + 1).coerceAtLeast(0) }
        Stat.TRUE_DEFENSE -> trueDefense = number(p, 0).coerceAtLeast(0); Stat.ARMOR_STACKS -> armorStacks = number(p, 0).coerceAtLeast(0)
        Stat.TERMINATOR -> terminatorStage = p[1] - '0'; else -> {}
    }

    private fun number(s: String, from: Int): Int {
        var v = 0L; var any = false; var i = from
        while (i < s.length) { val c = s[i]; if (c in '0'..'9') { if (v < Int.MAX_VALUE) v = v * 10 + (c - '0'); any = true } else if (c != ',') break; i++ }
        return if (any) v.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() else -1
    }

    private fun display(raw: String): String {
        val sb = StringBuilder(raw.length); var i = 0; while (i < raw.length) { val c = raw[i]; if (c == '§' && i + 1 < raw.length) sb.append(c).append(raw[++i]) else if (c != ' ') break; i++ }
        return sb.append(raw, i, raw.length).trimEnd().toString()
    }

    init {
        on<RoomEnterEvent> { skipNextSecrets = true }
        on<TickEvent.End> { currentHealth = mc.player?.let { (maxHealth * it.health / it.maxHealth).toInt() } ?: 0; currentSpeed = floor((mc.player?.getAttribute(Attributes.MOVEMENT_SPEED)?.baseValue?.toFloat() ?: 0f) * 1000f).toInt() }
        on<MessageEvent.Overlay> { secrets(message); parse(component.string); effectiveHP = (currentHealth * (1 + currentDefense / 100f)).toInt() }
    }
}

data class Split(val regex: Regex, val name: String, var time: Long = 0L, var ticks: Long = 0L)
data class SplitsGroup(val splits: List<Split>, val personalBest: PersonalBest?)
data class SplitRow(val name: String, val time: Long, val tickTime: Long, val isCurrent: Boolean)

object SplitsManager {
    private var currentSplits = SplitsGroup(emptyList(), null); private var tickCounter = 0L
    init {
        on<MessageEvent.Chat> { if (message == "Starting in 1 second.") startRun() else onSplitMessage(message) }
        on<TickEvent.Server> { tickCounter++ }; on<LevelEvent.Load> { currentSplits = SplitsGroup(emptyList(), null); tickCounter = 0L }
    }

    private fun startRun() {
        tickCounter = 0L
        currentSplits = when (LocationUtils.currentArea) {
            Island.Dungeon -> DungeonListener.floor?.let { f -> SplitsGroup(buildList { add(Split(MORT_REGEX, "§2Blood Open")); add(Split(BLOOD_OPEN_REGEX, "§bBlood Clear")); add(Split(PORTAL_ENTRY_REGEX, "§dPortal Entry")); dungeonSplits[f.floorNumber].forEach { add(it.copy()) }; add(Split(DUNGEON_CLEARED_REGEX, "§1Total")) }, Splits.dungeonPBsList[f.ordinal]) } ?: return
            Island.Kuudra -> when (KuudraUtils.kuudraTier) {
                5 -> SplitsGroup(kuudraT5SplitsGroup.map { it.copy() }, Splits.kuudraT5PBs); 4 -> SplitsGroup(kuudraSplitsGroup.map { it.copy() }, Splits.kuudraT4PBs)
                3 -> SplitsGroup(kuudraSplitsGroup.map { it.copy() }, Splits.kuudraT3PBs); 2 -> SplitsGroup(kuudraSplitsGroup.map { it.copy() }, Splits.kuudraT2PBs)
                1 -> SplitsGroup(kuudraSplitsGroup.map { it.copy() }, Splits.kuudraT1PBs); else -> SplitsGroup(emptyList(), null)
            }
            else -> SplitsGroup(emptyList(), null)
        }
    }

    private fun onSplitMessage(message: String) {
        val splits = currentSplits.splits; val split = splits.find { it.regex.matches(message) } ?: return; if (split.time != 0L) return
        split.time = System.currentTimeMillis(); split.ticks = tickCounter; val idx = splits.indexOf(split); if (idx == 0) return
        val prev = splits[idx - 1]; val seg = if (prev.time != 0L) (split.time - prev.time) / 1000f else null; if (!displayAllowed()) return
        if (idx == splits.lastIndex) finishRun(idx, seg) else if (seg != null) currentSplits.personalBest?.time(prev.name, seg, "s§7!", "§6${prev.name} §7took §6", Splits.enabled)
    }

    private fun finishRun(totalIndex: Int, lastSegmentTime: Float?) {
        val rows = currentRows(); val splits = currentSplits.splits; val pb = currentSplits.personalBest
        schedule(10) {
            if (rows.isEmpty()) return@schedule
            if (lastSegmentTime != null) pb?.time(splits[totalIndex - 1].name, lastSegmentTime, "s§7!", "§6${splits[totalIndex - 1].name} §7took §6", Splits.enabled)
            if (rows.last().time > 0) pb?.time(splits[totalIndex].name, rows.last().time / 1000f, "s§7!", "§6Total time §7took §6", Splits.enabled)
            rows.forEachIndexed { i, row -> if (Splits.enabled) modMessage("§6${if (i == rows.lastIndex) "Total" else row.name} §7took §6${formatTime(row.time)}§7.") }
        }
    }

    private fun displayAllowed() = when (LocationUtils.currentArea) { Island.Dungeon -> Splits.splitLocation != Splits.SplitLocation.KUUDRA_ONLY; Island.Kuudra -> Splits.splitLocation != Splits.SplitLocation.DUNGEONS_ONLY; else -> true }
    val showing get() = currentSplits.splits.isNotEmpty() && displayAllowed()
    val counting: Boolean get() = currentSplits.splits.let { it.isNotEmpty() && it[0].time != 0L && it.last().time == 0L }
    fun timesHash(): Long { var h = 1L; for (s in currentSplits.splits) h = EngineerHudCache.mixLong(EngineerHudCache.mixLong(h, s.time), s.ticks); return h }
    fun currentSplitName(): String? { val s = currentSplits.splits; for (i in s.size - 2 downTo 0) if (s[i].time != 0L) return s[i].name; return null }

    fun currentRows(): List<SplitRow> {
        val splits = currentSplits.splits; if (splits.isEmpty() || !displayAllowed()) return emptyList()
        if (splits[0].time == 0L) return splits.map { SplitRow(it.name, 0L, 0L, false) }
        val last = splits.last(); val latestTime = if (last.time != 0L) last.time else System.currentTimeMillis(); val latestTicks = if (last.ticks != 0L) last.ticks else tickCounter
        val times = LongArray(splits.size).apply { this[splits.lastIndex] = latestTime - splits.first().time }; val ticks = LongArray(splits.size).apply { this[splits.lastIndex] = latestTicks - splits.first().ticks }
        var cur = -1
        for (i in 0 until splits.lastIndex) {
            val next = splits[i + 1]; if (next.time != 0L) { times[i] = next.time - splits[i].time; ticks[i] = next.ticks - splits[i].ticks }
            else { times[i] = latestTime - splits[i].time; ticks[i] = latestTicks - splits[i].ticks; cur = i; break }
        }
        return splits.indices.map { i -> SplitRow(splits[i].name, times[i], ticks[i], i == cur) }
    }
}

private val KUUDRA_SUPPLIES = Split(Regex("^\\[NPC] Elle: Okay adventurers, I will go and fish up Kuudra!$"), "§2Supplies")
private val KUUDRA_BUILD = Split(Regex("^\\[NPC] Elle: OMG! Great work collecting my supplies!$"), "§bBuild")
private val KUUDRA_CLEARED = Split(Regex("^\\[NPC] Elle: POW! SURELY THAT'S IT! I don't think he has any more in him!$"), "§4Cleared")
private val KUUDRA_TOTAL = Split(Regex("^\\[NPC] Elle: Good job everyone. A hard fought battle come to an end. Let's get out of here before we run into any more trouble!$"), "Total")
val kuudraT5SplitsGroup = mutableListOf(KUUDRA_SUPPLIES, KUUDRA_BUILD, Split(Regex("^\\[NPC] Elle: Phew! The Ballista is finally ready! It should be strong enough to tank Kuudra's blows now!$"), "§dEaten"), Split(Regex("^(?!Elle has been eaten by Kuudra!$)(.{1,16}) has been eaten by Kuudra!$"), "§cStun"), Split(Regex("^(.{1,16}) destroyed one of Kuudra's pods!$"), "§4DPS"), KUUDRA_CLEARED, KUUDRA_TOTAL)
val kuudraSplitsGroup = mutableListOf(KUUDRA_SUPPLIES, KUUDRA_BUILD, Split(Regex("^\\[NPC] Elle: Phew! The Ballista is finally ready! It should be strong enough to tank Kuudra's blows now!$"), "§cStun"), KUUDRA_CLEARED, KUUDRA_TOTAL)

private val entryRegexes = listOf(
    Regex("^\\[BOSS] Bonzo: Gratz for making it this far, but I'm basically unbeatable\\.$"), Regex("^\\[BOSS] Scarf: This is where the journey ends for you, Adventurers\\.$"),
    Regex("^\\[BOSS] The Professor: I was burdened with terrible news recently\\.\\.\\.$"), Regex("^\\[BOSS] Thorn: Welcome Adventurers! I am Thorn, the Spirit! And host of the Vegan Trials!$"),
    Regex("^\\[BOSS] Livid: Welcome, you've arrived right on time\\. I am Livid, the Master of Shadows\\.$"), Regex("^\\[BOSS] Sadan: So you made it all the way here\\.\\.\\. Now you wish to defy me\\? Sadan\\?!$"),
    Regex("^\\[BOSS] Maxor: WELL! WELL! WELL! LOOK WHO'S HERE!$")
)
val floor7SplitGroup = mutableListOf(Split(entryRegexes[6], "§5Maxor"), Split(Regex("\\[BOSS] Storm: Pathetic Maxor, just like expected\\."), "§3Storm"), Split(Regex("\\[BOSS] Goldor: Who dares trespass into my domain\\?"), "§6Terminals"), Split(Regex("The Core entrance is opening!"), "§7Goldor"), Split(Regex("\\[BOSS] Necron: You went further than any human before, congratulations\\."), "§cNecron"), Split(Regex("^\\[BOSS] Wither King: You\\.\\.\\. again\\?$"), "§4Cleared"))
val dungeonSplits = listOf(
    mutableListOf(), mutableListOf(Split(entryRegexes[0], "§cBonzo's Sike"), Split(Regex("\\[BOSS] Bonzo: Oh I'm dead!"), "§4Cleared")),
    mutableListOf(Split(entryRegexes[1], "§cScarf's minions"), Split(Regex("^\\[BOSS] Scarf: Did you forget\\? I was taught by the best! Let's dance\\.$"), "§4Cleared")),
    mutableListOf(Split(entryRegexes[2], "§cThe Guardians"), Split(Regex("^\\[BOSS] The Professor: Oh\\? You found my Guardians' one weakness\\?$"), "§aThe Professor"), Split(Regex("^\\[BOSS] The Professor: What\\?! My Guardian power is unbeatable!$"), "§4Cleared")),
    mutableListOf(Split(entryRegexes[3], "§4Cleared")), mutableListOf(Split(entryRegexes[4], "§4Cleared")),
    mutableListOf(Split(entryRegexes[5], "§cTerracottas"), Split(Regex("^\\[BOSS] Sadan: ENOUGH!$"), "§aGiants"), Split(Regex("^\\[BOSS] Sadan: You did it\\. I understand now, you have earned my respect\\.$"), "§4Cleared")),
    floor7SplitGroup,
)
private val PORTAL_ENTRY_REGEX = Regex("\\[BOSS] The Watcher: You have proven yourself\\. You may pass\\.")
private val DUNGEON_CLEARED_REGEX = Regex("^\\s*☠ Defeated (.+) in 0?([\\dhms ]+?)\\s*(\\(NEW RECORD!\\))?$")
private val BLOOD_OPEN_REGEX = Regex("^\\[BOSS] The Watcher: (Congratulations, you made it through the Entrance\\.|Ah, you've finally arrived\\.|Ah, we meet again\\.\\.\\.|So you made it this far\\.\\.\\. interesting\\.|You've managed to scratch and claw your way here, eh\\?|I'm starting to get tired of seeing you around here\\.\\.\\.|Oh\\.\\. hello\\?|Things feel a little more roomy now, eh\\?)$|^The BLOOD DOOR has been opened!$")
val MORT_REGEX = Regex("\\[NPC] Mort: Here, I found this map when I first entered the dungeon\\.|\\[NPC] Mort: Right-click the Orb for spells, and Left-click \\(or Drop\\) to use your Ultimate!")
