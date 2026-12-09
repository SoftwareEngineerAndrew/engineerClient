package io.github.aeterna.residency

import net.minecraft.SharedConstants
import net.minecraft.core.BlockPos
import net.minecraft.server.Bootstrap
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.entity.ChestBlockEntity
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

// Per-section block entity list cache: reused while no input changes, rebuilt on a bump / input change / source size change
// (OBE removes baked entries from the section list in place), A/B off rebuilds every use, never hands the source back.
class BlockEntityFilterTest {
    init {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
    }

    private val fixed = BlockEntityFilter.Inputs()

    private fun chests(n: Int): MutableList<BlockEntity> =
        MutableList(n) { ChestBlockEntity(BlockPos(it, 64, 0), Blocks.CHEST.defaultBlockState()) }

    private fun setUp() {
        BlockEntityFilter.inputSource = java.util.function.Supplier { fixed }
        BlockEntityFilter.caching = true
        BlockEntityFilter.shadow = false
    }

    @AfterTest
    fun restore() {
        BlockEntityFilter.inputSource = java.util.function.Supplier { BlockEntityFilter.liveInputs() }
        BlockEntityFilter.caching = true
        BlockEntityFilter.shadow = false
    }

    @Test
    fun reusedUntilAnInputChanges() {
        setUp()
        val src = chests(5)
        val out = ArrayList<BlockEntityRenderState>()
        val r0 = BlockEntityFilter.rebuilds
        val a = BlockEntityFilter.filter(src, null, out, true)
        assertNotSame(src, a, "own copy, never the section's list")
        assertEquals(src, a)
        val b = BlockEntityFilter.filter(src, null, out, true)
        assertSame(a, b)
        assertEquals(1, BlockEntityFilter.rebuilds - r0, "second use reused")

        BlockEntityFilter.bump(BlockEntityFilter.BUMP_BE_STATE)
        BlockEntityFilter.filter(src, null, out, true)
        assertEquals(2, BlockEntityFilter.rebuilds - r0, "bump rebuilds")

        fixed.epoch++
        BlockEntityFilter.filter(src, null, out, true)
        assertEquals(3, BlockEntityFilter.rebuilds - r0, "input change rebuilds")

        src.removeAt(0) // OBE's in-place removal
        val c = BlockEntityFilter.filter(src, null, out, true)
        assertEquals(4, BlockEntityFilter.rebuilds - r0, "source size change rebuilds")
        assertEquals(4, c.size)
        assertTrue(out.isEmpty(), "no cached skull states for chests")
    }

    @Test
    fun abOffRebuildsEveryUseAndShadowFindsNoMismatchOnStableInputs() {
        setUp()
        val src = chests(3)
        val out = ArrayList<BlockEntityRenderState>()
        BlockEntityFilter.caching = false
        val r0 = BlockEntityFilter.rebuilds
        repeat(3) { BlockEntityFilter.filter(src, null, out, true) }
        assertEquals(3, BlockEntityFilter.rebuilds - r0)
        BlockEntityFilter.caching = true
        BlockEntityFilter.shadow = true
        val m0 = BlockEntityFilter.shadowMismatches
        repeat(3) { BlockEntityFilter.filter(src, null, out, true) }
        assertEquals(m0, BlockEntityFilter.shadowMismatches)
    }

    @Test
    fun arraysAreFilteredToo() {
        setUp()
        val src = chests(4).toTypedArray()
        val out = ArrayList<BlockEntityRenderState>()
        val a = BlockEntityFilter.filter(src, null, out)!!
        assertNotSame(src, a)
        assertEquals(src.toList(), a.toList())
        assertSame(a, BlockEntityFilter.filter(src, null, out))
    }
}
