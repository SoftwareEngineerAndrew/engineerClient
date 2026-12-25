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

    // Bridge Feature used for /adm MenuHost and HudEngine ownership.
    internal val bridgeFeature: Feature = object : Feature("ec_${name.lowercase().replace(Regex("[^a-z0-9]+"), "_")}", enabled) {}.also { bf ->
        bf.onEnabledChanged = { newState ->
            if (alwaysActive && !newState) {
                bf.enabled = true
            } else if (enabled != newState) {
                setEnabled(newState)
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
        bridgeFeature.enabled = newState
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
        val elem = HudElement(x, y, scale, true, render)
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
        val elem = HudElement(x, y, scale, true, { g, ex -> g.render(ex) })
        return registerSetting(HUDSetting(name, elem, toggleable, desc))
    }

    override fun toString(): String = "Module($name)"
}

object ModuleManager {
    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val configFile: Path by lazy { AdmMod.configDir.resolve("ec-modules.json") }
    private val modulesList = CopyOnWriteArrayList<Module>()
    private val byName = HashMap<String, Module>()
    private val hudBridges = ArrayList<Pair<Module, HUDSetting>>()
    private var loaded = false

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
            if (mod.enabled || mod.alwaysActive) {
                EventBus.subscribeOwner(mod)
            } else {
                EventBus.unsubscribeOwner(mod)
            }
            MenuHost.editors[mod.bridgeFeature.id] = EcModuleEditor(mod)
        }
    }

    fun getModuleByName(name: String): Module? = byName[name.lowercase()]

    fun registerHudBridge(module: Module, setting: HUDSetting) {
        hudBridges.add(module to setting)
        if (hudSettingsCache.none { it === setting }) hudSettingsCache.add(setting)
        val safeId = setting.name.lowercase().replace(Regex("[^a-z0-9]+"), "_")
        val elem = setting.value
        val kitHud = KitHudElement(
            feature = module.bridgeFeature,
            id = safeId,
            label = "${module.name}: ${setting.name}",
            phase = HudPhase.BOTH,
            defaultX = elem.x,
            defaultY = elem.y,
            defaultScale = elem.scale,
            bossPhase = BossPhase.ALL,
            defaultSlot = null,
            enabledWhen = { module.enabled && elem.enabled },
            stateHash = { HudEngine.frame60() },
            bake = { _, example -> elem.width to elem.height },
            live = { g, kh ->
                elem.x = kh.x
                elem.y = kh.y
                elem.scale = kh.scale
                elem.draw(g, example = false)
            },
        )
        runCatching { HudEngine.register(kitHud) }
    }

    fun renderForCache(graphics: GuiGraphicsExtractor, delta: Float, tier: Int = 0) {
        for (i in hudBridges.indices) {
            val (mod, hud) = hudBridges[i]
            if (!mod.enabled || !hud.value.enabled) continue
            runCatching { hud.value.draw(graphics, example = false) }
        }
    }

    // Builds /adm Layout tabs for EC modules so they appear alongside Freshgineer features.
    fun buildTabs(): List<Layout.Tab> {
        if (modulesList.isEmpty()) return emptyList()
        return modulesList
            .groupBy { it.category }
            .entries
            .sortedBy { it.key.ordinal }
            .map { (cat, mods) ->
                Layout.Tab(
                    "EC: ${cat.displayName}",
                    mods.map { Layout.Entry(it.name, it.bridgeFeature) },
                )
            }
    }

    fun loadConfig() {
        loaded = true
        if (!Files.isRegularFile(configFile)) return
        val root = runCatching {
            val text = Files.readString(configFile)
            if (text.isBlank()) null else JsonParser.parseString(text).asJsonObject
        }.getOrNull() ?: return

        for (mod in modulesList) {
            val obj = root.getAsJsonObject(mod.name) ?: continue
            if (!mod.alwaysActive) {
                obj.get("enabled")?.takeIf { it.isJsonPrimitive }?.let {
                    val on = it.asBoolean
                    if (on != mod.enabled) {
                        mod.setEnabled(on)
                    }
                }
            }
            val settingsObj = obj.getAsJsonObject("settings") ?: continue
            for (s in mod.settings) {
                if (s is Saving) {
                    val elem = settingsObj.get(s.name) ?: continue
                    runCatching { s.read(elem) }
                        .onFailure { AdmMod.logger.warn("Bad EC setting {}.{}", mod.name, s.name) }
                }
            }
        }
        SubscribeWhile.changed()
    }

    fun saveConfigurations() = saveConfig()

    fun saveConfig() {
        if (!loaded) return
        val root = JsonObject()
        for (mod in modulesList) {
            val obj = JsonObject()
            obj.addProperty("enabled", mod.enabled)
            val settingsObj = JsonObject()
            for (s in mod.settings) {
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

    private val ROW_H = 18
    private val PAD = 8
    private val GAP = 3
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

    private val COLOR_PRESETS = intArrayOf(
        0xFFFFFFFF.toInt(),
        0xFF55FF55.toInt(),
        0xFFFF5555.toInt(),
        0xFFFFAA00.toInt(),
        0xFFFFFF55.toInt(),
        0xFF55FFFF.toInt(),
        0xFFFF55FF.toInt(),
        0xFF5555FF.toInt(),
        0xFF000000.toInt(),
        0x00000000,
    )

    private fun visibleSettings(): List<Setting<*>> =
        module.settings.filter { it.isVisible }

    override fun draw(c: Canvas, w: Int, h: Int, mx: Int, my: Int) {
        val th = MenuHost.theme
        pw = minOf(w - 32, 380)
        ph = minOf(h - 32, 320)
        px = (w - pw) / 2
        py = (h - ph) / 2

        c.fill(0, 0, w, h, th.shade)
        c.fill(px, py, px + pw, py + ph, th.bg)
        c.border(px, py, px + pw, py + ph, th.border)

        val hy = py + PAD
        val rx = px + PAD
        val rw = pw - PAD * 2
        c.fill(rx, hy, rx + rw, hy + 20, th.header)
        if (inside(mx, my, rx, hy, rx + rw, hy + 20)) c.fill(rx, hy, rx + rw, hy + 20, th.hover)
        val status = if (module.enabled) "ON" else "OFF"
        c.text("< ${module.name}", rx + 8, hy + (20 - c.line) / 2 + 1, th.text)
        c.text(status, rx + rw - 8 - c.width(status), hy + (20 - c.line) / 2 + 1, if (module.enabled) th.accent else th.dim)

        val listTop = hy + 24
        val listBot = py + ph - PAD
        val list = visibleSettings()
        val totalH = list.size * (ROW_H + GAP)
        val viewH = (listBot - listTop).coerceAtLeast(ROW_H)
        scroll = scroll.coerceIn(0, (totalH - viewH).coerceAtLeast(0))

        c.clip(rx, listTop, rx + rw, listBot) {
            var y = listTop - scroll
            for (s in list) {
                if (y + ROW_H > listTop && y < listBot) {
                    c.fill(rx, y, rx + rw, y + ROW_H, th.surface)
                    if (inside(mx, my, rx, maxOf(y, listTop), rx + rw, minOf(y + ROW_H, listBot))) {
                        c.fill(rx, y, rx + rw, y + ROW_H, th.hover)
                    }
                    drawSettingRow(c, s, rx, y, rw, th)
                }
                y += ROW_H + GAP
            }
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
                c.text(s.name, rx + 8, ty, th.muted)
                val barW = 90
                val barX = rx + rw - barW - 8
                val barY = y + ROW_H / 2 - 2
                c.fill(barX, barY, barX + barW, barY + 4, th.border)
                val frac = if (s.max > s.min) ((s.valueDouble - s.min) / (s.max - s.min)).coerceIn(0.0, 1.0) else 0.0
                c.fill(barX, barY, barX + (barW * frac).toInt(), barY + 4, th.accent)
                c.text(valStr, barX - c.width(valStr) - 6, ty, th.text)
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

    override fun click(x: Int, y: Int, right: Boolean) {
        editingString?.let {
            it.value = stringBuffer
            editingString = null
            ModuleManager.saveConfig()
        }
        bindingKey = null

        val hy = py + PAD
        val rx = px + PAD
        val rw = pw - PAD * 2
        if (inside(x, y, rx, hy, rx + rw, hy + 20)) {
            if (right) module.toggle() else MenuHost.pop()
            return
        }
        val listTop = hy + 24
        val listBot = py + ph - PAD
        if (!inside(x, y, rx, listTop, rx + rw, listBot)) return

        var cy = listTop - scroll
        for (s in visibleSettings()) {
            if (y in cy until (cy + ROW_H)) {
                when (s) {
                    is DropdownSetting -> s.toggle()
                    is BooleanSetting -> s.toggle()
                    is NumberSetting<*> -> {
                        val barW = 90
                        val barX = rx + rw - barW - 8
                        draggingNum = s
                        dragBarX = barX
                        dragBarW = barW
                        updateNum(s, x, barX, barW)
                    }
                    is ColorSetting -> {
                        val idx = COLOR_PRESETS.indexOfFirst { it == s.value.rgba }
                        val next = (idx + if (right) -1 else 1).mod(COLOR_PRESETS.size)
                        s.value = adm.ec.utils.Color(COLOR_PRESETS[next])
                    }
                    is SelectorSetting<*> -> s.step(if (right) -1 else 1)
                    is StringSelectorSetting -> s.step(if (right) -1 else 1)
                    is StringSetting -> {
                        editingString = s
                        stringBuffer = s.value
                    }
                    is KeybindSetting -> {
                        if (right) s.value = InputConstants.UNKNOWN else bindingKey = s
                    }
                    is ActionSetting -> s.invoke()
                    is HUDSetting -> s.value.enabled = !s.value.enabled
                }
                ModuleManager.saveConfig()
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
        val listTop = py + PAD + 24
        val listBot = py + ph - PAD
        val list = visibleSettings()
        var cy = listTop - scroll
        for (s in list) {
            if (s is NumberSetting<*> && y in cy until (cy + ROW_H)) {
                val step = if (s.increment > 0) s.increment else (s.max - s.min) / 40.0
                s.setFromDouble(s.valueDouble + if (amount > 0) step else -step)
                ModuleManager.saveConfig()
                return
            }
            cy += ROW_H + GAP
        }
        val totalH = list.size * (ROW_H + GAP)
        val viewH = (listBot - listTop).coerceAtLeast(ROW_H)
        scroll = (scroll - (amount * 18).toInt()).coerceIn(0, (totalH - viewH).coerceAtLeast(0))
    }

    override fun key(code: Int, ctrl: Boolean): Boolean {
        bindingKey?.let { kb ->
            kb.value = if (code == InputConstants.KEY_ESCAPE) InputConstants.UNKNOWN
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
            }
            return true
        }
        if (code == InputConstants.KEY_ESCAPE) {
            MenuHost.pop()
            return true
        }
        return false
    }

    override fun char(cp: Int): Boolean {
        val st = editingString ?: return false
        if (cp < 32 || cp == 127 || stringBuffer.length >= st.length) return false
        stringBuffer += cp.toChar()
        return true
    }

    private fun updateNum(s: NumberSetting<*>, mx: Int, barX: Int, barW: Int) {
        val frac = ((mx - barX).toDouble() / barW.toDouble()).coerceIn(0.0, 1.0)
        s.setFromDouble(s.min + frac * (s.max - s.min))
    }

    private fun inside(x: Int, y: Int, x1: Int, y1: Int, x2: Int, y2: Int) =
        x in x1 until x2 && y in y1 until y2
}
