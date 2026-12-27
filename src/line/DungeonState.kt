package adm.line

import kotlin.math.roundToInt

// Clean-room shared dungeon state derived purely from log lines (chat, tab, boss bars, timeline).
object DungeonState {
    fun reset() {
        DungeonScore.reset()
        Blessings.reset()
        DungeonParty.reset()
        BossState.reset()
    }

    fun readChat(plain: String, tick: Int, ms: Long) {
        DungeonScore.readChat(plain)
        Blessings.readChat(plain)
        DungeonParty.readChat(plain)
        BossState.readChat(plain, tick, ms)
    }

    fun readTabLine(plain: String) {
        DungeonScore.readTabLine(plain)
        Blessings.readTabLine(plain)
        DungeonParty.readTabLine(plain)
    }
}

object DungeonScore {
    private val CRYPTS_RE = Regex("""Crypts:\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val SECRETS_COUNT_RE = Regex("""Secrets Found:\s*(\d+)$""", RegexOption.IGNORE_CASE)
    private val SECRETS_PCT_RE = Regex("""Secrets Found:\s*([\d.]+)%""", RegexOption.IGNORE_CASE)
    private val COMPLETED_ROOMS_RE = Regex("""Completed Rooms:\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val CLEARED_PCT_RE = Regex("""Cleared:\s*(\d+)%""", RegexOption.IGNORE_CASE)
    private val DEATH_CHAT_RE = Regex("""^☠\s+\S+.*became a ghost\.$""")
    private val DEATH_TAB_RE = Regex("""Deaths:\s*\((\d+)\)""", RegexOption.IGNORE_CASE)
    private val PUZZLE_DONE_RE = Regex("""✔""")
    private val PUZZLE_FAIL_RE = Regex("""✖""")
    private val PUZZLE_COUNT_RE = Regex("""Puzzles:\s*\((\d+)\)""", RegexOption.IGNORE_CASE)

    var crypts = 0
        private set
    var deaths = 0
        private set
    var secretsFound = 0
        private set
    var secretPercent = 0.0
        private set
    var completedRooms = 0
        private set
    var totalRooms = 0
        private set
    var clearedPercent = 0
        private set
    var puzzlesDone = 0
        private set
    var puzzlesTotal = 0
        private set
    var puzzlesFailed = 0
        private set
    var mimicKilled = false
        private set
    var princeKilled = false
        private set
    var paulBonus = false
    var reached270 = false
        private set
    var reached300 = false
        private set
    var version = 0
        private set

    private val seenPuzzles = HashMap<String, Int>() // name -> 0 open, 1 done, -1 failed
    val puzzleStates: Map<String, Int> get() = seenPuzzles
    private val on270Listeners = ArrayList<() -> Unit>()
    private val on300Listeners = ArrayList<() -> Unit>()

    fun on270(fn: () -> Unit) { on270Listeners += fn }
    fun on300(fn: () -> Unit) { on300Listeners += fn }

    fun reset() {
        crypts = 0
        deaths = 0
        secretsFound = 0
        secretPercent = 0.0
        completedRooms = 0
        totalRooms = 0
        clearedPercent = 0
        puzzlesDone = 0
        puzzlesTotal = 0
        puzzlesFailed = 0
        mimicKilled = false
        princeKilled = false
        reached270 = false
        reached300 = false
        seenPuzzles.clear()
        version++
    }

    val skill: Int
        get() {
            val roomFactor = if (totalRooms > 0) {
                (completedRooms.toDouble() / totalRooms.toDouble()).coerceIn(0.0, 1.0)
            } else {
                (clearedPercent / 100.0).coerceIn(0.0, 1.0)
            }
            val deathPenalty = (deaths * 2).coerceAtLeast(0)
            val uncompletedPuzzles = maxOf(puzzlesFailed, (puzzlesTotal - puzzlesDone).coerceAtLeast(0))
            val puzzlePenalty = uncompletedPuzzles * 10
            val raw = 20.0 + (80.0 * roomFactor) - puzzlePenalty - deathPenalty
            return raw.roundToInt().coerceIn(0, 100)
        }

    val explore: Int
        get() {
            val roomFactor = if (totalRooms > 0) {
                (completedRooms.toDouble() / totalRooms.toDouble()).coerceIn(0.0, 1.0)
            } else {
                (clearedPercent / 100.0).coerceIn(0.0, 1.0)
            }
            val secretTarget = secretTargetPercent(Run.floor)
            val secretFactor = if (secretTarget > 0.0) (secretPercent / secretTarget).coerceIn(0.0, 1.0) else 0.0
            return (60.0 * roomFactor + 40.0 * secretFactor).roundToInt().coerceIn(0, 100)
        }

    val speed: Int
        get() {
            val open = Run.timeline.firstOrNull { it.what == "open" } ?: return 100
            val end = Run.timeline.lastOrNull { it.what == "end" }
            val elapsedSec = ((end?.tick ?: Core.serverTick) - open.tick).coerceAtLeast(0) / 20.0
            val limit = speedLimitSeconds(Run.floor)
            if (elapsedSec <= limit) return 100
            val over = elapsedSec - limit
            val penalty = (over / 10.0)
            return (100.0 - penalty).roundToInt().coerceIn(0, 100)
        }

    val bonus: Int
        get() {
            var b = crypts.coerceAtMost(5)
            if (mimicKilled) b += 2
            if (princeKilled) b += 1
            if (paulBonus) b += 10
            return b
        }

    val total: Int get() = skill + explore + speed + bonus

    private fun secretTargetPercent(floor: String): Double = when (floor.uppercase()) {
        "F1" -> 30.0
        "F2" -> 40.0
        "F3" -> 50.0
        "F4" -> 60.0
        "F5" -> 70.0
        "F6" -> 85.0
        else -> 100.0
    }

    private fun speedLimitSeconds(floor: String): Double = when (floor.uppercase()) {
        "F1", "F2", "F3", "F5" -> 600.0
        "F4", "F6" -> 720.0
        "F7", "M7" -> 840.0
        "M1", "M2", "M3", "M4", "M5", "M6" -> 480.0
        else -> 600.0
    }

    fun setCounts(
        crypts: Int = this.crypts,
        deaths: Int = this.deaths,
        secretPercent: Double = this.secretPercent,
        completedRooms: Int = this.completedRooms,
        totalRooms: Int = this.totalRooms,
        puzzlesFailed: Int = this.puzzlesFailed,
        mimicKilled: Boolean = this.mimicKilled,
        princeKilled: Boolean = this.princeKilled,
    ) {
        this.crypts = crypts
        this.deaths = deaths
        this.secretPercent = secretPercent
        this.completedRooms = completedRooms
        this.totalRooms = totalRooms
        this.puzzlesFailed = puzzlesFailed
        this.mimicKilled = mimicKilled
        this.princeKilled = princeKilled
        afterChange()
    }

    fun readChat(plain: String) {
        val m = plain.trim()
        var changed = false
        if (m.contains("A Prince falls.", ignoreCase = true) && !princeKilled) {
            princeKilled = true
            changed = true
        }
        if (m.contains("Mimic Killed!", ignoreCase = true) && !mimicKilled) {
            mimicKilled = true
            changed = true
        }
        if (DEATH_CHAT_RE.matches(m)) {
            deaths++
            changed = true
        }
        if (changed) afterChange()
    }

    fun readTabLine(raw: String) {
        val s = raw.trim()
        if (s.isEmpty()) return
        var changed = false
        CRYPTS_RE.find(s)?.groupValues?.get(1)?.toIntOrNull()?.let {
            if (it != crypts) { crypts = it; changed = true }
        }
        SECRETS_PCT_RE.find(s)?.groupValues?.get(1)?.toDoubleOrNull()?.let {
            if (it != secretPercent) { secretPercent = it; changed = true }
        } ?: SECRETS_COUNT_RE.find(s)?.groupValues?.get(1)?.toIntOrNull()?.let {
            if (it != secretsFound) { secretsFound = it; changed = true }
        }
        COMPLETED_ROOMS_RE.find(s)?.groupValues?.get(1)?.toIntOrNull()?.let {
            if (it != completedRooms) { completedRooms = it; changed = true }
        }
        CLEARED_PCT_RE.find(s)?.groupValues?.get(1)?.toIntOrNull()?.let {
            if (it != clearedPercent) { clearedPercent = it; changed = true }
        }
        DEATH_TAB_RE.find(s)?.groupValues?.get(1)?.toIntOrNull()?.let {
            if (it > deaths) { deaths = it; changed = true }
        }
        PUZZLE_COUNT_RE.find(s)?.groupValues?.get(1)?.toIntOrNull()?.let {
            if (it != puzzlesTotal) { puzzlesTotal = it; changed = true }
        }
        if (s.contains(':')) {
            val idx = s.indexOf(':')
            val name = s.substring(0, idx).trim()
            if (name in PUZZLE_NAMES) {
                val state = when {
                    PUZZLE_DONE_RE.containsMatchIn(s) -> 1
                    PUZZLE_FAIL_RE.containsMatchIn(s) -> -1
                    else -> 0
                }
                if (seenPuzzles[name] != state) {
                    seenPuzzles[name] = state
                    puzzlesDone = seenPuzzles.values.count { it == 1 }
                    puzzlesFailed = seenPuzzles.values.count { it == -1 }
                    changed = true
                }
            }
        }
        if (changed) afterChange()
    }

    private fun afterChange() {
        version++
        val t = total
        if (!reached270 && t >= 270) {
            reached270 = true
            for (fn in on270Listeners) fn()
        }
        if (!reached300 && t >= 300) {
            reached300 = true
            for (fn in on300Listeners) fn()
        }
    }

    private val PUZZLE_NAMES = setOf(
        "Quiz", "Ice Fill", "Ice Path", "Tic Tac Toe", "Creeper Beams",
        "Teleport Maze", "Water Board", "Boulder", "Three Weirdos", "Bomb Defuse", "Higher Or Lower",
    )
}

object Blessings {
    private val CHAT_RE = Regex("""Blessing of (Power|Time|Stone|Life|Wisdom)\s+([IVXLCDM]+|\d+)""", RegexOption.IGNORE_CASE)

    var power = 0; private set
    var time = 0; private set
    var stone = 0; private set
    var life = 0; private set
    var wisdom = 0; private set
    var version = 0; private set

    fun reset() {
        power = 0; time = 0; stone = 0; life = 0; wisdom = 0
        version++
    }

    fun readChat(plain: String) {
        if (!plain.contains("Blessing of", ignoreCase = true)) return
        val m = CHAT_RE.find(plain) ?: return
        val kind = m.groupValues[1].lowercase()
        val lvl = parseRoman(m.groupValues[2])
        if (lvl > 0) apply(kind, lvl)
    }

    fun readTabLine(raw: String) = readChat(raw)

    private fun apply(kind: String, lvl: Int) {
        val changed = when (kind) {
            "power" -> if (lvl > power) { power = lvl; true } else false
            "time" -> if (lvl > time) { time = lvl; true } else false
            "stone" -> if (lvl > stone) { stone = lvl; true } else false
            "life" -> if (lvl > life) { life = lvl; true } else false
            "wisdom" -> if (lvl > wisdom) { wisdom = lvl; true } else false
            else -> false
        }
        if (changed) version++
    }

    fun anyActive(): Boolean = power > 0 || time > 0 || stone > 0 || life > 0 || wisdom > 0

    fun roman(n: Int): String = when (n) {
        1 -> "I"; 2 -> "II"; 3 -> "III"; 4 -> "IV"; 5 -> "V"
        6 -> "VI"; 7 -> "VII"; 8 -> "VIII"; 9 -> "IX"; 10 -> "X"
        else -> n.toString()
    }

    fun parseRoman(s: String): Int {
        s.toIntOrNull()?.let { return it }
        var total = 0
        var prev = 0
        for (i in s.length - 1 downTo 0) {
            val v = when (s[i].uppercaseChar()) {
                'I' -> 1; 'V' -> 5; 'X' -> 10; 'L' -> 50; 'C' -> 100; 'D' -> 500; 'M' -> 1000
                else -> return 0
            }
            if (v < prev) total -= v else { total += v; prev = v }
        }
        return total
    }
}

object DungeonParty {
    data class Member(val name: String, var clazz: String = "", var level: Int = 0, var dead: Boolean = false)

    private val TAB_MEMBER_RE = Regex("""^(?:(?:\[[^\]]+]|[^\w\s]+)\s*)*([A-Za-z0-9_]{1,16})\b.*?\((Archer|Berserk|Healer|Mage|Tank|DEAD|EMPTY)(?:\s+([IVXLCDM]+|\d+))?\)""", RegexOption.IGNORE_CASE)
    private val DEATH_RE = Regex("""^☠\s+(\S{1,16})\s+.*became a ghost\.$""")
    private val REVIVE_RE = Regex("""^\s*(\S{1,16})\s+was revived by\s+\S+""", RegexOption.IGNORE_CASE)

    val members = LinkedHashMap<String, Member>()
    var version = 0; private set

    fun find(name: String): Member? =
        members[name] ?: members.values.firstOrNull { it.name.equals(name, ignoreCase = true) }

    fun reset() {
        members.clear()
        version++
    }

    fun readTabLine(raw: String) {
        val m = TAB_MEMBER_RE.find(raw.trim()) ?: return
        val name = m.groupValues[1]
        val clazzOrDead = m.groupValues[2]
        val lvlStr = m.groupValues[3]
        if (clazzOrDead.equals("EMPTY", ignoreCase = true)) return
        val entry = find(name) ?: Member(name).also { members[name] = it }
        var changed = false
        if (clazzOrDead.equals("DEAD", ignoreCase = true)) {
            if (!entry.dead) { entry.dead = true; changed = true }
        } else {
            val lvl = Blessings.parseRoman(lvlStr)
            if (entry.clazz != clazzOrDead) { entry.clazz = clazzOrDead; changed = true }
            if (lvl > 0 && entry.level != lvl) { entry.level = lvl; changed = true }
            if (entry.dead) { entry.dead = false; changed = true }
        }
        if (changed) version++
    }

    fun readChat(plain: String) {
        val t = plain.trim()
        DEATH_RE.matchEntire(t)?.groupValues?.get(1)?.let { name ->
            val entry = members.getOrPut(name) { Member(name) }
            if (!entry.dead) { entry.dead = true; version++ }
        }
        REVIVE_RE.find(t)?.groupValues?.get(1)?.let { name ->
            members[name]?.let { entry ->
                if (entry.dead) { entry.dead = false; version++ }
            }
        }
    }
}

object BossState {
    private val TERM_PROGRESS_RE = Regex("""^(\S{1,16})\s+(?:activated|completed) a (?:terminal|device|lever)!\s*\((\d+)/(\d+)\)$""")
    private val MELODY_FRAC_RE = Regex("""(?:^|\]\s*|^Party\s*>\s*)([A-Za-z0-9_]{1,16}):?\s+.*?([1-4])/4""")
    private val MELODY_PCT_RE = Regex("""(?:^|\]\s*|^Party\s*>\s*)([A-Za-z0-9_]{1,16}):?\s+.*?(25|50|75|100)%""")
    private val CRYSTAL_ACTIVE_RE = Regex("""^(\d)/(\d) Energy Crystals are now active!$""")
    private val DRAGON_SPAWN_RE = Regex("""^The\s+(Red|Orange|Green|Blue|Purple)\s+Dragon\b""", RegexOption.IGNORE_CASE)

    var section = 1; private set
    var sectionDone = 0; private set
    var sectionTotal = 7; private set
    var gateDestroyed = false; private set
    var melodyPlayer = ""; private set
    var melodyProgress = 0; private set
    var crystalsActive = 0; private set
    var lastDragon = ""; private set
    var dragonSpawnTick = -1; private set
    var stormThunderTick = -1; private set
    var version = 0; private set

    fun reset() {
        section = 1
        sectionDone = 0
        sectionTotal = 7
        gateDestroyed = false
        melodyPlayer = ""
        melodyProgress = 0
        crystalsActive = 0
        lastDragon = ""
        dragonSpawnTick = -1
        stormThunderTick = -1
        version++
    }

    fun readChat(plain: String, tick: Int, ms: Long) {
        val m = plain.trim()
        if (m.isEmpty()) return
        var changed = false

        TERM_PROGRESS_RE.matchEntire(m)?.let { match ->
            val done = match.groupValues[2].toIntOrNull() ?: return@let
            val tot = match.groupValues[3].toIntOrNull() ?: return@let
            sectionDone = done
            sectionTotal = tot
            changed = true
            if (done >= tot && gateDestroyed) advanceSection()
        }
        if (m == "The gate has been destroyed!") {
            gateDestroyed = true
            changed = true
            if (sectionDone >= sectionTotal) advanceSection()
        }
        if (m == "The Core entrance is opening!") {
            section = 4
            sectionDone = sectionTotal
            gateDestroyed = true
            changed = true
        }
        if (m.contains("melody", ignoreCase = true)) {
            MELODY_FRAC_RE.find(m)?.let {
                melodyPlayer = it.groupValues[1]
                melodyProgress = it.groupValues[2].toInt() * 25
                changed = true
            } ?: MELODY_PCT_RE.find(m)?.let {
                melodyPlayer = it.groupValues[1]
                melodyProgress = it.groupValues[2].toInt()
                changed = true
            }
        }
        CRYSTAL_ACTIVE_RE.matchEntire(m)?.let { match ->
            crystalsActive = match.groupValues[1].toIntOrNull() ?: crystalsActive
            changed = true
        }
        if (m.contains("THUNDER", ignoreCase = true) && m.contains("Storm", ignoreCase = true)) {
            stormThunderTick = tick
            changed = true
        }
        DRAGON_SPAWN_RE.find(m)?.let {
            lastDragon = it.groupValues[1].replaceFirstChar(Char::uppercase)
            dragonSpawnTick = tick
            changed = true
        }
        if (changed) version++
    }

    private fun advanceSection() {
        if (section < 4) {
            section++
            sectionDone = 0
            sectionTotal = if (section == 2) 8 else 7
            gateDestroyed = false
        }
    }
}
