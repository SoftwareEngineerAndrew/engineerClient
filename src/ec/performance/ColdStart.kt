package com.engineerclient.performance

import com.engineerclient.EngineerClient
import com.google.gson.JsonParser
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.chunk.LevelChunkSection
import java.nio.file.Files

// One-off costs that otherwise land on the game thread mid-run, paid on background threads before.
object ColdStart {
    private var classesQueued = false

    fun register() {
        // Lithium drops all block-state flags on every tag reload (each server join); the next block change rebuilt them on
        // the game thread (~30-40 ms, first block broken in a run). A scratch section's setBlockState runs the same lazy init.
        ClientPlayConnectionEvents.JOIN.register { handler, _, _ ->
            val factory = handler.level.palettedContainerFactory()
            background("ec warm block info") { LevelChunkSection(factory).setBlockState(0, 0, 0, Blocks.STONE.defaultBlockState(), false) }
        }
        // First use of a class mid-run costs ~1-4 ms each on the game thread (jar read + mixin scan + define); load them all once here
        ClientTickEvents.END_CLIENT_TICK.register { mc ->
            if (!classesQueued && mc.isGameLoadFinished && mc.gui.overlay() == null) {
                classesQueued = true
                background("ec preload classes") { preloadClasses() }
                // render thread (font), once, at the title screen: the first Click GUI open no longer builds every view
                EngineerClient.safely("ec prebuild click gui") { com.engineerclient.gui.AdmClickGui.prebuild() }
            }
        }
    }

    private fun background(name: String, block: () -> Unit) {
        Thread({ EngineerClient.safely(name) { block() } }, name).apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    private fun preloadClasses() {
        val roots = FabricLoader.getInstance().getModContainer("engineerclient").orElse(null)?.rootPaths ?: return
        val mixinPackages = roots.flatMap { root ->
            Files.list(root).use { s -> s.filter { it.fileName.toString().endsWith("mixins.json") }.toList() }
                .mapNotNull { runCatching { JsonParser.parseString(Files.readString(it)).asJsonObject.get("package")?.asString }.getOrNull() }
        }
        val loader = ColdStart::class.java.classLoader
        var loaded = 0
        val t0 = System.nanoTime()
        for (root in roots) Files.walk(root).use { s ->
            for (p in s) {
                val name = className(root.relativize(p).toString(), mixinPackages) ?: continue
                try { Class.forName(name, false, loader); loaded++ } catch (_: Throwable) {}
            }
        }
        EngineerClient.logger.info("[ec] preloaded $loaded classes in ${(System.nanoTime() - t0) / 1_000_000} ms")
    }

    // Mixin packages must never be loaded directly (Mixin throws).
    internal fun className(entry: String, mixinPackages: List<String>): String? {
        val path = entry.replace('\\', '/')
        if (!path.endsWith(".class") || path.startsWith("META-INF/") || path.endsWith("module-info.class") || path.endsWith("package-info.class")) return null
        val name = path.removeSuffix(".class").replace('/', '.')
        return name.takeIf { n -> mixinPackages.none { n.startsWith("$it.") } }
    }
}
