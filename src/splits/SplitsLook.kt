package com.engineerclient.splits

import com.engineerclient.EngineerClient
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.ActionSetting
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.clickgui.settings.impl.HUDSetting
import com.adm.clickgui.settings.impl.HudElement
import com.adm.clickgui.settings.impl.KeybindSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.clickgui.settings.impl.StringSetting
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.features.ModuleManager
import com.adm.features.impl.skyblock.Splits
import com.adm.utils.Colors
import com.adm.utils.render.text
import com.adm.utils.skyblock.Island
import com.adm.utils.skyblock.LocationUtils
import com.adm.utils.skyblock.SplitsManager
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.Floor
import com.adm.utils.skyblock.dungeonSplits
import com.adm.utils.skyblock.floor7SplitGroup
import com.adm.utils.skyblock.kuudraSplitsGroup
import com.adm.utils.skyblock.kuudraT5SplitsGroup
import com.engineerclient.hud.EngineerHudCache
import net.minecraft.client.gui.GuiGraphicsExtractor

// splits HUD: ADM Splits in ADM look + Pace/Lag + per-split switches. settings live in ADM Splits module (ADM saves them,
// HUDs keep place); HudElementMixin calls render(). split set stays ADM's
object SplitsLook {

    private enum class PaceFloor { F7, M7 }
    enum class PaceFrom(private val label: String) { RECENT("Recent Runs"), TARGETS("Targets"); override fun toString() = label }

    private val colourByTime = BooleanSetting("Color Based Off Time", true,
        desc = "Floor 7 split times coloured by how fast they were (dark green to black), here and in Sub Splits. Off: each time in its split's own colour. Added by engineerClient.")

    private val showPb = BooleanSetting("Show PB", false,
        desc = "Times that tie or beat your best for that split in gold. Off: they get their colour from the time like any other. Added by engineerClient.")
        .withDependency { colourByTime.value }

    private val shownSplits = DropdownSetting("Shown Splits", desc = "Which splits the HUD shows, each on its own.")

    private fun toggle(name: String, desc: String) = BooleanSetting("Show $name", true, desc = desc).withDependency { shownSplits.value }

    private val showLag = toggle("Lag", "The time lost to lag so far this run (floor 7).")
    private val showPace = toggle("Pace", "The projected finish.")
    private val show300 = BooleanSetting("Show 300", false, desc = "The run time when the score reached 300.").withDependency { shownSplits.value }

    private val runToggles = listOf("Open", "Blood", "Portal", "Enter", "Maxor", "Storm", "Terms", "Goldor", "Necron", "Dragons")
        .associateWith { toggle(it, "The $it split.") }

    private val separate = BooleanSetting("Separate Splits", false, desc = "Each split is its own HUD, placed and linked in the HUD editor.")

    // Separate Splits: HUD per split; lines w/o own HUD (other floors) stay in Splits Display
    private val SEPARATE = listOf("Lag", "Pace", "Open", "Blood", "Portal", "Enter", "Maxor", "Storm", "Terms", "Goldor", "Necron", "Dragons", "Total")
    private val separateHuds = SEPARATE.mapIndexed { i, name ->
        name to Splits.HUD("$name Split", "The $name split on its own.", false, 10, 10 + i * 10, 1f) { example -> drawOne(this, name, example) }
            .withStateHash { hash() }
            .withDependency { separate.value && shownSplits.value }
    }.toMap()
    private val bossToggles by lazy {
        dungeonSplits.subList(1, 7).flatten().map { strip(it.name) }.distinct()
            .associateWith { toggle(if (it == "Cleared") "Boss Cleared" else it, "F1-F6: the $it split.") }
    }
    private val kuudraToggles by lazy {
        (kuudraT5SplitsGroup + kuudraSplitsGroup).map { strip(it.name) }.filter { it != "Total" }.distinct()
            .associateWith { toggle("Kuudra $it", "Kuudra: the $it split.") }
    }

    private val colourCode = Regex("§.")
    private val stripped = HashMap<String, String>()
    private fun strip(s: String): String {
        stripped[s]?.let { return it }
        if (stripped.size >= 256) stripped.clear()
        return s.replace(colourCode, "").trim().also { stripped[s] = it }
    }

    private fun shownName(name: String): Boolean = when (name) {
        "Pace" -> showPace.value
        "Lag" -> showLag.value
        else -> runToggles[name]?.value ?: true
    }

    // first enable: each split HUD stacked under previous, linked, at Splits Display pos
    private fun stackSeparate() {
        if (separateHuds.values.any { it.value.link != null }) return
        val display = (Splits.settings["Splits Display HUD"] as? HUDSetting)?.value ?: return
        var above: HudElement? = null
        for (hud in separateHuds.values.map { it.value }) {
            hud.scale = display.scale
            hud.x = display.x
            hud.y = above?.let { it.y + (LINE * it.scale).toInt() } ?: display.y
            above?.let { hud.linkTo(it) }
            above = hud
        }
    }

    private fun shown(label: String, place: EngineerLook.Place): Boolean {
        val name = strip(label)
        // Pace/Lag switched in options; Kuudra has no Enter
        if (name == "Pace" || name == "Lag") return true
        if (place == EngineerLook.Place.OTHER) return kuudraToggles[name]?.value ?: false
        return (runToggles[name] ?: bossToggles[name])?.value ?: true
    }

    private val enterAfterEntry = BooleanSetting("Enter After Entry", true, desc = "Only show Enter once you are in the boss.")
        .withDependency { shownSplits.value && runToggles.getValue("Enter").value }

    private val pace = DropdownSetting("Pace", desc = "The target times Pace projects the finish from.")

    private val paceFrom = SelectorSetting("Pace From", PaceFrom.RECENT,
        desc = "What Pace counts each split still to come as. Recent Runs: your typical time for it, the median of your last 20 (until 5 are kept, its target), so Pace is where this run will likely finish. Targets: the boxes below (or PBs), which add up to faster than you usually run.")
        .withDependency { pace.value }

    private val paceFloor = SelectorSetting("Pace Targets", PaceFloor.F7,
        desc = "Which floor's targets the boxes below are for. Pace uses the ones for the floor you are on; other floors and Kuudra have no targets, so there Pace is the time so far.")
        .withDependency { pace.value }

    private fun boxes(floor: String, master: Boolean, index: Int) = EngineerLook.targetLabels(master).map { name ->
        StringSetting("$floor $name", "", 12, desc = "How long $name should take on $floor, in seconds (61.5) or minutes (1:01.5). Blank uses your PB for it, shown grayed in the box (on F7 without a PB, its dark green time).", placeholder = "")
            .withDependency { pace.value && paceFloor.value.ordinal == index }
    }

    private val f7 = boxes("F7", false, 0)
    private val m7 = boxes("M7", true, 1)

    private val fillFromPbs = ActionSetting("Fill From PBs", desc = "Fills the targets shown (F7 or M7) with your PB for each split, fixed from now on (blank boxes follow your PBs as they improve). Each is that split's best ever, so together they add up to faster than any run you have done.") {
        fillFromPbs()
    }.withDependency { pace.value }

    // ADM read config before these settings existed -> reread (idempotent: toggles only if saved differs).
    // Look first, Keybind removed (also from ADM keybind cache -> saved key can't toggle Splits)
    fun install() {
        dragonsOnRelics()
        SubSplitGrades.byTime = { colourByTime.value }
        SubSplitGrades.showBest = { showPb.value }
        val toggles = listOf(showPace, showLag, show300) + runToggles.values + bossToggles.values + kuudraToggles.values
        for (s in listOf(colourByTime, showPb, shownSplits, separate) + separateHuds.values + toggles + listOf(enterAfterEntry, pace, paceFrom, paceFloor) + f7 + m7 + fillFromPbs) Splits.registerSetting(s)
        on<TickEvent.End> {
            val wasOff = separateHuds.values.none { it.value.enabled }
            for ((name, hud) in separateHuds) hud.value.enabled = separate.value && shownName(name)
            if (wasOff && separate.value) stackSeparate()
            // undrawn 1s -> drop cache; next draw relayouts anyway
            if (cached != null && System.nanoTime() - drawnAt > 1_000_000_000L) { cached = null; cachedKey = -1L }
        }
        SubscribeWhile.add(this, { cached = null; cachedKey = -1L }) { Splits.enabled }
        (Splits.settings.remove("Keybind") as? KeybindSetting)?.let { ModuleManager.keybindSettingsCache.remove(it) }
        // Show switches replace ADM Boss Entry toggle
        Splits.settings.remove("Boss Entry Split")
        val all = LinkedHashMap(Splits.settings)
        Splits.settings.clear()
        all.remove(colourByTime.name)?.let { Splits.settings[colourByTime.name] = it }
        all.remove(showPb.name)?.let { Splits.settings[showPb.name] = it }
        Splits.settings.putAll(all)
        ModuleManager.loadConfigurations()
        PB_NAMES
    }

    // M7 only: ADM ends Necron / starts "Cleared" (Dragons) on "[BOSS] Necron: All this, for nothing...", dropped in Hypixel
    // 5 Oct 2026 boss update. patch ADM's public F7 split list: last split starts on Wither King first line (after all relics)
    // -> Necron split spans relics, like Sub Splits. F7 never says it: Necron runs to run end
    private fun dragonsOnRelics() {
        val i = floor7SplitGroup.indexOfFirst { it.regex.pattern.contains("All this, for nothing") }
        if (i < 0) return
        floor7SplitGroup[i] = floor7SplitGroup[i].copy(regex = Regex(Regex.escape(SplitTracker.RELICS_PLACED)))
    }

    private fun fillFromPbs() {
        val master = paceFloor.value == PaceFloor.M7
        val boxes = if (master) m7 else f7
        var filled = 0
        boxes.forEachIndexed { i, box ->
            val pb = pb(i, master) ?: return@forEachIndexed
            box.value = EngineerLook.formatSeconds(pb.ms / 1000.0)
            filled++
        }
        ModuleManager.saveConfigurations()
        EngineerClient.msg(if (filled == 0) "§7No ${if (master) "M7" else "F7"} PBs yet - finish a run first." else "§aFilled §f$filled §atargets from your ${if (master) "M7" else "F7"} PBs.")
    }

    private var failed = false
    // resolved once: the map lookup ran on every HUD draw
    private var displaySetting: HUDSetting? = null

    // size as ADM's draw returns; null -> ADM draws (other HUDs, or after one logged error)
    @JvmStatic
    fun render(hud: HudElement, g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int>? {
        if (failed) return null
        val setting = displaySetting ?: (Splits.settings["Splits Display HUD"] as? HUDSetting)?.also { displaySetting = it }
        if (hud !== setting?.value) return null
        return try {
            drawDisplay(g, example)
        } catch (t: Throwable) {
            failed = true
            EngineerClient.logger.error("[ec] Splits look failed - back to ADM's look for this session", t)
            null
        }
    }

    private fun bool(name: String, fallback: Boolean) = (Splits.settings[name] as? BooleanSetting)?.value ?: fallback

    private fun options() = EngineerLook.Options(
        bossEntry = true,
        show0 = bool("Show 0 splits", false),
        showTicks = Splits.showTickTime,
        enterAfterEntry = enterAfterEntry.value,
        showPace = showPace.value,
        showLag = showLag.value,
    )

    private fun place(): Pair<EngineerLook.Place, Boolean> {
        if (LocationUtils.currentArea != Island.Dungeon) return EngineerLook.Place.OTHER to false
        val floor = DungeonUtils.floor ?: return EngineerLook.Place.DUNGEON to false
        val master = floor.name.startsWith("M")
        return (if (floor.floorNumber == 7) EngineerLook.Place.FLOOR7 else EngineerLook.Place.DUNGEON) to master
    }

    // targets in s; null off F7. blank/non-time box follows ADM PB live
    private fun targets(place: EngineerLook.Place, master: Boolean): List<Double?>? {
        if (place != EngineerLook.Place.FLOOR7) return null
        return (if (master) m7 else f7).indices.map { i ->
            (typical(i, master) ?: target(i, master) ?: darkGreen(i, master))?.let { it.ms / 1000.0 }
        }
    }

    // F7/M7 Pace target i (EngineerLook.targetLabels order): box > PB > null
    private fun target(i: Int, master: Boolean): SplitPace.Clocks? {
        (if (master) m7 else f7).getOrNull(i)?.let { box -> EngineerLook.parseSeconds(box.value)?.let { return secs(it) } }
        return pb(i, master)
    }

    // by SplitTracker label: box > PB > null (dark green)
    fun paceTarget(label: String, master: Boolean): SplitPace.Clocks? =
        SplitPace.ORDER.indexOf(label).takeIf { it >= 0 }?.let { typical(it, master) ?: target(it, master) }

    // Pace From Recent Runs: median of recent
    private fun typical(i: Int, master: Boolean): SplitPace.Clocks? {
        if (paceFrom.value != PaceFrom.RECENT) return null
        val label = SplitPace.ALL.getOrNull(i) ?: return null
        return DungeonSplits.typical(if (master) "M7" else "F7", label)
    }

    // PB = faster of Sub Splits best (own tracker/clock) and ADM PB, each only if >= split floor. ADM F7 PBs unreliable:
    // Necron split never ends (waits for line no longer said), old configs may have 0.01s Portal
    private fun pb(i: Int, master: Boolean): SplitPace.Clocks? {
        val floor = if (master) "M7" else "F7"
        val id = SplitPace.ALL.getOrNull(i)?.let { SplitPace.SPLIT_IDS[it] }
        val ours = id?.let { sid -> DungeonSplits.bestOf(floor, sid)?.takeIf { SubSplitGrades.canBeBest(sid, it, floor) }?.let { SplitPace.clocks(sid, it) } }
        val core = PB_NAMES.getOrNull(i)?.let { Splits.dungeonPBsList[(if (master) Floor.M7 else Floor.F7).ordinal].get(it) }
            ?.let { secs(it.toDouble()) }
            ?.takeIf { c -> if (id != null) SubSplitGrades.canBeBest(id, SubSplitGrades.value(id, c.ms, c.ticks), floor) else c.ms >= 1000 }
        return listOfNotNull(ours, core).minByOrNull { it.ms }
    }

    // F7 dark green (SplitPace) = Pace fallback w/o box/PB; none on M7
    private fun darkGreen(i: Int, master: Boolean): SplitPace.Clocks? =
        if (master) null else SplitPace.ORDER.getOrNull(i)?.let { SplitPace.ref(it) }

    private fun secs(s: Double) = SplitPace.Clocks(Math.round(s * 1000), Math.round(s * 20))

    private val placeholderField = runCatching { StringSetting::class.java.getDeclaredField("placeholder").apply { isAccessible = true } }.getOrNull()

    // greyed placeholder in blank boxes = PB or (F7 w/o PB) dark green; run on Click GUI open
    @JvmStatic
    fun refreshPlaceholders() {
        val field = placeholderField ?: return
        for ((master, boxes) in listOf(false to f7, true to m7)) boxes.forEachIndexed { i, box ->
            val text = pb(i, master)?.let { "PB " + EngineerLook.formatSeconds(it.ms / 1000.0) }
                ?: darkGreen(i, master)?.let { EngineerLook.formatSeconds(it.ms / 1000.0) + " (no PB)" } ?: ""
            runCatching { field.set(box, text) }
        }
    }

    fun f7Target(name: String): Double? {
        val i = PB_NAMES.indexOf(name).takeIf { it >= 0 } ?: return null
        return targets(EngineerLook.Place.FLOOR7, false)?.getOrNull(i)
    }

    // ADM PB key = split name incl. colour codes
    private val PB_NAMES by lazy { listOf("§2Blood Open", "§bBlood Clear", "§dPortal Entry") + floor7SplitGroup.map { it.name } }

    // F7 split colour (SubSplitGrades): bands from recorded F7 runs, gold = best (stored w/ sub split bests); M7 gold only
    private fun grade(name: String, ms: Long, ticks: Long, over: Boolean, master: Boolean): String? {
        val id = SubSplitGrades.MAIN_SPLITS[strip(name)] ?: return null
        val floor = if (master) "M7" else "F7"
        val value = SubSplitGrades.value(id, ms, ticks)
        return SubSplitGrades.colour(id, value, over, DungeonSplits.bestOf(floor, id), floor, "")
            .takeIf { it.isNotEmpty() }
    }

    // Called per tick; does the work only when its result can change. recordBest acts only on finished segments, whose
    // ms/ticks are fixed by split times -> SplitsManager.timesHash() changes exactly when a split completes (or the run
    // starts/resets). Plus the floor, Split Location and the saved bests.
    object Bests {
        // A/B: off = rebuild every tick (old path)
        @JvmField @Volatile var onChange = true
        // also rebuild every tick and count saves the change key missed
        @JvmField @Volatile var shadow = false
        @JvmField var runs = 0L
        @JvmField var skipped = 0L
        @JvmField var mismatches = 0L
    }
    private var bestsKey = Long.MIN_VALUE

    fun recordBestsIfChanged() {
        if (!Bests.onChange) { Bests.runs++; recordBests(); return }
        val floor = DungeonUtils.floor
        var k = SplitsManager.timesHash()
        k = k * 31 + LocationUtils.currentArea.ordinal
        k = k * 31 + (floor?.ordinal ?: -1)
        k = k * 31 + Splits.splitLocation.ordinal
        if (floor != null && floor.floorNumber == 7) k = k * 31 + DungeonSplits.bestsStamp(if (floor.name.startsWith("M")) "M7" else "F7")
        if (k != bestsKey) { bestsKey = k; Bests.runs++; recordBests(); return }
        Bests.skipped++
        if (Bests.shadow) {
            val saves = DungeonSplits.bestSaves
            recordBests()
            if (DungeonSplits.bestSaves != saves) {
                Bests.mismatches++
                if (Bests.mismatches <= 20) EngineerClient.logger.warn("[TickWave][SplitsShadow] a best was saved with no split time change")
            }
        }
    }

    // bests kept even when HUD undrawn; only finished splits record, no display lines built
    fun recordBests() {
        if (LocationUtils.currentArea != Island.Dungeon) return
        val floor = DungeonUtils.floor
        if (floor == null || floor.floorNumber != 7) return
        val master = floor.name.startsWith("M")
        val name = if (master) "M7" else "F7"
        EngineerLook.finished(rows(), EngineerLook.Place.FLOOR7, master) { split, ms, ticks ->
            SubSplitGrades.MAIN_SPLITS[strip(split)]?.let { DungeonSplits.recordBest(name, it, SubSplitGrades.value(it, ms, ticks), true) }
        }
    }

    // run left / bests not kept this tick: next check reworks
    fun forgetBests() { bestsKey = Long.MIN_VALUE }

    private fun rows(): List<EngineerLook.Row> =
        SplitsManager.currentRows().map { EngineerLook.Row(it.name, it.time, it.tickTime, it.isCurrent) }

    private fun exampleRows(): List<EngineerLook.Row> {
        val names = listOf("§2Blood Open", "§bBlood Clear", "§dPortal Entry") + floor7SplitGroup.map { it.name } + "§1Total"
        val secs = listOf(59.0, 30.1, 4.2, 25.5, 45.9, 35.0, 3.1, 0.0, 0.0, 0.0)
        return names.mapIndexed { i, n -> EngineerLook.Row(n, (secs[i] * 1000).toLong(), (secs[i] * 20).toLong() - (if (secs[i] > 0) 1 else 0), i == 6) }
    }

    private const val LINE = 9

    private class Layout(val lines: List<EngineerLook.Line>, val nameW: Int, val timeW: Int) {
        val names = Array(lines.size) { strip(lines[it].label) }
        val times = Array(lines.size) { time(lines[it]) }
        val timeWs = IntArray(lines.size) { EngineerClient.mc.font.width(times[it]) }
        val width = nameW + GAP + timeW
    }

    private var cached: Layout? = null
    private var cachedKey = -1L
    private var cachedState = 0L
    private var drawnAt = 0L

    private fun time(l: EngineerLook.Line) = (if (l.graded) l.colour else "§a") + l.time + (l.ticks?.let { " §8(§7$it§8)" } ?: "")

    fun hash(): Long = if (!SplitsManager.showing) 0L else EngineerHudCache.countWhile(SplitsManager.counting) { state() }

    private fun state(): Long {
        val h = EngineerHudCache.mix(SplitsManager.timesHash(), DungeonUtils.floor?.ordinal ?: -1)
        return EngineerHudCache.mixLong(h, DungeonSplits.lagMs())
    }

    // all separate splits request it in same redraw
    private fun layout(example: Boolean): Layout? {
        val now = System.nanoTime()
        drawnAt = now
        val key = now / 50_000_000 * 2 + if (example) 1 else 0
        val state = state()
        if (key == cachedKey && state == cachedState) return cached
        cached = computeLayout(example)
        cachedKey = key
        cachedState = state
        return cached
    }

    private const val SCORE_300 = "§c300"
    private var at300: EngineerLook.Line? = null
    private var at300Level: Any? = null

    // run time when score first hit 300, kept for run
    private fun line300(rows: List<EngineerLook.Row>, opts: EngineerLook.Options): EngineerLook.Line? {
        val level = EngineerClient.mc.level
        if (level !== at300Level) { at300Level = level; at300 = null }
        if (at300 == null && DungeonUtils.inDungeons && DungeonUtils.score >= 300) {
            val total = rows.lastOrNull()?.takeIf { it.ms > 0 } ?: return null
            at300 = EngineerLook.Line(SCORE_300, "§c", SplitFormat.minutes(total.ms), if (opts.showTicks) SplitFormat.minutes(total.ticks * 50) else null)
        }
        return at300
    }

    private fun computeLayout(example: Boolean): Layout? {
        val (place, master) = if (example) EngineerLook.Place.FLOOR7 to (paceFloor.value == PaceFloor.M7) else place()
        val rows = if (example) exampleRows() else rows()
        val opts = options()
        val all = EngineerLook.lines(rows, opts, place, master, targets(if (example) EngineerLook.Place.FLOOR7 else place, master),
            if (example || place != EngineerLook.Place.FLOOR7) null else { n, ms, t, over -> grade(n, ms, t, over, master) },
            if (example || place != EngineerLook.Place.FLOOR7 || master) null else DungeonSplits.pace()?.let { it.ms to it.ticks },
            if (example || place != EngineerLook.Place.FLOOR7) null else DungeonSplits.lag())
        val lines = all.filter { shown(it.label, place) }.toMutableList()
        if (!example && show300.value && place != EngineerLook.Place.OTHER) line300(rows, opts)?.let { l ->
            val blood = lines.indexOfFirst { strip(it.label) == "Blood" }
            lines.add(if (blood >= 0) blood + 1 else lines.size, l)
        }
        if (lines.isEmpty()) return null
        val font = EngineerClient.mc.font

        // Fixed Width: columns sized for max -> no width change mid-run
        val fixed = bool("Fixed Width", true)
        val labels = if (fixed) EngineerLook.allLabels(rows, opts, place, master).filter { shown(it, place) } + lines.map { it.label } else lines.map { it.label }
        val nameW = labels.maxOf { font.width(it) }
        val widest = if (opts.showTicks) "§a59m 59.9s §8(§759m 59.9s§8)" else "§a59m 59.9s"
        val timeW = maxOf(if (fixed) font.width(widest) else 0, lines.maxOf { font.width(time(it)) })
        return Layout(lines, nameW, timeW)
    }

    private fun drawLine(g: GuiGraphicsExtractor, layout: Layout, i: Int, y: Int) {
        g.text(layout.lines[i].label, 0, y, Colors.WHITE)
        g.text(layout.times[i], layout.width - layout.timeWs[i], y, Colors.WHITE)
    }

    // ADM look: name in colour left; real time green, server time gray right
    private fun drawDisplay(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val layout = layout(example) ?: return 0 to 0
        val split = separate.value
        var n = 0
        for (i in layout.lines.indices) {
            if (split && layout.names[i] in separateHuds) continue
            drawLine(g, layout, i, n++ * LINE)
        }
        if (n == 0) return 0 to 0
        return layout.width to n * LINE
    }

    private fun drawOne(g: GuiGraphicsExtractor, name: String, example: Boolean): Pair<Int, Int> {
        if (!separate.value) return 0 to 0
        val layout = layout(example) ?: return 0 to 0
        val i = layout.names.indexOf(name)
        if (i < 0) {
            if (!example) return 0 to 0
            g.text("§7$name", 0, 0, Colors.WHITE)
            return layout.width to LINE
        }
        drawLine(g, layout, i, 0)
        return layout.width to LINE
    }

    private const val GAP = 8

}
