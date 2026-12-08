package com.engineerclient.misc

import com.adm.AdmMod.mc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.*
import com.adm.features.impl.dungeon.*
import com.adm.features.impl.dungeon.puzzlesolvers.PuzzleSolvers
import com.adm.features.impl.skyblock.PlayerDisplay
import com.adm.utils.*
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.render.*
import com.adm.utils.skyblock.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.hud.EngineerHudCache
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.multiplayer.PlayerInfo
import net.minecraft.network.chat.Component
import net.minecraft.world.level.GameType
import net.minecraft.world.scores.*
import java.util.IdentityHashMap

object DoorOutline {
    private val outlineOnly = BooleanSetting("Outline Only", false, desc = "Doors are drawn as an outline with no fill. Added by ADM.")
    @JvmStatic fun style(original: BoxStyle) = if (outlineOnly.value) BoxStyle.OUTLINE else original
    fun install() { DoorHighlight.registerSetting(outlineOnly) }
}
object LeapScale {
    private val scaleGetter by lazy { runCatching { LeapMenu::class.java.getDeclaredMethod("getScale").apply { isAccessible = true } }.getOrNull() }
    fun get(): Float = runCatching { scaleGetter?.invoke(LeapMenu) as? Float }.getOrNull() ?: 1f
}
object OnScreen {
    private var moved = IntArray(48)
    @JvmStatic fun hudsOnScreen(draw: Runnable) {
        val w = mc.window.guiScaledWidth; val h = mc.window.guiScaledHeight
        if (w <= 0 || h <= 0) return draw.run()
        val settings = ModuleManager.hudSettingsCache; var n = 0
        for (i in settings.indices) {
            val s = settings[i]; if (!s.isEnabled) continue
            val hud = s.hud; val x = hud.x.coerceIn(0, (w - hud.scaledWidth).coerceAtLeast(0)); val y = hud.y.coerceIn(0, (h - hud.scaledHeight).coerceAtLeast(0))
            if (x == hud.x && y == hud.y) continue
            if (n + 3 > moved.size) moved = moved.copyOf(moved.size * 2)
            moved[n] = i; moved[n + 1] = hud.x; moved[n + 2] = hud.y; n += 3; hud.x = x; hud.y = y
        }
        try { draw.run() } finally { var k = 0; while (k < n) { val hud = settings[moved[k]].hud; hud.x = moved[k + 1]; hud.y = moved[k + 2]; k += 3 } }
    }
}
object ColorPalette : Module("Colors", null, Category.RENDER, "Edit ADM's shared colour palette; settings still on their default colour follow it.") {
    private val palette = arrayOf(
        "Dark Blue" to Colors.MINECRAFT_DARK_BLUE, "Dark Green" to Colors.MINECRAFT_DARK_GREEN, "Dark Aqua" to Colors.MINECRAFT_DARK_AQUA,
        "Dark Red" to Colors.MINECRAFT_DARK_RED, "Dark Purple" to Colors.MINECRAFT_DARK_PURPLE, "Gold" to Colors.MINECRAFT_GOLD,
        "Gray" to Colors.MINECRAFT_GRAY, "Dark Gray" to Colors.MINECRAFT_DARK_GRAY, "Blue" to Colors.MINECRAFT_BLUE,
        "Green" to Colors.MINECRAFT_GREEN, "Aqua" to Colors.MINECRAFT_AQUA, "Red" to Colors.MINECRAFT_RED,
        "Light Purple" to Colors.MINECRAFT_LIGHT_PURPLE, "Yellow" to Colors.MINECRAFT_YELLOW, "White" to Colors.WHITE,
        "Black" to Colors.BLACK, "Transparent" to Colors.TRANSPARENT, "GUI Gray 38" to Colors.gray38, "GUI Gray 26" to Colors.gray26,
    )
    private val originals = palette.map { it.second.copy() }
    private val edits = palette.map { (name, color) -> +ColorSetting(name, color.copy(), true, desc = "ADM's $name.") }
    private var pushed = 0; private var stale = true
    init { on<TickEvent.End> { var h = 1; for (e in edits) h = h * 31 + e.value.rgba; if (h != pushed || stale) { pushed = h; stale = false; sync { edits[it].value } } } }
    override fun onEnable() { super.onEnable(); sync { edits[it].value } }
    override fun onDisable() { super.onDisable(); stale = true; sync { originals[it] } }
    private fun sync(target: (Int) -> Color) {
        for (i in palette.indices) {
            val shared = palette[i].second; val next = target(i); if (shared.rgba == next.rgba) continue; val old = shared.rgba
            shared.hue = next.hue; shared.saturation = next.saturation; shared.brightness = next.brightness; shared.alphaFloat = next.alphaFloat
            for (m in ModuleManager.modules.values) if (m !== this) for (s in m.settings.values) if (s is ColorSetting && s.default === shared && s.value.rgba == old) s.value = shared.copy()
        }
    }
}
object HealthMana {
    private val dropdown = DropdownSetting("Health & Mana Bars", desc = "Shows settings for the health and mana bars.")
    private val hideUnlessLowSetting = BooleanSetting("Hide Health/Mana Above %", false, desc = "Hides the health and mana HUDs and bars until the stat drops below the threshold.").withDependency { dropdown.value }
    private val thresholdSetting = NumberSetting("Threshold", 50, 1..100, 1, desc = "Shown once the stat drops below this percent of max.", unit = "%").withDependency { dropdown.value && hideUnlessLowSetting.value }
    private val healthBar = PlayerDisplay.HUD("Health Bar HUD", "Your health as a filled bar, in ADM's Player Display Health Color.", true, 434, 501, 1.6f) { ex ->
        renderBar(ex, 3000, 4000, ActionBarListener.currentHealth, ActionBarListener.maxHealth, "Health Color", Colors.MINECRAFT_RED, healthBarWidth.value, healthBarHeight.value)
    }.withStateHash { barHash(ActionBarListener.currentHealth, ActionBarListener.maxHealth, "Health Color", Colors.MINECRAFT_RED, healthBarWidth.value, healthBarHeight.value) }.withDependency { dropdown.value }
    private val healthBarWidth = NumberSetting("Health Bar Width", 60, 20..200, 5, desc = "Width of the health bar.").withDependency { dropdown.value }
    private val healthBarHeight = NumberSetting("Health Bar Height", 8, 2..30, 1, desc = "Height of the health bar.").withDependency { dropdown.value }
    private val manaBar = PlayerDisplay.HUD("Mana Bar HUD", "Your mana as a filled bar, in ADM's Player Display Mana Color.", true, 434, 480, 1.6f) { ex ->
        renderBar(ex, 2000, 20000, ActionBarListener.currentMana, ActionBarListener.maxMana, "Mana Color", Colors.MINECRAFT_AQUA, manaBarWidth.value, manaBarHeight.value)
    }.withStateHash { barHash(ActionBarListener.currentMana, ActionBarListener.maxMana, "Mana Color", Colors.MINECRAFT_AQUA, manaBarWidth.value, manaBarHeight.value) }.withDependency { dropdown.value }
    private val manaBarWidth = NumberSetting("Mana Bar Width", 60, 20..200, 5, desc = "Width of the mana bar.").withDependency { dropdown.value }
    private val manaBarHeight = NumberSetting("Mana Bar Height", 8, 2..30, 1, desc = "Height of the mana bar.").withDependency { dropdown.value }
    fun install() {
        healthBar.value.enabled = false; manaBar.value.enabled = false
        for (s in arrayOf(dropdown, hideUnlessLowSetting, thresholdSetting, healthBar, healthBarWidth, healthBarHeight, manaBar, manaBarWidth, manaBarHeight)) PlayerDisplay.registerSetting(s)
    }
    fun hidesCoreHud(hud: HudElement): Boolean {
        if (!PlayerDisplay.enabled || !hideUnlessLowSetting.value) return false
        return when (hud) {
            (PlayerDisplay.settings["Health HUD"] as? HUDSetting)?.value -> aboveThreshold(ActionBarListener.currentHealth, ActionBarListener.maxHealth)
            (PlayerDisplay.settings["Mana HUD"] as? HUDSetting)?.value -> aboveThreshold(ActionBarListener.currentMana, ActionBarListener.maxMana)
            else -> false
        }
    }
    internal fun hideThresholdHash() = if (hideUnlessLowSetting.value) (thresholdSetting.value shl 1) or 1 else 0
    private fun aboveThreshold(cur: Int, max: Int) = hideUnlessLowSetting.value && max > 0 && cur.toFloat() / max >= thresholdSetting.value / 100f
    private fun playerDisplayColor(name: String, fallback: Color) = (PlayerDisplay.settings[name] as? ColorSetting)?.value ?: fallback
    private fun barHash(cur: Int, max: Int, col: String, fb: Color, w: Int, h: Int): Long {
        if (!LocationUtils.isInSkyblock || max == 0 || aboveThreshold(cur, max)) return 0L
        var x = EngineerHudCache.mix(cur.toLong(), max); x = EngineerHudCache.mix(x, playerDisplayColor(col, fb).rgba)
        return EngineerHudCache.mix(EngineerHudCache.mix(x, w), h)
    }
    private fun GuiGraphicsExtractor.renderBar(ex: Boolean, exCur: Int, exMax: Int, cur: Int, max: Int, col: String, fb: Color, w: Int, h: Int): Pair<Int, Int> {
        val c = if (ex) exCur else if (!LocationUtils.isInSkyblock || max == 0 || aboveThreshold(cur, max)) return 0 to 0 else cur
        return statBar(c, if (ex) exMax else max, playerDisplayColor(col, fb), w, h)
    }
    private fun GuiGraphicsExtractor.statBar(current: Int, max: Int, color: Color, width: Int, height: Int): Pair<Int, Int> {
        val pct = if (max <= 0) 0f else (current.toFloat() / max).coerceIn(0f, 1f)
        fill(0, 0, width, height, Colors.BLACK.withAlpha(0.6f).rgba)
        val filled = (width * pct).toInt().let { if (pct > 0f) it.coerceAtLeast(1) else it }
        fill(0, 0, filled, height, color.rgba)
        return width to height
    }
}
object ScoreboardLines {
    @JvmField var hideLines = false; @JvmField var hideAll = false; @JvmField var hideCatacombsLocation = false; @JvmField var hideTimeElapsed = true; @JvmField var hideCleared = true
    enum class Kind { BLANK, DATE, SEASON, CLOCK, LOCATION_CATACOMBS, LOCATION_OTHER, PURSE, BITS, OBJECTIVE, OBJECTIVE_TASK, HYPE, PROTOTYPE_LOBBY, FOOTER, STARTING, TEAMMATE_LOBBY, TEAMMATE_RUN, SOLO, TIME_ELAPSED, KEYS, CLEARED }
    private val ALWAYS_HIDDEN = setOf(Kind.BLANK, Kind.DATE, Kind.SEASON, Kind.CLOCK, Kind.LOCATION_OTHER, Kind.OBJECTIVE, Kind.OBJECTIVE_TASK, Kind.HYPE, Kind.PROTOTYPE_LOBBY, Kind.FOOTER, Kind.STARTING, Kind.SOLO, Kind.KEYS)
    private const val NUM = """\d[\d,.]*"""
    private val KINDS = arrayOf(
        Kind.DATE to Regex("""^\d{2}/\d{2}/\d{2}\s+\S+.*$"""), Kind.SEASON to Regex("""^(?:Early |Late )?(?:Spring|Summer|Autumn|Winter) \d{1,2}(?:st|nd|rd|th)$"""),
        Kind.CLOCK to Regex("""^\d{1,2}:\d{2}(?:am|pm)(?: [☀☽])?$"""), Kind.LOCATION_CATACOMBS to Regex("""^\W*The Catacombs \((?:[FM][1-7]|E)\)$"""),
        Kind.LOCATION_OTHER to Regex("""^\uE067 .+$"""), Kind.PURSE to Regex("""^(?:Purse|Piggy): $NUM(?: \(\+$NUM\))?$"""),
        Kind.BITS to Regex("""^Bits: $NUM(?: \(\+$NUM\))?$"""), Kind.OBJECTIVE to Regex("""^Objective(?: \S)?$"""), Kind.HYPE to Regex("""^Hype: $NUM/$NUM$"""),
        Kind.PROTOTYPE_LOBBY to Regex("""^(?:Games in this lobby are|under heavy development!|Report bugs and leave|feedback at|hypixel\.net/ptl)$"""),
        Kind.FOOTER to Regex("""^www\.hypixel\.net$"""), Kind.STARTING to Regex("""^(?:Starting in|Auto-closing in): .+$"""),
        Kind.TEAMMATE_LOBBY to Regex("""^\[[MHABT]\] \w{1,16} \[Lv\d*\]?$"""), Kind.TEAMMATE_RUN to Regex("""^\[[MHABT]\] \w{1,16} $NUM❤?$"""),
        Kind.SOLO to Regex("""^Solo$"""), Kind.TIME_ELAPSED to Regex("""^Time Elapsed: .+$"""), Kind.KEYS to Regex("""^Keys: .+$"""), Kind.CLEARED to Regex("""^Cleared: $NUM% \($NUM\)$"""),
    )
    internal fun kindOf(text: String, previous: Kind?): Kind? { val t = text.trim(); if (t.isEmpty()) return Kind.BLANK; for ((k, r) in KINDS) if (r.matches(t)) return k; return if (previous == Kind.OBJECTIVE) Kind.OBJECTIVE_TASK else null }
    internal fun hidesKind(kind: Kind?) = when (kind) { null -> false; Kind.LOCATION_CATACOMBS -> hideCatacombsLocation; Kind.TIME_ELAPSED -> hideTimeElapsed; Kind.CLEARED -> hideCleared; else -> kind in ALWAYS_HIDDEN }
    private val DISPLAY_ORDER = compareByDescending<PlayerScoreEntry> { it.value() }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.owner() }
    internal fun lineText(sb: Scoreboard, e: PlayerScoreEntry): Component = PlayerTeam.formatNameForTeam(sb.getPlayersTeam(e.owner()), e.ownerName())
    fun shouldHide(line: Component) = hideLines && hides(plain(line))
    fun hidesTitle() = hideLines
    internal fun hides(raw: String, previous: Kind? = null) = hidesKind(kindOf(raw, previous))
    fun visibleEntries(sb: Scoreboard, obj: Objective): Collection<PlayerScoreEntry> {
        val all = sb.listPlayerScores(obj); if (!hideLines) { shownObjective = null; return all }
        val s = (if (hideCatacombsLocation) 1 else 0) or (if (hideTimeElapsed) 2 else 0) or (if (hideCleared) 4 else 0)
        if (!dirty && obj === shownObjective && s == shownSettings && all.size == shownSize) return shown
        dirty = false; shownObjective = obj; shownSettings = s; shownSize = all.size
        val hidden = HashSet<PlayerScoreEntry>(); var prev: Kind? = null
        for (e in all.filter { !it.isHidden }.sortedWith(DISPLAY_ORDER)) { val k = kindOf(plain(lineText(sb, e)), prev); if (hidesKind(k)) hidden += e; prev = k }
        return all.filter { it !in hidden }.also { shown = it }
    }
    private var shown: Collection<PlayerScoreEntry> = emptyList(); private var shownObjective: Objective? = null; private var shownSettings = -1; private var shownSize = -1; private var dirty = false
    @JvmField @Volatile var version: Int = 0
    @JvmStatic fun settingsMask() = (if (hideLines) 1 else 0) or (if (hideCatacombsLocation) 2 else 0) or (if (hideTimeElapsed) 4 else 0) or (if (hideCleared) 8 else 0)
    @JvmStatic fun markDirty() { dirty = true; version++ }
    private val FORMATTING = Regex("§.")
    internal fun plain(c: Component) = c.string.replace(FORMATTING, "").trim()
}
object TabPuzzles {
    enum class Status { INCOMPLETE, COMPLETED, FAILED }
    data class Slot(val name: String?, val status: Status, val player: String? = null)
    data class Section(val count: Int?, val slots: List<Slot>)
    private class Line(val info: PlayerInfo, val name: Component, val counts: Boolean, val count: Int?, val slot: Slot?)
    private val memo = IdentityHashMap<PlayerInfo, Line>()
    private val LINE_ORDER = compareBy(compareByDescending<PlayerInfo> { it.tabListOrder }.thenBy { it.gameMode == GameType.SPECTATOR }.thenBy { it.team?.name ?: "" }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.profile.name() }) { l: Line -> l.info }
    private val COUNT_LINE = Regex("^Puzzles: \\((\\d+)\\)$"); private val PUZZLE_LINE = Regex("^ (\\w+(?: \\w+)*|\\?\\?\\?): \\[([✖✔✦])] ?(?:\\((\\w+)\\))?$")
    fun read(): Section {
        val infos = mc.connection?.listedOnlinePlayers ?: return Section(null, emptyList())
        if (memo.size > 512) memo.clear(); val hits = ArrayList<Line>()
        for (info in infos) { val name = info.tabListDisplayName ?: continue; val l = memo[info]?.takeIf { it.name === name } ?: lineOf(info, name).also { memo[info] = it }; if (l.counts || l.slot != null) hits += l }
        hits.sortWith(LINE_ORDER); var count: Int? = null; val slots = ArrayList<Slot>()
        for (l in hits) if (l.counts) count = l.count ?: count else slots += l.slot!!
        return Section(count, slots)
    }
    private fun lineOf(info: PlayerInfo, name: Component): Line {
        val text = name.string; COUNT_LINE.find(text)?.let { return Line(info, name, true, it.groupValues[1].toIntOrNull(), null) }
        val m = PUZZLE_LINE.find(text) ?: return Line(info, name, false, null, null)
        return Line(info, name, false, null, Slot(m.groupValues[1].takeUnless { it == "???" }, when (m.groupValues[2]) { "✔" -> Status.COMPLETED; "✖" -> Status.FAILED; else -> Status.INCOMPLETE }, m.groupValues[3].ifEmpty { null }))
    }
    fun overlayLines(s: Section): List<Pair<String, Status?>> {
        val count = maxOf(s.count ?: s.slots.size, s.slots.size)
        return buildList(count + 1) { add("Puzzles($count):" to null); for (slot in s.slots) add((if (slot.status == Status.FAILED) "${slot.name ?: "???"} ✖" else slot.name ?: "???") to slot.status); repeat(count - s.slots.size) { add("???" to Status.INCOMPLETE) } }
    }
}
object PuzzleOverlay {
    private enum class Style(private val label: String) { ADM("ADM"), CLASSIC("Classic"); override fun toString() = label }
    private val mc: Minecraft get() = Minecraft.getInstance()
    private val dropdown = DropdownSetting("Overlay", desc = "Shows settings for the puzzle overlay.")
    private val hud = PuzzleSolvers.HUD("Puzzle Overlay", "The dungeon's puzzles in the tab list's order: green done, orange failed, red not, ??? not found yet.", true, 10, 60, 1f) { ex ->
        val s = if (ex) EXAMPLE else section?.takeIf { shown() } ?: return@HUD 0 to 0; drawRows(s, styleSetting.value == Style.CLASSIC)
    }.withStateHash { if (!shown()) 0L else EngineerHudCache.mix(System.identityHashCode(section).toLong(), styleSetting.value.ordinal or (if (playerNamesSetting.value) 16 else 0)) }.withDependency { dropdown.value }
    private val beforeStartSetting = BooleanSetting("Before Start", true, desc = "Shows before the run starts (dtmap's default).").withDependency { dropdown.value }
    private val duringClearSetting = BooleanSetting("During Clear", true, desc = "Shows during the clear too, until the boss.").withDependency { dropdown.value }
    private val styleSetting = SelectorSetting("Overlay Style", Style.ADM, desc = "ADM: dtmap's list. Classic: the Puzzle HUD.").withDependency { dropdown.value }
    private val playerNamesSetting = BooleanSetting("Overlay Player Names", true, desc = "Shows who solved or failed each puzzle.").withDependency { dropdown.value && styleSetting.value == Style.CLASSIC }
    private var section: TabPuzzles.Section? = null; private var started = false
    private val EXAMPLE = TabPuzzles.Section(3, listOf(TabPuzzles.Slot("Tic Tac Toe", TabPuzzles.Status.COMPLETED), TabPuzzles.Slot("Quiz", TabPuzzles.Status.FAILED, "odtheking"), TabPuzzles.Slot(null, TabPuzzles.Status.INCOMPLETE)))
    private val GREEN = Color(0, 255, 0); private val RED = Color(255, 0, 0); private val ORANGE = Color(255, 150, 0)
    private var linesFor: TabPuzzles.Section? = null; private var linesClassic = false; private var linesNames = false
    private var lines = emptyArray<String>(); private var lineColors = emptyArray<Color>()
    private fun mayShow() = DungeonUtils.inDungeons && !DungeonUtils.inBoss && (if (started) duringClearSetting.value else beforeStartSetting.value || duringClearSetting.value)
    private fun shown() = DungeonUtils.inDungeons && !DungeonUtils.inBoss && if (started) duringClearSetting.value else beforeStartSetting.value
    private fun linesOf(s: TabPuzzles.Section, classic: Boolean): Array<String> {
        val names = classic && playerNamesSetting.value
        if (s === linesFor && classic == linesClassic && names == linesNames) return lines
        linesFor = s; linesClassic = classic; linesNames = names
        if (classic) {
            val count = maxOf(s.count ?: s.slots.size, s.slots.size)
            lines = if (count == 0) emptyArray() else Array(count + 1) { i ->
                if (i == 0) return@Array "§5Puzzles §8(§3$count§8)"; val slot = s.slots.getOrNull(i - 1)
                val (ic, col) = when (slot?.status ?: TabPuzzles.Status.INCOMPLETE) { TabPuzzles.Status.COMPLETED -> "✔" to "§a"; TabPuzzles.Status.FAILED -> "✖" to "§c"; TabPuzzles.Status.INCOMPLETE -> "✦" to "§6" }
                "§e${slot?.name ?: "???"}§8: [$col$ic§8]" + if (names && slot?.player != null) " §7(§6${slot.player}§7)" else ""
            }
        } else {
            val rows = TabPuzzles.overlayLines(s); lines = Array(rows.size) { rows[it].first }
            lineColors = Array(rows.size) { when (rows[it].second) { null -> Colors.WHITE; TabPuzzles.Status.COMPLETED -> GREEN; TabPuzzles.Status.FAILED -> ORANGE; TabPuzzles.Status.INCOMPLETE -> RED } }
        }
        return lines
    }
    private fun GuiGraphicsExtractor.drawRows(s: TabPuzzles.Section, classic: Boolean): Pair<Int, Int> {
        val rows = linesOf(s, classic); if (rows.isEmpty()) return 0 to 0
        val step = if (classic) 12 else mc.font.lineHeight + 2; var w = 0
        for (i in rows.indices) { text(rows[i], 0, i * step, if (classic) Colors.WHITE else lineColors[i], shadow = !classic); w = maxOf(w, mc.font.width(rows[i])) }
        return w to if (classic) rows.size * step else rows.size * step - 2
    }
    fun install() {
        PuzzleSolvers.moveToEnd(listOf("Puzzle Timers", "Draft", "Draft Mode"))
        for (s in arrayOf(dropdown, hud, beforeStartSetting, duringClearSetting, styleSetting, playerNamesSetting)) PuzzleSolvers.registerSetting(s)
        on<LevelEvent.Load> { started = false; section = null }
        on<MessageEvent.Chat> { if (message.contains("Mort: Here, I found this map when I first entered the dungeon.")) started = true }
        on<TickEvent.End> { section = if (PuzzleSolvers.enabled && hud.value.enabled && mayShow()) TabPuzzles.read().takeIf { it != section } ?: section else null }
        SubscribeWhile.add(this, { started = DungeonUtils.inDungeons && SplitsManager.currentSplitName() != null }, { section = null }) {
            PuzzleSolvers.enabled && (beforeStartSetting.value || duringClearSetting.value)
        }
    }
}
