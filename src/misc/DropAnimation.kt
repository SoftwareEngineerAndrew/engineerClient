package com.engineerclient.misc

import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

// Visibility "No Drop Animation": Hypixel rejects dungeon item drop -> vanilla shows vanish + re-raise. While remembered,
// FirstPersonDropAnimationMixin draws item fully raised until item/slot change, attack, or FIX_IN_TICKS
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

    // air: no anim to hide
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
