package com.engineerclient.culling

import com.engineerclient.dungeonpack.pack.DungeonFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Cleanup wave: culling tunables default to the literals they replaced; dungeon door coordinates come from DungeonFrame
// and match the ground truth measured on lossless captures (18 door openings, 3 runs of dungeon-recorder-data-2026-10-16:
// every opening changed exactly y 69..72, along 14..16, across offsets {30, 31, 0}; lintel y 73 never changed).
class CullTunablesTest {
    @Test
    fun defaultsEqualOldLiterals() {
        assertEquals(5, CullTunables.DEF_MAX_STEPS)
        assertEquals(1.5, CullTunables.DEF_MARGIN)
        assertEquals(15.0, CullTunables.DEF_ANGLE_MARGIN_DEG)
        assertEquals(105.0, CullTunables.DEF_ROOF_Y)
        assertEquals(30.0, CullTunables.DEF_FOV_MIN)
        assertEquals(150.0, CullTunables.DEF_FOV_MAX)
        assertEquals(0.5, CullTunables.DEF_ASPECT_FLOOR)
        assertEquals(0.1, CullTunables.DEF_DEPTH_EPSILON)
        assertEquals(140.0, CullTunables.DEF_JOIN_TOP_Y)
        assertEquals(8, CullTunables.DEF_MAX_ROOM)
        assertEquals(0.25f, CullTunables.DEF_RESOLVE_ANGLE_DEG)
        assertEquals(0.5f, CullTunables.DEF_RESOLVE_FOV_DEG)
        assertEquals(1000L, CullTunables.DEF_LINK_GAP_MS)
        assertEquals(10_000L, CullTunables.DEF_LINK_OPEN_MS)
        assertEquals(100L, CullTunables.DEF_LINK_UNKNOWN_MS)
        assertEquals(16L, CullTunables.DEF_LINK_STAGGER_MS)
        // Particle Culling's Keep Nearby was the literal 16.0 (4 blocks squared)
        assertEquals(4.0, CullTunables.DEF_PARTICLE_KEEP_NEAR)
        assertEquals(CullTunables.DEF_MAX_STEPS, CullTunables.maxSteps)
        assertEquals(CullTunables.DEF_ROOF_Y, CullTunables.roofY)
    }

    @Test
    fun doorGeometryMatchesCaptureGroundTruth() {
        // Block range of the opening (inclusive) and its exclusive top face (lintel row).
        assertEquals(69, DungeonFrame.DOOR_Y_MIN)
        assertEquals(72, DungeonFrame.DOOR_Y_MAX)
        assertEquals(73, DungeonFrame.DOOR_TOP_EXCLUSIVE)
        // PortalRule's opening box uses world coordinates: bottom face of 69 to top face of 72 (was the literal 69.0..73.0).
        assertEquals(69.0, PortalRule.DOOR_Y_MIN)
        assertEquals(73.0, PortalRule.DOOR_Y_TOP)
        // Along the wall: 14..16 from the tile min (pillars 13 and 17), centred on tileCentre.
        assertEquals(14, DungeonFrame.DOOR_ALONG_MIN)
        assertEquals(16, DungeonFrame.DOOR_ALONG_MAX)
        assertEquals(DungeonFrame.tileCentre(0) - DungeonFrame.tileMin(0), (DungeonFrame.DOOR_ALONG_MIN + DungeonFrame.DOOR_ALONG_MAX) / 2)
        // Across: last column of a tile, the gap column, first column of the next (was ox == 30 || 31 || 0).
        val across = (0 until DungeonFrame.PITCH).filter { DungeonFrame.isDoorAcross(it) }
        assertEquals(listOf(0, 30, 31), across)
        // Early-out band was -201..-9.
        assertEquals(-201, DungeonFrame.DOOR_BAND_MIN)
        assertEquals(-9, DungeonFrame.DOOR_BAND_MAX)
        assertTrue(DungeonFrame.inDoorBand(-201) && DungeonFrame.inDoorBand(-9))
        assertFalse(DungeonFrame.inDoorBand(-202) || DungeonFrame.inDoorBand(-8))
        // Every door slot's centre lies on the gap column at along 15 (doorSpot is the same point).
        for (tz in 0 until DungeonFrame.TILES) for (tx in 0 until DungeonFrame.TILES - 1) {
            val (x, z) = DungeonFrame.doorSpot('E', tx, tz)
            assertEquals(DungeonFrame.TILE_SIZE, Math.floorMod(x - DungeonFrame.ORIGIN, DungeonFrame.PITCH))
            assertEquals(15, Math.floorMod(z - DungeonFrame.ORIGIN, DungeonFrame.PITCH))
            assertEquals(x, Links.cellX('E', tx, Links.MIDDLE))
        }
    }

    @Test
    fun solverResultUnchangedByTuningIndirection() {
        // Straight corridor of open doors east of tile (0,2): reach is capped by maxSteps doorway hops.
        val links = Array(Links.COUNT) { Link.GAP }
        for (tx in 0 until DungeonFrame.TILES - 1) links[Links.index('E', tx, 2)] = Link.OPEN_DOOR
        val solver = PortalRule.Solver()
        val cx = DungeonFrame.tileCentre(0).toDouble()
        val cz = DungeonFrame.tileCentre(2).toDouble()
        val mask = solver.relevantAt(cx, 70.0, cz, -90f, 0f, 70f, 16f / 9f, false, true, true, null) { links[it] }
        for (tx in 0 until DungeonFrame.TILES) assertTrue((mask and (1L shl (2 * DungeonFrame.TILES + tx))) != 0L, "tile $tx")
        val saved = CullTunables.maxSteps
        try {
            CullTunables.maxSteps = 2
            val capped = solver.relevantAt(cx, 70.0, cz, -90f, 0f, 70f, 16f / 9f, false, true, true, null) { links[it] }
            assertEquals(3, java.lang.Long.bitCount(capped))
        } finally {
            CullTunables.maxSteps = saved
        }
    }
}
