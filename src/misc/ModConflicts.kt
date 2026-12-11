package com.engineerclient.misc

import com.engineerclient.EngineerClient
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.loader.api.FabricLoader

// Mod ids whose features EC has built in; ids also listed under "conflicts" in fabric.mod.json.
object ModConflicts {
    val MODS = linkedMapOf(
        "packdisabler" to "Pack Disabler",
        "gnetum" to "Gnetum",
        "exordium" to "Exordium",
        "entityculling" to "Entity Culling",
        "immediatelyfast" to "ImmediatelyFast",
        "catharsis" to "Catharsis",
    )

    fun found(loaded: (String) -> Boolean): List<String> = MODS.filterKeys(loaded).values.toList()

    private var told = false

    fun install() {
        val names = found(FabricLoader.getInstance()::isModLoaded)
        if (names.isEmpty()) return
        EngineerClient.logger.warn("[ec] conflicting mods loaded: {}", names.joinToString())
        ClientPlayConnectionEvents.JOIN.register { _, _, client ->
            client.execute { EngineerClient.safely("mod conflicts") { if (!told) { told = true; tell(names) } } }
        }
    }

    private fun tell(names: List<String>) {
        EngineerClient.msg("§c§lConflicting mods: §f${names.joinToString("§7, §f")}")
        EngineerClient.msg("§7EngineerClient already has these built in. Remove them from your mods folder.")
    }
}
