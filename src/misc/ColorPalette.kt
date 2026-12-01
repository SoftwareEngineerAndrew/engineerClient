package com.engineerclient.misc

import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.features.ModuleManager
import com.adm.utils.Color
import com.adm.utils.Colors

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

    // Settings say nothing when they change, so a tick only pushes the palette when the edits add up differently.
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

    // Settings copy their default when built, so the ones never changed by the user are moved along by hand.
    private fun followDefault(shared: Color, old: Int) {
        for (module in ModuleManager.modules.values) {
            if (module === this) continue
            for (setting in module.settings.values) {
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
        alphaFloat = other.alphaFloat
    }
}
