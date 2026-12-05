package com.engineerclient

import com.engineerclient.misc.ImportTables
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.fabricmc.loader.api.FabricLoader
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint
import org.slf4j.LoggerFactory
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

// PreLaunch, before other mods read configs. Fresh install: copy Odin/Devonian/Blade Addons configs -> ImportTables.IMPORTED (for ModImport) + Odin's ADM_NAMES modules -> adm-config.json. Fresh install or new EC version: switch off overlapping features in those configs; nothing else touched.
object ModTakeover : PreLaunchEntrypoint {
    private val logger = LoggerFactory.getLogger("engineerclient")
    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    // Odin modules with identical name+settings in ADM.
    private val ADM_NAMES = setOf(
        "Better Party Finder", "Blessing Display", "Blood Camp", "Camera", "Chat Commands",
        "Command Keybinds", "Croesus", "Door Highlight", "Dungeon Map", "Etherwarp", "Gyro Wand",
        "Invincibility Timer", "Leap Menu", "Livid Solver", "Mage Beam", "Melody Message",
        "Mimic", "Player Display", "Player Size", "Ragnarock",
        "Slot Binds", "Spirit Bear", "Splits", "Spring Boots", "Terracotta Timer",
        "Waypoints", "Wither Dragons",
    )
    private val ODIN_TAKEN = ADM_NAMES + ImportTables.ODIN.keys + setOf("Dungeon Queue", "Tick Timers")

    private val switched = mutableListOf<String>()

    fun announce() {
        if (switched.isEmpty()) return
        EngineerClient.msg("§7Switched off what Engineer Client also does: §f${switched.joinToString("§7, §f")}")
        switched.clear()
    }

    override fun onPreLaunch() {
        try { run(File(FabricLoader.getInstance().gameDir.toFile(), "config")) } catch (t: Throwable) { logger.warn("[ec] taking over other mods' configs failed", t) }
    }

    private fun run(config: File) {
        val odin = File(config, "odin/odin-config.json")
        val devonian = File(config, "devonianConfig.json")
        val blade = File(config, "blade-addons.json")

        if (!File(config, "engineerclient/config.json").exists()) {
            val saved = File(config, ImportTables.IMPORTED)
            // Existing copy = from a launch that died before import, taken before anything was switched off.
            val kept = listOf(odin, devonian, blade).count { keep(it, File(saved, it.name)) }
            if (kept > 0) File(saved, ImportTables.PENDING).let { if (!it.exists()) it.createNewFile() }
            val adm = File(config, "adm/adm-config.json")
            val odinJson = (read(File(saved, odin.name)) ?: read(odin)) as? JsonArray
            if (!adm.exists() && odinJson != null) {
                val own = JsonArray().apply { odinJson.filter { (it as? JsonObject)?.get("name")?.asString in ADM_NAMES }.forEach(::add) }
                adm.parentFile.mkdirs()
                write(adm, own)
            }
        }

        // Only on new install/version: a module re-enabled by hand stays on.
        val stamp = File(config, "engineerclient/takeover-version")
        val version = FabricLoader.getInstance().getModContainer("engineerclient").map { it.metadata.version.friendlyString }.orElse("?")
        if (stamp.isFile && stamp.readText().trim() == version) return

        (read(odin) as? JsonArray)?.let { list ->
            var off = 0
            for (m in list) {
                val o = m as? JsonObject ?: continue
                val name = o["name"]?.asString ?: continue
                if (name in ODIN_TAKEN && o["enabled"]?.asBoolean == true) { o.addProperty("enabled", false); off++; switched += "Odin $name" }
            }
            if (off > 0) { write(odin, list); logger.info("[ec] switched off $off Odin modules Engineer Client has") }
        }
        (read(devonian) as? JsonObject)?.let { root ->
            val c = root.getAsJsonObject("config") ?: return@let
            if (switchOff(c, ImportTables.DEVONIAN.keys, "Devonian") > 0) write(devonian, root)
        }
        (read(blade) as? JsonObject)?.let { root ->
            if (switchOff(root, ImportTables.BLADE.keys, "Blade") > 0) write(blade, root)
        }
        stamp.parentFile.mkdirs()
        stamp.writeText(version)
    }

    private fun keep(from: File, to: File): Boolean {
        if (to.isFile) return true
        if (!from.isFile) return false
        return try {
            to.parentFile.mkdirs()
            val tmp = File(to.parentFile, to.name + ".ec-tmp")
            Files.copy(from.toPath(), tmp.toPath(), StandardCopyOption.REPLACE_EXISTING)
            Files.move(tmp.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (t: Throwable) {
            logger.warn("[ec] copying ${from.name} failed", t)
            false
        }
    }

    private fun switchOff(json: JsonObject, keys: Set<String>, mod: String): Int {
        var off = 0
        for (k in keys) {
            val v = json[k] ?: continue
            if (v.isJsonPrimitive && v.asJsonPrimitive.isBoolean && v.asBoolean) { json.addProperty(k, false); off++; switched += "$mod $k" }
        }
        return off
    }

    private fun read(file: File): JsonElement? = try { if (file.isFile) JsonParser.parseString(file.readText()) else null } catch (t: Throwable) { null }

    private fun write(file: File, json: JsonElement) {
        val tmp = File(file.parentFile, file.name + ".ec-tmp")
        tmp.writeText(gson.toJson(json))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}
