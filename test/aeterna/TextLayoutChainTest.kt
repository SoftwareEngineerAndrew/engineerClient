package io.github.aeterna

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

// P29 step 1: chain-length bins (0, 1, 2, 3-4, 5-8, 9-16, 17-32, 33+)
class TextLayoutChainTest {
    @Test
    fun binsCoverEveryLength() {
        val expect = mapOf(0 to 0, 1 to 1, 2 to 2, 3 to 3, 4 to 3, 5 to 4, 8 to 4, 9 to 5, 16 to 5, 17 to 6, 32 to 6, 33 to 7, 1000 to 7)
        for ((len, bin) in expect) assertEquals(bin, TextLayoutCache.chainBin(len), "len $len")
        assertEquals(TextLayoutCache.CHAIN_COUNTERS.size, TextLayoutCache.chainCounters().size)
    }
}
