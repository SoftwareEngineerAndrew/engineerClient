package com.engineerclient.splits

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.features.ModuleManager
import com.adm.features.impl.skyblock.Splits
import com.adm.utils.Colors
import com.adm.utils.render.roundedRectOutlined
import com.adm.utils.render.text
import com.adm.utils.skyblock.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.Floor
import com.engineerclient.EngineerClient
import com.engineerclient.hud.EngineerHudCache
import net.minecraft.client.gui.GuiGraphicsExtractor

object SplitsLook {
    private enum class PaceFloor { F7, M7 }
    enum class PaceFrom(private val label: String) { RECENT("Recent Runs"), TARGETS("Targets"); override fun toString() = label }

    private val colourByTime = BooleanSetting("Color Based Off Time", true, desc = "Floor 7 split times coloured by how fast they were (dark green to black), here and in Sub Splits. Off: each time in its split's own colour. Added by engineerClient.")
    private val showPb = BooleanSetting("Show PB", false, desc = "Times that tie or beat your best for that split in gold. Off: they get their colour from the time like any other. Added by engineerClient.").withDependency { colourByTime.value }
    private val shownSplits = DropdownSetting("Shown Splits", desc = "Which splits the HUD shows, each on its own.")
    private fun toggle(name: String, desc: String) = BooleanSetting("Show $name", true, desc = desc).withDependency { shownSplits.value }

    private val showLag = toggle("Lag", "The time lost to lag so far this run (floor 7).")
    private val showPace = toggle("Pace", "The projected finish.")
    private val show300 = BooleanSetting("Show 300", false, desc = "The run time when the score reached 300.").withDependency { shownSplits.value }
    private val runToggles = listOf("Open", "Blood", "Portal", "Enter", "Maxor", "Storm", "Terms", "Goldor", "Necron", "Dragons").associateWith { toggle(it, "The $it split.") }
    private val separate = BooleanSetting("Separate Splits", false, desc = "Each split is its own HUD, placed and linked in the HUD editor.")

    private val separateHuds = listOf("Lag", "Pace", "Open", "Blood", "Portal", "Enter", "Maxor", "Storm", "Terms", "Goldor", "Necron", "Dragons", "Total").mapIndexed { i, name ->
        name to Splits.HUD("$name Split", "The $name split on its own.", false, 10, 10 + i * 10, 1f) { ex -> drawOne(this, name, ex) }
            .withStateHash { hash() }.withDependency { separate.value && shownSplits.value }
    }.toMap()
    private val bossToggles by lazy { dungeonSplits.subList(1, 7).flatten().map { strip(it.name) }.distinct().associateWith { toggle(if (it == "Cleared") "Boss Cleared" else it, "F1-F6: the $it split.") } }
    private val kuudraToggles by lazy { (kuudraT5SplitsGroup + kuudraSplitsGroup).map { strip(it.name) }.filter { it != "Total" }.distinct().associateWith { toggle("Kuudra $it", "Kuudra: the $it split.") } }

    private val colourCode = Regex("§."); private val stripped = HashMap<String, String>()
    private fun strip(s: String): String { stripped[s]?.let { return it }; if (stripped.size >= 256) stripped.clear(); return s.replace(colourCode, "").trim().also { stripped[s] = it } }
    private fun shown(label: String, place: EngineerLook.Place): Boolean {
        val name = strip(label); if (name == "Pace" || name == "Lag") return true
        return if (place == EngineerLook.Place.OTHER) kuudraToggles[name]?.value ?: false else (runToggles[name] ?: bossToggles[name])?.value ?: true
    }

    private val enterAfterEntry = BooleanSetting("Enter After Entry", true, desc = "Only show Enter once you are in the boss.").withDependency { shownSplits.value && runToggles.getValue("Enter").value }
    private val pace = DropdownSetting("Pace", desc = "The target times Pace projects the finish from.")
    private val paceFrom = SelectorSetting("Pace From", PaceFrom.RECENT, desc = "What Pace counts each split still to come as. Recent Runs: your typical time for it, the median of your last 20 (until 5 are kept, its target), so Pace is where this run will likely finish. Targets: the boxes below (or PBs), which add up to faster than you usually run.").withDependency { pace.value }
    private val paceFloor = SelectorSetting("Pace Targets", PaceFloor.F7, desc = "Which floor's targets the boxes below are for. Pace uses the ones for the floor you are on; other floors and Kuudra have no targets, so there Pace is the time so far.").withDependency { pace.value }

    private fun boxes(floor: String, master: Boolean, index: Int) = EngineerLook.targetLabels(master).map { name ->
        StringSetting("$floor $name", "", 12, desc = "How long $name should take on $floor, in seconds (61.5) or minutes (1:01.5). Blank uses your PB for it, shown grayed in the box (on F7 without a PB, its dark green time).", placeholder = "")
            .withDependency { pace.value && paceFloor.value.ordinal == index }
    }
    private val f7 = boxes("F7", false, 0); private val m7 = boxes("M7", true, 1)
    private val fillFromPbs = ActionSetting("Fill From PBs", desc = "Fills the targets shown (F7 or M7) with your PB for each split, fixed from now on (blank boxes follow your PBs as they improve). Each is that split's best ever, so together they add up to faster than any run you have done.") {
        val master = paceFloor.value == PaceFloor.M7; var filled = 0
        (if (master) m7 else f7).forEachIndexed { i, b -> pb(i, master)?.let { b.value = EngineerLook.formatSeconds(it.ms / 1000.0); filled++ } }
        ModuleManager.saveConfigurations()
        EngineerClient.msg(if (filled == 0) "§7No ${if (master) "M7" else "F7"} PBs yet - finish a run first." else "§aFilled §f$filled §atargets from your ${if (master) "M7" else "F7"} PBs.")
    }.withDependency { pace.value }

    fun install() {
        floor7SplitGroup.indexOfFirst { it.regex.pattern.contains("All this, for nothing") }.takeIf { it >= 0 }?.let { floor7SplitGroup[it] = floor7SplitGroup[it].copy(regex = Regex(Regex.escape(SplitTracker.RELICS_PLACED))) }
        SubSplitGrades.byTime = { colourByTime.value }; SubSplitGrades.showBest = { showPb.value }
        val toggles = listOf(showPace, showLag, show300) + runToggles.values + bossToggles.values + kuudraToggles.values
        for (s in listOf(colourByTime, showPb, shownSplits, separate) + separateHuds.values + toggles + listOf(enterAfterEntry, pace, paceFrom, paceFloor) + f7 + m7 + fillFromPbs) Splits.registerSetting(s)
        on<TickEvent.End> {
            val wasOff = separateHuds.values.none { it.value.enabled }
            for ((name, hud) in separateHuds) hud.value.enabled = separate.value && when (name) { "Pace" -> showPace.value; "Lag" -> showLag.value; else -> runToggles[name]?.value ?: true }
            if (wasOff && separate.value && separateHuds.values.none { it.value.link != null }) (Splits.settings["Splits Display HUD"] as? HUDSetting)?.value?.let { d ->
                var above: HudElement? = null
                for (h in separateHuds.values.map { it.value }) { h.scale = d.scale; h.x = d.x; h.y = above?.let { it.y + (9 * it.scale).toInt() } ?: d.y; above?.let { h.linkTo(it) }; above = h }
            }
            if (cached != null && System.nanoTime() - drawnAt > 1_000_000_000L) { cached = null; cachedKey = -1L }
        }
        on<LevelEvent.Load> { at300Level = null; at300 = null }
        SubscribeWhile.add(this, { cached = null; cachedKey = -1L; at300Level = null; at300 = null }) { Splits.enabled }
        (Splits.settings.remove("Keybind") as? KeybindSetting)?.let { ModuleManager.keybindSettingsCache.remove(it) }
        Splits.settings.remove("Boss Entry Split")
        val all = LinkedHashMap(Splits.settings); Splits.settings.clear()
        for (k in listOf(colourByTime.name, showPb.name)) all.remove(k)?.let { Splits.settings[k] = it }
        Splits.settings.putAll(all)
        ModuleManager.loadConfigurations()
        PB_NAMES
    }

    private var failed = false
    @JvmStatic fun render(hud: HudElement, g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int>? {
        if (failed || hud !== (Splits.settings["Splits Display HUD"] as? HUDSetting)?.value) return null
        return try { drawDisplay(g, example) } catch (t: Throwable) { failed = true; EngineerClient.logger.error("[ec] Splits look failed - back to ADM's look for this session", t); null }
    }

    private fun bool(name: String, fallback: Boolean) = (Splits.settings[name] as? BooleanSetting)?.value ?: fallback
    private fun options() = EngineerLook.Options(true, bool("Show 0 splits", false), Splits.showTickTime, enterAfterEntry.value, showPace.value, showLag.value)
    private fun place(): Pair<EngineerLook.Place, Boolean> {
        if (LocationUtils.currentArea != Island.Dungeon) return EngineerLook.Place.OTHER to false
        val floor = DungeonUtils.floor ?: return EngineerLook.Place.DUNGEON to false
        return (if (floor.floorNumber == 7) EngineerLook.Place.FLOOR7 else EngineerLook.Place.DUNGEON) to floor.name.startsWith("M")
    }

    private fun targets(place: EngineerLook.Place, master: Boolean) =
        if (place != EngineerLook.Place.FLOOR7) null else (if (master) m7 else f7).indices.map { i -> (typical(i, master) ?: target(i, master) ?: darkGreen(i, master))?.let { it.ms / 1000.0 } }
    private fun target(i: Int, master: Boolean, bestFn: (String, String) -> Long? = DungeonSplits::bestOf): SplitPace.Clocks? {
        (if (master) m7 else f7).getOrNull(i)?.value?.let { EngineerLook.parseSeconds(it)?.let { s -> return secs(s) } }; return pb(i, master, bestFn)
    }
    fun paceTarget(label: String, master: Boolean, bestFn: (String, String) -> Long? = DungeonSplits::bestOf) =
        SplitPace.ORDER.indexOf(label).takeIf { it >= 0 }?.let { typical(it, master) ?: target(it, master, bestFn) }
    private fun typical(i: Int, master: Boolean) = if (paceFrom.value != PaceFrom.RECENT) null else SplitPace.ALL.getOrNull(i)?.let { DungeonSplits.typical(if (master) "M7" else "F7", it) }

    private fun pb(i: Int, master: Boolean, bestFn: (String, String) -> Long? = DungeonSplits::bestOf): SplitPace.Clocks? {
        val floor = if (master) "M7" else "F7"; val id = SplitPace.ALL.getOrNull(i)?.let { SplitPace.SPLIT_IDS[it] }
        val ours = id?.let { sid -> bestFn(floor, sid)?.takeIf { SubSplitGrades.canBeBest(sid, it, floor) }?.let { SplitPace.clocks(sid, it) } }
        val core = PB_NAMES.getOrNull(i)?.let { Splits.dungeonPBsList[(if (master) Floor.M7 else Floor.F7).ordinal].get(it) }?.let { secs(it.toDouble()) }
            ?.takeIf { c -> if (id != null) SubSplitGrades.canBeBest(id, SubSplitGrades.value(id, c.ms, c.ticks), floor) else c.ms >= 1000 }
        return when { ours == null -> core; core == null -> ours; ours.ms <= core.ms -> ours; else -> core }
    }

    private fun darkGreen(i: Int, master: Boolean) = if (master) null else SplitPace.ORDER.getOrNull(i)?.let { SplitPace.ref(it) }
    private fun secs(s: Double) = SplitPace.Clocks(Math.round(s * 1000), Math.round(s * 20))
    private val placeholderField = runCatching { StringSetting::class.java.getDeclaredField("placeholder").apply { isAccessible = true } }.getOrNull()

    @JvmStatic fun refreshPlaceholders() {
        val field = placeholderField ?: return
        for ((master, boxes) in listOf(false to f7, true to m7)) boxes.forEachIndexed { i, box ->
            val text = pb(i, master)?.let { "PB " + EngineerLook.formatSeconds(it.ms / 1000.0) } ?: darkGreen(i, master)?.let { EngineerLook.formatSeconds(it.ms / 1000.0) + " (no PB)" } ?: ""
            runCatching { field.set(box, text) }
        }
    }

    fun f7Target(name: String) = PB_NAMES.indexOf(name).takeIf { it >= 0 }?.let { targets(EngineerLook.Place.FLOOR7, false)?.getOrNull(it) }
    private val PB_NAMES by lazy { listOf("§2Blood Open", "§bBlood Clear", "§dPortal Entry") + floor7SplitGroup.map { it.name } }

    fun recordBests() {
        val (place, master) = place(); if (place != EngineerLook.Place.FLOOR7) return
        val rows = SplitsManager.currentRows(); if (rows.size <= 1) return
        val floor = if (master) "M7" else "F7"; val limit = rows.size - 1
        var cur = -1; var started = rows[limit].time > 0L; var segCount = 0
        for (i in 0 until limit) { val r = rows[i]; if (!master && strip(r.name) == "Cleared") continue; if (r.isCurrent && cur < 0) cur = segCount; if (r.time > 0L) started = true; segCount++ }
        var segIdx = 0; var f3Ms = 0L; var f3T = 0L
        for (i in 0 until limit) {
            val r = rows[i]; if (!master && strip(r.name) == "Cleared") continue
            if (r.time != 0L && (cur < 0 || segIdx < cur)) SubSplitGrades.MAIN_SPLITS[strip(r.name)]?.let { DungeonSplits.recordBest(floor, it, SubSplitGrades.value(it, r.time, r.tickTime), true) }
            if (segIdx < 3) { f3Ms += r.time; f3T += r.tickTime }
            if (segIdx == 2 && rows.size > 3 && f3Ms != 0L && (cur > 2 || (cur == -1 && started))) DungeonSplits.recordBest(floor, "split.enter", SubSplitGrades.value("split.enter", f3Ms, f3T), true)
            segIdx++
        }
    }

    private fun rows() = SplitsManager.currentRows().map { EngineerLook.Row(it.name, it.time, it.tickTime, it.isCurrent) }
    private fun exampleRows(): List<EngineerLook.Row> {
        val names = listOf("§2Blood Open", "§bBlood Clear", "§dPortal Entry") + floor7SplitGroup.map { it.name } + "§1Total"
        val secs = listOf(59.0, 30.1, 4.2, 25.5, 45.9, 35.0, 3.1, 0.0, 0.0, 0.0)
        return names.mapIndexed { i, n -> EngineerLook.Row(n, (secs[i] * 1000).toLong(), (secs[i] * 20).toLong() - (if (secs[i] > 0) 1 else 0), i == 6) }
    }

    private fun time(l: EngineerLook.Line) = (if (l.graded) l.colour else "§a") + l.time + (l.ticks?.let { " §8(§7$it§8)" } ?: "")

    private class Layout(val lines: List<EngineerLook.Line>, val nameW: Int, val timeW: Int) {
        val names = Array(lines.size) { strip(lines[it].label) }
        val times = Array(lines.size) { time(lines[it]) }; val timeWs = IntArray(lines.size) { EngineerClient.mc.font.width(times[it]) }
        val width = nameW + 8 + timeW
    }

    private var cached: Layout? = null; private var cachedKey = -1L; private var cachedState = 0L; private var drawnAt = 0L
    fun hash(): Long = if (!SplitsManager.showing) 0L else EngineerHudCache.countWhile(SplitsManager.counting) { state() }
    private fun state() = EngineerHudCache.mixLong(EngineerHudCache.mix(SplitsManager.timesHash(), DungeonUtils.floor?.ordinal ?: -1), DungeonSplits.lag() ?: -1L)

    private fun layout(example: Boolean): Layout? {
        val now = System.nanoTime(); drawnAt = now
        val key = now / 50_000_000 * 2 + if (example) 1 else 0; val state = state()
        if (key == cachedKey && state == cachedState) return cached
        return computeLayout(example).also { cached = it; cachedKey = key; cachedState = state }
    }

    private var at300: EngineerLook.Line? = null; private var at300Level: Any? = null
    private fun line300(rows: List<EngineerLook.Row>, opts: EngineerLook.Options): EngineerLook.Line? {
        val level = EngineerClient.mc.level; if (level !== at300Level) { at300Level = level; at300 = null }
        if (at300 == null && DungeonUtils.inDungeons && DungeonUtils.score >= 300) rows.lastOrNull()?.takeIf { it.ms > 0 }?.let {
            at300 = EngineerLook.Line("§c300", "§c", SplitFormat.minutes(it.ms), if (opts.showTicks) SplitFormat.minutes(it.ticks * 50) else null)
        }
        return at300
    }

    private fun computeLayout(example: Boolean): Layout? {
        val (place, master) = if (example) EngineerLook.Place.FLOOR7 to (paceFloor.value == PaceFloor.M7) else place()
        val rows = if (example) exampleRows() else rows(); val opts = options()
        val gradeFn = if (example || place != EngineerLook.Place.FLOOR7) null else { n: String, ms: Long, t: Long, over: Boolean ->
            val floor = if (master) "M7" else "F7"
            SubSplitGrades.MAIN_SPLITS[strip(n)]?.let { id -> SubSplitGrades.colour(id, SubSplitGrades.value(id, ms, t), over, DungeonSplits.bestOf(floor, id), floor, "").takeIf { it.isNotEmpty() } }
        }
        val lines = EngineerLook.lines(rows, opts, place, master, targets(if (example) EngineerLook.Place.FLOOR7 else place, master), gradeFn,
            if (example || place != EngineerLook.Place.FLOOR7 || master) null else DungeonSplits.pace()?.let { it.ms to it.ticks },
            if (example || place != EngineerLook.Place.FLOOR7) null else DungeonSplits.lag()).filterTo(ArrayList()) { shown(it.label, place) }
        if (!example && show300.value && place != EngineerLook.Place.OTHER) line300(rows, opts)?.let { l ->
            lines.add(lines.indexOfFirst { strip(it.label) == "Blood" }.let { if (it >= 0) it + 1 else lines.size }, l)
        }
        if (lines.isEmpty()) return null
        val font = EngineerClient.mc.font; val fixed = bool("Fixed Width", true)
        val rawLabels = if (fixed) EngineerLook.allLabels(rows, opts, place, master).filter { shown(it, place) } + lines.map { it.label } else lines.map { it.label }
        val widest = if (opts.showTicks) "§a59m 59.9s §8(§759m 59.9s§8)" else "§a59m 59.9s"
        return Layout(lines, rawLabels.maxOf { font.width(it) }, maxOf(if (fixed) font.width(widest) else 0, lines.maxOf { font.width(time(it)) }))
    }

    private fun drawLine(g: GuiGraphicsExtractor, layout: Layout, i: Int, y: Int) {
        g.text(layout.lines[i].label, 0, y, Colors.WHITE)
        g.text(layout.times[i], layout.width - layout.timeWs[i], y, Colors.WHITE)
    }

    private fun drawDisplay(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val layout = layout(example) ?: return 0 to 0
        val split = separate.value; var count = 0
        for (i in layout.lines.indices) if (!split || layout.names[i] !in separateHuds) drawLine(g, layout, i, count++ * 9)
        return if (count == 0) 0 to 0 else layout.width to count * 9
    }

    private fun drawOne(g: GuiGraphicsExtractor, name: String, example: Boolean): Pair<Int, Int> {
        if (!separate.value) return 0 to 0; val layout = layout(example) ?: return 0 to 0
        val i = layout.names.indexOf(name)
        if (i < 0) { if (!example) return 0 to 0; g.text("§7$name", 0, 0, Colors.WHITE); return layout.width to 9 }
        drawLine(g, layout, i, 0); return layout.width to 9
    }
}
