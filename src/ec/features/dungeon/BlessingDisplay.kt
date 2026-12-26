package adm.ec.features.dungeon

import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.kit.BossPhase
import adm.kit.Feature
import adm.kit.HudElement
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.line.Blessings

object BlessingDisplay : Module(
    name = "Blessing Display",
    category = Category.DUNGEON,
    description = "Displays active dungeon blessings on a moveable HUD overlay.",
) {
    private val powerBlessing = +BooleanSetting("Power Blessing", true, desc = "Displays the Power blessing level.")
    private val powerColor = +ColorSetting("Power Color", Colors.MINECRAFT_RED, allowAlpha = false, desc = "Text color for Power blessing.").withDependency { powerBlessing.value }
    private val timeBlessing = +BooleanSetting("Time Blessing", true, desc = "Displays the Time blessing level.")
    private val timeColor = +ColorSetting("Time Color", Colors.MINECRAFT_LIGHT_PURPLE, allowAlpha = false, desc = "Text color for Time blessing.").withDependency { timeBlessing.value }
    private val stoneBlessing = +BooleanSetting("Stone Blessing", true, desc = "Displays the Stone blessing level.")
    private val stoneColor = +ColorSetting("Stone Color", Colors.MINECRAFT_GRAY, allowAlpha = false, desc = "Text color for Stone blessing.").withDependency { stoneBlessing.value }
    private val lifeBlessing = +BooleanSetting("Life Blessing", true, desc = "Displays the Life blessing level.")
    private val lifeColor = +ColorSetting("Life Color", Colors.MINECRAFT_GREEN, allowAlpha = false, desc = "Text color for Life blessing.").withDependency { lifeBlessing.value }
    private val wisdomBlessing = +BooleanSetting("Wisdom Blessing", true, desc = "Displays the Wisdom blessing level.")
    private val wisdomColor = +ColorSetting("Wisdom Color", Colors.MINECRAFT_AQUA, allowAlpha = false, desc = "Text color for Wisdom blessing.").withDependency { wisdomBlessing.value }
    private val romanNumerals = +BooleanSetting("Roman Numerals", true, desc = "Formats blessing levels using Roman numerals instead of integers.")

    private val hudFeature = object : Feature("ec_blessing_display_hud", enabled) {}

    private data class Row(val label: String, val level: Int, val color: Color)

    init {
        onToggle { hudFeature.enabled = it }

        val hud = HudElement(
            feature = hudFeature,
            id = "blessings",
            label = "Blessing Display",
            phase = HudPhase.BOTH,
            defaultX = 10,
            defaultY = 120,
            defaultScale = 1f,
            bossPhase = BossPhase.ALL,
            enabledWhen = { enabled },
            stateHash = { stateKey() },
            bake = { canvas, example ->
                val rows = activeRows(example)
                if (rows.isEmpty()) return@HudElement 0 to 0
                val lineH = canvas.line + 2
                var maxW = 0
                var y = 0
                for (r in rows) {
                    val lvl = if (romanNumerals.value) Blessings.roman(r.level) else r.level.toString()
                    val text = "${r.label}: $lvl"
                    val w = canvas.width(text)
                    if (w > maxW) maxW = w
                    canvas.text(text, 0, y, r.color.rgba)
                    y += lineH
                }
                maxW to y
            },
        )
        runCatching { HudEngine.register(hud) }
    }

    private fun stateKey(): Long {
        if (!enabled || !DungeonUtils.inDungeons) return 0L
        var h = 17L
        h = h * 31L + Blessings.version
        h = h * 31L + (if (romanNumerals.value) 1L else 0L)
        h = h * 31L + (if (powerBlessing.value) powerColor.value.rgba.toLong() else 0L)
        h = h * 31L + (if (timeBlessing.value) timeColor.value.rgba.toLong() else 0L)
        h = h * 31L + (if (stoneBlessing.value) stoneColor.value.rgba.toLong() else 0L)
        h = h * 31L + (if (lifeBlessing.value) lifeColor.value.rgba.toLong() else 0L)
        h = h * 31L + (if (wisdomBlessing.value) wisdomColor.value.rgba.toLong() else 0L)
        return if (activeRows(false).isEmpty()) 0L else h
    }

    private fun activeRows(example: Boolean): List<Row> {
        val out = ArrayList<Row>(5)
        fun add(on: Boolean, label: String, level: Int, sample: Int, color: Color) {
            if (!on) return
            val v = if (example) sample else level
            if (v > 0) out.add(Row(label, v, color))
        }
        add(powerBlessing.value, "Power", Blessings.power, 5, powerColor.value)
        add(timeBlessing.value, "Time", Blessings.time, 3, timeColor.value)
        add(stoneBlessing.value, "Stone", Blessings.stone, 4, stoneColor.value)
        add(lifeBlessing.value, "Life", Blessings.life, 2, lifeColor.value)
        add(wisdomBlessing.value, "Wisdom", Blessings.wisdom, 5, wisdomColor.value)
        return out
    }
}
