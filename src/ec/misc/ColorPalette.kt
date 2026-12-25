package com.engineerclient.misc

import adm.ec.settings.impl.ColorSetting
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.features.ModuleManager
import adm.ec.utils.Color
import adm.ec.utils.Colors

object ColorPalette : Module(
    name = "Colors",
    category = Category.RENDER,
    description = "Edit ADM's shared colour palette; settings still on their default colour follow it.",
    key = null,
) {
    private val palette: List<Pair<String, Color>> = listOf(
        "Dark Blue" to Colors.MINECRAFT_DARK_BLUE,
        "Dark Green" to Colors.MINECRAFT_DARK_GREEN,
        "Dark Aqua" to Colors.MINECRAFT_DARK_AQUA,
        "Dark Red" to Colors.MINECRAFT_DARK_RED,
        "Dark Purple" to Colors.MINECRAFT_DARK_PURPLE,
        "Gold" to Colors.MINECRAFT_GOLD,
        "Gray" to Colors.MINECRAFT_GRAY,
        "Dark Gray" to Colors.MINECRAFT_DARK_GRAY,
        "Blue" to Colors.MINECRAFT_BLUE,
        "Green" to Colors.MINECRAFT_GREEN,
        "Aqua" to Colors.MINECRAFT_AQUA,
        "Red" to Colors.MINECRAFT_RED,
        "Light Purple" to Colors.MINECRAFT_LIGHT_PURPLE,
        "Yellow" to Colors.MINECRAFT_YELLOW,
        "White" to Colors.WHITE,
        "Black" to Colors.BLACK,
        "Transparent" to Colors.TRANSPARENT,
        "GUI Gray 38" to Colors.gray38,
        "GUI Gray 26" to Colors.gray26,
    )

    private val originals = palette.map { it.second.copy() }

    private val edits = palette.map { (name, color) ->
        +ColorSetting(name, color.copy(), true, desc = "ADM's $name.")
    }

    // settings fire no change event -> tick pushes palette only when edit sum differs
    private var pushed = 0
    private var stale = true

    init {
        on<TickEvent.End> {
            var h = 1
            for (e in edits) h = h * 31 + e.value.rgba
            if (h == pushed && !stale) return@on
            pushed = h
            stale = false
            sync { edits[it].value }
        }
    }

    override fun onEnable() {
        super.onEnable()
        sync { edits[it].value }
    }

    override fun onDisable() {
        super.onDisable()
        stale = true
        sync { originals[it] }
    }

    private fun sync(target: (Int) -> Color) {
        palette.forEachIndexed { i, (_, shared) ->
            val next = target(i)
            if (shared.rgba == next.rgba) return@forEachIndexed
            val old = shared.rgba
            shared.assign(next)
            followDefault(shared, old)
        }
    }

    // settings copy default at build -> user-untouched ones updated by hand
    private fun followDefault(shared: Color, old: Int) {
        for (module in ModuleManager.modules) {
            if (module === this) continue
            for (setting in module.settings) {
                if (setting is ColorSetting && setting.default === shared && setting.value.rgba == old) {
                    setting.value = shared.copy()
                }
            }
        }
    }

    private fun Color.assign(other: Color) {
        hue = other.hue
        saturation = other.saturation
        brightness = other.brightness
        // Note: adm.ec.utils.Color is immutable (alphaFloat is val; hsb setters are no-ops)
    }
}
