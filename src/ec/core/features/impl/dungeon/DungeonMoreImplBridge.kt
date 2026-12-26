@file:Suppress("unused", "UNUSED_PARAMETER")

package adm.ec.features.impl.dungeon

import adm.ec.settings.Setting
import adm.ec.skyblock.DungeonPlayer
import adm.ec.skyblock.DungeonUtils
import net.minecraft.client.gui.screens.Screen

object BetterPartyFinder {
    val enabled: Boolean get() = adm.ec.features.dungeon.BetterPartyFinder.enabled
    val settings: MutableList<Setting<*>> get() = adm.ec.features.dungeon.BetterPartyFinder.settings
    fun <S : Setting<*>> registerSetting(setting: S): S =
        adm.ec.features.dungeon.BetterPartyFinder.registerSetting(setting)
    fun decorateTooltip(
        screen: net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<*>,
        stack: net.minecraft.world.item.ItemStack,
        original: List<net.minecraft.network.chat.Component>,
    ): List<net.minecraft.network.chat.Component> =
        adm.ec.features.dungeon.BetterPartyFinder.decorateTooltip(stack, original) ?: original
}

object Croesus {
    val enabled: Boolean get() = adm.ec.features.dungeon.Croesus.enabled
    val settings: MutableList<Setting<*>> get() = adm.ec.features.dungeon.Croesus.settings
    fun <S : Setting<*>> registerSetting(setting: S): S =
        adm.ec.features.dungeon.Croesus.registerSetting(setting)
}

object InvincibilityTimer {
    val enabled: Boolean get() = adm.ec.features.dungeon.InvincibilityTimer.enabled
    val settings: MutableList<Setting<*>> get() = adm.ec.features.dungeon.InvincibilityTimer.settings
    fun <S : Setting<*>> registerSetting(setting: S): S =
        adm.ec.features.dungeon.InvincibilityTimer.registerSetting(setting)
    fun wearingMask(): Boolean = adm.ec.features.dungeon.InvincibilityTimer.wearingMask()
    fun resetTimers() = adm.ec.features.dungeon.InvincibilityTimer.resetTimers()
}

object MageBeam {
    val enabled: Boolean get() = adm.ec.features.dungeon.MageBeam.enabled
    val settings: MutableList<Setting<*>> get() = adm.ec.features.dungeon.MageBeam.settings
    fun <S : Setting<*>> registerSetting(setting: S): S =
        adm.ec.features.dungeon.MageBeam.registerSetting(setting)
}

object MapInfo {
    val enabled: Boolean get() = adm.ec.features.map.DungeonMap.enabled && adm.ec.features.map.DungeonMap.showMapInfo.value
}

object SecretClicked {
    val enabled: Boolean get() = adm.ec.features.dungeon.SecretClicked.enabled
    val settings: MutableList<Setting<*>> get() = adm.ec.features.dungeon.SecretClicked.settings
    fun <S : Setting<*>> registerSetting(setting: S): S =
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

object LeapMenu {
    val enabled: Boolean get() = adm.ec.features.dungeon.LeapMenu.enabled
    val settings: MutableList<Setting<*>> get() = adm.ec.features.dungeon.LeapMenu.settings
    fun <S : Setting<*>> registerSetting(setting: S): S =
        adm.ec.features.dungeon.LeapMenu.registerSetting(setting)
    var customLeapOrder: List<String>
        get() = DungeonUtils.customLeapOrder
        set(value) { DungeonUtils.customLeapOrder = value }
    @JvmField var coreSorting: Boolean = false
    val leapTeammates: List<DungeonPlayer> get() = DungeonUtils.dungeonTeammatesNoSelf
    @JvmStatic fun isLeapScreen(screen: Screen?): Boolean = adm.ec.features.dungeon.LeapMenu.isSpiritLeapMenu(screen)
    @JvmStatic fun visualPos(player: DungeonPlayer?): Pair<Int, Int>? = null
    @JvmStatic fun locked(): Boolean = false
    @JvmStatic fun turn(xo: Double, yo: Double) {}
    @JvmStatic fun visualLook(partialTicks: Float): FloatArray? = adm.ec.features.dungeon.LeapMenu.visualLook(partialTicks)
}
