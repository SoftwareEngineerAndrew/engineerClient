@file:Suppress("unused")

package com.adm.config

import com.adm.AdmMod
import com.adm.AdmMod.logger
import com.adm.clickgui.settings.Saving
import com.adm.features.Module
import com.adm.features.ModuleManager
import com.engineerclient.misc.DiskWrites
import com.google.gson.*
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal fun atomicWriteText(target: File, text: String) {
    val tmp = File(target.parentFile, target.name + ".tmp").apply { writeText(text, Charsets.UTF_8) }
    try { Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }
    catch (_: Exception) { Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING) }
}

class ModuleConfig internal constructor(file: File) {
    constructor(fileName: String) : this(File(AdmMod.configFile, "addons/$fileName"))
    internal val modules: HashMap<String, Module> = hashMapOf()
    internal val file: File = file.apply { try { parentFile.mkdirs(); createNewFile() } catch (e: Exception) { logger.error("Error initializing module config", e) } }

    fun load() {
        DiskWrites.flush()
        val json = readFile() ?: return
        for (entry in json) {
            val obj = entry as? JsonObject ?: continue
            try {
                val module = modules[obj.get("name")?.asString?.lowercase() ?: continue] ?: continue
                obj.get("enabled")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { if (it != module.enabled) module.toggle() }
                val settingObj = obj.get("settings")?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet() ?: continue
                for ((key, value) in settingObj) {
                    try { (module.settings[key] as? Saving)?.read(value ?: continue, gson) } catch (e: Exception) { logger.error("Error loading setting $key of ${module.name}", e) }
                }
            } catch (e: Exception) { logger.error("Error loading module ${obj.get("name")}", e) }
        }
    }

    fun save() = save(modules.values)
    fun saveAsync() = save()
    fun saveNow() { save(modules.values); DiskWrites.flush() }
    fun saveModule(module: Module) = save(listOf(module))

    private fun save(changed: Collection<Module>) {
        val entries = changed.map(::entry)
        DiskWrites.write { synchronized(lock) { try { atomicWriteText(file, gson.toJson(merge(readFile() ?: JsonArray(), entries))) } catch (e: Exception) { logger.error("Error saving module config.", e) } } }
    }

    private fun entry(module: Module): JsonObject {
        val settings = JsonObject()
        for ((name, setting) in module.settings) if (setting is Saving) try { settings.add(name, setting.write(gson)) } catch (e: Exception) { logger.error("Error saving setting $name of ${module.name}", e) }
        return JsonObject().apply { addProperty("name", module.name); addProperty("enabled", module.enabled); add("settings", settings) }
    }

    private fun readFile(): JsonArray? {
        val text = try { if (file.isFile) file.readText(Charsets.UTF_8) else return null } catch (e: Exception) { logger.error("Error reading module config", e); return null }
        if (text.isBlank()) return null
        return try { JsonParser.parseString(text).asJsonArray } catch (e: Exception) {
            logger.error("Module config $file is broken, keeping a copy", e)
            try { file.copyTo(File(file.parentFile, file.name + ".broken"), overwrite = true) } catch (_: Exception) {}
            null
        }
    }

    internal companion object {
        private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
        private val lock = Any()
        private fun key(entry: JsonObject) = entry.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.lowercase()
        fun merge(file: JsonArray, entries: List<JsonObject>): JsonArray {
            val old = file.filterIsInstance<JsonObject>().associateBy(::key)
            for (new in entries) {
                val entry = old[key(new)] ?: JsonObject().also(file::add)
                val settings = entry.get("settings")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
                for ((name, value) in new.getAsJsonObject("settings").entrySet()) settings.add(name, value)
                entry.add("name", new.get("name")); entry.add("enabled", new.get("enabled")); entry.add("settings", settings)
            }
            return file
        }
    }

    override fun toString(): String = "ModuleConfig(file=$file)"
}

object Profiles {
    private val dir = File(AdmMod.configFile, "profiles")
    private val validName = Regex("[A-Za-z0-9_-]{1,32}")
    fun valid(name: String) = validName.matches(name)
    fun list(): List<String> = dir.listFiles()?.filter { it.isDirectory }?.map { it.name }?.sorted().orEmpty()
    fun save(name: String) {
        ModuleManager.saveConfigurationsNow()
        val target = File(dir, name).apply { deleteRecursively() }
        for (c in ModuleManager.configs) c.file.takeIf { it.isFile }?.copyTo(File(target, c.file.relativeTo(AdmMod.configFile).path), overwrite = true)
    }
    fun load(name: String): Boolean {
        val source = File(dir, name).takeIf { it.isDirectory } ?: return false
        DiskWrites.flush()
        for (c in ModuleManager.configs) File(source, c.file.relativeTo(AdmMod.configFile).path).takeIf { it.isFile }?.copyTo(c.file, overwrite = true)
        ModuleManager.loadConfigurations(); return true
    }
    fun delete(name: String): Boolean = File(dir, name).let { it.isDirectory && it.deleteRecursively() }
}
