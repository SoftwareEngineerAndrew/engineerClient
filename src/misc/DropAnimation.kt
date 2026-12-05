package com.engineerclient.misc

import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

// Hypixel rejects a dropped dungeon item, so vanilla shows the held item vanish and rise again.
object DropAnimation {
    private const val FIX_IN_TICKS = 20

    private var scheduledFix = 0

    @JvmStatic
    var droppedItem: ItemStack? = null
        private set

    @JvmStatic
    var selectedSlot = -1
        private set

    @JvmStatic
    fun shouldProceed(): Boolean = com.engineerclient.render.Visibility.hidesDropAnimation() && DungeonUtils.inDungeons

    // A drop of air has no animation to hide.
    @JvmStatic
    fun setDroppedData(stack: ItemStack, slot: Int) {
        if (stack.item == Items.AIR) return
        droppedItem = stack
        selectedSlot = slot
        scheduledFix = FIX_IN_TICKS
    }

    @JvmStatic
    fun clearData() {
        droppedItem = null
        selectedSlot = -1
        scheduledFix = 0
    }

    @JvmStatic
    fun tick() {
        if (droppedItem == null) return
        if (scheduledFix <= 0) clearData() else scheduledFix--
    }
}
