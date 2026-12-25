@file:Suppress("unused", "UNUSED_PARAMETER")

package adm.ec.features.impl.dungeon

import adm.ec.features.Module
import adm.ec.skyblock.DungeonPlayer
import adm.ec.skyblock.DungeonUtils
import net.minecraft.client.gui.screens.Screen

object BetterPartyFinder : Module("Better Party Finder") {
    fun decorateTooltip(
        screen: net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<*>,
        stack: net.minecraft.world.item.ItemStack,
        original: List<net.minecraft.network.chat.Component>,
    ): List<net.minecraft.network.chat.Component> =
        adm.ec.features.dungeon.BetterPartyFinder.decorateTooltip(stack, original) ?: original
}
object Croesus : Module("Croesus")
object InvincibilityTimer : Module("Invincibility Timer")
object MageBeam : Module("Mage Beam")
object MapInfo : Module("Map Info")
object SecretClicked : Module("Secret Clicked")

object LeapMenu : Module("Leap Menu") {
    enum class Sorting { ODDBALL, NAME, CLASS, CUSTOM, DEFAULT }

    @JvmField var customLeapOrder: MutableList<String> = ArrayList()
    @JvmField var coreSorting: Boolean = false
    val leapTeammates: List<DungeonPlayer> get() = DungeonUtils.dungeonTeammatesNoSelf
    @JvmStatic fun isLeapScreen(screen: Screen?): Boolean = adm.ec.features.dungeon.LeapMenu.isSpiritLeapMenu(screen)
    @JvmStatic fun visualPos(player: DungeonPlayer?): Pair<Int, Int>? = null
    @JvmStatic fun locked(): Boolean = false
    @JvmStatic fun turn(xo: Double, yo: Double) {}
    @JvmStatic fun visualLook(partialTicks: Float): FloatArray? = null
}
