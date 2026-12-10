package com.engineerclient.performance

import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Non-blocking reserved server-block rebuild lane (§4 #8): replaces the guessed radius-24 flag-8 stall.
class ServerBlockPromotionTest {
    @Test fun queueDeduplicatesMarksBoundariesAndLoadsWithoutSodium() {
        val src = Files.readString(Path.of("src/performance/ServerBlockPromotion.java"))
        assertFalse(Regex("""^import net\.caffeinemc""", RegexOption.MULTILINE).containsMatchIn(src), "must load without Sodium (ClientLevelMixin runs on vanilla too)")
        assertTrue(ServerBlockPromotion.describe().contains("reserved non-blocking lane"))

        ServerBlockPromotion.resetForTest()
        // Interior block (8, 8, 8): only 1 section touched
        ServerBlockPromotion.mark(BlockPos(8, 8, 8))
        assertEquals(1L, ServerBlockPromotion.seen)
        assertEquals(1L, ServerBlockPromotion.sectionsMarked)

        // Duplicate block in same interior section deduplicates
        ServerBlockPromotion.mark(BlockPos(9, 8, 8))
        assertEquals(2L, ServerBlockPromotion.seen)
        assertEquals(1L, ServerBlockPromotion.sectionsMarked)

        val buf = LongArray(16)
        assertEquals(1, ServerBlockPromotion.drain(buf, buf.size))
        assertEquals(SectionPos.asLong(0, 0, 0), buf[0])
        assertEquals(0, ServerBlockPromotion.pendingCount())

        // Corner block on 16-block boundary (0, 0, 0): marks 2x2x2 = 8 neighboring sections for face/AO culling
        ServerBlockPromotion.mark(BlockPos(0, 0, 0))
        assertEquals(8, ServerBlockPromotion.pendingCount())
        assertEquals(8, ServerBlockPromotion.drain(buf, buf.size))
        assertEquals(0, ServerBlockPromotion.pendingCount())
        ServerBlockPromotion.resetForTest()
    }

    @Test fun mixinsUseReservedNonBlockingLaneWithoutBlockingFlag8() {
        val clMixin = Files.readString(Path.of("src/aeterna/mixin/ClientLevelMixin.java"))
        assertTrue("ServerBlockPromotion.mark(pos);" in clMixin)
        assertFalse("flags | 8" in clMixin, "must never re-inject blocking flag-8 wait")
        assertFalse("serverBlockUpdateRadius" in clMixin)

        val queueMixin = Files.readString(Path.of("src/mixin/sodium/ChunkJobQueueIdleMixin.java"))
        assertTrue("ec\$pollServerBlockFirst" in queueMixin)
        assertTrue("this.ec\$serverBlock.poll()" in queueMixin)

        val mgrMixin = Files.readString(Path.of("src/mixin/sodium/ChunkBuildManagerMixin.java"))
        assertTrue("ec\$submitServerBlockLane" in mgrMixin)
        assertTrue("UnlimitedResourceBudget.INSTANCE" in mgrMixin)
        assertTrue("pending & ~ChunkUpdateTypes.IMPORTANT" in mgrMixin)

        val engine = Files.readString(Path.of("src/performance/ChunkBuildEngine.kt"))
        for (c in listOf("serverBlockUpdates", "serverBlockMarked", "serverBlockSubmitted", "serverBlockStallsAvoided")) {
            assertTrue("\"$c\" to" in engine, c)
        }
        assertTrue("ServerBlockPromotion.describe()" in engine)
    }
}
