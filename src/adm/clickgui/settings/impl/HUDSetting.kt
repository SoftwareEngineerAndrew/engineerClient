package com.adm.clickgui.settings.impl

import com.engineerclient.hud.StateHash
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

    // set -> drawn directly, [content] not composed.
    internal var drawer: (GuiGraphicsExtractor.(example: Boolean) -> Pair<Int, Int>)? = null

    // EngineerHudCache: redraw only on hash change; 0L when hidden/idle = no redraws.
    internal var stateHash: StateHash? = null

    // the Dungeon Map's tier is never reclassified (its live player markers are recorded in the static capture)
    internal val alwaysStatic = name == "Dungeon Map"

    // binary compat: mods built against the () -> Long signature
    @Deprecated("use StateHash", level = DeprecationLevel.HIDDEN)
    fun withStateHash(provider: () -> Long): HUDSetting = withStateHash(StateHash { provider() })

    fun withStateHash(provider: StateHash): HUDSetting {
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