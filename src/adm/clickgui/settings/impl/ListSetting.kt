package com.adm.clickgui.settings.impl

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.reflect.TypeToken
import com.adm.clickgui.settings.Saving
import com.adm.clickgui.settings.Setting
import java.lang.reflect.Type

class ListSetting<E, T : MutableCollection<E>>(
    name: String,
    override val default: T,
    private val type: Type
) : Setting<T>(name, description = ""), Saving {

    override var value: T = default
        set(v) {
            field = v
            version++
            com.adm.clickgui.settings.settingChanged()
        }

    // in-place mutators must call markChanged() (client thread: it re-runs SubscribeWhile's gates)
    @Volatile var version = 0
        private set

    fun markChanged() {
        version++
        com.adm.clickgui.settings.settingChanged()
    }

    override fun write(gson: Gson): JsonElement = gson.toJsonTree(value)

    override fun read(element: JsonElement, gson: Gson) {
        element.asJsonArray?.let {
            val temp = gson.fromJson<T>(it, type)
            value.clear()
            value.addAll(temp)
            version++
            com.adm.clickgui.settings.settingChanged()
        }
    }
}

inline fun <reified E : Any, reified T : MutableCollection<E>> ListSetting(
    name: String,
    default: T,
): ListSetting<E, T> = ListSetting(name, default, object : TypeToken<T>() {}.type)