package com.adm.clickgui.settings.impl

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.reflect.TypeToken
import com.adm.clickgui.settings.Saving
import com.adm.clickgui.settings.Setting
import java.lang.reflect.Type

class MapSetting<K : Any, V : Any, T : MutableMap<K, V>>(
    name: String,
    override val default: T,
    private val type: Type,
) : Setting<T>(name, description = ""), Saving {

    override var value: T = default
        set(v) {
            field = v
            version++
            com.adm.clickgui.settings.settingChanged()
        }

    // in-place mutators that change what a HUD or gate reads must call markChanged() (client thread)
    @Volatile var version = 0
        private set

    fun markChanged() {
        version++
        com.adm.clickgui.settings.settingChanged()
    }

    override fun write(gson: Gson): JsonElement = gson.toJsonTree(value)

    override fun read(element: JsonElement, gson: Gson) {
        val temp = gson.fromJson<Map<K, V>>(element, type)
        value.clear()
        value.putAll(temp)
        version++
        com.adm.clickgui.settings.settingChanged()
    }
}

inline fun <reified K : Any, reified V : Any, reified T : MutableMap<K, V>> MapSetting(
    name: String,
    default: T,
): MapSetting<K, V, T> = MapSetting(name, default, object : TypeToken<T>() {}.type)