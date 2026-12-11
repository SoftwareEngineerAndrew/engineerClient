package io.github.aeterna.gpu

import java.util.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

// P08: grouping a list already non-decreasing in `order` gives exactly the stable (a, b, c, order) sort RetainedTextEngine used
class GroupStableSortTest {
    class D(val a: Int, val b: Int, val c: Int, val order: Int, val id: Int)

    private val keys = object : GroupStableSort.Keys<D> {
        override fun a(t: D) = t.a
        override fun b(t: D) = t.b
        override fun c(t: D) = t.c
        override fun order(t: D) = t.order
    }
    private val cmp = Comparator<D> { x, y -> io.github.aeterna.gpu.HologramGpuBatchManager.compareSliceOrder(x.a, x.b, x.c, x.order, y.a, y.b, y.c, y.order) }

    @Test
    fun matchesTheStableComparisonSortOnEveryShape() {
        val r = Random(1234)
        val g = GroupStableSort<D>()
        val s = StableSort()
        repeat(4000) { trial ->
            val n = r.nextInt(if (trial % 50 == 0) 3000 else 120)
            val distinct = 1 + r.nextInt(if (trial % 3 == 0) 3 else 40)
            val pool = List(distinct) { intArrayOf(r.nextInt(5) - 2, r.nextInt(), if (r.nextBoolean()) 0 else r.nextInt()) }
            var order = 0
            val list = ArrayList<D>()
            for (i in 0 until n) {
                if (r.nextInt(3) != 0) order += r.nextInt(3)
                val k = pool[r.nextInt(distinct)]
                list += D(k[0], k[1], k[2], order, i)
            }
            val expected = ArrayList(list).also { s.sort(it, cmp) }
            assert(g.sort(list, keys))
            assertEquals(expected.map { it.id }, list.map { it.id }, "trial $trial n=$n groups=$distinct")
        }
    }

    @Test
    fun anOutOfOrderListIsLeftUntouchedForTheFallback() {
        val list = arrayListOf(D(1, 0, 0, 5, 0), D(0, 0, 0, 3, 1))
        val before = ArrayList(list)
        val fallbacks = GroupStableSort.fallbacks
        assertFalse(GroupStableSort<D>().sort(list, keys))
        assertEquals(fallbacks + 1, GroupStableSort.fallbacks)
        for (i in list.indices) assertSame(before[i], list[i])
    }
}
