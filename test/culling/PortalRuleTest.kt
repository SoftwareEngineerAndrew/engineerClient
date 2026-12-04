package com.engineerclient.culling

import com.engineerclient.dungeonpack.pack.DungeonFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PortalRuleTest {
    private fun links(join: String = "", openDoor: String = "", closedDoor: String = "", unknown: String = ""): Array<Link> {
        val all = Array(Links.COUNT) { Link.GAP }
        fun put(names: String, link: Link) {
            for (m in Regex("([ES]) (\\d),(\\d)").findAll(names)) {
                val i = Links.index(m.groupValues[1][0], m.groupValues[2].toInt(), m.groupValues[3].toInt())
                assertTrue(i >= 0, m.value)
                all[i] = link
            }
        }
        put(join, Link.JOIN)
        put(openDoor, Link.OPEN_DOOR)
        put(closedDoor, Link.CLOSED_DOOR)
        put(unknown, Link.UNKNOWN)
        return all
    }

    private fun tileBit(tx: Int, tz: Int): Long = 1L shl (tz * DungeonFrame.TILES + tx)
    private fun hasTile(mask: Long, tx: Int, tz: Int): Boolean = (mask and tileBit(tx, tz)) != 0L

    @Test
    fun twoByTwoRoomSeesDoorwaysFromAllTiles() {
        // 2x2 room at (1,1)..(2,2), open door east of (2,1) -> (3,1) and south of (1,2) -> (1,3)
        val map = links(
            join = "E 1,1 S 1,1 E 1,2 S 2,1",
            openDoor = "E 2,1 S 1,2",
        )
        val solver = PortalRule.Solver()
        val cx = DungeonFrame.tileCentre(1).toDouble()
        val cz = DungeonFrame.tileCentre(1).toDouble()
        // Looking south-east from (1,1) covers both (2,1)->(3,1) and (1,2)->(1,3)
        val mask = solver.relevantAt(
            cx, 70.6, cz,
            yawDeg = -45f, pitchDeg = 0f, fovDeg = 110f, aspect = 16f / 9f,
            useFrustum = true, cullClosedDoors = true, trackBrokenWalls = true, broken = null,
        ) { map[it] }
        assertTrue(hasTile(mask, 1, 1) && hasTile(mask, 2, 1) && hasTile(mask, 1, 2) && hasTile(mask, 2, 2))
        assertTrue(hasTile(mask, 3, 1), "2x2 room must see doorway off sibling tile (2,1)")
        assertTrue(hasTile(mask, 1, 3), "2x2 room must see doorway off sibling tile (1,2)")
    }

    @Test
    fun closedDoorBlocksUntilOpened() {
        val map = links(closedDoor = "E 1,1", openDoor = "S 1,1")
        val solver = PortalRule.Solver()
        val cx = DungeonFrame.tileCentre(1).toDouble()
        val cz = DungeonFrame.tileCentre(1).toDouble()

        val closedMask = solver.relevantAt(
            cx, 70.6, cz,
            yawDeg = -90f, pitchDeg = 0f, fovDeg = 110f, aspect = 16f / 9f,
            useFrustum = true, cullClosedDoors = true, trackBrokenWalls = true, broken = null,
        ) { map[it] }
        assertFalse(hasTile(closedMask, 2, 1), "sealed wither/blood door should block room behind it")

        map[Links.index('E', 1, 1)] = Link.OPEN_DOOR
        val openMask = solver.relevantAt(
            cx, 70.6, cz,
            yawDeg = -90f, pitchDeg = 0f, fovDeg = 110f, aspect = 16f / 9f,
            useFrustum = true, cullClosedDoors = true, trackBrokenWalls = true, broken = null,
        ) { map[it] }
        assertTrue(hasTile(openMask, 2, 1), "opening door must immediately reveal room behind it")
    }

    @Test
    fun brokenWallRevealsAcrossGapEdge() {
        val map = links()
        val broken = BooleanArray(Links.COUNT)
        val solver = PortalRule.Solver()
        val cx = DungeonFrame.tileCentre(2).toDouble()
        val cz = DungeonFrame.tileCentre(2).toDouble()

        val intactMask = solver.relevantAt(
            cx, 70.6, cz,
            yawDeg = 0f, pitchDeg = 0f, fovDeg = 110f, aspect = 16f / 9f,
            useFrustum = true, cullClosedDoors = true, trackBrokenWalls = true, broken = broken,
        ) { map[it] }
        assertFalse(hasTile(intactMask, 2, 3))

        broken[Links.index('S', 2, 2)] = true
        val brokenMask = solver.relevantAt(
            cx, 70.6, cz,
            yawDeg = 0f, pitchDeg = 0f, fovDeg = 110f, aspect = 16f / 9f,
            useFrustum = true, cullClosedDoors = true, trackBrokenWalls = true, broken = broken,
        ) { map[it] }
        assertTrue(hasTile(brokenMask, 2, 3), "breaking a wall across a GAP edge must reveal the adjacent tile")
    }

    @Test
    fun behindCameraDoorwayIsCulledWhileCurrentRoomStaysVisible() {
        // 1x2 room (2,2)..(2,3) with open doors north (2,1) and south (2,4)
        val map = links(join = "S 2,2", openDoor = "S 2,1 S 2,3")
        val solver = PortalRule.Solver()
        val cx = DungeonFrame.tileCentre(2).toDouble()
        val cz = DungeonFrame.tileCentre(2).toDouble()

        // Looking south (+Z, yaw=0) keeps (2,2), (2,3), and (2,4), but culls (2,1) behind camera
        val mask = solver.relevantAt(
            cx, 70.6, cz,
            yawDeg = 0f, pitchDeg = 0f, fovDeg = 90f, aspect = 16f / 9f,
            useFrustum = true, cullClosedDoors = true, trackBrokenWalls = true, broken = null,
        ) { map[it] }
        assertTrue(hasTile(mask, 2, 2) && hasTile(mask, 2, 3), "entire current room must remain visible 360 deg")
        assertTrue(hasTile(mask, 2, 4), "doorway ahead (+Z) must be visible")
        assertFalse(hasTile(mask, 2, 1), "doorway behind (-Z) should be culled")
    }

    @Test
    fun aboveRoofOffGridAndNonDungeonReturnZero() {
        val map = links(openDoor = "E 2,2")
        val solver = PortalRule.Solver()
        val cx = DungeonFrame.tileCentre(2).toDouble()
        val cz = DungeonFrame.tileCentre(2).toDouble()

        assertEquals(0L, solver.relevantAt(cx, PortalRule.ROOF_Y + 2.0, cz, 0f, 0f, 110f, 1.77f, true, true, true, null) { map[it] })
        assertEquals(0L, solver.relevantAt(-500.0, 70.0, -500.0, 0f, 0f, 110f, 1.77f, true, true, true, null) { map[it] })

        val allJoin = Array(Links.COUNT) { Link.JOIN }
        assertEquals(0L, solver.relevantAt(cx, 70.0, cz, 0f, 0f, 110f, 1.77f, true, true, true, null) { allJoin[it] })
    }

    @Test
    fun reEnqueuingAcrossOpenGridNeverOverflowsQueue() {
        val allOpen = Array(Links.COUNT) { Link.OPEN_DOOR }
        val solver = PortalRule.Solver()
        val cx = DungeonFrame.tileCentre(0).toDouble()
        val cz = DungeonFrame.tileCentre(0).toDouble()
        val frustumMask = solver.relevantAt(
            cx, 70.6, cz,
            yawDeg = -45f, pitchDeg = 0f, fovDeg = 120f, aspect = 16f / 9f,
            useFrustum = true, cullClosedDoors = true, trackBrokenWalls = true, broken = null,
        ) { allOpen[it] }
        assertTrue(hasTile(frustumMask, 0, 0))
        assertTrue(hasTile(frustumMask, 1, 0) || hasTile(frustumMask, 0, 1))

        val fullMask = solver.relevantAt(
            cx, 70.6, cz,
            yawDeg = -45f, pitchDeg = 0f, fovDeg = 120f, aspect = 16f / 9f,
            useFrustum = false, cullClosedDoors = true, trackBrokenWalls = true, broken = null,
        ) { allOpen[it] }
        assertTrue(hasTile(fullMask, 1, 1))
    }

    @Test
    fun lRoomInnerCornerClipsHiddenDoorway() {
        // L-room {(1,1), (2,1), (2,2)} with camera at (1,1) looking due west (+180 yaw = -X, away from (2,1)->(2,2)->(2,3))
        val map = links(
            join = "E 1,1 S 2,1",
            openDoor = "S 2,2",
        )
        val solver = PortalRule.Solver()
        val cx = DungeonFrame.tileCentre(1).toDouble()
        val cz = DungeonFrame.tileCentre(1).toDouble()
        val mask = solver.relevantAt(
            cx, 70.6, cz,
            yawDeg = 90f, pitchDeg = 0f, fovDeg = 90f, aspect = 16f / 9f,
            useFrustum = true, cullClosedDoors = true, trackBrokenWalls = true, broken = null,
        ) { map[it] }
        assertTrue(hasTile(mask, 1, 1) && hasTile(mask, 2, 1) && hasTile(mask, 2, 2), "entire L-room must stay visible")
        assertFalse(hasTile(mask, 2, 3), "doorway off sibling tile behind camera must be clipped")
    }
}
