package com.engineerclient

import com.google.gson.GsonBuilder
import net.minecraft.client.Minecraft
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object EcConfig {

    data class Data(
        // Kept so the class is known outside a dungeon.
        var lastKnownClass: String? = null,
        // Each client knows only its own role; the team's binding is built from what each announces in party chat.
        var myStartingRole: String? = null,
        // Legacy whole-team map, kept only to migrate the own-role entry.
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

    // Fabric can start the mod before the account is known; with no name yet the old map is kept and this runs again on join.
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
