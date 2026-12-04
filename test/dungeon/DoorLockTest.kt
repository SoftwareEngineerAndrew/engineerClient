package com.engineerclient.dungeon

import com.adm.features.impl.dungeon.map.DoorScan
import com.adm.features.impl.dungeon.map.tile.DoorType
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.world.item.DyeColor
import net.minecraft.world.level.block.Blocks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DoorLockTest {
    init {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
    }

    @Test fun shutFairyDoorIsAWitherDoor() = assertEquals(DoorType.Wither, DoorScan.lock(Blocks.COAL_BLOCK, DoorType.Fairy))

    @Test fun openedBeforeTheMapSaysSo() {
        assertNull(DoorScan.lock(Blocks.BARRIER, DoorType.Wither))
        assertNull(DoorScan.lock(Blocks.AIR, DoorType.Wither))
        assertNull(DoorScan.lock(Blocks.AIR, DoorType.Blood))
    }

    @Test fun bloodDoor() = assertEquals(DoorType.Blood, DoorScan.lock(Blocks.DYED_TERRACOTTA.pick(DyeColor.RED), DoorType.Normal))

    @Test fun mapWhereTheWorldIsntLoaded() {
        assertEquals(DoorType.Wither, DoorScan.lock(Blocks.VOID_AIR, DoorType.Wither))
        assertEquals(DoorType.Blood, DoorScan.lock(Blocks.VOID_AIR, DoorType.Blood))
        assertNull(DoorScan.lock(Blocks.VOID_AIR, DoorType.Fairy))
    }
}
