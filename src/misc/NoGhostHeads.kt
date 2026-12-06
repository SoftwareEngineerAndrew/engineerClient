package com.engineerclient.misc

import com.adm.utils.itemId
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

// SkyBlock head items (leaps etc.) clicked on a block: client predicts a head placement, Hypixel refuses w/o a block
// correction -> ghost head stays. In dungeons nothing places -> skip the local place; the click packet still goes out.
// Outside dungeons heads do place (minions) -> left alone.
object NoGhostHeads {
    @JvmStatic
    fun skip(stack: ItemStack): Boolean = stack.`is`(Items.PLAYER_HEAD) && DungeonUtils.inDungeons && stack.itemId.isNotEmpty()
}
