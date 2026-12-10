package com.engineerclient.hud

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// R3 §3: debug-HUD text is built on the HUD pass at its cadence, never inside stateHash; the key moves only when the text does.
class SnapshotLinesTest {
    @Test fun buildsOnlyWhenShownAndDueAndKeysOnTextChanges() {
        var text = "a"
        var builds = 0
        val snap = SnapshotLines("probe", { 4 }) { builds++; listOf(text) }
        val t = 9_000_000
        assertEquals(0L, snap.key(false))
        SnapshotLines.tickAll(t)
        assertEquals(0, builds, "not shown: nothing built")

        val k0 = snap.key(true)
        SnapshotLines.tickAll(t + 1)
        assertEquals(1, builds)
        val k1 = snap.key(true)
        assertTrue(k1 != k0 && k1 != 0L, "first text")
        assertEquals(listOf("a"), snap.lines)

        SnapshotLines.tickAll(t + 2)
        assertEquals(1, builds, "not due yet")
        snap.key(true)
        SnapshotLines.tickAll(t + 5)
        assertEquals(2, builds, "due after 4 ticks")
        assertEquals(k1, snap.key(true), "same text: same key, no re-capture")

        text = "b"
        SnapshotLines.tickAll(t + 9)
        assertEquals(3, builds)
        assertTrue(snap.key(true) != k1, "changed text: new key")
        assertEquals(listOf("b"), snap.lines)
    }

    // a HUD whose shown condition is live data (not just its toggles) re-checks it when drawn: a tier re-capture for a neighbour
    // must not draw the last snapshot after the data went away
    @Test fun cullingHudDrawRechecksItsShownCondition() {
        val src = Files.readString(Path.of("src/culling/ChunkCulling.kt"))
        val draw = src.substring(src.indexOf("\"Culling HUD\","), src.indexOf("}.withStateHash {", src.indexOf("\"Culling HUD\",")))
        assertTrue("if (!statsShown()) return@HUD 0 to 0" in draw)
        assertTrue("statsSnap.key(statsShown())" in src)
    }

    // every converted debug HUD's stateHash is a version read: no string building, hashing or list walking per frame
    @Test fun convertedDebugHudKeysAreVersionReads() {
        val files = mapOf(
            "src/performance/AeternaModule.kt" to listOf("guiHudSnap", "hudWaveSnap", "entitySnap", "mobSnap", "drvSnap"),
            "src/performance/ChunkBuildEngine.kt" to listOf("hudSnap"), "src/performance/HookEngine.kt" to listOf("hudSnap"),
            "src/performance/ItemNameTagEngine.kt" to listOf("hudSnap"), "src/performance/TickEngine.kt" to listOf("hudSnap"),
            "src/culling/ChunkCulling.kt" to listOf("statsSnap"), "src/performance/EntityEngine.kt" to listOf("hudSnap"),
            "src/render/overlay/WorldOverlays.kt" to listOf("hudSnap"), "src/render/terrain/TerrainDraw.kt" to listOf("hudSnap"),
        )
        for ((f, snaps) in files) {
            val src = Files.readString(Path.of(f))
            for (snap in snaps) {
                val at = src.indexOf("$snap.key(")
                assertTrue(at >= 0, "$f: $snap keyed")
                val block = src.substring(src.lastIndexOf("withStateHash {", at), at)
                for (bad in listOf("hashCode", "format(", "Lines()", "Line()", "tickToken")) {
                    assertTrue(bad !in block, "$f $snap: '$bad' in stateHash")
                }
            }
            assertTrue("tickToken() / " !in src || f.endsWith("AeternaModule.kt"), "$f: bucket keys replaced by SnapshotLines")
        }
    }
}
