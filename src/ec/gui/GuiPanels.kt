package com.engineerclient.gui

import adm.ec.AdmMod.mc
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.features.ModuleManager
import adm.ec.settings.RenderableSetting
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.ActionSetting
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.StringSelectorSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.utils.Color
import adm.ec.utils.Color.Companion.brighter
import adm.ec.utils.Color.Companion.darker
import adm.ec.utils.render.Corners
import adm.ec.utils.render.roundedRect
import adm.ec.utils.render.roundedShadow
import adm.kit.Settings
import adm.kit.menu.Layout
import adm.kit.menu.MenuHost
import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object Placement {
    // kept out of panels, opened on their own
    val HIDDEN = setOf("POV Previews")

    val PANELS = listOf("Dungeon", "Boss", "M4", "Player", "Visuals", "Engine", "Client")

    fun home(name: String): Pair<Int, Int> {
        val i = PANELS.indexOf(name).coerceAtLeast(0)
        return Panel.home(i, PANELS.size)
    }

    private val lists = listOf(
        "Dungeon" to listOf(
            "Dungeon Map", "Clear Info", "Sub Splits", "BR Roles",
            "Secret Clicked", "Secret Ping", "Dungeon Waypoints", "Door Highlight", "Highlight",
            "Puzzle Solvers", "Blood Camp", "Better Party Finder", "Dungeon Queue",
            "Leap Menu", "Croesus", "Salvage Overlay", "Refill",
            "Positional Messages", "Crit Highlights", "Dungeonbreaker", "Mimic",
            "Class Colors", "Class Warning", "Blessing Display", "ADR",
            "Clear Gallery", "POV Previews", "LCM Mini Warning",
        ),
        "Boss" to listOf(
            "Wither Dragons", "Relics", "Terminal GUIs", "Terminal Section",
            "Devices", "Tick Timers", "EE Highlight", "Recore",
            "Melody Message", "Storm Last Breath", "Boss Dead",
            "Invincibility Timer", "Mask Warning", "Livid Solver",
            "Terracotta Timer", "Agro Sphere", "Explosive Shot", "ADS",
        ),
        "M4" to listOf(
            "Bear Timer", "Block Overkill", "Hide Crowd", "Hide Spirit Tags",
            "M4 Highlight", "M4 Titles", "M4 Waypoints", "Mob Counter",
            "Rabbits", "Stun Timer",
        ),
        "Player" to listOf(
            "Etherwarp", "Legit Zpew", "Camera", "Item Animations",
            "Item Tweaks", "Item Protection", "Enchant Colors", "Arrows",
            "Ragnarock", "GyroWand", "Mage Beam", "PlayerDisplay",
            "PlayerSize", "PetDisplay", "SlotBinds", "SpringBoots",
            "MenuKeybinds", "AbilityKeybind", "ChatCommands", "Command Aliases",
            "50 Ping Menus", "Search Bar", "Random Stuff",
        ),
        "Visuals" to listOf(
            "Visibility", "Block Overlay", "Boss Bar", "Sounds",
            "Scrollable Tooltip", "Pack Disabler", "Custom Textures",
            "Colors", "Block Instaclear", "Lag Warning",
        ),
        "Engine" to listOf(
            "Performance", "Render Engine", "Chunk Build Engine",
            "Entity Engine", "Hook Engine", "Item & Name Tag Engine",
            "Tick Engine", "World Overlays", "Terrain Draw",
            "Chunk Culling", "Entity Culling", "Particle Culling",
        ),
    )

    private val byName: Map<String, String> = lists.flatMap { (panel, names) -> names.map { it to panel } }.toMap()

    private val ORDERED = PANELS.toSet()

    fun rank(module: Module): Int {
        if (of(module) !in ORDERED) return 0
        return order.indexOf(module.name).let { if (it < 0) Int.MAX_VALUE else it }
    }

    private val order: List<String> by lazy { lists.flatMap { it.second } }

    fun of(module: Module): String {
        when (module.category.name) {
            "Performance" -> return byName[module.name] ?: "Engine"
        }
        byName[module.name]?.let { return it }
        return when (module.category) {
            Category.DUNGEON -> "Dungeon"
            Category.FLOOR7, Category.BOSS -> "Boss"
            Category.RENDER -> "Visuals"
            Category.PERFORMANCE, Category.DEV -> "Engine"
            else -> "Player"
        }
    }
}

class ModuleView(
    val name: String,
    val description: String,
    private val isEnabled: () -> Boolean,
    private val onToggle: () -> Unit,
    val views: List<SettingView>,
) {
    constructor(module: Module) : this(
        name = module.name,
        description = module.description,
        isEnabled = { module.enabled },
        onToggle = { module.toggle() },
        views = module.settings.filterIsInstance<RenderableSetting<*>>().map(SettingView::of),
    )

    val enabled: Boolean get() = isEnabled()
    var expanded = false
    private val expand = Anim(250f)
    private val toggled = Anim(150f, enabled)
    private val hover = Anim(150f)
    private val shown = Anim(150f, true)

    private var shownP = 1f
    private var expandP = 0f
    private val settingP = FloatArray(views.size)
    private var settingsHeight = -1

    private var nameX = 0
    private var minusX = 0
    private var plusX = 0
    private var headerT = -1f
    private var headerH = -1f
    private var headerAccent = 0
    private var headerColor = 0

    fun layout() {
        nameX = (Theme.WIDTH - mc.font.width(name)) / 2
        minusX = Theme.WIDTH - Theme.PAD - mc.font.width("-")
        plusX = Theme.WIDTH - Theme.PAD - mc.font.width("+")
    }

    private var matchQuery: String? = null
    private var nameMatch = true
    private var settingMatch: Set<SettingView> = emptySet()

    private fun match(query: String) {
        if (query == matchQuery) return
        matchQuery = query
        nameMatch = query.isEmpty() || name.contains(query, true)
        // settings match even when the module name does: "door" must reveal Highlight Normal Doors inside Door Highlight
        settingMatch = if (query.isEmpty()) emptySet() else {
            val found = HashSet<RenderableSetting<*>>()
            for (v in views) {
                val s = v.setting
                if (s.hidden || !s.name.contains(query, true)) continue
                // a matching dropdown brings the settings inside it
                if (s is adm.ec.settings.impl.DropdownSetting) { found += s; found += s.children.filterIsInstance<RenderableSetting<*>>() } else found += s
            }
            views.filter { it.setting in found && !it.setting.hidden }.toSet()
        }
    }

    val matches get() = matchQuery.isNullOrEmpty() || nameMatch || settingMatch.isNotEmpty()

    fun measure(query: String, openMatches: Boolean): Int {
        match(query)
        shownP = shown.update(nameMatch || settingMatch.isNotEmpty())
        expandP = expand.update(views.isNotEmpty() && (expanded || (openMatches && settingMatch.isNotEmpty())))
        // collapsed+settled: settings add no height, defer their animations until open
        if (expandP > 0f || settingsHeight < 0) {
            settingsHeight = 0
            for (i in views.indices) {
                val v = views[i]
                settingP[i] = v.shown.update(if (settingMatch.isEmpty()) v.setting.isVisible else v in settingMatch)
                settingsHeight += (v.height() * settingP[i]).roundToInt()
            }
        }
        return ((Theme.MODULE + settingsHeight * expandP) * shownP).roundToInt()
    }

    fun draw(ui: Ui, x: Int, y: Int, height: Int) {
        if (height <= 0) return
        if (shownP >= 1f && expandP <= 0f) {
            header(ui, x, y)
            return
        }
        ui.clipped(x, y, x + Theme.WIDTH, y + height) {
            header(ui, x, y)
            if (expandP <= 0f) return@clipped
            var sy = y + Theme.MODULE
            ui.clipped(x, sy, x + Theme.WIDTH, sy + (settingsHeight * expandP).roundToInt()) {
                views.forEachIndexed { i, v ->
                    val p = settingP[i]
                    if (p <= 0f) return@forEachIndexed
                    val full = v.height()
                    val h = (full * p).roundToInt()
                    if (h > 0) {
                        if (ui.hovered(x, sy, x + Theme.WIDTH, sy + h)) AdmClickGui.hoveredView = v
                        if (p < 1f) ui.clipped(x, sy, x + Theme.WIDTH, sy + h) { v.draw(ui, x, sy) } else v.draw(ui, x, sy)
                    }
                    sy += h
                }
            }
        }
    }

    private fun header(ui: Ui, x: Int, y: Int) {
        val t = toggled.update(enabled)
        val h = hover.update(ui.hovered(x, y, x + Theme.WIDTH, y + Theme.MODULE))
        val accent = Theme.accent.rgba
        // colour changes only during animation or accent change
        if (t != headerT || h != headerH || accent != headerAccent) {
            headerT = t; headerH = h; headerAccent = accent
            var color = blend(Theme.background.rgba, accent, t)
            if (h > 0f) color = blend(color, blend(Theme.background.brighter(1.4f).rgba, Theme.accent.darker(0.8f).rgba, t), h)
            headerColor = color
        }
        ui.g.fill(x, y, x + Theme.WIDTH, y + Theme.MODULE, headerColor)
        ui.text(name, x + nameX, y + (Theme.MODULE - 8) / 2)
        if (views.isNotEmpty()) ui.text(if (expanded) "-" else "+", x + if (expanded) minusX else plusX, y + (Theme.MODULE - 8) / 2, 0x80FFFFFF.toInt())
        ui.tooltip(x, y, x + Theme.WIDTH, y + Theme.MODULE, description)
        ui.click(x, y, x + Theme.WIDTH, y + Theme.MODULE, right = { if (views.isNotEmpty()) expanded = !expanded }) { onToggle() }
    }

    companion object {
        private fun fmtPick(d: Double): String = if (d == Math.floor(d)) d.toLong().toString() else d.toString()

        fun forFeature(displayName: String, feature: adm.kit.Feature): ModuleView {
            val bridged = ArrayList<SettingView>()
            for (s in feature.settings.values) {
                if (!s.visible) continue
                val proxy: RenderableSetting<*> = when (s) {
                    is adm.kit.Toggle -> object : BooleanSetting(s.label, s.default) {
                        override var value: Boolean
                            get() = s.value
                            set(v) { s.value = v }
                    }
                    is adm.kit.Choice -> object : StringSelectorSetting(s.label, s.default, s.options) {
                        override var value: String
                            get() = s.value
                            set(v) { s.pick(v) }
                    }
                    is adm.kit.Num -> object : NumberSetting<Double>(s.label, s.default, s.min, s.max, s.step) {
                        override var value: Double
                            get() = s.value
                            set(v) { s.value = s.snap(v) }
                    }
                    is adm.kit.Pick -> {
                        val labels = s.numOptions.map(::fmtPick)
                        val labelToVal = s.numOptions.associateBy(::fmtPick)
                        object : StringSelectorSetting(s.label, fmtPick(s.default), labels) {
                            override var value: String
                                get() = fmtPick(s.value)
                                set(v) { labelToVal[v]?.let { s.value = it } }
                        }
                    }
                    is adm.kit.Colour -> object : ColorSetting(s.label, Color(s.default), allowAlpha = true) {
                        override var value: Color
                            get() = Color(s.value)
                            set(v) { s.value = v.rgba }
                    }
                    is adm.kit.Text -> object : StringSetting(s.label, s.default) {
                        override var value: String
                            get() = s.value
                            set(v) { s.value = v }
                    }
                    else -> if (s.options.isNotEmpty()) {
                        object : StringSelectorSetting(s.label, s.default.toString(), s.options) {
                            override var value: String
                                get() = s.value.toString()
                                set(v) { s.load(v) }
                        }
                    } else continue
                }
                s.shownWhen?.let { pred -> proxy.withDependency(pred) }
                bridged += SettingView.of(proxy)
            }
            MenuHost.editors[feature.id]?.let { editor ->
                bridged += SettingView.of(
                    ActionSetting("Open Editor", desc = "Open the full $displayName editor.") {
                        AdmClickGui.openKitEditor(editor)
                    }
                )
            }
            return ModuleView(
                name = displayName,
                description = "",
                isEnabled = { feature.enabled },
                onToggle = { feature.enabled = !feature.enabled },
                views = bridged,
            )
        }
    }
}

class Panel(val name: String, val modules: List<ModuleView>, defaultX: Int, defaultY: Int, dataKey: String = name) {
    val data: PanelData = panelPositions.getOrPut(dataKey) { PanelData(defaultX, defaultY) }
    private val extend = Anim(250f, data.extended)
    private var scroll = 0f
    private val smooth = Follow(0f)
    private var maxScroll = 0
    var bounds = Rect(0, 0, 0, 0)
        private set
    private val title = "§l$name"
    private var titleX = 0
    private val heights = IntArray(modules.size)
    private var open = data.extended

    fun layout() {
        titleX = (Theme.WIDTH - mc.font.width(title)) / 2
        for (m in modules) m.layout()
    }

    fun scrollBy(amount: Double) {
        if (!open) return
        scroll = (scroll - amount.toFloat() * 24f).coerceIn(0f, maxScroll.toFloat())
    }

    fun draw(ui: Ui, vw: Int, vh: Int, query: String, openMatches: Boolean) {
        val x = data.x.coerceIn(0, maxX(vw))
        val y = data.y.coerceIn(0, maxY(vh))
        var total = 0
        for (i in modules.indices) { heights[i] = modules[i].measure(query, openMatches); total += heights[i] }
        // a closed panel opens while the search has a match in it
        open = data.extended || query.isNotEmpty() && modules.any { it.matches }
        val ext = extend.update(open)
        val room = max(MIN_LIST, vh - y - Theme.ROW - Theme.CAP - 4)
        val visible = min(total, room)
        maxScroll = max(0, total - visible)
        scroll = scroll.coerceIn(0f, maxScroll.toFloat())
        val offset = smooth.update(scroll).roundToInt()
        val shown = (visible * ext).roundToInt()
        val bottom = y + Theme.ROW + shown + Theme.CAP
        bounds = Rect(x, y, x + Theme.WIDTH, bottom)

        ui.g.roundedShadow(x, y, x + Theme.WIDTH, bottom, Theme.shadow, Theme.RADIUS, 2f)
        ui.hit(x, y, x + Theme.WIDTH, bottom) { _, _, _ -> true }

        ui.g.roundedRect(x, y, x + Theme.WIDTH, y + Theme.ROW, Theme.background.rgba, TOP)
        ui.text(title, x + titleX, y + (Theme.ROW - 8) / 2)
        ui.hit(x, y, x + Theme.WIDTH, y + Theme.ROW) { button, mx, my ->
            when (button) {
                InputConstants.MOUSE_BUTTON_RIGHT -> {
                    data.extended = !data.extended
                    scroll = 0f
                    Panel.savePositions()
                }
                InputConstants.MOUSE_BUTTON_LEFT -> {
                    val grabX = mx - x
                    val grabY = my - y
                    AdmClickGui.drag({ dx, dy ->
                        data.x = (dx - grabX).toInt().coerceIn(0, maxX(vw))
                        data.y = (dy - grabY).toInt().coerceIn(0, maxY(vh))
                    }) { Panel.savePositions() }
                }
                else -> return@hit false
            }
            true
        }

        var lastShown: ModuleView? = null
        if (shown > 0) ui.clipped(x, y + Theme.ROW, x + Theme.WIDTH, y + Theme.ROW + shown) {
            ui.g.fill(x, y + Theme.ROW, x + Theme.WIDTH, y + Theme.ROW + shown, Theme.background.rgba)
            var my = y + Theme.ROW - offset
            modules.forEachIndexed { i, m ->
                val h = heights[i]
                if (h > 0) lastShown = m
                if (h > 0 && my + h > y + Theme.ROW && my < y + Theme.ROW + shown) m.draw(ui, x, my, h)
                my += h
            }
            if (maxScroll > 0) {
                val barH = max(12, shown * visible / total)
                val barY = y + Theme.ROW + ((shown - barH) * (offset.toFloat() / maxScroll)).roundToInt()
                ui.g.roundedRect(x + Theme.WIDTH - 3, barY, x + Theme.WIDTH - 1, barY + barH, Theme.accent.rgba, 1f)
            }
        }

        val accented = shown > 0 && offset >= maxScroll && lastShown?.enabled == true
        ui.g.roundedRect(x, bottom - Theme.CAP, x + Theme.WIDTH, bottom, (if (accented) Theme.accent else Theme.background).rgba, BOTTOM)
    }

    private fun maxX(vw: Int) = max(0, vw - Theme.WIDTH)
    private fun maxY(vh: Int) = max(0, vh - Theme.ROW - Theme.CAP - MIN_LIST)

    data class PanelData(var x: Int, var y: Int, var extended: Boolean = true)

    companion object {
        const val MIN_LIST = 72
        private const val POS_VERSION = 2
        private val ALL = Corners(Theme.RADIUS)
        private val TOP = Corners(Theme.RADIUS, Theme.RADIUS, 0f, 0f)
        private val BOTTOM = Corners(0f, 0f, Theme.RADIUS, Theme.RADIUS)
        private val panelPositions = HashMap<String, PanelData>()
        private var positionsLoaded = false

        fun home(index: Int, totalPanels: Int, vw: Int = 960): Pair<Int, Int> {
            val stepX = Theme.WIDTH + 10
            val perRow = ((vw - 20 + 10) / stepX).coerceIn(1, totalPanels.coerceAtLeast(1))
            if (totalPanels == 7 && perRow == 6 && index == 6) {
                return 10 + 4 * stepX to 258
            }
            return 10 + (index % perRow) * stepX to 26 + (index / perRow) * 210
        }

        fun loadPositions() {
            if (positionsLoaded) return
            positionsLoaded = true
            val obj = Settings.ui.get("classicPanels")?.takeIf { it.isJsonObject }?.asJsonObject ?: return
            val ver = obj.get("_v")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: 0
            if (ver != POS_VERSION) {
                panelPositions.clear()
                return
            }
            for ((k, v) in obj.entrySet()) {
                if (k == "_v" || !v.isJsonObject) continue
                val o = v.asJsonObject
                val x = o.get("x")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: continue
                val y = o.get("y")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: continue
                val ext = o.get("extended")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: true
                panelPositions[k] = PanelData(x, y, ext)
            }
        }

        fun savePositions() {
            if (panelPositions.isEmpty()) return
            val obj = JsonObject()
            obj.addProperty("_v", POS_VERSION)
            for ((k, p) in panelPositions) {
                obj.add(k, JsonObject().apply {
                    addProperty("x", p.x)
                    addProperty("y", p.y)
                    addProperty("extended", p.extended)
                })
            }
            Settings.ui.add("classicPanels", obj)
            Settings.save()
        }

        fun buildFromTabs(
            tabs: List<Layout.Tab>,
            vw: Int = 960,
            moduleView: (Module) -> ModuleView = ::ModuleView,
            featureView: (String, adm.kit.Feature) -> ModuleView = ModuleView::forFeature,
        ): List<Panel> {
            loadPositions()
            if (tabs.isEmpty()) return buildFallback(vw, moduleView)
            val result = ArrayList<Panel>(tabs.size)
            for ((i, tab) in tabs.withIndex()) {
                val items = ArrayList<ModuleView>(tab.entries.size)
                for (entry in tab.entries) {
                    val feat = entry.feature ?: continue
                    val ecMod = ModuleManager.moduleForFeature(feat)
                    if (ecMod != null) {
                        if (ecMod.name in Placement.HIDDEN) continue
                        items += moduleView(ecMod)
                    } else {
                        items += featureView(entry.name, feat)
                    }
                }
                if (items.isEmpty()) continue
                val (x, y) = home(i, tabs.size, vw)
                result += Panel(tab.name, items, x, y)
            }
            return result
        }

        private fun buildFallback(vw: Int, views: (Module) -> ModuleView): List<Panel> {
            val grouped = LinkedHashMap<String, MutableList<Module>>()
            for (name in Placement.PANELS) grouped[name] = mutableListOf()
            for (m in ModuleManager.modules) if (m.name !in Placement.HIDDEN) grouped.getOrPut(Placement.of(m)) { mutableListOf() }.add(m)
            val nonEmpty = grouped.filterValues { it.isNotEmpty() }
            val entries = nonEmpty.entries.toList()
            return entries.mapIndexed { i, (name, list) ->
                val (x, y) = home(i, entries.size, vw)
                Panel(name, list.sortedBy { Placement.rank(it) }.map(views), x, y)
            }
        }

        fun build(views: (Module) -> ModuleView): List<Panel> =
            buildFromTabs(MenuHost.tabs, vw = 960, moduleView = views)
    }
}
