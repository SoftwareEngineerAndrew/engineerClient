package com.engineerclient.misc

import com.engineerclient.EngineerClient
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.loader.api.FabricLoader
import net.fabricmc.loader.api.metadata.ModOrigin
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

// Mod ids whose features EC has built in; ids also listed under "conflicts" in fabric.mod.json.
// Jars in EC's own folder get renamed to .jar.disabled (the launchers' disabled-mod name); already loaded, so it applies next launch.
object ModConflicts {
    val MODS = linkedMapOf(
        "packdisabler" to "Pack Disabler",
        "gnetum" to "Gnetum",
        "exordium" to "Exordium",
        "entityculling" to "Entity Culling",
        "immediatelyfast" to "ImmediatelyFast",
        "catharsis" to "Catharsis",
        "noammaddons" to "NoammAddons",
        "ixeris" to "Ixeris",
        "betterblockentities" to "Better Block Entities",
        "odin" to "Odin",
        "devonian" to "Devonian",
        "lumen" to "Lumen",
        "birdaddon" to "Bird Addons",
        "birdaddons" to "Bird Addons",
        "blade-addons" to "Blade Addons",
        "bladeaddons" to "Blade Addons",
    )

    fun found(loaded: (String) -> Boolean): List<String> = MODS.filterKeys(loaded).values.toList()

    // Only top-level jars beside EC's jar; dev runs (EC from a classes folder) disable nothing.
    fun sameFolder(ec: Path?, jars: Map<String, Path?>): Map<String, Path> {
        val dir = ec?.takeIf { it.toString().endsWith(".jar") }?.toAbsolutePath()?.parent ?: return emptyMap()
        return jars.mapNotNull { (id, jar) ->
            jar?.takeIf { it.toString().endsWith(".jar") && it.toAbsolutePath().parent == dir }?.let { id to it }
        }.toMap()
    }

    fun disabledName(jar: Path): Path = jar.resolveSibling("${jar.fileName}.disabled")

    private var told = false

    fun install() {
        val loader = FabricLoader.getInstance()
        val ids = MODS.keys.filter(loader::isModLoaded)
        if (ids.isEmpty()) return
        val jars = sameFolder(jarOf("engineerclient"), ids.associateWith(::jarOf))
        jars.values.forEach(::disable)
        val off = ids.filter { it in jars }.map { MODS.getValue(it) }
        val left = ids.filter { it !in jars }.map { MODS.getValue(it) }
        EngineerClient.logger.warn("[ec] conflicting mods loaded: {}; disabled: {}", (off + left).joinToString(), off.joinToString())
        ClientPlayConnectionEvents.JOIN.register { _, _, client ->
            client.execute { EngineerClient.safely("mod conflicts") { if (!told) { told = true; tell(off, left) } } }
        }
    }

    private fun jarOf(id: String): Path? = FabricLoader.getInstance().getModContainer(id).orElse(null)
        ?.origin?.takeIf { it.kind == ModOrigin.Kind.PATH }?.paths?.singleOrNull()

    private fun disable(jar: Path) {
        val to = disabledName(jar)
        try {
            Files.move(jar, to, StandardCopyOption.REPLACE_EXISTING)
        } catch (t: Throwable) {
            // Windows locks loaded jars: rename once this process has exited.
            if (!System.getProperty("os.name").startsWith("Windows")) return EngineerClient.logger.warn("[ec] disabling {} failed", jar, t)
            val pid = ProcessHandle.current().pid()
            fun q(p: Path) = "'" + p.toAbsolutePath().toString().replace("'", "''") + "'"
            val cmd = "Wait-Process -Id $pid -ErrorAction SilentlyContinue; Move-Item -LiteralPath ${q(jar)} -Destination ${q(to)} -Force"
            Runtime.getRuntime().addShutdownHook(Thread {
                runCatching { ProcessBuilder("powershell", "-NoProfile", "-WindowStyle", "Hidden", "-Command", cmd).start() }
            })
        }
    }

    private fun tell(off: List<String>, left: List<String>) {
        if (off.isNotEmpty()) {
            EngineerClient.msg("§c§lDisabled conflicting mods: §f${off.joinToString("§7, §f")}")
            EngineerClient.msg("§7EngineerClient already has these built in. Restart the game to finish.")
        }
        if (left.isNotEmpty()) {
            EngineerClient.msg("§c§lConflicting mods: §f${left.joinToString("§7, §f")}")
            EngineerClient.msg("§7EngineerClient already has these built in. Remove them from your mods folder.")
        }
    }
}
