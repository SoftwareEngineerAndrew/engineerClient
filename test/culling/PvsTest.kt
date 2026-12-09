package com.engineerclient.culling

import com.engineerclient.dungeonpack.pack.DungeonFrame
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Room PVS: every tile a sampled top-down sightline reaches through the wall model (doors: both tunnel mouths inside the
// opening; joined / unknown sides open; walls and culled closed doors block) must be in the table's mask.
class PvsTest {
    private val table = PvsBuilder.build(DungeonPvs.CELL)
    private val n = DungeonFrame.TILES
    private val pitch = DungeonFrame.PITCH.toDouble()

    private fun reached(links: Array<Link>, closedDoors: Boolean, u0: Double, v0: Double, ang: Double, startTile: Int): Long {
        val du = cos(ang); val dv = sin(ang)
        var tx = startTile % n; var tz = startTile / n
        var mask = 1L shl startTile
        while (true) {
            val sx = if (du > 0) 1 else -1; val sz = if (dv > 0) 1 else -1
            val pu = (if (sx > 0) tx else tx - 1) * pitch + 31.5
            val pv = (if (sz > 0) tz else tz - 1) * pitch + 31.5
            val tu = if (du != 0.0) (pu - u0) / du else Double.MAX_VALUE
            val tv = if (dv != 0.0) (pv - v0) / dv else Double.MAX_VALUE
            val acrossX = tu < tv
            val nx = if (acrossX) tx + sx else tx; val nz = if (acrossX) tz else tz + sz
            if (nx !in 0 until n || nz !in 0 until n) return mask
            val lk = links[Links.between(tx, tz, nx - tx, nz - tz)]
            if (lk == Link.GAP || (lk == Link.CLOSED_DOOR && closedDoors)) return mask
            if (lk == Link.OPEN_DOOR || lk == Link.CLOSED_DOOR) {
                val m = (if (acrossX) minOf(tx, nx) else minOf(tz, nz)) * pitch
                val rowMin = (if (acrossX) tz else tx) * pitch
                for (mouth in doubleArrayOf(m + 30.0, m + 33.0)) {
                    val s = if (acrossX) (mouth - u0) / du else (mouth - v0) / dv
                    if (s < 0) continue
                    val along = (if (acrossX) v0 + dv * s else u0 + du * s) - rowMin
                    if (along < 14.0 || along > 17.0) return mask
                }
            }
            tx = nx; tz = nz
            mask = mask or (1L shl (tz * n + tx))
        }
    }

    @Test
    fun sampledSightlinesNeverReachAHiddenTile() {
        val rnd = Random(11)
        val kinds = Link.values()
        var checked = 0
        repeat(300) {
            val links = Array(Links.COUNT) { kinds[rnd.nextInt(kinds.size)] }
            val closed = rnd.nextBoolean()
            val ls = LinkSource { links[it] }
            repeat(40) {
                val ci = rnd.nextInt(table.cellsPerAxis * table.cellsPerAxis)
                val cu = (ci % table.cellsPerAxis) * table.cell
                val cv = (ci / table.cellsPerAxis) * table.cell
                val vis = table.visible(ci, ls, null, closed, true, BooleanArray(PvsTable.MAX_DEPTH + 2))
                repeat(50) {
                    val u = cu + rnd.nextDouble() * table.cell
                    val v = cv + rnd.nextDouble() * table.cell
                    if (u % pitch > 31.4 || v % pitch > 31.4) return@repeat
                    val hit = reached(links, closed, u, v, rnd.nextDouble() * 2 * Math.PI, table.cellTile(ci))
                    assertEquals(0L, hit and vis.inv(), "cell $ci at ($u,$v): reached ${java.lang.Long.toHexString(hit)} pvs ${java.lang.Long.toHexString(vis)}")
                    checked++
                }
            }
        }
        assertTrue(checked > 100_000)
    }

    @Test
    fun aDoorOffTheLineOfTwoDoorsIsHidden() {
        val links = Array(Links.COUNT) { Link.GAP }
        links[Links.index('E', 0, 2)] = Link.OPEN_DOOR
        links[Links.index('E', 1, 2)] = Link.OPEN_DOOR
        links[Links.index('S', 2, 2)] = Link.OPEN_DOOR
        val ci = table.cellIndex(DungeonFrame.tileMin(0) + 1.0, DungeonFrame.tileMin(2) + 15.0)
        val vis = table.visible(ci, { links[it] }, null, true, true, BooleanArray(PvsTable.MAX_DEPTH + 2))
        assertTrue(vis and TileRule.bit(1, 2) != 0L && vis and TileRule.bit(2, 2) != 0L)
        assertEquals(0L, vis and TileRule.bit(2, 3))
    }

    @Test
    fun joinedSidesAreOpen() {
        val links = Array(Links.COUNT) { Link.JOIN }
        val ci = table.cellIndex(DungeonFrame.tileMin(0) + 1.0, DungeonFrame.tileMin(0) + 1.0)
        val vis = table.visible(ci, { links[it] }, null, true, true, BooleanArray(PvsTable.MAX_DEPTH + 2))
        assertEquals((1L shl 36) - 1, vis)
    }
}
