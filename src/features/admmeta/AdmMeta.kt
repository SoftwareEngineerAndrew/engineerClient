package adm.features.admmeta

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
import com.google.gson.JsonObject
import com.google.gson.JsonParser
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
    val layout by choice("Layout", listOf("columns", "panel", "engineerclient"), "columns")
    private var syncing = false

    init {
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
    val preset by choice("Theme", listOf("midnight", "slate", "emerald", "crimson", "amber"), "midnight")

    private var applied = ""

    fun palette(name: String): MenuTheme = when (name.lowercase()) {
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

    init {
        tick {
            if (applied != preset) {
                applied = preset
                MenuHost.theme = palette(preset)
            }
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

    fun importIfFirstRun() {
        val current = Settings.configDir.resolve("adm.json")
        if (Files.isRegularFile(current)) return
        val count = importLegacyConfig(Settings.configDir)
        if (count > 0) {
            Alert.chat("Imported §e$count §fsettings and HUD positions from your previous config.")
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

        if (keepBackup) {
            val existing = configDir.resolve("adm.json")
            if (Files.isRegularFile(existing)) {
                runCatching {
                    val backup = configDir.resolve("adm.json.bak")
                    Files.copy(existing, backup, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }

        // Legacy migration targets Freshgineer's adm.json + HUD placements only,
        // intentionally leaving newer EC module settings in ec-modules.json untouched.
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

        applied += applyLegacyHuds(modules)
        applied += runCatching { adm.ec.features.ModuleManager.importLegacyConfig(configDir) }.getOrDefault(0)

        if (applied > 0) {
            HudEngine.invalidateAll()
            Settings.save()
        }
        return applied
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
        place("storminfo.storm", pickHud(modules, "Tick Timers" to "Storm Death Time", "Tick Timers" to "Storm HUD", "Tick Timers" to "Combined Timer"))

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
