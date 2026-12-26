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
object SecretClicked {
    val enabled: Boolean get() = adm.ec.features.dungeon.SecretClicked.enabled
    val settings: MutableList<adm.ec.settings.Setting<*>> get() = adm.ec.features.dungeon.SecretClicked.settings
    fun <S : adm.ec.settings.Setting<*>> registerSetting(setting: S): S =
        adm.ec.features.dungeon.SecretClicked.registerSetting(setting)
    fun HUD(
        name: String,
        desc: String = "",
        toggleable: Boolean = true,
        x: Int = 10,
        y: Int = 10,
        scale: Float = 1f,
        render: net.minecraft.client.gui.GuiGraphicsExtractor.(Boolean) -> Pair<Int, Int>,
    ) = adm.ec.features.dungeon.SecretClicked.HUD(name, desc, toggleable, x, y, scale, render)
}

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
