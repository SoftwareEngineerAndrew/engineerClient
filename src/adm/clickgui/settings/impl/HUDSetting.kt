package com.adm.clickgui.settings.impl

import androidx.compose.runtime.Composable
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.adm.AdmMod.mc
import com.adm.clickgui.HudManager
import com.adm.clickgui.settings.RenderableSetting
import com.adm.clickgui.settings.Saving
import com.adm.clickgui.ui.Icon
import com.adm.clickgui.ui.SWITCH_HEIGHT
import com.adm.clickgui.ui.SettingRow
import com.adm.clickgui.ui.Switch
import com.adm.features.Module
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.resources.Identifier

class HUDSetting(
    name: String,
    hud: HudElement,
    private val toggleable: Boolean = false,
    desc: String,
    val module: Module,
    val content: @Composable (example: Boolean) -> Unit,
) : RenderableSetting<HudElement>(name, desc), Saving {

    override val default: HudElement = hud
    override var value: HudElement = default

    init {
        hud.id = "${module.name}/$name"
    }

    val isEnabled: Boolean get() = module.enabled && value.enabled
    val hud get() = value

    // Drawn straight from this when set, without composing [content].
    internal var drawer: (GuiGraphicsExtractor.(example: Boolean) -> Pair<Int, Int>)? = null

    /**
     * Event-driven state fingerprint for Retained HUD Caching ({@code EngineerHudCache}).
     * When set, the EngineerClient HUD cache only redraws when the returned hash changes
     * (returning 0L when hidden/idle causes zero redraws).
     */
    internal var stateHash: (() -> Long)? = null

    fun withStateHash(provider: () -> Long): HUDSetting {
        stateHash = provider
        return this
    }

    @Composable
    override fun Content() {
        SettingRow {
            if (toggleable) Switch(hud.enabled, onClick = { hud.enabled = !hud.enabled })
            Icon(MOVEMENT, SWITCH_HEIGHT, onClick = { mc.setScreenAndShow(HudManager) })
        }
    }

    override fun write(gson: Gson): JsonElement = value.write()

    override fun read(element: JsonElement, gson: Gson) = value.read(element, toggleable)

    private companion object {
        val MOVEMENT: Identifier = Identifier.fromNamespaceAndPath("engineerclient", "textures/movementicon.png")
    }
}