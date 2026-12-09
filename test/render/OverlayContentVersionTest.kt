package com.engineerclient.render.overlay

import com.adm.features.impl.dungeon.map.DoorEdits
import com.adm.features.impl.dungeon.map.tile.DoorRotation
import com.adm.features.impl.dungeon.map.tile.DoorType
import com.adm.features.impl.dungeon.map.tile.DungeonDoor
import com.adm.utils.Colors
import com.adm.utils.IVec2
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

// Audit section 5 (V1 + item 6): retained overlay keys are content versions bumped at the write, never identity hashes or counts
// sampled a tick later.
class OverlayContentVersionTest {

    private fun key(doorsVersion: Int, predVersion: Int) =
        OverlayKeys.doors(3, true, false, true, 2, 0x7F0000, 0x007F00, 9, doorsVersion, predVersion)

    @Test
    fun everyScannedDoorWriteBumpsTheDoorVersionAndTheKey() {
        val doors = ConcurrentHashMap<IVec2, DungeonDoor>()
        val k = IVec2(1, 2)
        var v = DoorEdits.version
        fun bumped(what: String) {
            assertNotEquals(v, DoorEdits.version, "$what bumps DoorEdits.version")
            assertNotEquals(key(v, 0), key(DoorEdits.version, 0), "$what changes the door layer key")
            v = DoorEdits.version
        }
        fun same(what: String) = assertEquals(v, DoorEdits.version, "$what: no content change, no rebuild")

        DoorEdits.mark(doors, k, 0, 1, DoorRotation.Horizontal, DoorType.Wither); bumped("map adds a door")
        DoorEdits.mark(doors, k, 0, 1, DoorRotation.Horizontal, DoorType.Wither); same("same door again")
        // the in-place recolour (MapScan.markDoor): same key, same count, only door.type changes. Was invisible to the count check.
        DoorEdits.mark(doors, k, 0, 1, DoorRotation.Horizontal, DoorType.Normal); bumped("map changes the door type in place")
        assertEquals(DoorType.Normal, doors[k]!!.type)
        assertFalse(DoorEdits.add(doors, k, DungeonDoor(IVec2(0, 1), DoorRotation.Horizontal, DoorType.Blood, Colors.WHITE))); same("add over an existing door")
        assertTrue(DoorEdits.add(doors, IVec2(3, 3), DungeonDoor(IVec2(1, 1), DoorRotation.Vertical, DoorType.Wither, Colors.WHITE))); bumped("world scan reveals a door")
        // same-count swap: one removed, another added between two reads. Was: count 2 -> 2, stale.
        assertTrue(DoorEdits.remove(doors, k)); bumped("map forbids a door")
        assertFalse(DoorEdits.remove(doors, k)); same("remove of a missing door")
        DoorEdits.mark(doors, IVec2(5, 5), 2, 2, DoorRotation.Vertical, DoorType.Blood); bumped("swap-in")
        DoorEdits.setType(doors[IVec2(5, 5)]!!, DoorType.Blood); same("setType to the same type")
        DoorEdits.clear(doors); bumped("world load clears")
        assertTrue(doors.isEmpty())
    }

    @Test
    fun predictionSnapshotVersionMovesOnlyWhenTheSnapshotChanges() {
        val ov = ObservedVersion()
        val a = listOf(1, 2)
        val v0 = ov.observe(a)
        assertEquals(v0, ov.observe(a), "same snapshot every frame: stable key")
        val v1 = ov.observe(listOf(1, 2))
        assertNotEquals(v0, v1, "a new prediction pass publishes a new snapshot (even equal content): seen the frame it is first read")
        assertNotEquals(key(0, v0), key(0, v1))
        val v2 = ov.observe(null)
        assertNotEquals(v1, v2)
        assertEquals(v2, ov.observe(null))
    }

    @Test
    fun contentVersionBumps() {
        val cv = ContentVersion()
        val a = cv.value
        cv.bump()
        assertNotEquals(a, cv.value)
        assertNotEquals(
            OverlayKeys.versioned(OverlayKeys.L_MAP_INFO, a.toLong(), 7L),
            OverlayKeys.versioned(OverlayKeys.L_MAP_INFO, cv.value.toLong(), 7L),
        )
    }

    private fun src(path: String) = File(path).readText()

    @Test
    fun noIdentityHashKeysLeftInTheConvertedOwners() {
        for (p in listOf(
            "src/adm/features/impl/dungeon/MapInfo.kt",
            "src/adm/features/impl/dungeon/puzzlesolvers/BlazeSolver.kt",
            "src/dungeon/BossWaypoints.kt",
        )) assertFalse("identityHashCode" in src(p), "$p: layer key must be a content version, not an identity hash")
        val boss = src("src/dungeon/BossWaypoints.kt")
        // every list mutation bumps the version on the same line (add/remove/clear/load)
        for (line in boss.lines()) {
            val t = line.trim()
            if (t.startsWith("//")) continue
            if (Regex("""waypoints(\s*\+=|\.remove\(|\.removeIf|\.clear\(\))""").containsMatchIn(t)) {
                val idx = boss.indexOf(line)
                val window = boss.substring(idx, minOf(boss.length, idx + line.length + 120))
                assertTrue("version.bump()" in window, "BossWaypoints mutation without a version bump: $t")
            }
        }
    }

    @Test
    fun everyScannedDoorWriterGoesThroughDoorEdits() {
        val dir = File("src/adm/features/impl/dungeon")
        val bad = Regex("""doors\[[^\]]+\]\s*=(?!=)|doors\.(remove|clear|put|putIfAbsent|compute|merge)\(|door\.type\s*=(?!=)|\.type\s*=\s*type\b""")
        dir.walkTopDown().filter { it.extension == "kt" && it.name != "DoorEdits.kt" }.forEach { f ->
            f.readLines().forEachIndexed { i, line ->
                if (line.trim().startsWith("//")) return@forEachIndexed
                assertFalse(bad.containsMatchIn(line), "${f.path}:${i + 1} writes scanned doors without DoorEdits (no version bump): ${line.trim()}")
            }
        }
        val dh = src("src/adm/features/impl/dungeon/DoorHighlight.kt")
        assertTrue("DoorEdits.version" in dh && "MapPrediction.certainDoorsVersion" in dh, "door key takes both source versions")
        assertFalse("lastDoorCount" in dh || "lastPredictedCount" in dh, "the tick-late count check is gone")
    }
}
