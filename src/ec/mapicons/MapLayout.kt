package com.engineerclient.mapicons

import adm.ec.settings.RenderableSetting
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.Setting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.features.impl.dungeon.map.DungeonMap

object MapLayout {
    private val look = DropdownSetting("Map Look", desc = "Background, outline and sizes.")

    private val TOP = listOf("Dungeon Map", "Disable in Boss", "LCM Style", "Room Text", "Text Scaling", "Show Checkmarks", "Show Question Marks", "Parse map websocket")
    private val LOOK = listOf("Background Color", "Background Outline", "Outline Width", "Room Size", "Door Width", "Custom Map Padding", "Map Padding")
    private val PLAYERS = listOf("Players", "Player Names Scaling", "Player Name Color", "Own Player Head", "Player Head Scale", "Player Class Color Size", "Player Pointer Scale", "Pointer Style", "Pointer Outline", "LCM Pointer Color", "Own Marker Color")

    fun install() {
        val settings = DungeonMap.settings
        DungeonMap.registerSetting(look)
        val byName = LinkedHashMap<String, Setting<*>>()
        for (s in settings) byName[s.name] = s
        for (name in LOOK) inside(byName[name], look)
        (byName["Players"] as? DropdownSetting)?.let { inside(byName["Own Marker Color"], it) }

        val order = TOP + listOf("Map Look") + LOOK + byName.keys.filter { it.startsWith("Room Colors") } +
            listOf("Normal Room", "Puzzle Room", "Trap Room", "Blood Room", "Entrance Room", "Fairy Room", "Champion Room", "Rare Room", "Pending Room", "Unknown Room",
                "Door Colors", "Normal Door", "Wither Door", "Blood Door", "Fairy Door", "Unknown Door") + PLAYERS + listOf("Disable Prediction")
        val rebuilt = LinkedHashMap<String, Setting<*>>()
        for (name in order) byName[name]?.let { rebuilt[name] = it }
        for ((k, v) in byName) if (k !in rebuilt) rebuilt[k] = v
        settings.clear()
        settings.addAll(rebuilt.values)
    }

    private fun inside(setting: Setting<*>?, drop: DropdownSetting) {
        val s = setting as? RenderableSetting<*> ?: return
        val before = s.dependency
        s.withDependency { drop.value && before?.invoke() != false }
    }
}
