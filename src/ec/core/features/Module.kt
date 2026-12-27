package adm.ec.features

import adm.ec.AdmMod
import adm.ec.events.core.EventBus
import adm.ec.events.core.SubscribeWhile
import adm.ec.settings.AlwaysActive
import adm.ec.settings.Saving
import adm.ec.settings.Setting
import adm.ec.settings.impl.ActionSetting
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.HUDSetting
import adm.ec.settings.impl.HudElement
import adm.ec.settings.impl.KeybindSetting
import adm.ec.settings.impl.ListSetting
import adm.ec.settings.impl.MapSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.settings.impl.StringSelectorSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.settings.impl.drawAtHud
import adm.kit.BossPhase
import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.kit.menu.Canvas
import adm.kit.menu.EditorUi
import adm.kit.menu.Layout
import adm.kit.menu.Menu
import adm.kit.menu.MenuHost
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.GuiGraphicsExtractor
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.CopyOnWriteArrayList
import adm.kit.HudElement as KitHudElement

enum class Category(val displayName: String) {
    DUNGEON("Dungeon"),
    FLOOR7("Floor 7"),
    BOSS("Boss"),
    RENDER("Render"),
    SKYBLOCK("Skyblock"),
    NETHER("Nether"),
    COMMANDS("Commands"),
    MISC("Misc"),
    PERFORMANCE("Performance"),
    DEV("Dev");

    companion object {
        @JvmStatic
        fun custom(name: String, x: Int = 0, y: Int = 0): Category = when (name.trim().lowercase()) {
            "dungeon", "dungeons" -> DUNGEON
            "floor7", "floor 7", "f7" -> FLOOR7
            "render" -> RENDER
            "skyblock" -> SKYBLOCK
            "nether" -> NETHER
            "performance" -> PERFORMANCE
            "dev" -> DEV
            else -> MISC
        }
    }
}

abstract class Module(
    val name: String,
    val category: Category = Category.MISC,
    val description: String = "",
    defaultEnabled: Boolean = false,
    val key: InputConstants.Key? = InputConstants.UNKNOWN,
    toggled: Boolean = defaultEnabled,
) {
    val mc: net.minecraft.client.Minecraft get() = AdmMod.mc

    val settings: MutableList<Setting<*>> = ArrayList()

    val alwaysActive: Boolean = this::class.java.isAnnotationPresent(AlwaysActive::class.java)

    var enabled: Boolean = toggled || defaultEnabled || alwaysActive
        private set

    val isEnabled: Boolean get() = enabled

    private val toggleListeners = ArrayList<(Boolean) -> Unit>()

    @Volatile private var syncingBridge = false

    // Bridge Feature used for /adm MenuHost and HudEngine ownership.
    internal val bridgeFeature: Feature = object : Feature("ec_${name.lowercase().replace(Regex("[^a-z0-9]+"), "_")}", enabled) {}.also { bf ->
        bf.onEnabledChanged = { newState ->
            if (!syncingBridge) {
                if (alwaysActive && !newState) {
                    syncingBridge = true
                    try {
                        bf.enabled = true
                    } finally {
                        syncingBridge = false
                    }
                } else if (enabled != newState) {
                    setEnabled(newState)
                }
            }
        }
    }

    fun toggle() {
        if (alwaysActive) return
        setEnabled(!enabled)
    }

    fun setEnabled(newState: Boolean) {
        if (alwaysActive && !newState) return
        if (enabled == newState) return
        enabled = newState
        if (bridgeFeature.enabled != newState) {
            syncingBridge = true
            try {
                bridgeFeature.enabled = newState
            } finally {
                syncingBridge = false
            }
        }
        if (newState) {
            EventBus.subscribeOwner(this)
            onEnable()
        } else {
            onDisable()
            EventBus.unsubscribeOwner(this)
        }
        toggleListeners.forEach { it(newState) }
        SubscribeWhile.changed()
        ModuleManager.saveConfig()
    }

    open fun onEnable() {}
    open fun onDisable() {}

    fun onToggle(fn: (Boolean) -> Unit) {
        toggleListeners += fn
    }

    fun <S : Setting<*>> registerSetting(setting: S): S {
        if (settings.none { it === setting }) {
            settings.add(setting)
            if (setting is HUDSetting) {
                setting.ownerModule = this
                ModuleManager.registerHudBridge(this, setting)
            }
        }
        return setting
    }

    operator fun <S : Setting<*>> S.unaryPlus(): S = registerSetting(this)

    fun hudElement(
        name: String,
        x: Int = 10,
        y: Int = 10,
        scale: Float = 1f,
        toggleable: Boolean = true,
        desc: String = "",
        render: HudElement.(GuiGraphicsExtractor, Boolean) -> Pair<Int, Int>,
    ): HUDSetting {
        val elem = HudElement(x, y, scale, !toggleable, render)
        return registerSetting(HUDSetting(name, elem, toggleable, desc))
    }

    fun HUD(
        name: String,
        desc: String = "",
        toggleable: Boolean = true,
        x: Int = 10,
        y: Int = 10,
        scale: Float = 1f,
        render: GuiGraphicsExtractor.(Boolean) -> Pair<Int, Int>,
    ): HUDSetting {
        val elem = HudElement(x, y, scale, !toggleable, { g, ex -> g.render(ex) })
        return registerSetting(HUDSetting(name, elem, toggleable, desc))
    }

    override fun toString(): String = "Module($name)"
}

object ModuleManager {
    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val configFile: Path by lazy { AdmMod.configDir.resolve("ec-modules.json") }
    private val modulesList = CopyOnWriteArrayList<Module>()
    private val byName = HashMap<String, Module>()
    private val byBridgeFeature = java.util.IdentityHashMap<Feature, Module>()
    private val hudBridges = ArrayList<Pair<Module, HUDSetting>>()
    private val hudKitMap = java.util.IdentityHashMap<HUDSetting, KitHudElement>()
    private var loaded = false
    @Volatile private var bulkImporting = false

    val modules: List<Module> get() = modulesList
    val hudSettingsCache: MutableList<HUDSetting> = ArrayList()
    val configs: MutableList<Any> = ArrayList()

    fun loadConfigurations() = loadConfig()

    fun register(vararg mods: Module) {
        for (mod in mods) {
            val key = mod.name.lowercase()
            if (key in byName) continue
            modulesList.add(mod)
            byName[key] = mod
            byBridgeFeature[mod.bridgeFeature] = mod
            if (mod.enabled || mod.alwaysActive) {
                EventBus.subscribeOwner(mod)
            } else {
                EventBus.unsubscribeOwner(mod)
            }
            MenuHost.editors[mod.bridgeFeature.id] = EcModuleEditor(mod)
        }
    }

    fun getModuleByName(name: String): Module? = byName[name.lowercase()]

    fun moduleForFeature(feature: Feature): Module? = byBridgeFeature[feature]

    @JvmStatic
    fun onKeyPress(code: Int, action: Int) {
        if (action != InputConstants.PRESS) return
        val mc = AdmMod.mc
        if (mc.gui.screen() != null || mc.level == null || mc.player == null) return
        for (mod in modulesList) {
            if (!mod.enabled) continue
            for (s in mod.settings) {
                if (s is KeybindSetting && s.value.type == InputConstants.Type.KEYBOARD && s.value.value == code && code != InputConstants.UNKNOWN.value) {
                    runCatching { s.triggerPress() }
                        .onFailure { AdmMod.logger.warn("Keybind {} on {} failed", s.name, mod.name, it) }
                }
            }
        }
    }

    @JvmStatic
    fun onMousePress(button: Int, action: Int) {
        if (action != InputConstants.PRESS) return
        val mc = AdmMod.mc
        if (mc.gui.screen() != null || mc.level == null || mc.player == null) return
        for (mod in modulesList) {
            if (!mod.enabled) continue
            for (s in mod.settings) {
                if (s is KeybindSetting && s.value.type == InputConstants.Type.MOUSE && s.value.value == button) {
                    runCatching { s.triggerPress() }
                        .onFailure { AdmMod.logger.warn("Mouse keybind {} on {} failed", s.name, mod.name, it) }
                }
            }
        }
    }

    fun registerHudBridge(module: Module, setting: HUDSetting) {
        hudBridges.add(module to setting)
        if (hudSettingsCache.none { it === setting }) hudSettingsCache.add(setting)
        val safeId = setting.name.lowercase().replace(Regex("[^a-z0-9]+"), "_")
        val elem = setting.value
        val kitHud = KitHudElement(
            feature = module.bridgeFeature,
            id = safeId,
            label = "${module.name}: ${setting.name}",
            phase = setting.hudPhase,
            defaultX = elem.x,
            defaultY = elem.y,
            defaultScale = elem.scale,
            bossPhase = BossPhase.ALL,
            defaultSlot = null,
            enabledWhen = { module.enabled && elem.enabled && (setting.activeWhen?.invoke() ?: true) },
            stateHash = { setting.stateHash?.invoke() ?: 1L },
            bake = { c, example ->
                if (example) {
                    val txt = setting.name
                    val w = maxOf(elem.width, c.width(txt) + 8)
                    val h = maxOf(elem.height, c.line + 4)
                    c.fill(0, 0, w, h, 0x7016161E.toInt())
                    c.text(txt, (w - c.width(txt)) / 2, (h - c.line) / 2 + 1, 0xFFFFFFFF.toInt())
                    w to h
                } else {
                    elem.width to elem.height
                }
            },
            live = null,
            managedByRetainedCache = true,
        )
        hudKitMap[setting] = kitHud
        runCatching { HudEngine.register(kitHud) }
    }

    internal fun syncHudPlacement(setting: HUDSetting) {
        val kh = hudKitMap[setting] ?: return
        val win = AdmMod.mc?.window
        if (win != null) {
            kh.place(win.guiScaledWidth, win.guiScaledHeight)
        }
        val elem = setting.hud
        elem.x = kh.x
        elem.y = kh.y
        elem.scale = kh.scale
    }

    fun renderForCache(graphics: GuiGraphicsExtractor, delta: Float, tier: Int = 0) {
        if (HudEngine.editing) return
        val list = hudSettingsCache
        for (i in list.indices) {
            if (!com.engineerclient.hud.EngineerHudCache.shouldRenderHudInTier(i, tier)) continue
            val setting = list[i]
            val owner = setting.ownerModule
            if (owner != null && !owner.enabled) continue
            if (setting.activeWhen?.invoke() == false) continue
            val elem = setting.hud
            if (!elem.enabled) continue
            if (com.engineerclient.hud.HudPhases.gate(elem) == com.engineerclient.hud.HudPhaseRules.HIDDEN) continue
            syncHudPlacement(setting)
            graphics.drawAtHud(elem) { elem.draw(this, example = false) }
            val kh = hudKitMap[setting]
            if (kh != null) {
                if (elem.width > 0) kh.w = elem.width
                if (elem.height > 0) kh.h = elem.height
            }
        }
    }

    // Builds unified /adm Layout tabs merging Freshgineer features and EC modules into 7 single-mod tabs.
    fun buildUnifiedTabs(freshgineerTabs: List<Layout.Tab>): List<Layout.Tab> {
        val freshById = HashMap<String, Layout.Entry>()
        for (tab in freshgineerTabs) {
            for (e in tab.entries) {
                e.feature?.id?.let { freshById[it] = e }
            }
        }
        val ecByName = HashMap<String, Module>()
        for (mod in modulesList) {
            ecByName[mod.name] = mod
        }

        val order: List<Pair<String, List<Any>>> = listOf(
            "Dungeon" to listOf(
                "fresh:splits", "fresh:damageinfo",
                "Dungeon Map", "Clear Info", "Sub Splits", "BR Roles",
                "Secret Clicked", "Secret Ping", "Dungeon Waypoints", "Door Highlight", "Highlight",
                "Puzzle Solvers", "Blood Camp", "Better Party Finder", "Dungeon Queue",
                "Leap Menu", "Croesus", "Salvage Overlay", "Refill",
                "Positional Messages", "Crit Highlights", "Dungeonbreaker", "Mimic",
                "Class Colors", "Class Warning", "Blessing Display", "ADR",
                "Clear Gallery", "POV Previews", "LCM Mini Warning",
            ),
            "Boss" to listOf(
                "fresh:storminfo",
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
                "fresh:commands", "fresh:keybinds",
                "Etherwarp", "Legit Zpew", "Camera", "Item Animations",
                "Item Tweaks", "Ability Cooldown", "Item Protection", "Enchant Colors", "Arrows",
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
                "fresh:performance:Perf Monitor", "fresh:fastlaunch",
            ),
            "Client" to listOf(
                "fresh:hud", "fresh:menu", "fresh:themes",
                "fresh:sharing", "fresh:update", "fresh:import",
            ),
        )

        val buckets = LinkedHashMap<String, MutableList<Layout.Entry>>()
        for ((tabName, _) in order) buckets[tabName] = ArrayList()
        val placedEc = HashSet<String>()
        val placedFresh = HashSet<String>()

        for ((tabName, items) in order) {
            val out = buckets.getValue(tabName)
            for (raw in items) {
                val spec = raw as String
                if (spec.startsWith("fresh:")) {
                    val parts = spec.split(':')
                    val fid = parts[1]
                    val e = freshById[fid] ?: continue
                    if (placedFresh.add(fid)) {
                        val label = if (parts.size >= 3) parts[2] else e.name
                        out.add(Layout.Entry(label, e.feature))
                    }
                } else {
                    val mod = ecByName[spec] ?: continue
                    if (placedEc.add(mod.name)) {
                        out.add(Layout.Entry(mod.name, mod.bridgeFeature))
                    }
                }
            }
        }

        // Fallback so any additional registered EC module is never dropped or given an "EC:" tab.
        for (mod in modulesList) {
            if (!placedEc.add(mod.name)) continue
            val fallbackTab = when (mod.category) {
                Category.DUNGEON -> "Dungeon"
                Category.FLOOR7, Category.BOSS -> "Boss"
                Category.RENDER -> "Visuals"
                Category.PERFORMANCE, Category.DEV -> "Engine"
                Category.SKYBLOCK, Category.NETHER, Category.COMMANDS, Category.MISC -> "Player"
            }
            buckets.getValue(fallbackTab).add(Layout.Entry(mod.name, mod.bridgeFeature))
        }

        return buckets.entries.map { (name, entries) -> Layout.Tab(name, entries) }
    }

    fun buildTabs(): List<Layout.Tab> = buildUnifiedTabs(emptyList())

    private fun normKey(s: String): String = s.lowercase().filter(Char::isLetterOrDigit)

    private fun parseLegacyRgbaHex(raw: String): Int? {
        val hex = raw.trim().removePrefix("#")
        if (hex.length == 8) {
            val rgb = hex.substring(0, 6).toLongOrNull(16) ?: return null
            val a = hex.substring(6, 8).toLongOrNull(16) ?: return null
            return ((a shl 24) or rgb).toInt()
        }
        if (hex.length == 6) {
            val rgb = hex.toLongOrNull(16) ?: return null
            return (0xFF000000L or rgb).toInt()
        }
        return null
    }

    private val LEGACY_EC_ALIASES: Map<String, String> = mapOf(
        "puzzles" to "Puzzle Solvers",
        "waypoints" to "Dungeon Waypoints",
        "ld wd pet keybinds" to "MenuKeybinds",
        "secrets" to "Secret Clicked",
        "highlights" to "Highlight",
        "spirit bear" to "Bear Timer",
    )

    private val LEGACY_SETTING_ALIASES: Map<String, Map<String, String>> = mapOf(
        "item animations" to mapOf(
            "old blocking" to "Sword Blocking (1.8)",
        ),
        "dungeon map" to mapOf(
            "disable in boss" to "Hide In Boss",
        ),
        "highlight" to mapOf(
            "hide non-starred mobs" to "Hide Non-Starred Names",
        ),
        "chunk culling" to mapOf(
            "chunk culling" to "Culling HUD",
        ),
        "wither dragons" to mapOf(
            "arrow stack countdown" to "Arrow Stack Label",
        ),
        "rabbits" to mapOf(
            "rabbit countdown" to "Rabbits",
        ),
        "mob counter" to mapOf(
            "overkill counter" to "Mob Counter",
        ),
        "salvage overlay" to mapOf(
            "highlight color" to "Salvageable Tint",
            "50% stats color" to "Max Quality Tint",
            "highlight junk" to "Mark Dungeon Junk",
            "junk color" to "Dungeon Junk Tint",
        ),
        "puzzle solvers" to mapOf(
            "blaze solver next line" to "Next Line",
            "blaze solver line" to "Line",
            "blaze solver lines width" to "Lines Width",
            "blaze standing spot" to "Standing Spot",
            "blaze block wrong shots" to "Block Wrong Shots",
            "beams color alpha" to "Color Alpha",
            "beams spread sds" to "Spread SDs",
            "beams spread lines" to "Spread Lines",
            "beams punch slack" to "Punch Slack",
            "beams arrow window" to "Arrow Window",
            "beams teammate reach" to "Teammate Reach",
            "beams max pair risk" to "Max Pair Risk",
            "ice path route" to "Route",
            "ice path route color" to "Route Color",
            "ice path next color" to "Next Color",
            "weirdos solver" to "Three Weirdos Solver",
            "weirdos correct color" to "Correct Color",
            "weirdos wrong color" to "Wrong Color",
            "quiz depth" to "Depth",
        ),
    )

    private fun resolveLegacySetting(
        mod: Module,
        key: String,
        sExact: Map<String, Setting<*>>,
        sNorm: Map<String, Setting<*>>,
    ): Setting<*>? {
        val lower = key.lowercase()
        return sExact[lower]
            ?: LEGACY_SETTING_ALIASES[mod.name.lowercase()]?.get(lower)?.let { sExact[it.lowercase()] }
            ?: sNorm[normKey(key)]
            ?: sNorm[normKey(key.substringBefore('(').trim())]
    }

    fun legacyConfigFiles(configDir: Path = AdmMod.configDir): List<Path> = listOf(
        configDir.resolve("adm-config.json"),
        configDir.resolve("adm/adm-config.json"),
        configDir.resolve("engineerclient.json"),
        configDir.resolve("engineerclient/engineerclient.json"),
        configDir.resolve("adm/addons/ascentclient.json"),
        configDir.resolve("adm/addons/devgineerclient.json"),
        configDir.resolve("adm/addons/engineerclient.json"),
    )

    fun parseLegacyModulesElement(root: com.google.gson.JsonElement): LinkedHashMap<String, JsonObject> {
        val legacyModules = LinkedHashMap<String, JsonObject>()
        when {
            root.isJsonArray -> {
                for (elem in root.asJsonArray) {
                    if (!elem.isJsonObject) continue
                    val obj = elem.asJsonObject
                    val name = obj.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
                    legacyModules[name] = obj
                }
            }
            root.isJsonObject -> {
                for ((name, elem) in root.asJsonObject.entrySet()) {
                    if (!elem.isJsonObject) continue
                    val obj = elem.asJsonObject
                    if (obj.has("enabled") || obj.has("settings")) {
                        legacyModules[name] = obj
                    }
                }
            }
        }
        return legacyModules
    }

    internal fun readLegacyModules(configDir: Path): LinkedHashMap<String, JsonObject> {
        val legacyModules = LinkedHashMap<String, JsonObject>()
        for (file in legacyConfigFiles(configDir)) {
            if (!Files.isRegularFile(file)) continue
            val root = runCatching { JsonParser.parseString(Files.readString(file)) }.getOrNull() ?: continue
            legacyModules.putAll(parseLegacyModulesElement(root))
        }
        return legacyModules
    }

    private fun applyLegacySetting(mod: Module, s: Setting<*>, v: com.google.gson.JsonElement): Boolean {
        if (s !is Saving) return false
        val ok = runCatching {
            when (s) {
                is HUDSetting -> {
                    if (!v.isJsonObject) return@runCatching false
                    s.read(v)
                    true
                }
                is ColorSetting -> {
                    if (v.isJsonPrimitive && v.asJsonPrimitive.isString) {
                        val argb = parseLegacyRgbaHex(v.asString)
                        if (argb != null) {
                            s.value = adm.ec.utils.Color(argb)
                            true
                        } else {
                            false
                        }
                    } else {
                        false
                    }
                }
                is KeybindSetting -> {
                    if (!v.isJsonPrimitive || !v.asJsonPrimitive.isString) return@runCatching false
                    val raw = v.asString.trim()
                    if (raw.isEmpty() || raw.equals("key.keyboard.unknown", ignoreCase = true)) {
                        s.value = com.mojang.blaze3d.platform.InputConstants.UNKNOWN
                        true
                    } else if (raw.startsWith("key.mouse.", ignoreCase = true)) {
                        val suffix = raw.substringAfter("key.mouse.").lowercase()
                        val btn = when (suffix) {
                            "left" -> com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT
                            "right" -> com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_RIGHT
                            "middle" -> com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_MIDDLE
                            else -> suffix.toIntOrNull()?.let { it - 1 }?.takeIf { it >= 0 }
                        } ?: return@runCatching false
                        s.value = com.mojang.blaze3d.platform.InputConstants.Type.MOUSE.getOrCreate(btn)
                        true
                    } else {
                        val parsed = runCatching { com.mojang.blaze3d.platform.InputConstants.getKey(raw) }.getOrNull()
                            ?: return@runCatching false
                        s.value = parsed
                        true
                    }
                }
                is StringSetting -> {
                    if (mod.name == "Better Party Finder" && s.name == "Minimum PB" && v.isJsonPrimitive && v.asJsonPrimitive.isNumber) {
                        val sec = v.asInt.coerceAtLeast(0)
                        s.value = "%02d:%02d".format(sec / 60, sec % 60)
                        true
                    } else if (v.isJsonArray) {
                        val joined = v.asJsonArray
                            .mapNotNull { el -> el.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.trim()?.takeIf(String::isNotEmpty) }
                            .joinToString(",")
                        if (joined.isNotEmpty()) {
                            s.value = joined
                            true
                        } else {
                            false
                        }
                    } else if (v.isJsonPrimitive && v.asJsonPrimitive.isString) {
                        val before = s.value
                        s.read(v)
                        s.value == v.asString.take(s.length) || s.value != before
                    } else {
                        false
                    }
                }
                is BooleanSetting -> {
                    if (mod.name == "ChatCommands" && s.name == "Party Action Filter" && v.isJsonPrimitive && v.asJsonPrimitive.isString) {
                        s.value = !v.asString.equals("OFF", ignoreCase = true)
                        true
                    } else if (mod.name == "Melody Message" && s.name == "Show Player" && v.isJsonPrimitive && v.asJsonPrimitive.isString) {
                        s.value = !v.asString.equals("OFF", ignoreCase = true)
                        true
                    } else if ((mod.name == "M4 Titles" || (mod.name == "Invincibility Timer" && s.name == "Equipped Mask")) && v.isJsonPrimitive && v.asJsonPrimitive.isString) {
                        s.value = v.asString.isNotBlank()
                        true
                    } else if (mod.name == "Croesus" && s.name == "Reroll Guard" && v.isJsonPrimitive && v.asJsonPrimitive.isNumber) {
                        s.value = v.asDouble > 0.0
                        true
                    } else if (v.isJsonPrimitive && v.asJsonPrimitive.isBoolean) {
                        s.read(v)
                        true
                    } else if (v.isJsonPrimitive && v.asJsonPrimitive.isString) {
                        when (v.asString.trim().lowercase()) {
                            "true", "false" -> {
                                s.read(v)
                                true
                            }
                            else -> false
                        }
                    } else {
                        false
                    }
                }
                is NumberSetting<*> -> {
                    if (!v.isJsonPrimitive || !v.asJsonPrimitive.isNumber) return@runCatching false
                    s.read(v)
                    true
                }
                is SelectorSetting<*>, is StringSelectorSetting -> {
                    if (!v.isJsonPrimitive || !v.asJsonPrimitive.isString) return@runCatching false
                    s.read(v)
                    true
                }
                is MapSetting<*, *> -> {
                    if (!v.isJsonObject) return@runCatching false
                    s.read(v)
                    true
                }
                is ListSetting<*> -> {
                    if (!v.isJsonArray) return@runCatching false
                    s.read(v)
                    true
                }
                else -> {
                    s.read(v)
                    true
                }
            }
        }.getOrDefault(false)
        if (ok && s is HUDSetting && v.isJsonObject) {
            val kh = hudKitMap[s]
            if (kh != null) {
                kh.applyLegacyPlacement(s.value.x, s.value.y, s.value.scale)
            }
        }
        return ok
    }

    private fun findModule(
        name: String,
        exactMap: Map<String, Module>,
        normMap: Map<String, Module>,
    ): Module? {
        val lower = name.lowercase()
        return exactMap[lower]
            ?: LEGACY_EC_ALIASES[lower]?.let { exactMap[it.lowercase()] }
            ?: normMap[normKey(name)]
    }

    fun importLegacyConfig(configDir: Path = AdmMod.configDir): Int =
        importModuleMap(readLegacyModules(configDir), persistToDisk = configDir == AdmMod.configDir)

    fun importModuleMap(legacyModules: Map<String, JsonObject>, persistToDisk: Boolean = false): Int {
        if (legacyModules.isEmpty()) return 0

        val exactMap = HashMap<String, Module>(modulesList.size)
        val normMap = HashMap<String, Module>(modulesList.size)
        for (mod in modulesList) {
            exactMap[mod.name.lowercase()] = mod
            normMap.putIfAbsent(normKey(mod.name), mod)
        }

        var applied = 0
        bulkImporting = true
        try {
            for ((legacyName, obj) in legacyModules) {
                val mod = findModule(legacyName, exactMap, normMap) ?: continue

                val settingsObj = obj.get("settings")?.takeIf { it.isJsonObject }?.asJsonObject
                if (settingsObj != null) {
                    val sExact = HashMap<String, Setting<*>>(mod.settings.size)
                    val sNorm = HashMap<String, Setting<*>>(mod.settings.size)
                    for (s in mod.settings) {
                        sExact[s.name.lowercase()] = s
                        sNorm.putIfAbsent(normKey(s.name), s)
                    }
                    for ((k, v) in settingsObj.entrySet()) {
                        val s = resolveLegacySetting(mod, k, sExact, sNorm) ?: continue
                        if (applyLegacySetting(mod, s, v)) applied++
                    }
                }

                if (!mod.alwaysActive) {
                    obj.get("enabled")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.let {
                        val on = it.asBoolean
                        if (on != mod.enabled) {
                            mod.setEnabled(on)
                            applied++
                        }
                    }
                }
            }
        } finally {
            bulkImporting = false
        }

        if (applied > 0) {
            runCatching { adm.ec.features.map.DungeonMap.sanitizeLegacyPendingColor() }
            runCatching { com.engineerclient.practice.LeapHighlightLook.clearPreviews() }
            SubscribeWhile.changed()
            HudEngine.invalidateAll()
            if (persistToDisk) {
                val prevLoaded = loaded
                loaded = true
                try {
                    saveConfig()
                } finally {
                    loaded = prevLoaded
                }
            }
        }
        return applied
    }

    fun applyImportSteps(steps: List<com.engineerclient.misc.ImportTables.Step>, persistToDisk: Boolean = false): Int {
        if (steps.isEmpty()) return 0

        val exactMap = HashMap<String, Module>(modulesList.size)
        val normMap = HashMap<String, Module>(modulesList.size)
        for (mod in modulesList) {
            exactMap[mod.name.lowercase()] = mod
            normMap.putIfAbsent(normKey(mod.name), mod)
        }

        var applied = 0
        bulkImporting = true
        try {
            for (step in steps) {
                val moduleName = step.to.substringBefore('>')
                val mod = findModule(moduleName, exactMap, normMap) ?: continue
                val settingName = step.to.substringAfter('>', "")
                val v = step.value
                val explicitFalse = v != null && v.isJsonPrimitive && v.asJsonPrimitive.isBoolean && !v.asBoolean

                if (settingName.isNotEmpty()) {
                    val sExact = HashMap<String, Setting<*>>(mod.settings.size)
                    val sNorm = HashMap<String, Setting<*>>(mod.settings.size)
                    for (s in mod.settings) {
                        sExact[s.name.lowercase()] = s
                        sNorm.putIfAbsent(normKey(s.name), s)
                    }
                    val s = resolveLegacySetting(mod, settingName, sExact, sNorm)
                    if (s == null) {
                        if (step.loose) continue
                    } else {
                        val settingApplied = runCatching {
                            when {
                                s is BooleanSetting && (v == null || (v.isJsonPrimitive && v.asJsonPrimitive.isBoolean)) -> {
                                    s.value = v?.asBoolean ?: true
                                    true
                                }
                                s is HUDSetting && v == null -> {
                                    s.value.enabled = true
                                    true
                                }
                                s is KeybindSetting && v != null -> {
                                    s.read(v)
                                    true
                                }
                                (s is SelectorSetting<*> || s is StringSelectorSetting) && v != null -> {
                                    s.read(v)
                                    true
                                }
                                step.loose -> false
                                else -> false
                            }
                        }.getOrDefault(false)
                        if (settingApplied) applied++
                        else if (step.loose) continue
                    }
                }

                if (!explicitFalse && !mod.alwaysActive && !mod.enabled) {
                    mod.setEnabled(true)
                    applied++
                }
            }
        } finally {
            bulkImporting = false
        }

        if (applied > 0) {
            runCatching { adm.ec.features.map.DungeonMap.sanitizeLegacyPendingColor() }
            runCatching { com.engineerclient.practice.LeapHighlightLook.clearPreviews() }
            SubscribeWhile.changed()
            HudEngine.invalidateAll()
            if (persistToDisk) {
                val prevLoaded = loaded
                loaded = true
                try {
                    saveConfig()
                } finally {
                    loaded = prevLoaded
                }
            }
        }
        return applied
    }

    fun loadConfig() {
        val enabledViaTransition = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Module, Boolean>())
        try {
            if (Files.isRegularFile(configFile)) {
                val parsedElement = runCatching {
                    val text = Files.readString(configFile)
                    if (text.isBlank()) null else {
                        val parsed = JsonParser.parseString(text)
                        if (!parsed.isJsonObject && !parsed.isJsonArray) throw IllegalStateException("root is not a JSON object or array")
                        parsed
                    }
                }.onFailure { err ->
                    AdmMod.logger.error("Broken EC module config, backing up to .broken", err)
                    runCatching {
                        Files.copy(configFile, configFile.resolveSibling("${configFile.fileName}.broken"), StandardCopyOption.REPLACE_EXISTING)
                    }
                }.getOrNull()

                if (parsedElement != null && parsedElement.isJsonArray) {
                    val legacyMap = parseLegacyModulesElement(parsedElement)
                    if (legacyMap.isNotEmpty()) {
                        AdmMod.logger.info("Migrating legacy array-format ec-modules.json ({} modules)", legacyMap.size)
                        importModuleMap(legacyMap, persistToDisk = true)
                    }
                }
                val root = parsedElement?.takeIf { it.isJsonObject }?.asJsonObject

                if (root != null) {
                    for (mod in modulesList) {
                        val obj = root.get(mod.name)?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                        val settingsObj = obj.get("settings")?.takeIf { it.isJsonObject }?.asJsonObject
                        if (settingsObj != null) {
                            for (s in mod.settings) {
                                if (s is Saving) {
                                    val elem = settingsObj.get(s.name)
                                        ?: (if (s.name == "Sword Blocking (1.8)") settingsObj.get("Old Blocking") else null)
                                        ?: (if (s.name == "Hide Non-Starred Names") settingsObj.get("Hide Non-Starred Mobs") else null)
                                        ?: continue
                                    runCatching { s.read(elem) }
                                        .onFailure { AdmMod.logger.warn("Bad EC setting {}.{}", mod.name, s.name) }
                                    if (s is HUDSetting) {
                                        val kh = hudKitMap[s]
                                        if (kh != null && !kh.anchored) {
                                            kh.applyLegacyPlacement(s.value.x, s.value.y, s.value.scale)
                                        }
                                    }
                                }
                            }
                        }
                        if (!mod.alwaysActive) {
                            obj.get("enabled")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.let {
                                val on = it.asBoolean
                                if (on != mod.enabled) {
                                    mod.setEnabled(on)
                                    if (on) enabledViaTransition.add(mod)
                                }
                            }
                        }
                    }
                }
            }
            for (mod in modulesList) {
                if ((mod.enabled || mod.alwaysActive) && mod !in enabledViaTransition) {
                    runCatching { mod.onEnable() }
                        .onFailure { AdmMod.logger.error("Failed onEnable for EC module {}", mod.name, it) }
                }
            }
            runCatching { adm.ec.features.map.DungeonMap.sanitizeLegacyPendingColor() }
            runCatching { com.engineerclient.practice.LeapHighlightLook.clearPreviews() }
            SubscribeWhile.changed()
        } finally {
            loaded = true
        }
    }

    fun saveConfigurations() = saveConfig()

    fun saveConfigNow() {
        val prevLoaded = loaded
        loaded = true
        try {
            saveConfig()
        } finally {
            loaded = prevLoaded
        }
    }

    fun saveConfig() {
        if (!loaded || bulkImporting) return
        val root = JsonObject()
        for (mod in modulesList) {
            val obj = JsonObject()
            obj.addProperty("enabled", mod.enabled)
            val settingsObj = JsonObject()
            for (s in mod.settings) {
                if (s is HUDSetting) {
                    val kh = hudKitMap[s]
                    if (kh != null && (kh.anchored || kh.w > 0)) {
                        s.value.x = kh.x
                        s.value.y = kh.y
                        s.value.scale = kh.scale
                    }
                }
                if (s is Saving) {
                    runCatching { settingsObj.add(s.name, s.write()) }
                }
            }
            obj.add("settings", settingsObj)
            root.add(mod.name, obj)
        }
        runCatching {
            Files.createDirectories(configFile.parent)
            val tmp = configFile.resolveSibling("${configFile.fileName}.tmp")
            Files.writeString(tmp, gson.toJson(root))
            try {
                Files.move(tmp, configFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, configFile, StandardCopyOption.REPLACE_EXISTING)
            }
        }.onFailure { AdmMod.logger.error("Failed to save EC module config", it) }
    }
}

// Full-featured /adm Menu editor for any adm.ec.features.Module and all setting types.
class EcModuleEditor(val module: Module) : Menu {
    override val id = "ec:${module.name}"
    override val label = module.name

    private val ROW_H = 15
    private val PAD = 6
    private val GAP = 2
    private var px = 0
    private var py = 0
    private var pw = 0
    private var ph = 0
    private var scroll = 0
    private var draggingNum: NumberSetting<*>? = null
    private var dragBarX = 0
    private var dragBarW = 1
    private var editingString: StringSetting? = null
    private var stringBuffer = ""
    private var bindingKey: KeybindSetting? = null
    var searchFilter: String = ""
    private var editingSearch = false

    override fun open() {
        searchFilter = ""
        editingSearch = false
        scroll = 0
    }

    private fun visibleSettings(): List<Setting<*>> {
        val q = searchFilter.trim()
        if (q.isEmpty()) return module.settings.filter { it.isVisible }
        // When filtering, ignore collapsed dropdowns so buried settings (e.g. Sword Blocking) appear immediately.
        return module.settings.filter { s ->
            !s.hidden && (s.name.contains(q, ignoreCase = true) || s.description.contains(q, ignoreCase = true))
        }
    }

    override fun draw(c: Canvas, w: Int, h: Int, mx: Int, my: Int) {
        val th = MenuHost.theme
        pw = minOf(w - 32, 400)
        ph = minOf(h - 32, 340)
        px = (w - pw) / 2
        py = (h - ph) / 2

        c.fill(0, 0, w, h, th.shade)
        c.fill(px, py, px + pw, py + ph, th.bg)
        c.border(px, py, px + pw, py + ph, th.border)

        val hy = py + PAD
        val rx = px + PAD
        val rw = pw - PAD * 2
        c.fill(rx, hy, rx + rw, hy + 18, th.header)
        if (inside(mx, my, rx, hy, rx + rw, hy + 18)) c.fill(rx, hy, rx + rw, hy + 18, th.hover)
        val status = if (module.enabled) "ON" else "OFF"
        c.text("< ${module.name}", rx + 6, hy + (18 - c.line) / 2 + 1, th.text)
        c.text(status, rx + rw - 6 - c.width(status), hy + (18 - c.line) / 2 + 1, if (module.enabled) th.accent else th.dim)

        // Inline search bar inside EcModuleEditor
        val sbx = rx
        val sby = hy + 21
        val sbw = rw
        val sbh = 15
        c.fill(sbx, sby, sbx + sbw, sby + sbh, th.header)
        c.border(sbx, sby, sbx + sbw, sby + sbh, if (editingSearch) th.accent else th.border)
        val qShown = if (searchFilter.isEmpty()) "Filter settings..." else searchFilter + (if (editingSearch && (System.currentTimeMillis() / 500L) % 2L == 0L) "_" else "")
        c.text(qShown, sbx + 6, sby + (sbh - c.line) / 2 + 1, if (searchFilter.isEmpty()) th.dim else th.text)
        if (searchFilter.isNotEmpty()) {
            c.text("x", sbx + sbw - 10, sby + (sbh - c.line) / 2 + 1, th.muted)
        }

        val listTop = sby + sbh + 4
        val footerH = 14
        val listBot = py + ph - PAD - footerH
        val list = visibleSettings()
        val totalH = list.size * (ROW_H + GAP)
        val viewH = (listBot - listTop).coerceAtLeast(ROW_H)
        scroll = scroll.coerceIn(0, (totalH - viewH).coerceAtLeast(0))
        val hasScroll = totalH > viewH
        val rowW = if (hasScroll) rw - 5 else rw
        var hoveredDesc = ""

        c.clip(rx, listTop, rx + rw, listBot) {
            if (list.isEmpty()) {
                val empty = if (searchFilter.isNotEmpty()) "No matching settings" else "No settings"
                c.text(empty, rx + (rw - c.width(empty)) / 2, listTop + 16, th.dim)
            }
            var y = listTop - scroll
            val q = searchFilter.trim()
            for (s in list) {
                if (y + ROW_H > listTop && y < listBot) {
                    c.fill(rx, y, rx + rowW, y + ROW_H, th.surface)
                    if (q.isNotEmpty()) {
                        c.fill(rx, y, rx + 2, y + ROW_H, th.accent)
                    }
                    val hov = inside(mx, my, rx, maxOf(y, listTop), rx + rowW, minOf(y + ROW_H, listBot))
                    if (hov) {
                        c.fill(rx, y, rx + rowW, y + ROW_H, th.hover)
                        hoveredDesc = s.description
                    }
                    drawSettingRow(c, s, rx, y, rowW, th)
                }
                y += ROW_H + GAP
            }
        }
        if (hasScroll) {
            val trackX = rx + rw - 3
            c.fill(trackX, listTop, trackX + 2, listBot, th.header)
            val thumbH = maxOf(12, (viewH.toFloat() / totalH.toFloat() * viewH).toInt())
            val maxScroll = (totalH - viewH).coerceAtLeast(1)
            val thumbY = listTop + (scroll.toFloat() / maxScroll.toFloat() * (viewH - thumbH)).toInt()
            c.fill(trackX, thumbY, trackX + 2, thumbY + thumbH, th.accent)
        }
        val fy = py + ph - PAD - footerH + 2
        c.fill(rx, fy, rx + rw, fy + 1, th.border)
        if (hoveredDesc.isNotEmpty()) {
            c.text(EditorUi.fit(c, hoveredDesc, rw - 4), rx + 2, fy + 3, th.dim)
        }
    }

    private fun drawSettingRow(c: Canvas, s: Setting<*>, rx: Int, y: Int, rw: Int, th: adm.kit.menu.MenuTheme) {
        val ty = y + (ROW_H - c.line) / 2 + 1
        when (s) {
            is DropdownSetting -> {
                c.fill(rx, y, rx + rw, y + ROW_H, th.header)
                val arrow = if (s.value) "v" else ">"
                c.text("$arrow ${s.name}", rx + 6, ty, if (s.value) th.accent else th.text)
            }
            is BooleanSetting -> {
                val bx = rx + 8
                val by = y + (ROW_H - 7) / 2
                c.border(bx, by, bx + 7, by + 7, if (s.value) th.accent else th.dim)
                if (s.value) c.fill(bx + 2, by + 2, bx + 5, by + 5, th.accent)
                c.text(s.name, bx + 12, ty, if (s.value) th.text else th.muted)
            }
            is NumberSetting<*> -> {
                val valStr = EditorUi.number(s.valueDouble) + s.unit
                val barW = 86
                val barX = rx + rw - barW - 6
                val barY = y + ROW_H / 2 - 1
                val vw = c.width(valStr)
                c.text(EditorUi.fit(c, s.name, (barX - vw - rx - 14).coerceAtLeast(24)), rx + 6, ty, th.muted)
                c.fill(barX, barY, barX + barW, barY + 2, th.border)
                val frac = if (s.max > s.min) ((s.valueDouble - s.min) / (s.max - s.min)).coerceIn(0.0, 1.0) else 0.0
                val fillW = (barW * frac).toInt()
                c.fill(barX, barY, barX + fillW, barY + 2, th.accent)
                val thumbX = (barX + fillW - 1).coerceIn(barX, barX + barW - 3)
                c.fill(thumbX, barY - 2, thumbX + 3, barY + 4, th.text)
                c.text(valStr, barX - vw - 5, ty, th.text)
            }
            is ColorSetting -> {
                c.text(s.name, rx + 8, ty, th.muted)
                val hex = "#${s.value.hex}"
                val sx = rx + rw - 20
                val sy = y + 3
                c.fill(sx, sy, sx + 12, sy + 12, s.value.rgba)
                c.border(sx, sy, sx + 12, sy + 12, th.border)
                c.text(hex, sx - c.width(hex) - 6, ty, th.accent)
            }
            is SelectorSetting<*> -> {
                c.text(s.name, rx + 8, ty, th.muted)
                val v = s.selectedName
                c.text(v, rx + rw - 8 - c.width(v), ty, th.accent)
            }
            is StringSelectorSetting -> {
                c.text(s.name, rx + 8, ty, th.muted)
                val v = s.value
                c.text(v, rx + rw - 8 - c.width(v), ty, th.accent)
            }
            is StringSetting -> {
                c.text(s.name, rx + 8, ty, th.muted)
                val shown = if (editingString === s) stringBuffer + "_" else s.value.ifEmpty { s.placeholder.ifEmpty { "(empty)" } }
                val fit = EditorUi.fit(c, shown, rw / 2 - 12)
                c.text(fit, rx + rw - 8 - c.width(fit), ty, if (editingString === s) th.accent else th.text)
            }
            is KeybindSetting -> {
                c.text(s.name, rx + 8, ty, th.muted)
                val v = if (bindingKey === s) "[Press key...]" else s.value.displayName.string
                c.text(v, rx + rw - 8 - c.width(v), ty, if (bindingKey === s) th.accent else th.text)
            }
            is ActionSetting -> {
                c.text(s.name, rx + 8, ty, th.accent)
                val runTxt = "[Run]"
                c.text(runTxt, rx + rw - 8 - c.width(runTxt), ty, th.text)
            }
            is HUDSetting -> {
                val bx = rx + 8
                val by = y + (ROW_H - 7) / 2
                c.border(bx, by, bx + 7, by + 7, if (s.value.enabled) th.accent else th.dim)
                if (s.value.enabled) c.fill(bx + 2, by + 2, bx + 5, by + 5, th.accent)
                c.text("${s.name} (HUD)", bx + 12, ty, if (s.value.enabled) th.text else th.muted)
            }
            is ListSetting<*> -> {
                c.text(s.name, rx + 8, ty, th.muted)
                val v = "${s.value.size} item(s)"
                c.text(v, rx + rw - 8 - c.width(v), ty, th.dim)
            }
            is MapSetting<*, *> -> {
                c.text(s.name, rx + 8, ty, th.muted)
                val v = "${s.value.size} entr(y/ies)"
                c.text(v, rx + rw - 8 - c.width(v), ty, th.dim)
            }
            else -> {
                c.text(s.name, rx + 8, ty, th.muted)
                val v = s.value.toString()
                c.text(v, rx + rw - 8 - c.width(v), ty, th.dim)
            }
        }
    }

    override fun close() {
        draggingNum = null
        editingString = null
        bindingKey = null
        editingSearch = false
        searchFilter = ""
        ModuleManager.saveConfig()
    }

    override fun click(x: Int, y: Int, right: Boolean) {
        if (editingString != null) {
            val st = editingString!!
            st.value = stringBuffer
            editingString = null
            ModuleManager.saveConfig()
            return
        }
        bindingKey = null

        val hy = py + PAD
        val rx = px + PAD
        val rw = pw - PAD * 2
        if (inside(x, y, rx, hy, rx + rw, hy + 18)) {
            editingSearch = false
            if (right) module.toggle() else MenuHost.pop()
            return
        }
        // Search box click
        val sby = hy + 21
        val sbh = 15
        if (inside(x, y, rx, sby, rx + rw, sby + sbh)) {
            if (right || (searchFilter.isNotEmpty() && x >= rx + rw - 16)) {
                searchFilter = ""
                scroll = 0
            }
            editingSearch = true
            return
        }
        editingSearch = false

        val listTop = sby + sbh + 4
        val listBot = py + ph - PAD - 14
        if (!inside(x, y, rx, listTop, rx + rw, listBot)) return

        val list = visibleSettings()
        val totalH = list.size * (ROW_H + GAP)
        val viewH = (listBot - listTop).coerceAtLeast(ROW_H)
        val rowW = if (totalH > viewH) rw - 6 else rw

        var cy = listTop - scroll
        for (s in list) {
            if (y in cy until (cy + ROW_H)) {
                var changed = false
                when (s) {
                    is DropdownSetting -> { s.toggle(); changed = true }
                    is BooleanSetting -> { s.toggle(); changed = true }
                    is NumberSetting<*> -> {
                        val barW = 90
                        val barX = rx + rowW - barW - 8
                        if (x >= barX - 4) {
                            draggingNum = s
                            dragBarX = barX
                            dragBarW = barW
                            updateNum(s, x, barX, barW)
                            changed = true
                        }
                    }
                    is ColorSetting -> {
                        MenuHost.push(
                            adm.kit.menu.ColorPickerMenu(
                                title = s.name,
                                allowAlpha = s.allowAlpha,
                                defaultArgb = s.default.rgba,
                                getColor = { s.value.rgba },
                                setColor = { s.value = adm.ec.utils.Color(it) },
                                onSave = { ModuleManager.saveConfig() },
                            )
                        )
                    }
                    is SelectorSetting<*> -> { s.step(if (right) -1 else 1); changed = true }
                    is StringSelectorSetting -> { s.step(if (right) -1 else 1); changed = true }
                    is StringSetting -> {
                        editingString = s
                        stringBuffer = s.value
                    }
                    is KeybindSetting -> {
                        if (right) {
                            s.value = InputConstants.UNKNOWN
                            changed = true
                        } else {
                            bindingKey = s
                        }
                    }
                    is ActionSetting -> {
                        s.invoke()
                        changed = true
                    }
                    is HUDSetting -> {
                        if (s.toggleable) {
                            s.value.enabled = !s.value.enabled
                            changed = true
                        }
                    }
                }
                if (changed) ModuleManager.saveConfig()
                return
            }
            cy += ROW_H + GAP
        }
    }

    override fun drag(x: Int, y: Int, right: Boolean) {
        val num = draggingNum ?: return
        updateNum(num, x, dragBarX, dragBarW)
    }

    override fun release(x: Int, y: Int, right: Boolean) {
        if (draggingNum != null) {
            draggingNum = null
            ModuleManager.saveConfig()
        }
    }

    override fun scroll(x: Int, y: Int, amount: Double) {
        val rx = px + PAD
        val rw = pw - PAD * 2
        val listTop = py + PAD + 44
        val listBot = py + ph - PAD
        if (!inside(x, y, rx, listTop, rx + rw, listBot)) return
        val list = visibleSettings()
        val totalH = list.size * (ROW_H + GAP)
        val viewH = (listBot - listTop).coerceAtLeast(ROW_H)
        scroll = (scroll - (amount * 21).toInt()).coerceIn(0, (totalH - viewH).coerceAtLeast(0))
    }

    override fun mouseButton(button: Int): Boolean {
        val kb = bindingKey ?: return false
        kb.value = InputConstants.Type.MOUSE.getOrCreate(button)
        bindingKey = null
        ModuleManager.saveConfig()
        return true
    }

    override fun key(code: Int, ctrl: Boolean): Boolean {
        bindingKey?.let { kb ->
            kb.value = if (
                code == InputConstants.KEY_ESCAPE ||
                code == InputConstants.KEY_BACKSPACE ||
                code == InputConstants.KEY_DELETE
            ) InputConstants.UNKNOWN
            else InputConstants.Type.KEYBOARD.getOrCreate(code)
            bindingKey = null
            ModuleManager.saveConfig()
            return true
        }
        editingString?.let { st ->
            when (code) {
                InputConstants.KEY_ESCAPE -> {
                    editingString = null
                    return true
                }
                InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> {
                    st.value = stringBuffer
                    editingString = null
                    ModuleManager.saveConfig()
                    return true
                }
                InputConstants.KEY_BACKSPACE -> {
                    stringBuffer = if (ctrl) "" else stringBuffer.dropLast(1)
                    return true
                }
                else -> return false
            }
        }
        if (ctrl && code == InputConstants.KEY_F) {
            editingSearch = true
            return true
        }
        if (editingSearch) {
            when (code) {
                InputConstants.KEY_ESCAPE -> {
                    if (searchFilter.isNotEmpty()) searchFilter = "" else editingSearch = false
                    scroll = 0
                    return true
                }
                InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> {
                    editingSearch = false
                    return true
                }
                InputConstants.KEY_BACKSPACE, InputConstants.KEY_DELETE -> {
                    searchFilter = if (ctrl) "" else searchFilter.dropLast(1)
                    scroll = 0
                    return true
                }
                else -> return false
            }
        }
        if (code == InputConstants.KEY_ESCAPE) {
            if (searchFilter.isNotEmpty()) {
                searchFilter = ""
                scroll = 0
                return true
            }
            MenuHost.pop()
            return true
        }
        return false
    }

    override fun char(cp: Int): Boolean {
        editingString?.let { st ->
            if (cp < 32 || cp == 127 || stringBuffer.length >= st.length) return false
            stringBuffer += cp.toChar()
            return true
        }
        if (editingSearch) {
            if (cp < 32 || cp == 127 || searchFilter.length >= 48) return false
            searchFilter += cp.toChar()
            scroll = 0
            return true
        }
        return false
    }

    private fun updateNum(s: NumberSetting<*>, mx: Int, barX: Int, barW: Int) {
        val frac = ((mx - barX).toDouble() / barW.toDouble()).coerceIn(0.0, 1.0)
        s.setFromDouble(s.min + frac * (s.max - s.min))
    }

    private fun inside(x: Int, y: Int, x1: Int, y1: Int, x2: Int, y2: Int) =
        x in x1 until x2 && y in y1 until y2
}
