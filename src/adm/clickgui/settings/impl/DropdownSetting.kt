package com.adm.clickgui.settings.impl

import androidx.compose.runtime.Composable
import com.adm.clickgui.settings.SettingState
import com.adm.clickgui.settings.RenderableSetting
import com.adm.clickgui.ui.Icon
import com.adm.clickgui.GuiTheme
import com.adm.clickgui.ui.SettingRow
import com.adm.clickgui.ui.animateProgress
import com.adm.utils.ui.animations.Easing
import net.minecraft.resources.Identifier
import kotlin.math.PI

class DropdownSetting(
    name: String,
    override val default: Boolean = false,
    desc: String
) : RenderableSetting<Boolean>(name, desc) {
    private var label = name
    override val shownName: String get() = label

    // 2nd ctor: keeps 1st's signature, other mods compiled against it
    constructor(name: String, default: Boolean = false, desc: String, label: String) : this(name, default, desc) { this.label = label }

    private var stored: Boolean by SettingState(default)
    override var value: Boolean
        get() = if (probe === this) probeOpen else stored
        set(v) { stored = v }
    private var enabled: Boolean by this::value

    // settings shown only while this is open: read with its value faked (a real write would save config and redraw HUDs)
    fun children(settings: Collection<RenderableSetting<*>>): List<RenderableSetting<*>> {
        val open = try { probe = this; probeOpen = true; settings.filter { it !== this && it.isVisible } } finally { probe = null }
        val closed = try { probe = this; probeOpen = false; settings.filter { it.isVisible }.toSet() } finally { probe = null }
        return open.filter { it !in closed }
    }

    @Composable
    override fun Content() {
        SettingRow(GuiTheme.DROPDOWN_HEIGHT) { hovered ->
            val turn = animateProgress(enabled, 200, Easing.EASE_IN_OUT)
            val toggle = { enabled = !enabled }
            Icon(CHEVRON, CHEVRON_SIZE, hovered = hovered, rotation = { turn.value * QUARTER_TURN }, onRightClick = toggle, onClick = toggle)
        }
    }

    private companion object {
        // client thread only (Click GUI search)
        var probe: DropdownSetting? = null
        var probeOpen = false
        val CHEVRON: Identifier = Identifier.fromNamespaceAndPath("engineerclient", "textures/chevron.png")
        const val QUARTER_TURN = (PI / 2).toFloat()
        const val CHEVRON_SIZE = 13
    }
}