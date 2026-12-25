package adm.ec.features.dungeon

import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.impl.ActionSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.skyblock.DungeonClass
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.modMessage

object ClassColors : Module(
    name = "Class Colors",
    category = Category.DUNGEON,
    description = "Configures display colors for each dungeon class across dungeon features.",
) {
    private val defaultArcher = Colors.MINECRAFT_GOLD
    private val defaultBerserk = Colors.MINECRAFT_RED
    private val defaultHealer = Colors.MINECRAFT_LIGHT_PURPLE
    private val defaultMage = Colors.MINECRAFT_AQUA
    private val defaultTank = Colors.MINECRAFT_GREEN
    private val defaultEmpty = Colors.MINECRAFT_GRAY

    val archerSetting = +ColorSetting("Archer", defaultArcher, allowAlpha = false, desc = "Color used for Archer.")
    val berserkSetting = +ColorSetting("Berserk", defaultBerserk, allowAlpha = false, desc = "Color used for Berserk.")
    val healerSetting = +ColorSetting("Healer", defaultHealer, allowAlpha = false, desc = "Color used for Healer.")
    val mageSetting = +ColorSetting("Mage", defaultMage, allowAlpha = false, desc = "Color used for Mage.")
    val tankSetting = +ColorSetting("Tank", defaultTank, allowAlpha = false, desc = "Color used for Tank.")
    val emptySetting = +ColorSetting("Empty", defaultEmpty, allowAlpha = false, desc = "Color used for empty or unknown classes.")
    val resetColours = +ActionSetting("Reset Colours", desc = "Resets all dungeon class colors to their defaults.") {
        resetAll()
        modMessage("§aReset all dungeon class colors to defaults.")
    }

    val archer: Color get() = archerSetting.value
    val berserk: Color get() = berserkSetting.value
    val healer: Color get() = healerSetting.value
    val mage: Color get() = mageSetting.value
    val tank: Color get() = tankSetting.value
    val empty: Color get() = emptySetting.value

    fun colorFor(clazz: DungeonClass): Color = when (clazz) {
        DungeonClass.ARCHER -> archer
        DungeonClass.BERSERK -> berserk
        DungeonClass.HEALER -> healer
        DungeonClass.MAGE -> mage
        DungeonClass.TANK -> tank
        DungeonClass.EMPTY, DungeonClass.UNKNOWN -> empty
    }

    fun colorFor(className: String): Color = colorFor(DungeonClass.fromName(className))

    fun resetAll() {
        archerSetting.reset()
        berserkSetting.reset()
        healerSetting.reset()
        mageSetting.reset()
        tankSetting.reset()
        emptySetting.reset()
    }
}
