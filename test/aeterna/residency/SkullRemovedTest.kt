package io.github.aeterna.residency

import io.github.aeterna.gpu.GpuRegionBatchManager
import net.minecraft.SharedConstants
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState
import net.minecraft.core.BlockPos
import net.minecraft.server.Bootstrap
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.entity.SkullBlockEntity
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

// A removed skull stays in its section's block entity list until the section rebuild lands (vanilla keeps drawing it from that
// list). Re-extracting it from there must not hand it a GPU cell: setRemoved already ran, so nothing would ever release the cell
// and it would draw after the rebuild dropped the skull (M6 terracotta skulls, reverted head placement prediction).
class SkullRemovedTest {
    init {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
    }

    @AfterTest
    fun restore() {
        GpuRegionBatchManager.clearAll()
        BlockEntityFilter.onUnload()
        BlockEntityFilter.inputSource = java.util.function.Supplier { BlockEntityFilter.liveInputs() }
    }

    private fun skull(x: Int) = SkullBlockEntity(BlockPos(x, 64, 1), Blocks.SKELETON_SKULL.defaultBlockState())

    private fun retained(skull: SkullBlockEntity): SkullBlockResident {
        val r = SkullBlockResident(skull)
        r.mode = SkullBlockResident.Mode.RETAINED_GPU
        GpuRegionBatchManager.registerResident(r)
        return r
    }

    // what the stale list's re-extraction does once the old resident was detached by setRemoved
    private fun reExtractAndPromote(skull: SkullBlockEntity): SkullBlockResident {
        val r = SkullBlockResident(skull)
        assertFalse(r.tryPromoteFromVertexEntry(null, null, null, 0, ByteArray(0), 0.0, 0.0, 0.0), "removed skull refused")
        return r
    }

    // BlockEntityMixin's setRemoved HEAD
    private fun remove(skull: SkullBlockEntity, r: SkullBlockResident?) {
        r?.invalidate()
        skull.setRemoved()
    }

    @Test
    fun m6SkullRemovedBesideAKeptSkullLeavesTheCell() {
        GpuRegionBatchManager.clearAll()
        val gone = skull(1)
        val kept = skull(2)
        val rGone = retained(gone)
        val rKept = retained(kept)
        val cell = GpuRegionBatchManager.cells().get(rGone.sectionKey)
        assertSame(cell, rKept.cell)
        assertEquals(2, cell.residents().size)

        remove(gone, rGone)
        assertEquals(listOf<Any>(rKept), cell.residents())

        val again = reExtractAndPromote(gone)
        assertNull(again.cell)
        assertEquals(listOf<Any>(rKept), cell.residents(), "removed skull never re-enters the cell")
    }

    @Test
    fun predictedHeadRevertedToAirLeavesNoCellAndVanillaKeepsTheStaleListEntry() {
        GpuRegionBatchManager.clearAll()
        val fixed = BlockEntityFilter.Inputs()
        fixed.skulls = true
        fixed.gpuRetained = true
        fixed.retainSkulls = true
        BlockEntityFilter.inputSource = java.util.function.Supplier { fixed }

        val predicted = skull(3)
        remove(predicted, null)
        val r = reExtractAndPromote(predicted)
        assertNull(r.cell)
        assertTrue(GpuRegionBatchManager.cells().isEmpty(), "no cell for a reverted prediction")

        // until the rebuild lands, the stale list entry goes through vanilla extraction exactly as without the engine
        val out = ArrayList<BlockEntityRenderState>()
        val stale = mutableListOf<BlockEntity>(predicted)
        assertEquals(stale, BlockEntityFilter.filter(stale, null, out, true))
        assertTrue(out.isEmpty())
    }
}
