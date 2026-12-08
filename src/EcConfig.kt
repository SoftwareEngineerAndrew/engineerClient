package com.engineerclient

import com.google.gson.GsonBuilder
import net.minecraft.client.Minecraft
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object EcConfig {
    data class Data(
        var lastKnownClass: String? = null,
        var myStartingRole: String? = null,
        var roleBindings: MutableMap<String, String>? = null,
        var hudGrid: Boolean = true,
    )

    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val file = Minecraft.getInstance().gameDirectory.toPath().resolve("config/engineerclient/config.json")
    var data: Data = Data(); private set

    fun load(): Boolean {
        try {
            if (Files.exists(file)) {
                data = gson.fromJson(Files.readString(file), Data::class.java) ?: Data()
                migrateRoleBindings(); return false
            }
        } catch (t: Throwable) {
            EngineerClient.logger.warn("[ec] failed to load config, keeping defaults", t); return false
        }
        save(); return true
    }

    fun migrateRoleBindings() {
        val old = data.roleBindings ?: return
        val me = Minecraft.getInstance().user?.name ?: return
        if (data.myStartingRole == null) data.myStartingRole = old.entries.firstOrNull { it.value.equals(me, true) }?.key
        data.roleBindings = null; save()
    }

    fun save() {
        val text = runCatching { gson.toJson(data) }.onFailure { EngineerClient.logger.warn("[ec] failed to serialize config", it) }.getOrNull() ?: return
        com.engineerclient.misc.DiskWrites.write {
            runCatching {
                Files.createDirectories(file.parent)
                val tmp = file.resolveSibling("config.json.tmp")
                Files.writeString(tmp, text)
                runCatching { Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }
                    .getOrElse { Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING) }
            }.onFailure { EngineerClient.logger.warn("[ec] failed to save config", it) }
        }
    }
}
