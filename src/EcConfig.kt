package com.engineerclient

import com.google.gson.GsonBuilder
import net.minecraft.client.Minecraft
import java.nio.file.Files
import java.nio.file.StandardCopyOption

// EC settings outside ADM module config: own P3 start role, class stash.
object EcConfig {

    data class Data(
        // DungeonClass name from tab; lets class be known outside dungeon.
        var lastKnownClass: String? = null,
        // Section-1 role id. Own only; team binding assembled on every client from party-chat announcements.
        var myStartingRole: String? = null,
        // Legacy whole-team map; only to migrate own entry.
        var roleBindings: MutableMap<String, String>? = null,
        var hudGrid: Boolean = true,
    )

    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val file = Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("engineerclient").resolve("config.json")

    var data: Data = Data()
        private set

    fun load(): Boolean {
        try {
            if (Files.exists(file)) {
                data = gson.fromJson(Files.readString(file), Data::class.java) ?: Data()
                migrateRoleBindings()
                return false
            }
        } catch (t: Throwable) {
            EngineerClient.logger.warn("[ec] failed to load config, keeping defaults", t)
            return false
        }
        save()
        return true
    }

    // Fabric may init before account known; no name -> old map kept, reruns on join.
    fun migrateRoleBindings() {
        val old = data.roleBindings ?: return
        val me = Minecraft.getInstance().user?.name ?: return
        if (data.myStartingRole == null) data.myStartingRole = old.entries.firstOrNull { it.value.equals(me, true) }?.key
        data.roleBindings = null
        save()
    }

    fun save() {
        try {
            Files.createDirectories(file.parent)
            val tmp = file.resolveSibling("config.json.tmp")
            Files.writeString(tmp, gson.toJson(data))
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (t: Throwable) {
            EngineerClient.logger.warn("[ec] failed to save config", t)
        }
    }
}
