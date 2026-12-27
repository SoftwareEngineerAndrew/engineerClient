package adm.features.splits

import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.kit.Settings
import adm.kit.TableHud
import adm.kit.TableHud.Piece
import adm.kit.TableHud.Table
import adm.line.Core
import adm.line.Moment
import adm.line.Run

// Visual style credit: Splits HUD presets inspired by Odin by odtheking (github.com/odtheking/Odin), Devonian by Synnerz (github.com/Synnerz/devonian), and Skytils by the Skytils team (github.com/Skytils/SkytilsMod). Clean-room implementation.
object Splits : Feature("splits", on = true) {
    class View(val floor: String, val t: List<Moment>, val tick: Int, val ms: Long, val lag: Long)

    // Simple top-level settings shown directly in /adm (matches docs/features.md).
    val style = choiceVal("style", "style", listOf("adm", "odin", "devonian", "skytils"), "adm", visible = true)
    val lagToggle = toggleVal("lag", "lag", true, visible = true)
    val paceToggle = toggleVal("pace", "pace", false, visible = true)

    // Advanced editor settings (visible = false -> edited in SplitsMenu, persisted cleanly in adm.json).
    val rows = textVal("rows", "Rows", Rows.write(Rows.adm))
    val gates = textVal("gates", "Gates", Grades.DEFAULT)
    val slower = colourVal("slower", "Slower", 0xFFFF5555.toInt())
    val pbColour = colourVal("pbColour", "PB colour", 0xFF55FFFF.toInt())
    val sets = textVal("sets", "Sets", "")
    val picks = textVal("picks", "Picks", "")
    val floorTimes = Grades.floors.associateWith { f -> textVal("times_$f", "Times $f", "") }

    // Look & behaviour (left panel of SplitsEditor)
    val show = choiceVal("show", "Show", listOf("all", "reached", "current", "done"), "all")
    val after = choiceVal("after", "After run", listOf("keep", "hide", "fade"), "keep")
    val clock = choiceVal("clock", "Clock", listOf("real", "server", "real (srv)", "srv (real)"), "srv (real)")
    val prio = choiceVal("prio", "Grade by", listOf("server", "real"), "server")
    val format = choiceVal("format", "Time format", TableHud.Clock.styles, TableHud.Clock.styles[0])
    val minutes = toggleVal("minutes", "Minutes", true)
    val decimals = pickVal("decimals", "Decimals", listOf(0.0, 1.0, 2.0), 2.0, min = 0.0, max = 3.0, step = 1.0)
    val minuteDecimals = pickVal("minuteDecimals", "Minute decimals", listOf(0.0, 1.0, 2.0), 1.0, min = 0.0, max = 3.0, step = 1.0)
    val brackets = choiceVal("brackets", "Brackets", listOf("()", "[]", "{}", "none"), "()")
    val sep = choiceVal("sep", "Separator", listOf("none", ":", "-", "->"), "none")
    val align = choiceVal("align", "Align", listOf("left", "right", "split"), "split")
    val pad = numVal("pad", "Padding", 3.0, 0.0, 12.0, 1.0, hints = arrayOf("scrub"))
    val gap = numVal("gap", "Column gap", 6.0, 0.0, 24.0, 1.0, hints = arrayOf("scrub"))
    val lineGap = numVal("lineGap", "Line gap", 1.0, 0.0, 8.0, 1.0, hints = arrayOf("scrub"))
    val shadow = toggleVal("shadow", "Shadow", true, visible = true)
    val bar = toggleVal("bar", "Grade bar", false)
    val background = colourVal("background", "Background", 0x00000000)
    val timeColour = colourVal("timeColour", "Time colour", 0xFFFFFFFF.toInt())
    val secondColour = colourVal("secondColour", "Second clock", 0xFF9A9A9A.toInt())
    val colourTime = toggleVal("colourTime", "Grade colours time", true)
    val diff = choiceVal("diff", "Compare to", listOf("off", "best", "usual", "pace"), "off")
    val bests = toggleVal("bests", "Announce PBs", true)
    val chat = toggleVal("chat", "Print to chat", false)
    val boss = toggleVal("boss", "Show Boss on 7", false)
    val currentHud = toggleVal("currentHud", "Current split HUD", false)
    val hudScale = numVal("hudScale", "HUD scale", 1.0, 0.5, 2.5, 0.1, hints = arrayOf("scrub"))

    // Per-split sub-splits settings (SubsEditor)
    val subRows = Subs.splits.associateWith { id -> textVal("sub_${id}_rows", "Parts $id", Subs.write(Subs.defaults.getValue(id))) }
    val subShow = Subs.splits.associateWith { id -> choiceVal("sub_${id}_show", "Show", listOf("off", "inline", "own HUD"), "off") }
    val subWhen = Subs.splits.associateWith { id -> choiceVal("sub_${id}_when", "When", listOf("during", "after", "always"), "during") }
    val subWhich = Subs.splits.associateWith { id -> choiceVal("sub_${id}_which", "Parts", listOf("all", "current", "done"), "all") }
    val subAhead = Subs.splits.associateWith { id -> toggleVal("sub_${id}_ahead", "Show upcoming", false) }
    val subClock = Subs.splits.associateWith { id -> choiceVal("sub_${id}_clock", "Clock", listOf("same", "real", "server", "real (srv)", "srv (real)"), "same") }
    val subColour = Subs.splits.associateWith { id -> choiceVal("sub_${id}_colour", "Colour", listOf("own", "split", "grade"), "own") }
    val subPrefix = Subs.splits.associateWith { id -> choiceVal("sub_${id}_prefix", "Prefix", listOf("  ", "- ", "| ", "none"), "  ") }
    val subGrade = Subs.splits.associateWith { id -> toggleVal("sub_${id}_grade", "Grade", true) }
    val subSkip = Subs.splits.associateWith { id -> toggleVal("sub_${id}_skip", "Skip 0s", true) }
    val subCount = Subs.splits.associateWith { id -> toggleVal("sub_${id}_count", "Count", true) }
    val subWho = Subs.splits.associateWith { id -> toggleVal("sub_${id}_who", "Who", false) }
    val subMine = Subs.splits.associateWith { id -> toggleVal("sub_${id}_mine", "Mark mine", false) }
    val subChat = Subs.splits.associateWith { id -> toggleVal("sub_${id}_chat", "Chat", false) }

    // Scorecard settings (CardEditor)
    val cardShow = choiceVal("cardShow", "Show", listOf("off", "after run", "always"), "off")
    val cardClock = choiceVal("cardClock", "Clock", listOf("each its best", "server", "real"), "each its best")
    val cardParts = toggleVal("cardParts", "Include parts", true)
    val cardNames = toggleVal("cardNames", "Player names", false)
    val cardDecimals = pickVal("cardDecimals", "Decimals", listOf(0.0, 1.0, 2.0), 2.0, min = 0.0, max = 3.0, step = 1.0)
    val cardGrade = toggleVal("cardGrade", "Grade colours", true)
    val cardChat = toggleVal("cardChat", "Print to chat", false)
    val cardBackground = colourVal("cardBackground", "Background", 0x00000000)
    val cardRows = textVal("cardRows", "Card rows", "open,blood,portal,maxor,storm,terms,goldor,necron,dragons")

    // Cached HUD tables (updated on Run.onChange + settings change)
    var mainTable: Table? = null
        private set
    var currentTable: Table? = null
        private set
    var subTables: Map<String, Table> = emptyMap()
        private set
    var cardTable: Table? = null
        private set

    private var syncing = false
    private val recorded = HashSet<String>()
    private var lastServer = ""
    private var lastRunVersion = -1
    private var lastSettingsVersion = -1
    private var lastEndTick = -1
    private var exampleVer = -1
    private var exampleMainCache: Table? = null
    private var exampleCardCache: Table? = null

    val mainHud = hudElement(
        id = "main",
        label = "Splits",
        phase = HudPhase.BOTH,
        x = 6,
        y = 20,
        enabledWhen = { true },
        stateHash = { if (!Run.here || !adm.line.Core.inDungeon) 0L else tableHash(mainTable) },
    ) { c, example ->
        val t = if (example) exampleMain() else mainTable ?: return@hudElement 0 to 0
        TableHud.draw(c, t)
    }

    val currentHudEl = hudElement(
        id = "current",
        label = "Current split",
        phase = HudPhase.BOTH,
        x = 6,
        y = 160,
        enabledWhen = { currentHud.value },
        stateHash = { if (!Run.here || !adm.line.Core.inDungeon) 0L else tableHash(currentTable) },
    ) { c, example ->
        val t = if (example) {
            val v = Sample.all.firstOrNull()?.view ?: return@hudElement 0 to 0
            val r = rowList().firstOrNull { !it.special && it.on } ?: return@hudElement 0 to 0
            val sp = Spans.of(r.from, r.to, v.t, v.floor, v.tick, v.ms) ?: return@hudElement 0 to 0
            Look.table(listOf(Line(r, sp, null, best(v.floor, r), active = true, clock = r.clock)), emptyList(), freeze = true)
        } else currentTable ?: return@hudElement 0 to 0
        TableHud.draw(c, t)
    }

    val subsHudEl = hudElement(
        id = "subs",
        label = "Sub splits",
        phase = HudPhase.BOTH,
        x = 180,
        y = 20,
        enabledWhen = { subShow.values.any { it.value == "own HUD" } },
        stateHash = {
            if (!Run.here || !adm.line.Core.inDungeon || subTables.isEmpty()) 0L
            else subTables.values.fold(1L) { acc, t -> HudEngine.mix(acc, tableHash(t)) }
        },
    ) { c, example ->
        if (example) {
            val v = Sample.all.firstOrNull()?.view ?: return@hudElement 0 to 0
            val r = rowList().firstOrNull { it.id == "maxor" } ?: return@hudElement 0 to 0
            val sp = Spans.of(r.from, r.to, v.t, v.floor, v.tick, v.ms)
            val lines = partLines(v, r, sp, forceShow = true)
            return@hudElement TableHud.draw(c, Look.table(lines, emptyList(), freeze = true))
        }
        var maxW = 0
        var cy = 0
        for (t in subTables.values) {
            c.push()
            c.move(0f, cy.toFloat())
            val (w, h) = TableHud.draw(c, t)
            c.pop()
            if (w > maxW) maxW = w
            cy += h + 4
        }
        maxW to maxOf(0, cy - 4)
    }

    val cardHudEl = hudElement(
        id = "card",
        label = "Scorecard",
        phase = HudPhase.BOTH,
        x = 280,
        y = 180,
        enabledWhen = { cardShow.value != "off" },
        stateHash = { if (!Run.here || !adm.line.Core.inDungeon) 0L else tableHash(cardTable) },
    ) { c, example ->
        val t = if (example) exampleCard() else cardTable ?: return@hudElement 0 to 0
        TableHud.draw(c, t)
    }

    private fun exampleMain(): Table {
        if (exampleMainCache == null || exampleVer != Settings.version) {
            exampleVer = Settings.version
            val v = Sample.all.firstOrNull()?.view
            exampleMainCache = v?.let { build(it, preview = true) }
            exampleCardCache = v?.let { Card.table(it, preview = true) }
        }
        return exampleMainCache ?: Table(emptyList(), emptyList(), listOf("left"), 0, 0, 0, true, 0, false, emptyList())
    }

    private fun exampleCard(): Table {
        exampleMain()
        return exampleCardCache ?: Table(emptyList(), emptyList(), listOf("left"), 0, 0, 0, true, 0, false, emptyList())
    }

    // 0 Hz when idle or run finished; 20 Hz on server-only live clocks; 60 Hz only when a live real-time clock ticks.
    private fun tableHash(t: Table?): Long {
        if (t == null || t.rows.isEmpty()) return 0L
        var h = HudEngine.mix(0x517CC1B727220A95L, Run.version)
        h = HudEngine.mix(h, Settings.version)
        var hasReal = false
        var hasServer = false
        for (row in t.rows) {
            for (cell in row) {
                for (p in cell) {
                    val clk = p.clock ?: continue
                    if (clk.ticks) hasServer = true else hasReal = true
                }
            }
        }
        if (hasReal) h = HudEngine.mix(h, HudEngine.frame60())
        else if (hasServer) h = HudEngine.mix(h, Core.serverTick)
        return if (h == 0L) 1L else h
    }

    init {
        // Style presets (adm, odin, devonian, skytils)
        style.preset("adm",
            rows to Rows.write(Rows.adm),
            clock to "srv (real)",
            format to TableHud.Clock.styles[0],
            brackets to "()",
            sep to "none",
            align to "split",
            shadow to true,
            bar to true,
            background to 0x60000000,
            colourTime to true,
            minutes to true,
        )
        style.preset("odin",
            rows to Rows.write(Rows.odin),
            clock to "real (srv)",
            format to TableHud.Clock.styles[1],
            brackets to "()",
            sep to ":",
            align to "split",
            shadow to true,
            bar to false,
            background to 0x00000000,
            colourTime to false,
            minutes to true,
        )
        style.preset("devonian",
            rows to Rows.write(Rows.devonian),
            clock to "real (srv)",
            format to TableHud.Clock.styles[0],
            brackets to "()",
            sep to ":",
            align to "left",
            shadow to true,
            bar to false,
            background to 0x00000000,
            colourTime to false,
            minutes to false,
        )
        style.preset("skytils",
            rows to Rows.write(Rows.skytils),
            clock to "real (srv)",
            format to TableHud.Clock.styles[2],
            brackets to "none",
            sep to ":",
            align to "left",
            shadow to true,
            bar to false,
            background to 0x00000000,
            colourTime to false,
            minutes to true,
        )

        // Bidirectional sync between simple /adm toggles (lag, pace) and the row list.
        lagToggle.onChange { on -> syncSpecialRow("lag", on) }
        paceToggle.onChange { on -> syncSpecialRow("pace", on) }
        rows.onChange { syncTogglesFromRows() }
        hudScale.onChange { s -> mainHud.scale = s.toFloat(); mainHud.invalidate() }

        editor(SplitsMenu)
        Run.onChange { onRunChanged() }
        tick {
            if (!Run.here && (mainTable != null || currentTable != null || subTables.isNotEmpty())) {
                mainTable = null
                currentTable = null
                subTables = emptyMap()
                HudEngine.invalidateAll()
            }
            if (Run.here && Run.reached("open") &&
                (lastRunVersion != Run.version || lastSettingsVersion != Settings.version || (mainTable == null && !(Run.over && after.value == "hide")))
            ) {
                rebuildLive()
            }
        }
    }

    private fun syncSpecialRow(id: String, on: Boolean) {
        if (syncing) return
        syncing = true
        try {
            val list = rowList().map { it.copy() }
            val r = list.firstOrNull { it.id == id }
            if (r != null && r.on != on) {
                r.on = on
                rows.value = Rows.write(list)
            }
        } finally {
            syncing = false
        }
    }

    private fun syncTogglesFromRows() {
        if (syncing) return
        syncing = true
        try {
            val list = rowList()
            list.firstOrNull { it.id == "lag" }?.let { if (lagToggle.value != it.on) lagToggle.value = it.on }
            list.firstOrNull { it.id == "pace" }?.let { if (paceToggle.value != it.on) paceToggle.value = it.on }
        } finally {
            syncing = false
        }
    }

    fun rowList(): List<Row> = Rows.read(rows.value).ifEmpty { Rows.adm }
    fun subList(split: String): List<Sub> = Subs.read(subRows.getValue(split).value).ifEmpty { Subs.defaults.getValue(split) }

    fun rowServer(r: Row): Boolean = when (r.clock) {
        "server" -> true
        "real" -> false
        else -> prio.value == "server"
    }

    fun partServer(split: String): Boolean {
        val m = subClock.getValue(split).value
        return when {
            m == "real" -> false
            m == "server" -> true
            m == "same" -> prio.value == "server"
            else -> m.startsWith("srv") || m.startsWith("server")
        }
    }

    fun best(floor: String, r: Row): Double? = History.best(floor, r.id, rowServer(r))

    fun gradeOf(floor: String, r: Row, span: Span, server: Boolean = rowServer(r)): Grade? {
        if (floor.isEmpty() || span.live) return null
        val sec = if (server) span.ticks / 20.0 else span.ms / 1000.0
        return Grades.grade(Sets.active(floor), r.id, sec, Grades.gates(gates.value), slower.value, pbColour.value, History.best(floor, r.id, server))
    }

    fun partGrade(floor: String, sub: Sub, span: Span, server: Boolean): Grade? {
        if (floor.isEmpty() || span.live) return null
        val sec = if (server) span.ticks / 20.0 else span.ms / 1000.0
        return Grades.grade(Sets.active(floor), sub.id, sec, Grades.gates(gates.value), slower.value, pbColour.value, History.best(floor, sub.id, server))
    }

    fun partRow(parent: Row, sub: Sub): Row {
        val pref = subPrefix.getValue(parent.id).value.let { if (it == "none") "" else it }
        val col = when (subColour.getValue(parent.id).value) {
            "split" -> parent.colour
            else -> sub.colour
        }
        return Row(sub.id, pref + sub.name, "", "", col, sub.on)
    }

    fun partLines(v: View, parent: Row, parentSpan: Span?, forceShow: Boolean = false): List<Line> {
        if (parent.id !in Subs.splits) return emptyList()
        val showMode = subShow.getValue(parent.id).value
        if (!forceShow && showMode == "off") return emptyList()
        val whenMode = subWhen.getValue(parent.id).value
        val active = parentSpan?.live == true
        val done = parentSpan != null && !parentSpan.live
        if (!forceShow) {
            when (whenMode) {
                "during" -> if (!active) return emptyList()
                "after" -> if (!done) return emptyList()
            }
        }
        val parts = Subs.of(parent, subList(parent.id), v.t, v.floor, v.tick, v.ms, subAhead.getValue(parent.id).value, subSkip.getValue(parent.id).value)
        val which = subWhich.getValue(parent.id).value
        val filtered = when (which) {
            "current" -> parts.filter { it.span.live }
            "done" -> parts.filter { !it.span.live && it.span.fromTick > 0 }
            else -> parts
        }
        val srv = partServer(parent.id)
        val clk = subClock.getValue(parent.id).value.let { if (it == "same") "" else it }
        val grade = subGrade.getValue(parent.id).value
        val showCount = subCount.getValue(parent.id).value
        val showWho = subWho.getValue(parent.id).value
        val markMine = subMine.getValue(parent.id).value
        val you = Core.youName
        return filtered.map { p ->
            val ahead = p.span.fromTick == 0 && !p.span.live && p.span.ticks == 0 && p.span.ms == 0L
            val g = if (grade && !ahead) partGrade(v.floor, p.sub, p.span, srv) else null
            val r = partRow(parent, p.sub)
            if (subColour.getValue(parent.id).value == "grade" && g != null) r.colour = g.colour
            val bits = mutableListOf<String>()
            if (showCount && p.count.isNotEmpty()) bits += p.count
            if (showWho && p.who.isNotEmpty()) bits += p.who
            if (markMine && you.isNotEmpty() && p.who.equals(you, ignoreCase = true)) bits += "*"
            Line(r, if (ahead) null else p.span, g, null, ahead = ahead, active = p.span.live, note = bits.joinToString(" "), clock = clk, sub = true)
        }
    }

    fun build(v: View, preview: Boolean = false): Table {
        val list = rowList().filter { r ->
            if (!r.on) return@filter false
            if (r.id == "boss" && (v.floor == "F7" || v.floor == "M7")) return@filter boss.value
            r.fits(v.floor)
        }
        val lines = mutableListOf<Line>()
        val times = Sets.active(v.floor)
        val gateCount = Grades.gates(gates.value).size
        for (r in list) {
            when (r.id) {
                "lag" -> {
                    val text = Look.formatMs(v.lag, false)
                    lines += Line(r, null, null, null, text = text, colour = r.colour)
                }
                "pace" -> {
                    val p = paceLine(v, r, times, gateCount)
                    if (p != null) lines += p
                }
                else -> {
                    val sp = Spans.of(r.from, r.to, v.t, v.floor, v.tick, v.ms)
                    val shown = when (show.value) {
                        "reached" -> sp != null
                        "current" -> sp?.live == true
                        "done" -> sp != null && !sp.live
                        else -> true
                    }
                    if (!shown) continue
                    val srv = rowServer(r)
                    val g = sp?.let { gradeOf(v.floor, r, it, srv) }
                    val note = sp?.takeIf { !it.live }?.let { noteFor(v.floor, r, it, srv, g, times, gateCount) } ?: ""
                    val clk = r.clock.ifEmpty { "" }
                    lines += Line(r, sp, g, best(v.floor, r), ahead = sp == null, active = sp?.live == true, note = note, clock = clk)
                    if (r.id in Subs.splits && subShow.getValue(r.id).value == "inline") {
                        lines += partLines(v, r, sp)
                    }
                }
            }
        }
        return Look.table(lines, Look.widest(list), freeze = preview)
    }

    private fun paceLine(v: View, r: Row, times: Times, gateCount: Int): Line? {
        val total = Spans.of("open", "end", v.t, v.floor, v.tick, v.ms) ?: return Line(r, null, null, null, ahead = true)
        val srv = prio.value == "server"
        val phaseRows = rowList().filter { !it.special && it.id != "total" && it.id != "enter" && it.id != "boss" && it.fits(v.floor) }
        var remaining = 0.0
        var anyTarget = false
        for (pr in phaseRows) {
            val sp = Spans.of(pr.from, pr.to, v.t, v.floor, v.tick, v.ms)
            if (sp != null && !sp.live) continue
            val target = Grades.target(times, pr.id, gateCount, srv) ?: continue
            anyTarget = true
            val elapsed = if (sp == null) 0.0 else if (srv) sp.ticks / 20.0 else sp.ms / 1000.0
            remaining += maxOf(0.0, target - elapsed)
        }
        if (!anyTarget) return Line(r, null, null, null, text = "-", colour = r.colour)
        val elapsedTotal = if (srv) total.ticks / 20.0 else total.ms / 1000.0
        val projected = elapsedTotal + remaining
        val targetTotal = Grades.target(times, "total", gateCount, srv)
        val diffText = targetTotal?.let { Look.paceDiff(projected - it).first } ?: ""
        return Line(r, null, null, null, text = Look.formatMs((projected * 1000).toLong()), colour = r.colour, note = diffText)
    }

    private fun noteFor(floor: String, r: Row, span: Span, server: Boolean, grade: Grade?, times: Times, gateCount: Int): String {
        if (grade?.pb == true) return "PB"
        val mode = diff.value
        if (mode == "off") return ""
        val sec = if (server) span.ticks / 20.0 else span.ms / 1000.0
        val ref = when (mode) {
            "best" -> History.best(floor, r.id, server) ?: Defaults.best(floor, r.id)
            "usual" -> History.median(floor, r.id, server) ?: Defaults.median(floor, r.id)
            "pace" -> Grades.target(times, r.id, gateCount, server)
            else -> null
        } ?: return ""
        return Look.paceDiff(sec - ref).first
    }

    fun currentView(): View = View(Run.floor, Run.timeline.toList(), Core.serverTick, Core.ms, Run.lagMs())

    private fun onRunChanged() {
        if (Run.server != lastServer) {
            lastServer = Run.server
            recorded.clear()
            lastEndTick = -1
        }
        val v = currentView()
        recordFinished(v)
        rebuildLive(v)
        mainHud.invalidate()
    }

    private fun recordFinished(v: View) {
        if (v.floor.isEmpty()) return
        val list = rowList()
        for (r in list) {
            if (r.special || !r.fits(v.floor)) continue
            if (r.id in recorded) continue
            val sp = Spans.of(r.from, r.to, v.t, v.floor, v.tick, v.ms) ?: continue
            if (sp.live || !sp.sure) continue
            recorded += r.id
            val srv = rowServer(r)
            val (pb, was) = History.record(v.floor, r.id, sp.ms, sp.ticks, srv)
            val nowSec = if (srv) sp.ticks / 20.0 else sp.ms / 1000.0
            if (chat.value || (pb && bests.value)) {
                val pieces = mutableListOf(
                    Piece("${r.name}: ", r.colour),
                    Piece(Look.format(sp, srv), 0xFFFFFFFF.toInt()),
                )
                if (pb && was != null) {
                    pieces += Piece("  PB (${History.diff(nowSec, was)})", pbColour.value)
                }
                TableHud.chat(pieces)
            }
        }
        // Record completed sub-splits
        for (splitId in Subs.splits) {
            val parent = list.firstOrNull { it.id == splitId } ?: continue
            val srv = partServer(splitId)
            val parts = Subs.of(parent, subList(splitId), v.t, v.floor, v.tick, v.ms, ahead = false, skipEmpty = subSkip.getValue(splitId).value)
            for (p in parts) {
                if (p.span.live || !p.span.sure || p.sub.id in recorded) continue
                recorded += p.sub.id
                History.record(v.floor, p.sub.id, p.span.ms, p.span.ticks, srv)
                if (subChat.getValue(splitId).value) {
                    TableHud.chat(listOf(Piece("${parent.name} / ${p.sub.name}: ", p.sub.colour), Piece(Look.format(p.span, srv), 0xFFFFFFFF.toInt())))
                }
            }
        }
        // Print end-of-run scorecard to chat once
        val end = v.t.lastOrNull { it.what == "end" }
        if (end != null && end.tick != lastEndTick) {
            lastEndTick = end.tick
            if (cardChat.value) {
                for (line in Card.chatLines(v)) TableHud.chat(line)
            }
        }
    }

    fun rebuildLive(v: View = currentView()) {
        lastRunVersion = Run.version
        lastSettingsVersion = Settings.version
        if (!Run.here || !Run.reached("open")) {
            mainTable = null
            currentTable = null
            subTables = emptyMap()
            cardTable = if (cardShow.value == "always" && v.t.any { it.what == "end" }) Card.table(v) else null
            return
        }
        if (Run.over && after.value == "hide") {
            mainTable = null
            currentTable = null
        } else {
            mainTable = build(v, preview = false)
            currentTable = if (!currentHud.value) null else {
                val active = rowList().firstOrNull { !it.special && it.on && it.fits(v.floor) && Spans.of(it.from, it.to, v.t, v.floor, v.tick, v.ms)?.live == true }
                active?.let { r ->
                    val sp = Spans.of(r.from, r.to, v.t, v.floor, v.tick, v.ms)!!
                    Look.table(listOf(Line(r, sp, null, best(v.floor, r), active = true, clock = r.clock)), emptyList(), freeze = false)
                }
            }
        }
        val subsMap = LinkedHashMap<String, Table>()
        for (id in Subs.splits) {
            if (subShow.getValue(id).value != "own HUD") continue
            val parent = rowList().firstOrNull { it.id == id } ?: continue
            val sp = Spans.of(parent.from, parent.to, v.t, v.floor, v.tick, v.ms)
            val lines = partLines(v, parent, sp)
            if (lines.isNotEmpty()) subsMap[id] = Look.table(lines, emptyList(), freeze = false)
        }
        subTables = subsMap
        cardTable = when (cardShow.value) {
            "after run" -> if (Run.over) Card.table(v) else null
            "always" -> if (Run.over) Card.table(v) else null
            else -> null
        }
    }
}

class Sample(val name: String, val view: Splits.View) {
    companion object {
        private val names = listOf("You", "P2", "P3", "P4", "P5")

        val all: List<Sample> by lazy {
            val stream = Sample::class.java.getResourceAsStream("/splits/samples.txt") ?: return@lazy emptyList()
            val out = mutableListOf<Sample>()
            var name = ""
            var floor = "F7"
            var tick = 0
            var ms = 0L
            var lag = 0L
            var moments = mutableListOf<Moment>()
            fun flush() {
                if (name.isNotEmpty()) out += Sample(name, Splits.View(floor, moments.toList(), tick, ms, lag))
            }
            fun who(raw: String): String {
                var r = raw
                for (i in names.indices) r = r.replace("{p$i}", names[i])
                return r
            }
            for (line in stream.bufferedReader().readLines()) {
                val p = line.trim().split(' ')
                if (p.isEmpty() || p[0].isEmpty()) continue
                if (p[0] == "sample" && p.size >= 6) {
                    flush()
                    name = p[1]
                    floor = p[2]
                    tick = p[3].toInt()
                    ms = p[4].toLong()
                    lag = p[5].toLong()
                    moments = mutableListOf()
                } else if (p[0] == "m" && p.size >= 4) {
                    moments += Moment(p[2].toInt(), p[3].toLong(), p[1], who(p.drop(4).joinToString(" ")))
                }
            }
            flush()
            out
        }
    }
}
