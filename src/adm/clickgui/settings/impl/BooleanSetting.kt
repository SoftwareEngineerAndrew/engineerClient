package com.adm.clickgui.settings.impl

import androidx.compose.runtime.Composable
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonPrimitive
import com.adm.clickgui.settings.SettingState
import com.adm.events.core.SubscribeWhile
import com.adm.clickgui.settings.RenderableSetting
import com.adm.clickgui.settings.Saving
import com.adm.clickgui.ui.SettingRow
import com.adm.clickgui.ui.Switch
import com.adm.features.Module
import com.adm.utils.ui.compose.UiHost
import kotlin.reflect.KProperty

open class BooleanSetting(
    name: String,
    override val default: Boolean = false,
    desc: String,
) : RenderableSetting<Boolean>(name, desc), Saving {

    // Non-volatile primitive fast-path for game-thread reads when not composing UI.
    @JvmField var raw: Boolean = default
    private var stored: Boolean by SettingState(default)
    override open var value: Boolean
        get() = if (UiHost.composing == 0) raw else stored
        set(v) {
            if (raw == v && stored == v) return
            raw = v
            stored = v
            SubscribeWhile.changed()
        }
    var enabled: Boolean by this::value

    override operator fun getValue(thisRef: Module, property: KProperty<*>): Boolean =
        if (UiHost.composing == 0) raw else stored

    @Composable
    override fun Content() {
        SettingRow {
            Switch(enabled, onClick = { enabled = !enabled })
        }
    }

    override fun write(gson: Gson): JsonElement = JsonPrimitive(enabled)

    override fun read(element: JsonElement, gson: Gson) {
        enabled = element.asBoolean
    }
}