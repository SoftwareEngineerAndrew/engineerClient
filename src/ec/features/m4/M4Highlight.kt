package adm.ec.features.m4

import adm.ec.events.RenderExtractEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.StringSelectorSetting
import adm.ec.utils.Colors
import adm.ec.utils.render.BoxStyle
import adm.ec.utils.render.renderBoundingBox
import com.engineerclient.thorn.HitDamage
import com.engineerclient.thorn.Thorn
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity

object M4Highlight : Module(
    name = "M4 Highlight",
    category = Category.BOSS,
    description = "Highlights Thorn, Spirit Bear, and spirit animals in F4/M4.",
) {
    // Exact 11 settings
    private val highlightStyle by StringSelectorSetting(
        "Highlight Style",
        "Filled Outline",
        listOf("Filled Outline", "Outline", "Filled"),
        desc = "Rendering style for highlighted M4 entities.",
    )
    private val highlightThorn by BooleanSetting("Highlight Thorn", true, desc = "Highlights Thorn (the Ghast boss).")
    private val thornColor by ColorSetting("Thorn Color", Colors.MINECRAFT_LIGHT_PURPLE, allowAlpha = true, desc = "Color for Thorn highlight.").withDependency { highlightThorn }
    private val highlightSpiritBear by BooleanSetting("Highlight Spirit Bear", true, desc = "Highlights the Spirit Bear.")
    private val spiritBearColor by ColorSetting("Spirit Bear Color", Colors.MINECRAFT_AQUA, allowAlpha = true, desc = "Color for Spirit Bear highlight.").withDependency { highlightSpiritBear }
    private val highlightAnimals by BooleanSetting("Highlight Animals", true, desc = "Highlights spirit animals inside the arena.")
    private val holdColor by BooleanSetting("Hold Color", true, desc = "Uses a distinct color for animals while holding kills.").withDependency { highlightAnimals }
    private val holdColorValue by ColorSetting("Hold Color Value", Colors.MINECRAFT_RED, allowAlpha = true, desc = "Highlight color when kills should be held.").withDependency { highlightAnimals && holdColor }
    private val oneTapColor by BooleanSetting("One Tap Color", true, desc = "Uses a distinct color for animals you can one-tap.").withDependency { highlightAnimals }
    private val oneTapColorValue by ColorSetting("One Tap Color Value", Colors.MINECRAFT_GREEN, allowAlpha = true, desc = "Highlight color for one-tap spirit animals.").withDependency { highlightAnimals && oneTapColor }
    private val hideHighlightedMobs by BooleanSetting("Hide Highlighted Mobs", false, desc = "Flags highlighted mobs so their entity model can be hidden.")

    init {
        M4State.ensureInstalled()

        on<RenderExtractEvent> {
            if (!M4State.inF4Boss) return@on
            val level = mc.level ?: return@on
            val player = mc.player
            val style = when (highlightStyle) {
                "Outline" -> BoxStyle.OUTLINE
                "Filled" -> BoxStyle.FILLED
                else -> BoxStyle.FILLED_OUTLINE
            }
            val heldDamage = player?.let { HitDamage.of(it.mainHandItem) } ?: Double.NaN
            val holding = Thorn.voids

            if (highlightThorn && M4State.thornEntityId != -1) {
                level.getEntity(M4State.thornEntityId)?.let { thorn ->
                    renderBoundingBox(thorn.boundingBox.inflate(0.2), thornColor, style, lineWidth = 2.5f, depth = false)
                }
            }

            if (highlightSpiritBear && M4State.bearEntityId != -1) {
                level.getEntity(M4State.bearEntityId)?.let { bear ->
                    renderBoundingBox(bear.boundingBox.inflate(0.15), spiritBearColor, style, lineWidth = 2.5f, depth = false)
                }
            }

            if (highlightAnimals) {
                for (id in M4State.spiritMobs.keys) {
                    val ent = level.getEntity(id) as? LivingEntity ?: continue
                    val color = when {
                        holdColor && holding -> holdColorValue
                        oneTapColor && !heldDamage.isNaN() && ent.health <= heldDamage -> oneTapColorValue
                        else -> Colors.MINECRAFT_YELLOW
                    }
                    renderBoundingBox(ent.boundingBox.inflate(0.08), color, style, lineWidth = 2.0f, depth = false)
                }
            }
        }
    }

    fun shouldHide(entity: Entity): Boolean {
        if (!enabled || !hideHighlightedMobs || !M4State.inF4Boss) return false
        return when {
            highlightThorn && entity.id == M4State.thornEntityId -> true
            highlightSpiritBear && entity.id == M4State.bearEntityId -> true
            highlightAnimals && M4State.spiritMobs.containsKey(entity.id) -> true
            else -> false
        }
    }
}
