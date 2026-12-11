package io.github.aeterna.gpu

import java.lang.management.ManagementFactory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

// R2: the per-frame draw lists sort through StableSort instead of ArrayList.sort (TimSort allocates per call of 32+ elements).
// It must give exactly List.sort's order (stable, any comparator) and allocate nothing once its scratch has grown.
class StableSortTest {
    private data class Item(val key: Int, val seq: Int)

    private val byKey = Comparator<Item> { a, b -> Integer.compare(a.key, b.key) }

    @Test fun sameOrderAsListSortIncludingTies() {
        val sorter = StableSort()
        val rnd = Random(1234)
        for (n in 0..300) {
            for (shape in 0 until 4) {
                val keys = when (shape) {
                    0 -> List(n) { rnd.nextInt(0, maxOf(1, n / 4)) }        // many ties
                    1 -> List(n) { it }                                       // presorted
                    2 -> List(n) { n - it }                                   // reversed
                    else -> List(n) { if (rnd.nextInt(10) == 0) rnd.nextInt(n + 1) else it } // nearly sorted
                }
                val items = keys.mapIndexed { i, k -> Item(k, i) }
                val expected = ArrayList(items).also { it.sortWith(byKey) }
                val actual = ArrayList(items)
                sorter.sort(actual, byKey)
                assertEquals(expected.size, actual.size)
                for (i in expected.indices) assertSame(expected[i], actual[i], "n=$n shape=$shape at $i")
            }
        }
    }

    // every per-frame draw list sorts through StableSort or GroupStableSort (both reuse their buffers), and every dynamic transform copy comes from FrameMatrixPool
    @Test fun perFrameSortsAndCopiesAreAllocationFree() {
        fun src(f: String) = java.nio.file.Files.readString(java.nio.file.Path.of(f))
        for (f in listOf("RetainedTextEngine", "RetainedItemEngine", "HologramGpuBatchManager", "ItemGpuBatchManager")) {
            val s = src("src/aeterna/gpu/$f.java")
            // Arrays.sort on primitives (ItemGpuBatchManager's rare cache eviction) is not a List sort
            assertTrue(!Regex("""\.sort\(""").containsMatchIn(s.replace("_SORT.sort(", "").replace("Arrays.sort(", "")), "$f: List.sort on a per-frame list")
        }
        // the one List.sort left in GpuRegionBatchManager is the cell build (allocates its own list anyway), not a frame path
        val region = src("src/aeterna/gpu/GpuRegionBatchManager.java").replace("_SORT.sort(", "")
        assertEquals(1, Regex("""\.sort\(""").findAll(region).count())
        assertTrue("sorted.sort(Comparator.comparingInt" in region)
        assertTrue("FrameMatrixPool.copy(modelView)" in src("src/aeterna/mixin/RenderTypePrepareMixin.java"))
        for (f in listOf("RetainedTextEngine", "RetainedItemEngine")) {
            assertTrue("writeTransform(new Matrix4f" !in src("src/aeterna/gpu/$f.java"), "$f copies through FrameMatrixPool")
        }
    }

    @Test fun allocatesNothingOnceWarm() {
        val sorter = StableSort()
        val rnd = Random(99)
        val items = List(400) { Item(rnd.nextInt(50), it) }
        val list = ArrayList(items)
        repeat(50) { list.shuffle(rnd); sorter.sort(list, byKey) }
        val mx = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val tid = Thread.currentThread().threadId()
        val shuffled = List(20) { ArrayList(items).also { l -> l.shuffle(rnd) } }
        val before = mx.getThreadAllocatedBytes(tid)
        for (l in shuffled) sorter.sort(l, byKey)
        val allocated = mx.getThreadAllocatedBytes(tid) - before
        assertTrue(allocated < 1024, "20 warm sorts of 400 items allocated $allocated bytes")
        for (l in shuffled) for (i in 1 until l.size) assertTrue(byKey.compare(l[i - 1], l[i]) <= 0)
    }
}
