package com.engineerclient.clickgui

import com.adm.clickgui.settings.impl.HudElement
import io.github.aeterna.gui.HudVersions
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Report O3: the engines copy their settings on SubscribeWhile.changed() instead of every tick, so every input of those copies
// must signal it. A HUD show/hide toggle (Driver Sync, Entity States, Mob Smoothness overlays feed engine flags) used to send none.
class EngineSyncSignalTest {
    @Test fun aHudToggleIsASettingsChange() {
        val hud = HudElement(0, 0, 1f, enabled = true)
        val before = HudVersions.settings
        hud.enabled = false
        assertEquals(1, HudVersions.settings - before, "a real toggle signals once")
        hud.enabled = false
        assertEquals(1, HudVersions.settings - before, "an equal write signals nothing")
        hud.enabled = true
        assertEquals(2, HudVersions.settings - before)
    }

    // A perf module's master off is its old path: no switch may stay on with it (inventory "Suspicious" #3: Item & Name Tag
    // Engine kept three on, Entity Culling's hide-rule switches ignored it). Settings meant to act with their module off are
    // AbFactors.MODULE_INDEPENDENT and are copied without the master on purpose.
    @Test fun aMasterOffIsTheOldPath() {
        val files = Files.list(Path.of("src/performance")).use { s -> s.filter { it.toString().endsWith(".kt") }.toList() } +
            listOf(Path.of("src/culling/EntityCulling.kt"))
        for (f in files) {
            val src = Files.readString(f)
            assertFalse(Regex("""=\s*!(on|enabled)\s*\|\|""").containsMatchIn(src), "$f keeps a switch on with its master off")
        }
        // the measuring rate never follows a master (inventory: Entity Engine off probed every refresh, biasing its own A/B)
        assertFalse("liveAllocSampleEvery = if (on)" in Files.readString(Path.of("src/performance/EntityEngine.kt")))
        val ec = Files.readString(Path.of("src/culling/EntityCulling.kt"))
        assertTrue("ecHidePerTick = enabled && hidePerTick" in ec && "cullBeforeHide = enabled && cullBeforeHide" in ec)
    }

    @Test fun engineSyncsArePushedNotPolled() {
        for (f in listOf("src/performance/AeternaModule.kt", "src/culling/EntityCulling.kt", "src/culling/ChunkCulling.kt")) {
            val src = Files.readString(Path.of(f))
            assertFalse(Regex("""on<TickEvent\.(End|Start)>\s*\{\s*syncToEngine\(\)""").containsMatchIn(src), "$f polls syncToEngine per tick")
            assertTrue("fun installEngineSync() = " in src && "SubscribeWhile.watch { syncToEngine() }" in src, "$f pushes on change")
        }
        val init = Files.readString(Path.of("src/EngineerClient.kt"))
        assertTrue("AeternaModule.installEngineSync()" in init && "EntityCulling.installEngineSync()" in init && "ChunkCulling.installEngineSync()" in init)
        // Chunk Culling's 5 switches and tuning numbers used to land up to 20 ticks late (inventory "Suspicious" #2)
        val cull = Files.readString(Path.of("src/culling/ChunkCulling.kt"))
        assertFalse(Regex("""%\s*20\s*==\s*0""").containsMatchIn(cull), "ChunkCulling polls its sync")
        assertFalse("TickEvent.End" in cull, "ChunkCulling needs no tick handler")
        assertFalse("syncToEngine()" in init, "EngineerClient only installs the syncs")
        val aeterna = Files.readString(Path.of("src/performance/AeternaModule.kt"))
        assertTrue("[AETERNA][SYNC][THREAD]" in aeterna, "off-thread syncs are handed to the client thread, loudly")
    }

    // Hook/Tick Engine re-read their HUD toggle and the profiler state every tick because profiler start/stop sent no signal
    // (tech-debt flag, owner chose "signal prof start/stop")
    @Test fun profilerStartStopIsAChangeSignal() {
        val prof = Files.readString(Path.of("src/aeterna/prof/AeternaProfiler.java"))
        assertTrue(Regex("""active = true;\s*(//[^\n]*\n\s*)*com\.adm\.events\.core\.SubscribeWhile\.changed\(\);""").containsMatchIn(prof), "start signals")
        val finish = prof.substring(prof.indexOf("private static void finishSession("))
        assertTrue(Regex("""active = false;\s*com\.adm\.events\.core\.SubscribeWhile\.changed\(\);""").containsMatchIn(finish), "finish signals")
        for (f in listOf("src/performance/HookEngine.kt", "src/performance/TickEngine.kt")) {
            val src = Files.readString(Path.of(f))
            val tickBodies = Regex("""on<TickEvent\.End>\s*\{([^{}]*)\}""").findAll(src).map { it.groupValues[1] }.toList()
            assertTrue(tickBodies.isNotEmpty(), "$f still has its gated tick handlers")
            for (b in tickBodies) {
                assertFalse("AeternaProfiler.active" in b || "overlay.enabled" in b || "live()" in b, "$f re-reads a signalled flag per tick: $b")
            }
            assertTrue(Regex("""RateWindow\.listen\(\{ overlayOn \}""").containsMatchIn(src), "$f rolls its rate window only while the HUD is shown")
            assertFalse("send none" in src || "sends no signal" in src, "$f keeps the stale 'no signal' comment")
        }
        for (f in listOf("src/render/terrain/TerrainDraw.kt", "src/performance/ChunkBuildEngine.kt")) {
            val src = Files.readString(Path.of(f))
            assertTrue("SubscribeWhile.watch { sync() }" in src, "$f pushes sync on change")
            assertFalse(Regex("""on<TickEvent\.End>\s*\{\s*sync\(\)""").containsMatchIn(src), "$f must not poll sync per tick")
        }
    }

    @Test fun terrainDrawInitializesDelegatesBeforeWatch() {
        val stream = javaClass.classLoader.getResourceAsStream("com/engineerclient/render/terrain/TerrainDraw.class")!!
        val node = org.objectweb.asm.tree.ClassNode().also {
            org.objectweb.asm.ClassReader(stream.readBytes()).accept(it, org.objectweb.asm.ClassReader.SKIP_FRAMES)
        }
        val clinit = node.methods.first { it.name == "<clinit>" }.instructions.toArray()
        val overlayPut = clinit.indexOfFirst {
            it is org.objectweb.asm.tree.FieldInsnNode && it.opcode == org.objectweb.asm.Opcodes.PUTSTATIC && it.name == "overlay\$delegate"
        }
        val watchCall = clinit.indexOfFirst {
            it is org.objectweb.asm.tree.MethodInsnNode && it.owner == "com/adm/events/core/SubscribeWhile" && it.name == "watch"
        }
        assertTrue(overlayPut >= 0 && watchCall > overlayPut, "TerrainDraw <clinit> must assign overlay\$delegate ($overlayPut) before SubscribeWhile.watch ($watchCall)")

        // Guard every Module calling SubscribeWhile.watch inside init { ... } against declaring delegates after init.
        for (path in listOf(
            "src/render/terrain/TerrainDraw.kt",
            "src/performance/ChunkBuildEngine.kt",
            "src/performance/HookEngine.kt",
            "src/performance/TickEngine.kt",
            "src/visual/Performance.kt",
            "src/render/Visibility.kt",
        )) {
            val src = Files.readString(Path.of(path))
            val initPos = src.indexOf("\n    init {")
            val lastDelegate = maxOf(src.lastIndexOf(" by HUD("), src.lastIndexOf("Setting("))
            assertTrue(initPos > lastDelegate, "$path declares a delegate after init { ... } which SubscribeWhile.watch runs synchronously")
        }
    }
}
