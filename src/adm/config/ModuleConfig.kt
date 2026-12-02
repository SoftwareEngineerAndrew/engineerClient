@file:Suppress("unused")

package com.adm.config

import com.google.gson.*
import com.adm.AdmMod
import com.adm.AdmMod.logger
import com.adm.clickgui.settings.Saving
import com.adm.features.Module
import com.engineerclient.misc.DiskWrites
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * # ModuleConfig
 *
 * This class handles saving Modules, and their settings, into a JSON format.
 */
class ModuleConfig internal constructor(file: File) {

    /**
     * Main constructor for Addons. (config/core/addons/{fileName})
     */
    constructor(fileName: String) : this(File(AdmMod.configFile, "addons/$fileName"))

    // key is module name in lowercase
    internal val modules: HashMap<String, Module> = hashMapOf()

    internal val file: File = file.apply {
        try {
            parentFile.mkdirs()
            createNewFile()
        } catch (e: Exception) {
            logger.error("Error initializing module config", e)
        }
    }

    /**
     * Loads configuration from file, into [modules]. A bad module or setting is skipped, not the rest of the file.
     */
    fun load() {
        DiskWrites.flush()
        val json = readFile() ?: return
        for (entry in json) {
            val moduleObj = entry as? JsonObject ?: continue
            try {
                val module = modules[moduleObj.get("name")?.asString?.lowercase() ?: continue] ?: continue
                val enabled = moduleObj.get("enabled")?.takeIf { it.isJsonPrimitive }?.asBoolean
                if (enabled != null && enabled != module.enabled) module.toggle()
                val settingObj = moduleObj.get("settings")?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet() ?: continue
                for ((key, value) in settingObj) {
                    try {
                        (module.settings[key] as? Saving)?.read(value ?: continue, gson)
                    } catch (e: Exception) {
                        logger.error("Error loading setting $key of ${module.name}", e)
                    }
                }
            } catch (e: Exception) {
                logger.error("Error loading module ${moduleObj.get("name")}", e)
            }
        }
    }

    /**
     * Saves configuration to files, from [modules]. Modules and settings in the file that aren't registered
     * (yet) are kept, so an early save or another build can't wipe them.
     */
    fun save() = save(modules.values)

    fun saveModule(module: Module) = save(listOf(module))

    /** The settings are read here, the file is read and written off the game thread. */
    private fun save(changed: Collection<Module>) {
        val entries = changed.map(::entry)
        DiskWrites.write {
            synchronized(lock) {
                try {
                    writeFile(merge(readFile() ?: JsonArray(), entries))
                } catch (e: Exception) {
                    logger.error("Error saving module config.", e)
                }
            }
        }
    }

    private fun entry(module: Module): JsonObject {
        val settings = JsonObject()
        for ((name, setting) in module.settings) {
            if (setting !is Saving) continue
            try { settings.add(name, setting.write(gson)) } catch (e: Exception) { logger.error("Error saving setting $name of ${module.name}", e) }
        }
        return JsonObject().apply {
            addProperty("name", module.name)
            addProperty("enabled", module.enabled)
            add("settings", settings)
        }
    }

    private fun writeFile(jsonArray: JsonArray) {
        val text = gson.toJson(jsonArray)
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text, Charsets.UTF_8)
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Exception) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /** The file's modules; null when empty or missing. A file that can't be read is copied aside before anything overwrites it. */
    private fun readFile(): JsonArray? {
        val text = try { if (file.isFile) file.readText(Charsets.UTF_8) else return null } catch (e: Exception) { logger.error("Error reading module config", e); return null }
        if (text.isBlank()) return null
        return try {
            JsonParser.parseString(text).asJsonArray
        } catch (e: Exception) {
            logger.error("Module config $file is broken, keeping a copy", e)
            try { file.copyTo(File(file.parentFile, file.name + ".broken"), overwrite = true) } catch (_: Exception) {}
            null
        }
    }

    internal companion object {
        private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
        private val lock = Any()

        private fun key(entry: JsonObject) = entry.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.lowercase()

        /** [file] with [entries] in it: each one's settings over its old ones, everything else as it was. */
        fun merge(file: JsonArray, entries: List<JsonObject>): JsonArray {
            val old = file.filterIsInstance<JsonObject>().associateBy(::key)
            for (new in entries) {
                val entry = old[key(new)] ?: JsonObject().also(file::add)
                val settings = entry.get("settings")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
                for ((name, value) in new.getAsJsonObject("settings").entrySet()) settings.add(name, value)
                entry.add("name", new.get("name"))
                entry.add("enabled", new.get("enabled"))
                entry.add("settings", settings)
            }
            return file
        }
    }

    override fun toString(): String {
        return "ModuleConfig(file=$file)"
    }
}