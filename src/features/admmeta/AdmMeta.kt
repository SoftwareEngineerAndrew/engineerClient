package adm.features.admmeta

import adm.features.keybinds.CommandBind
import adm.features.keybinds.Keybinds
import adm.features.performance.Performance
import adm.features.screens.Screens
import adm.features.splits.Splits
import adm.features.storm.StormInfo
import adm.features.terminals.TermSolver
import adm.kit.Alert
import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.Settings
import adm.kit.menu.MenuHost
import adm.kit.menu.MenuTheme
import com.engineerclient.misc.ImportTables
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mojang.blaze3d.platform.InputConstants
import java.nio.file.Files
import java.nio.file.Path

object HudSettings : Feature("hud") {
    val globalShadow = toggleVal("globalShadow", "Text drop shadow", true, visible = true).also {
        it.onChange { HudEngine.invalidateAll() }
    }
    val hideInDebug by toggle("Hide HUD in F3", true)

    fun shadowEnabled(): Boolean = enabled && globalShadow.value
}

object MenuSettings : Feature("menu") {
    val layout by choice("Layout", listOf("columns", "panel"), "columns")
    val columnsScale = numVal(
        "columnsScale",
        "Columns Scale",
        1.0,
        0.5,
        2.0,
        0.05,
        visible = true,
    )
    val menuKeyCodeSetting = numVal(
        "menuKey",
        "Menu Key",
        InputConstants.KEY_RSHIFT.toDouble(),
        0.0,
        512.0,
        1.0,
        visible = false,
    )
    val apiProxyUrlSetting: adm.kit.Text = textVal("apiProxyUrl", "API Proxy URL", "", visible = false)
    val hypixelApiKeySetting: adm.kit.Text = textVal("hypixelApiKey", "Hypixel API Key", "", visible = false)
    private var syncing = false

    fun columnsScaleFactor(): Float = columnsScale.value.toFloat().coerceIn(0.5f, 2.0f)

    fun menuKeyCode(): Int = menuKeyCodeSetting.value.toInt().coerceAtLeast(0)

    fun setMenuKey(code: Int) {
        menuKeyCodeSetting.value = code.coerceIn(0, 512).toDouble()
    }

    fun menuKeyName(): String {
        val code = menuKeyCode()
        if (code <= 0) return "None"
        return runCatching {
            InputConstants.Type.KEYBOARD.getOrCreate(code).displayName.string
        }.getOrDefault("Key $code")
    }

    fun syncApiConfig(proxyUrl: String = apiProxyUrlSetting.value, apiKey: String = hypixelApiKeySetting.value) {
        val cleanUrl = proxyUrl.trim()
        val cleanKey = apiKey.trim()
        adm.ec.features.impl.render.ClickGUIModule.hypixelApiUrl = cleanUrl
        adm.ec.utils.network.hypixelapi.HypixelData.apiBaseUrl = cleanUrl
        adm.ec.utils.network.hypixelapi.HypixelData.apiKey = cleanKey
    }

    init {
        apiProxyUrlSetting.onChange { v -> syncApiConfig(v, hypixelApiKeySetting.value) }
        hypixelApiKeySetting.onChange { v -> syncApiConfig(apiProxyUrlSetting.value, v) }
        settings["layout"]?.onChange { v ->
            if (syncing) return@onChange
            if (v is String && MenuHost.active.id != v) {
                syncing = true
                try { MenuHost.use(v, save = false) } finally { syncing = false }
            }
        }
        MenuHost.onSwitch = { id ->
            if (!syncing && id != layout) {
                syncing = true
                try {
                    @Suppress("UNCHECKED_CAST")
                    (settings["layout"] as? adm.kit.Setting<String>)?.value = id
                } finally {
                    syncing = false
                }
            }
        }
    }
}

object Themes : Feature("themes") {
    val preset by choice("Theme", listOf("midnight", "purple", "slate", "emerald", "crimson", "amber"), "midnight")
    val customColors = toggleVal("customColors", "Custom Colors", false, visible = true)
    val accentColor = colourVal("accentColor", "Accent Color", MenuTheme().accent, visible = true)
    val bgColor = colourVal("bgColor", "Background", MenuTheme().bg, visible = true)
    val headerColor = colourVal("headerColor", "Header", MenuTheme().header, visible = true)
    val surfaceColor = colourVal("surfaceColor", "Surface", MenuTheme().surface, visible = true)
    val surfaceOnColor = colourVal("surfaceOnColor", "Enabled Fill", MenuTheme().surfaceOn, visible = true)
    val borderColor = colourVal("borderColor", "Border", MenuTheme().border, visible = true)
    val textColor = colourVal("textColor", "Text Color", MenuTheme().text, visible = true)

    private var syncing = false
    private var autoSurfaceOn: Int = MenuTheme().surfaceOn

    fun blendSurfaceOn(surface: Int, accent: Int): Int {
        val sa = (surface ushr 24) and 0xFF
        val sr = (surface ushr 16) and 0xFF
        val sg = (surface ushr 8) and 0xFF
        val sb = surface and 0xFF
        val ar = (accent ushr 16) and 0xFF
        val ag = (accent ushr 8) and 0xFF
        val ab = accent and 0xFF
        val t = 0.24
        val r = (sr + (ar - sr) * t).toInt().coerceIn(0, 255)
        val g = (sg + (ag - sg) * t).toInt().coerceIn(0, 255)
        val b = (sb + (ab - sb) * t).toInt().coerceIn(0, 255)
        return (sa shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun palette(name: String): MenuTheme = when (name.lowercase()) {
        "purple" -> MenuTheme(
            bg = 0xEE181524.toInt(),
            header = 0xF512101C.toInt(),
            surface = 0xFF231E33.toInt(),
            surfaceOn = 0xFF332659.toInt(),
            accent = 0xFF8B5CF6.toInt(),
            border = 0xFF382E54.toInt(),
        )
        "slate" -> MenuTheme(
            bg = 0xEE1E242E.toInt(),
            header = 0xF5151A22.toInt(),
            surface = 0xFF2A3240.toInt(),
            surfaceOn = 0xFF36455E.toInt(),
            accent = 0xFF64B5F6.toInt(),
            border = 0xFF3A4456.toInt(),
        )
        "emerald" -> MenuTheme(
            bg = 0xEE101C18.toInt(),
            header = 0xF50B1411.toInt(),
            surface = 0xFF1A2C26.toInt(),
            surfaceOn = 0xFF224236.toInt(),
            accent = 0xFF4ADE80.toInt(),
            border = 0xFF2A4038.toInt(),
        )
        "crimson" -> MenuTheme(
            bg = 0xEE1F1418.toInt(),
            header = 0xF5160E11.toInt(),
            surface = 0xFF2E1E24.toInt(),
            surfaceOn = 0xFF4A2834.toInt(),
            accent = 0xFFFB7185.toInt(),
            border = 0xFF442C35.toInt(),
        )
        "amber" -> MenuTheme(
            bg = 0xEE1E1912.toInt(),
            header = 0xF514100B.toInt(),
            surface = 0xFF2C251A.toInt(),
            surfaceOn = 0xFF453722.toInt(),
            accent = 0xFFFBBF24.toInt(),
            border = 0xFF403524.toInt(),
        )
        else -> MenuTheme()
    }

    fun resolvedTheme(): MenuTheme {
        val base = palette(preset)
        if (!customColors.value) return base
        return base.copy(
            bg = bgColor.value,
            header = headerColor.value,
            surface = surfaceColor.value,
            surfaceOn = surfaceOnColor.value,
            accent = accentColor.value or (0xFF shl 24),
            border = borderColor.value,
            text = textColor.value or (0xFF shl 24),
        )
    }

    fun applyTheme() {
        MenuHost.theme = resolvedTheme()
    }

    init {
        settings["preset"]?.onChange {
            if (syncing) return@onChange
            if (Settings.isLoaded) {
                syncing = true
                try {
                    val pal = palette(preset)
                    accentColor.value = pal.accent
                    bgColor.value = pal.bg
                    headerColor.value = pal.header
                    surfaceColor.value = pal.surface
                    surfaceOnColor.value = pal.surfaceOn
                    borderColor.value = pal.border
                    textColor.value = pal.text
                    autoSurfaceOn = pal.surfaceOn
                    customColors.value = false
                } finally {
                    syncing = false
                }
            }
            applyTheme()
        }
        customColors.onChange {
            if (!syncing) applyTheme()
        }
        accentColor.onChange {
            if (syncing) return@onChange
            if (Settings.isLoaded) {
                syncing = true
                try {
                    customColors.value = true
                    if (surfaceOnColor.value == autoSurfaceOn || surfaceOnColor.value == surfaceOnColor.default) {
                        val tinted = blendSurfaceOn(surfaceColor.value, accentColor.value)
                        surfaceOnColor.value = tinted
                        autoSurfaceOn = tinted
                    }
                } finally {
                    syncing = false
                }
            }
            applyTheme()
        }
        for (c in listOf(bgColor, headerColor, surfaceColor, surfaceOnColor, borderColor, textColor)) {
            c.onChange {
                if (syncing) return@onChange
                if (Settings.isLoaded) {
                    syncing = true
                    try {
                        customColors.value = true
                    } finally {
                        syncing = false
                    }
                }
                applyTheme()
            }
        }
        tick {
            val next = resolvedTheme()
            if (MenuHost.theme != next) MenuHost.theme = next
        }
    }
}

object Sharing : Feature("sharing") {
    val shareRooms by toggle("Share room discovery", true)
    val shareSplits by toggle("Share split timings", true)
    val partyCallouts by toggle("Party callouts", false)
}

object UpdateFeature : Feature("update") {
    val checkOnStart by toggle("Check GitHub releases on start", false)
    const val REPO = "SoftwareEngineerAndrew/engineerClient"
}

object ImportFeature : Feature("import") {
    val keepBackup by toggle("Backup config before import", true)

    enum class Source(val id: String, val label: String, val hint: String) {
        LEGACY("legacy", "Legacy ADM / EC", "adm/adm-config.json, adm/addons/engineerclient.json"),
        ODIN("odin", "Odin", "odin/odin-config.json"),
        DEVONIAN("devonian", "Devonian", "devonianConfig.json"),
        BLADE("blade", "Blade Addons", "blade-addons.json"),
    }

    init {
        editor(ImportEditor)
    }

    private data class LegacyHud(
        val x: Int,
        val y: Int,
        val scale: Float,
        val enabled: Boolean,
        val placed: Boolean,
    )

    private val LEGACY_MODULE_MAP: Map<String, Feature> by lazy {
        mapOf(
            "Splits" to Splits,
            "Terminal GUIs" to TermSolver,
            "Performance" to Performance,
        )
    }

    // Legacy configs store "#RRGGBBAA"; convert to Java/MC 0xAARRGGBB.
    fun parseRgbaHex(raw: String): Int? {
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

    fun isAvailable(source: Source, configDir: Path = Settings.configDir): Boolean = when (source) {
        Source.LEGACY -> Files.isRegularFile(configDir.resolve("adm/adm-config.json")) ||
            Files.isRegularFile(configDir.resolve("adm-config.json")) ||
            Files.isRegularFile(configDir.resolve("adm/addons/engineerclient.json"))
        Source.ODIN -> ImportTables.odinConfigFile(configDir) != null
        Source.DEVONIAN -> ImportTables.devonianConfigFile(configDir) != null
        Source.BLADE -> ImportTables.bladeConfigFile(configDir) != null
    }

    fun importSource(source: Source, configDir: Path = Settings.configDir): Int = when (source) {
        Source.LEGACY -> importLegacyConfig(configDir)
        Source.ODIN -> importOdin(configDir)
        Source.DEVONIAN -> importDevonian(configDir)
        Source.BLADE -> importBlade(configDir)
    }

    private fun backupCurrentConfigs(configDir: Path) {
        if (!keepBackup) return
        val existing = configDir.resolve("adm.json")
        if (Files.isRegularFile(existing)) {
            runCatching {
                val backup = configDir.resolve("adm.json.bak")
                Files.copy(existing, backup, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
        }
        val existingEc = configDir.resolve("adm/ec-modules.json")
        if (Files.isRegularFile(existingEc)) {
            runCatching {
                val backupEc = configDir.resolve("adm/ec-modules.json.bak")
                Files.copy(existingEc, backupEc, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    fun importLegacyConfig(configDir: Path = Settings.configDir): Int {
        // Ensure all active target HUD features are initialized before HudEngine lookups.
        LEGACY_MODULE_MAP.size
        StormInfo.id

        val files = listOf(
            configDir.resolve("adm/adm-config.json"),
            configDir.resolve("adm/addons/engineerclient.json"),
        )
        val modules = LinkedHashMap<String, JsonObject>()
        for (file in files) {
            if (!Files.isRegularFile(file)) continue
            val root = runCatching { JsonParser.parseString(Files.readString(file)) }.getOrNull() ?: continue
            if (!root.isJsonArray) continue
            for (elem in root.asJsonArray) {
                if (!elem.isJsonObject) continue
                val obj = elem.asJsonObject
                val name = obj.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
                modules[name] = obj
            }
        }
        if (modules.isEmpty()) return 0

        backupCurrentConfigs(configDir)

        var applied = 0
        for ((name, obj) in modules) {
            val en = obj.get("enabled")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
            if (en != null) {
                LEGACY_MODULE_MAP[name]?.let { f ->
                    f.enabled = en
                    applied++
                }
            }
            val s = obj.get("settings")?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            applied += applyLegacySettings(name, s)
        }

        applied += importLegacyKeybinds(modules)
        applied += runCatching { adm.ec.features.ModuleManager.importLegacyConfig(configDir) }.getOrDefault(0)
        applied += applyLegacyHuds(modules)

        if (applied > 0) {
            HudEngine.invalidateAll()
            if (configDir == Settings.configDir) Settings.save()
        }
        return applied
    }

    fun importOdin(configDir: Path = Settings.configDir): Int {
        val file = ImportTables.odinConfigFile(configDir) ?: return 0
        LEGACY_MODULE_MAP.size
        StormInfo.id

        val root = runCatching { JsonParser.parseString(Files.readString(file)) }.getOrNull() ?: return 0
        if (!root.isJsonArray) return 0
        val modules = LinkedHashMap<String, JsonObject>()
        for (elem in root.asJsonArray) {
            if (!elem.isJsonObject) continue
            val obj = elem.asJsonObject
            val name = obj.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
            modules[name] = obj
        }
        if (modules.isEmpty()) return 0

        backupCurrentConfigs(configDir)

        var applied = 0
        for ((name, obj) in modules) {
            val en = obj.get("enabled")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
            if (en != null) {
                LEGACY_MODULE_MAP[name]?.let { f ->
                    f.enabled = en
                    applied++
                }
            }
            val s = obj.get("settings")?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            applied += applyLegacySettings(name, s)
        }

        applied += importLegacyKeybinds(modules)
        applied += runCatching {
            adm.ec.features.ModuleManager.importModuleMap(modules, persistToDisk = configDir == Settings.configDir)
        }.getOrDefault(0)
        applied += applyLegacyHuds(modules)
        applied += applyExternalSteps(ImportTables.planOdin(configDir), configDir, backup = false)

        if (applied > 0) {
            HudEngine.invalidateAll()
            if (configDir == Settings.configDir) Settings.save()
        }
        return applied
    }

    fun importDevonian(configDir: Path = Settings.configDir): Int {
        if (ImportTables.devonianConfigFile(configDir) == null) return 0
        return applyExternalSteps(ImportTables.planDevonian(configDir), configDir, backup = true)
    }

    fun importBlade(configDir: Path = Settings.configDir): Int {
        if (ImportTables.bladeConfigFile(configDir) == null) return 0
        return applyExternalSteps(ImportTables.planBlade(configDir), configDir, backup = true)
    }

    private fun applyExternalSteps(
        steps: List<ImportTables.Step>,
        configDir: Path,
        backup: Boolean,
    ): Int {
        if (steps.isEmpty()) return 0
        if (backup) backupCurrentConfigs(configDir)

        var applied = 0
        for (step in steps) {
            val modName = step.to.substringBefore('>')
            val isFalse = step.value?.let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && !it.asBoolean } == true
            if (!isFalse) {
                LEGACY_MODULE_MAP[modName]?.let { f ->
                    if (!f.enabled) {
                        f.enabled = true
                        applied++
                    }
                }
            }
        }
        applied += runCatching {
            adm.ec.features.ModuleManager.applyImportSteps(steps, persistToDisk = configDir == Settings.configDir)
        }.getOrDefault(0)

        if (applied > 0) {
            HudEngine.invalidateAll()
            if (configDir == Settings.configDir) Settings.save()
        }
        return applied
    }

    internal fun parseLegacyKey(raw: String): Pair<Int, Boolean>? {
        val name = raw.trim()
        if (name.isEmpty() || name.equals("key.keyboard.unknown", ignoreCase = true)) return null
        if (name.startsWith("key.mouse.", ignoreCase = true)) {
            val suffix = name.substringAfter("key.mouse.").lowercase()
            val btn = when (suffix) {
                "left" -> InputConstants.MOUSE_BUTTON_LEFT
                "right" -> InputConstants.MOUSE_BUTTON_RIGHT
                "middle" -> InputConstants.MOUSE_BUTTON_MIDDLE
                else -> suffix.toIntOrNull()?.let { it - 1 }?.takeIf { it >= 0 }
            }
            if (btn != null) return btn to true
        }
        val key = runCatching { InputConstants.getKey(name) }.getOrNull() ?: return null
        if (key == InputConstants.UNKNOWN || key.value == InputConstants.UNKNOWN.value) return null
        return key.value to (key.type == InputConstants.Type.MOUSE)
    }

    internal fun importLegacyKeybinds(modules: Map<String, JsonObject>): Int {
        val obj = modules["Command Keybinds"] ?: return 0
        val settings = obj.get("settings")?.takeIf { it.isJsonObject }?.asJsonObject ?: return 0
        val enabled = obj.get("enabled")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
        val imported = ArrayList<CommandBind>()

        for (i in 1..50) {
            val rawKey = settings.get("Custom Key $i")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: continue
            val rawCmd = settings.get("Custom Command $i")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.trim() ?: continue
            if (rawCmd.isEmpty()) continue
            val (code, mouse) = parseLegacyKey(rawKey) ?: continue
            imported.add(CommandBind(rawCmd, code, mouse))
        }

        val builtins = listOf(
            "Pets" to "/pets",
            "Loadouts" to "/loadouts",
            "Stats" to "/stats",
            "Storage" to "/storage",
            "Armor Wardrobe" to "/wd",
            "Dungeon Hub" to "/warp dhub",
            "Potion Bag" to "/potionbag",
        )
        for ((settingKey, cmd) in builtins) {
            val rawKey = settings.get(settingKey)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: continue
            val (code, mouse) = parseLegacyKey(rawKey) ?: continue
            imported.add(CommandBind(cmd, code, mouse))
        }

        if (imported.isEmpty()) return 0
        Keybinds.enabled = enabled ?: true
        Keybinds.settings["commands"]?.load("true")
        Keybinds.commandBinds.clear()
        Keybinds.commandBinds.addAll(imported)
        Keybinds.persist()
        return imported.size
    }

    private fun readBoolSetting(modules: Map<String, JsonObject>, module: String, key: String): Boolean? =
        modules[module]?.get("settings")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

    private fun readModuleEnabled(modules: Map<String, JsonObject>, module: String): Boolean =
        modules[module]?.get("enabled")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: false

    private fun readHud(modules: Map<String, JsonObject>, module: String, key: String): LegacyHud? {
        val o = modules[module]?.get("settings")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get(key)?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val x = o.get("x")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let { runCatching { it.asInt }.getOrNull() } ?: return null
        val y = o.get("y")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let { runCatching { it.asInt }.getOrNull() } ?: return null
        val scale = o.get("scale")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let { runCatching { it.asFloat }.getOrNull() }?.takeIf { it.isFinite() } ?: 1f
        val enabled = o.get("enabled")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: true
        val placed = o.get("placed")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: false
        return LegacyHud(x, y, scale, enabled, placed)
    }

    private fun pickHud(modules: Map<String, JsonObject>, vararg candidates: Pair<String, String>): LegacyHud? {
        val found = candidates.mapNotNull { (m, k) -> readHud(modules, m, k) }
        return found.firstOrNull { it.placed && it.enabled }
            ?: found.firstOrNull { it.placed }
            ?: found.firstOrNull { it.enabled }
            ?: found.firstOrNull()
    }

    private fun applyLegacyHuds(modules: Map<String, JsonObject>): Int {
        var count = 0

        fun place(targetKey: String, hud: LegacyHud?): Boolean {
            if (hud == null) return false
            val el = HudEngine.byKey(targetKey) ?: return false
            el.applyLegacyPlacement(hud.x, hud.y, hud.scale)
            count++
            return true
        }

        fun setToggle(feature: Feature, key: String, value: Boolean) {
            feature.settings[key]?.load(value.toString())
            count++
        }

        place("splits.main", pickHud(modules, "Splits" to "Splits Display HUD"))
        place("splits.subs", pickHud(modules, "Sub Splits" to "BR Sub Split"))

        pickHud(modules, "Performance" to "Performance HUD")?.let { h ->
            place("performance.perf_hud", h)
            setToggle(Performance, "performanceHud", h.enabled)
        }
        place("ec_tick_timers.storm_death_time", readHud(modules, "Tick Timers", "Storm Death Time"))
        place("ec_tick_timers.giga_lightning", readHud(modules, "Tick Timers", "Giga Lightning"))
        place("ec_tick_timers.storm_hud", readHud(modules, "Tick Timers", "Storm HUD"))
        place("ec_tick_timers.combined_timer", readHud(modules, "Tick Timers", "Combined Timer"))
        place("ec_tick_timers.purple_pad", readHud(modules, "Tick Timers", "Purple Pad"))
        place("ec_tick_timers.pad_ticks", readHud(modules, "Tick Timers", "Pad Ticks"))
        place("ec_tick_timers.storm_stuck", readHud(modules, "Tick Timers", "Storm Stuck"))
        place("storminfo.storm", pickHud(modules, "Tick Timers" to "Storm Death Time", "Tick Timers" to "Storm HUD", "Tick Timers" to "Combined Timer"))

        place("ec_dungeon_map_hud.ec_dungeon_map", pickHud(modules, "Dungeon Map" to "Dungeon Map"))
        place("ec_blood_camp_hud.blood_camp", pickHud(modules, "Blood Camp" to "Move HUD"))
        place("ec_invincibility_timer_hud.invincibility_timer", pickHud(modules, "Invincibility Timer" to "Invincibility Timer"))
        place("ec_blessing_display_hud.blessings", pickHud(modules, "Blessing Display" to "Blessing Display"))
        place("ec_secret_clicked.secret_counter", pickHud(modules, "Secrets" to "Secret Counter"))
        place("ec_puzzle_solvers.puzzle_overlay", pickHud(modules, "Puzzles" to "Puzzle Overlay"))
        place("puzzles.puzzles", pickHud(modules, "Puzzles" to "Puzzle Overlay"))
        place("ec_wither_dragons.arrow_stack_label", pickHud(modules, "Wither Dragons" to "Arrow Stack Countdown"))
        place("ec_chunk_culling.culling_hud", pickHud(modules, "Chunk Culling" to "Chunk Culling"))
        place("ec_rabbits.rabbits", pickHud(modules, "Rabbits" to "Rabbit Countdown"))
        place("ec_mob_counter.mob_counter", pickHud(modules, "Mob Counter" to "Overkill Counter"))
        place("ec_springboots_hud.spring_boots", pickHud(modules, "Spring Boots" to "Spring Boots"))

        return count
    }

    private fun applyLegacySettings(moduleName: String, s: JsonObject): Int {
        var n = 0
        fun bool(key: String, apply: (Boolean) -> Unit) {
            val v = s.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: return
            apply(v); n++
        }
        fun num(key: String, apply: (Double) -> Unit) {
            val v = s.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let { runCatching { it.asDouble }.getOrNull() }?.takeIf { it.isFinite() } ?: return
            apply(v); n++
        }
        fun str(key: String, apply: (String) -> Unit) {
            val v = s.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return
            apply(v); n++
        }
        when (moduleName) {
            "Splits" -> {
                bool("Show Pace") { Splits.paceToggle.value = it }
                bool("Show Lag") { Splits.lagToggle.value = it }
                bool("Color Based Off Time") { Splits.colourTime.value = it }
                bool("Show Tick Time") { Splits.clock.value = if (it) "srv (real)" else "real" }
                bool("Show PB") { if (it) Splits.diff.value = "best" }
            }
            "Visibility" -> {
                bool("Scoreboard Text Shadow") { HudSettings.globalShadow.value = it }
                bool("Clean Menus") { Screens.settings["cleanMenus"]?.load(it.toString()) }
                bool("Clean Loading Screen") { Screens.settings["cleanLoadingScreen"]?.load(it.toString()) }
                bool("Fullbright") { Screens.settings["fullbright"]?.load(it.toString()) }
            }
            "Performance" -> {
                str("Direction") { Performance.settings["horizontal"]?.load((it.equals("HORIZONTAL", ignoreCase = true)).toString()) }
                bool("Show Ping") { Performance.settings["showPing"]?.load(it.toString()) }
                str("Name Color") { parseRgbaHex(it)?.let { c -> Performance.nameColor.value = c } }
                str("Value Color") { parseRgbaHex(it)?.let { c -> Performance.valueColor.value = c } }
            }
        }
        return n
    }

    fun reportConfigPath() {
        val path = Settings.configDir.resolve("adm.json")
        val exists = Files.isRegularFile(path)
        Alert.chat("Config: §e$path §7(${if (exists) "present" else "not created yet"})")
    }
}
