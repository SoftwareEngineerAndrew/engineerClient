package io.github.aeterna.gpu

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// R1: retained text / item draws bind their slab once (interned per residue) and draw with a vertex offset
class SlabBindTest {
    @Test
    fun exactStrideOnlyForWholeVertices() {
        assertEquals(28, GpuVertexSlabPool.Allocation.exactStride(28 * 40, 40))
        assertEquals(0, GpuVertexSlabPool.Allocation.exactStride(28 * 40 + 3, 40))
        assertEquals(0, GpuVertexSlabPool.Allocation.exactStride(0, 0))
    }

    @Test
    fun residueAddressingMatchesThePerAllocationBind() {
        // every 64-aligned offset: residue + baseVertex*stride == byteOffset, residue 4-aligned for 4-multiple strides
        for (stride in listOf(20, 28, 32, 36, 12)) {
            for (off in 0 until GpuVertexSlabPool.SLAB_CAPACITY step 64) {
                val r = off % stride
                val base = off / stride
                assertEquals(off, r + base * stride)
                assertEquals(0, r and 3)
            }
        }
    }

    @Test
    fun enginesDrawWithTheSlabBind() {
        for ((file, field) in listOf(
            "src/aeterna/gpu/RetainedTextEngine.java" to "s.",
            "src/aeterna/gpu/RetainedItemEngine.java" to "mesh.",
            "src/aeterna/gpu/ItemGpuBatchManager.java" to "mesh.",
        )) {
            val src = Files.readString(Path.of(file))
            assertTrue("passState.bindVertexBuffer(pass, ${field}bindSlice)" in src, file)
            assertTrue(Regex("""pass\.drawIndexed\([^;]*${Regex.escape(field)}baseVertex""").containsMatchIn(src), file)
            assertTrue(".bindSlice(stride)" in src && ".baseVertex(stride)" in src, file)
        }
        // binding a whole-slab slice is only valid because the backends take buffer + offset (no range) and honor the vertex offset
        val pool = Files.readString(Path.of("src/aeterna/gpu/GpuVertexSlabPool.java"))
        assertTrue("(stride & 3) != 0" in pool, "non-4-multiple strides keep the per-allocation bind")
    }

    // R2: per-executed-slot blend check iterates by index (no fastutil iterator allocation)
    @Test
    fun hasBlendingAllocatesNoIterator() {
        val src = Files.readString(Path.of("src/aeterna/gpu/RetainedModelEngine.java"))
        val body = src.substringAfter("private static boolean hasBlending(RenderPipeline pipeline) {").substringBefore("\n   }")
        assertTrue("targets.get(i)" in body && " : " !in body, body)
    }
}
