package io.github.aeterna

import com.engineerclient.hud.EngineerHudCache
import io.github.aeterna.gpu.SodiumUniformPool
import io.github.aeterna.prof.AeternaProfiler
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WaveD1RegressionTest {

    @Test
    fun slowHudWidgetDoesNotLatchIntoFastTierOnZeroTickScreenDelta() {
        EngineerHudCache.resetTiersForTest()
        try {
            // 2 Hz widget updating every 10 ticks
            assertEquals(EngineerHudCache.TIER_STATIC, EngineerHudCache.stepTierForTest(0, hudTick = 10, hash = 1L))
            assertEquals(EngineerHudCache.TIER_SLOW, EngineerHudCache.stepTierForTest(0, hudTick = 20, hash = 2L))
            // Opening/closing a screen on the same tick produces a 0-tick delta: must NOT promote to TIER_FAST.
            assertEquals(EngineerHudCache.TIER_SLOW, EngineerHudCache.stepTierForTest(0, hudTick = 20, hash = 3L))
            assertEquals(EngineerHudCache.TIER_SLOW, EngineerHudCache.stepTierForTest(0, hudTick = 30, hash = 4L))
        } finally {
            EngineerHudCache.resetTiersForTest()
        }
    }

    @Test
    fun fastHudWidgetDemotesBackToSlowAfterConsecutiveSlowIntervals() {
        EngineerHudCache.resetTiersForTest()
        try {
            // Burst of fast updates promotes widget into TIER_FAST
            assertEquals(EngineerHudCache.TIER_STATIC, EngineerHudCache.stepTierForTest(1, hudTick = 10, hash = 1L))
            assertEquals(EngineerHudCache.TIER_FAST, EngineerHudCache.stepTierForTest(1, hudTick = 12, hash = 2L))
            // 3 consecutive slow (>= 8 tick) updates must demote back to TIER_SLOW
            assertEquals(EngineerHudCache.TIER_FAST, EngineerHudCache.stepTierForTest(1, hudTick = 22, hash = 3L))
            assertEquals(EngineerHudCache.TIER_FAST, EngineerHudCache.stepTierForTest(1, hudTick = 32, hash = 4L))
            assertEquals(EngineerHudCache.TIER_SLOW, EngineerHudCache.stepTierForTest(1, hudTick = 42, hash = 5L))
        } finally {
            EngineerHudCache.resetTiersForTest()
        }
    }

    @Test
    fun levelSwapGuardNestsAndResetsCleanly() {
        SodiumUniformPool.closeAll()
        assertFalse(SodiumUniformPool.isInLevelSwap())
        SodiumUniformPool.enterLevelSwap()
        assertTrue(SodiumUniformPool.isInLevelSwap())
        SodiumUniformPool.enterLevelSwap()
        SodiumUniformPool.exitLevelSwap()
        assertTrue(SodiumUniformPool.isInLevelSwap())
        SodiumUniformPool.exitLevelSwap()
        assertFalse(SodiumUniformPool.isInLevelSwap())
    }

    @Test
    fun profilerExposesDistinctTickRenderAndEventModuleBuckets() {
        assertEquals(0, AeternaProfiler.MODULE_BUCKET_TICK)
        assertEquals(1, AeternaProfiler.MODULE_BUCKET_RENDER)
        assertEquals(2, AeternaProfiler.MODULE_BUCKET_EVENT)
    }

    @Test
    fun vertexSlabPoolAlignsTo64Bytes() {
        assertEquals(64, io.github.aeterna.gpu.GpuVertexSlabPool.SLAB_CAPACITY % 64 + 64)
        assertEquals(262_144, io.github.aeterna.gpu.GpuVertexSlabPool.SLAB_CAPACITY)
        assertEquals(65_536, io.github.aeterna.gpu.GpuVertexSlabPool.MAX_SLAB_ALLOC)
    }

    @Test
    fun quietChunkColumnCullCheckIsSideEffectFree() {
        com.engineerclient.culling.CullState.clear()
        val beforeOffered = com.engineerclient.culling.CullState.lastOffered
        assertFalse(com.engineerclient.culling.CullState.cullsColumnQuiet(0, 0))
        assertEquals(beforeOffered, com.engineerclient.culling.CullState.lastOffered)
    }

    @Test
    fun dynamicTransformBatcherSlotsResetAndEmptyUploadIsNoOp() {
        io.github.aeterna.gpu.DynamicTransformBatcher.begin()
        assertEquals(0, io.github.aeterna.gpu.DynamicTransformBatcher.upload().size)
        io.github.aeterna.gpu.DynamicTransformBatcher.begin()
        val m = org.joml.Matrix4f()
        assertEquals(0, io.github.aeterna.gpu.DynamicTransformBatcher.add(m))
        assertEquals(1, io.github.aeterna.gpu.DynamicTransformBatcher.add(m))
        io.github.aeterna.gpu.DynamicTransformBatcher.begin()
        assertEquals(0, io.github.aeterna.gpu.DynamicTransformBatcher.add(m))
        io.github.aeterna.gpu.DynamicTransformBatcher.begin()
    }

    @Test
    fun sodiumDuckInterfaceLivesOutsideMixinPackage() {
        val pkg = com.engineerclient.culling.RenderSectionCoordAccess::class.java.packageName
        assertFalse(pkg.contains(".mixin"))
    }
}
