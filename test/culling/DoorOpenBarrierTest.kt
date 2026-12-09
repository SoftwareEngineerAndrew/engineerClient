package com.engineerclient.culling

import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.world.level.block.Blocks
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Captures show a door opens in two server steps: door block -> barrier, then barrier -> air ~13-15 ticks later.
// DungeonCullEngine re-reads the slot on any change inside the door box and LinkCache.isSealed tests isSolidRender, so the
// slot must already read open at the barrier step (otherwise rooms behind a just-opened door stay culled ~0.7 s).
class DoorOpenBarrierTest {
    init {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
    }

    @Test
    fun barrierStepAlreadyReadsOpen() {
        assertFalse(Blocks.BARRIER.defaultBlockState().isSolidRender)
        assertTrue(Blocks.COAL_BLOCK.defaultBlockState().isSolidRender)
        assertTrue(Blocks.TERRACOTTA.defaultBlockState().isSolidRender)
    }
}
