package com.engineerclient.misc

import net.minecraft.network.chat.Component
import net.minecraft.world.scores.Objective
import net.minecraft.world.scores.PlayerScoreEntry
import net.minecraft.world.scores.PlayerTeam
import net.minecraft.world.scores.Scoreboard

// sidebar hider (date/time, season, dungeon Keys/Cleared...). line = team prefix + entry display (or holder name) + suffix,
// mirroring Gui.displayScoreboardSidebar: PlayerTeam.formatNameForTeam(scoreboard.getPlayersTeam(owner), ownerName()).
// getPlayersTeam (membership), NOT getPlayerTeam (by team name): Hypixel teams named team_0.. -> always misses
object ScoreboardLines {

    // hideLines/hideAll written each tick by Random Stuff module (setting && module on); hideAll = no sidebar
    @JvmField var hideLines: Boolean = false

    @JvmField var hideAll: Boolean = false

    // kinds = all lines seen in recorded dungeon runs + lobbies (boss/other islands not covered). patterns match plain():
    // codes+salt stripped, trimmed. unmatched line kept (unknown more likely wanted)

    enum class Kind {
        BLANK, DATE, SEASON, CLOCK, LOCATION_CATACOMBS, LOCATION_OTHER, PURSE, BITS, OBJECTIVE,
        OBJECTIVE_TASK, HYPE, PROTOTYPE_LOBBY, FOOTER, STARTING, TEAMMATE_LOBBY, TEAMMATE_RUN, SOLO,
        TIME_ELAPSED, KEYS, CLEARED,
    }

    // the 3 kinds w/ own Random Stuff setting; rest fixed
    @JvmField var hideCatacombsLocation: Boolean = false
    @JvmField var hideTimeElapsed: Boolean = true
    @JvmField var hideCleared: Boolean = true

    // hidden whenever hideLines; Purse, Bits, both teammate kinds stay
    private val ALWAYS_HIDDEN = setOf(
        Kind.BLANK, Kind.DATE, Kind.SEASON, Kind.CLOCK, Kind.LOCATION_OTHER, Kind.OBJECTIVE,
        Kind.OBJECTIVE_TASK, Kind.HYPE, Kind.PROTOTYPE_LOBBY, Kind.FOOTER, Kind.STARTING, Kind.SOLO,
        Kind.KEYS,
    )

    private const val NUM = """\d[\d,.]*"""

    // first match wins -> Catacombs location before other locations
    private val KINDS: List<Pair<Kind, Regex>> = listOf(
        Kind.DATE to Regex("""^\d{2}/\d{2}/\d{2}\s+\S+.*$"""),
        Kind.SEASON to Regex("""^(?:Early |Late )?(?:Spring|Summer|Autumn|Winter) \d{1,2}(?:st|nd|rd|th)$"""),
        Kind.CLOCK to Regex("""^\d{1,2}:\d{2}(?:am|pm)(?: [☀☽])?$"""),
        // locations start w/ Hypixel location glyph U+E067
        Kind.LOCATION_CATACOMBS to Regex("""^\W*The Catacombs \((?:[FM][1-7]|E)\)$"""),
        Kind.LOCATION_OTHER to Regex("""^\uE067 .+$"""),
        Kind.PURSE to Regex("""^(?:Purse|Piggy): $NUM(?: \(\+$NUM\))?$"""),
        Kind.BITS to Regex("""^Bits: $NUM(?: \(\+$NUM\))?$"""),
        Kind.OBJECTIVE to Regex("""^Objective(?: \S)?$"""),
        Kind.HYPE to Regex("""^Hype: $NUM/$NUM$"""),
        Kind.PROTOTYPE_LOBBY to Regex("""^(?:Games in this lobby are|under heavy development!|Report bugs and leave|feedback at|hypixel\.net/ptl)$"""),
        Kind.FOOTER to Regex("""^www\.hypixel\.net$"""),
        Kind.STARTING to Regex("""^(?:Starting in|Auto-closing in): .+$"""),
        Kind.TEAMMATE_LOBBY to Regex("""^\[[MHABT]\] \w{1,16} \[Lv\d*\]?$"""),
        Kind.TEAMMATE_RUN to Regex("""^\[[MHABT]\] \w{1,16} $NUM❤?$"""),
        Kind.SOLO to Regex("""^Solo$"""),
        Kind.TIME_ELAPSED to Regex("""^Time Elapsed: .+$"""),
        Kind.KEYS to Regex("""^Keys: .+$"""),
        Kind.CLEARED to Regex("""^Cleared: $NUM% \($NUM\)$"""),
    )

    // objective task is free text: known only by being right under "Objective"
    internal fun kindOf(text: String, previous: Kind?): Kind? {
        val t = text.trim()
        if (t.isEmpty()) return Kind.BLANK
        KINDS.firstOrNull { it.second.matches(t) }?.let { return it.first }
        return if (previous == Kind.OBJECTIVE) Kind.OBJECTIVE_TASK else null
    }

    internal fun hidesKind(kind: Kind?): Boolean = when (kind) {
        null -> false
        Kind.LOCATION_CATACOMBS -> hideCatacombsLocation
        Kind.TIME_ELAPSED -> hideTimeElapsed
        Kind.CLEARED -> hideCleared
        else -> kind in ALWAYS_HIDDEN
    }

    // vanilla order: score desc, ties by holder name
    private val DISPLAY_ORDER = compareByDescending<PlayerScoreEntry> { it.value() }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.owner() }

    internal fun lineText(scoreboard: Scoreboard, entry: PlayerScoreEntry): Component =
        PlayerTeam.formatNameForTeam(scoreboard.getPlayersTeam(entry.owner()), entry.ownerName())

    // per line per frame
    fun shouldHide(line: Component): Boolean = hideLines && hides(plain(line))

    // title drawn separately -> own hook in ScoreboardSidebarMixin
    fun hidesTitle(): Boolean = hideLines

    // pure (testable); single line w/o context; objective task only recognised in visibleEntries
    internal fun hides(raw: String, previous: Kind? = null): Boolean =
        hidesKind(kindOf(raw, previous))

    // used by ScoreboardSidebarMixin; filter here not at draw -> box shrinks, no gaps
    fun visibleEntries(scoreboard: Scoreboard, objective: Objective): Collection<PlayerScoreEntry> {
        val all = scoreboard.listPlayerScores(objective)
        if (!hideLines) {
            shownObjective = null
            return all
        }
        val settings = (if (hideCatacombsLocation) 1 else 0) or (if (hideTimeElapsed) 2 else 0) or (if (hideCleared) 4 else 0)
        val version = io.github.aeterna.gui.HudVersions.scoreboard
        if (version == shownVersion && objective === shownObjective && settings == shownSettings && all.size == shownSize) return shown
        shownVersion = version
        shownObjective = objective
        shownSettings = settings
        shownSize = all.size
        val hidden = HashSet<PlayerScoreEntry>()
        var previous: Kind? = null
        for (entry in all.filter { !it.isHidden }.sortedWith(DISPLAY_ORDER)) {
            val text = plain(lineText(scoreboard, entry))
            val kind = kindOf(text, previous)
            if (hidesKind(kind)) hidden += entry
            previous = kind
        }
        shown = all.filter { it !in hidden }
        return shown
    }

    private var shown: Collection<PlayerScoreEntry> = emptyList()
    private var shownObjective: Objective? = null
    private var shownSettings = -1
    private var shownSize = -1
    // scoreboard version (io.github.aeterna.gui.HudVersions.scoreboard, the single source of truth) the shown set was built at
    private var shownVersion = Int.MIN_VALUE

    @JvmStatic
    fun settingsMask(): Int =
        (if (hideLines) 1 else 0) or
            (if (hideCatacombsLocation) 2 else 0) or
            (if (hideTimeElapsed) 4 else 0) or
            (if (hideCleared) 8 else 0)

    internal fun plain(component: Component): String = component.string.replace(FORMATTING, "").trim()

    // strip every §+char, not just legacy codes: Hypixel salts lines w/ § + non-legacy letter for uniqueness, often mid-word
    // ("Early Summer 19§wth", "The Catac§uombs (F7)"). "§j" alone = blank spacer
    private val FORMATTING = Regex("§.")
}
