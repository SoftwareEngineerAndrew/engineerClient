package io.github.aeterna.gpu

import org.joml.Matrix4f
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

// R2: dynamic transform copies come from a pool freed at DynamicGpuData.reset (the storages drop their dedupe reference there).
// Within one frame every copy is a distinct matrix; pooling only starts after a reset was seen and stops if a frame passes without.
class FrameMatrixPoolTest {
    @Test fun distinctWithinAFrameReusedAfterReset() {
        FrameMatrixPool.resetForTest()
        val src = Matrix4f().translation(1f, 2f, 3f)
        val freshBefore = FrameMatrixPool.fresh
        val early = FrameMatrixPool.copy(src)
        assertEquals(freshBefore + 1, FrameMatrixPool.fresh, "no reset seen yet: a fresh allocation, the old behaviour")
        assertEquals(src, early)

        GpuTextures.newFrame()
        FrameMatrixPool.onDynamicReset()
        GpuTextures.newFrame()
        val a = FrameMatrixPool.copy(src)
        val b = FrameMatrixPool.copy(Matrix4f().scaling(2f))
        assertNotSame(a, b, "a written copy stays untouched until the reset")
        assertEquals(src, a)

        FrameMatrixPool.onDynamicReset()
        GpuTextures.newFrame()
        val a2 = FrameMatrixPool.copy(Matrix4f().scaling(5f))
        assertSame(a, a2, "freed by the reset and reused")
        assertEquals(Matrix4f().scaling(5f), a2)

        // a frame passes without a reset: pooling switches itself off (fresh copies, logged)
        GpuTextures.newFrame()
        val freshMid = FrameMatrixPool.fresh
        val c = FrameMatrixPool.copy(src)
        assertEquals(freshMid + 1, FrameMatrixPool.fresh)
        assertTrue(c !== a && c !== b)
        assertTrue("\"disabled\": true" in FrameMatrixPool.json())
        FrameMatrixPool.resetForTest()
    }
}
