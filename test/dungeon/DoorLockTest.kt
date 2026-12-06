package com.engineerclient.dungeon

import com.adm.features.impl.dungeon.map.DoorScan
import com.adm.features.impl.dungeon.map.tile.DoorType
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.dungeon.map.tile.MapCheckmark
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.utils.IVec2
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.world.item.DyeColor
import net.minecraft.world.level.block.Blocks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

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

    private fun room(type: RoomType, seen: Boolean = false) = DungeonRoom(type, IVec2(0, 0)).apply { if (seen) checkmark = MapCheckmark.WHITE }

    @Test fun doorIntoFairyNeedsTheKeyBeforeEntering() {
        val fairy = room(RoomType.FAIRY)
        val here = room(RoomType.NORMAL, seen = true)
        assertTrue(DoorScan.fairyEntrance(here, fairy))
        assertTrue(DoorScan.fairyEntrance(fairy, here))
        fairy.walkedInto = true
        assertFalse(DoorScan.fairyEntrance(here, fairy))
    }

    @Test fun doorOutOfFairyIsLeftToItsBlocks() {
        assertFalse(DoorScan.fairyEntrance(room(RoomType.FAIRY), room(RoomType.NORMAL)))
        assertFalse(DoorScan.fairyEntrance(room(RoomType.FAIRY), null))
    }

    @Test fun nonFairyDoorsUnaffected() = assertFalse(DoorScan.fairyEntrance(room(RoomType.NORMAL, seen = true), room(RoomType.NORMAL, seen = true)))
}
