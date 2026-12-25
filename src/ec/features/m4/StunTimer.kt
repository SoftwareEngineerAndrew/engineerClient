package adm.ec.features.m4

import adm.ec.events.RenderExtractEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.drawAtHud
import adm.ec.skyblock.DungeonClass
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.Colors
import adm.ec.utils.render.BoxStyle
import adm.ec.utils.render.drawText
import adm.ec.utils.render.renderBoundingBox
import adm.ec.utils.render.textDim
import adm.ec.utils.toFixed
import com.engineerclient.thorn.Thorn

object StunTimer : Module(
    name = "Stun Timer",
    category = Category.BOSS,
    description = "Displays Thorn stun countdown and helper timing in F4/M4.",
) {
    private val stunHelper by BooleanSetting("Stun Helper", true, desc = "Shows Thorn stun helper indicator around Thorn when stun window opens.")
    private val onlyOnHealer by BooleanSetting("Only On Healer", false, desc = "Limits the stun helper to when playing Healer.").withDependency { stunHelper }

    private val hud = hudElement(
        name = "Stun Timer",
        x = 220,
        y = 180,
        scale = 1f,
        toggleable = true,
        desc = "Countdown for Thorn's current stun window.",
    ) { g, example ->
        val txt = if (example) {
            "§bStun: §a3.1s"
        } else {
            if (!M4State.inF4Boss) return@hudElement 0 to 0
            val now = M4State.serverTick()
            val activeLeft = Thorn.stunLeft(now)
            val firstLeft = Thorn.firstStunLeft(now)
            when {
                activeLeft > 0 -> {
                    val color = if (activeLeft <= 20) "§c" else "§a"
                    "§bStun: $color${(activeLeft / 20.0).toFixed(2)}s"
                }
                firstLeft > 0 && Thorn.hurt < 0 -> "§bFirst Stun: §e${(firstLeft / 20.0).toFixed(2)}s"
                else -> return@hudElement 0 to 0
            }
        }
        var dim = 0 to 0
        g.drawAtHud(this) {
            dim = g.textDim(txt, 0, 0, Colors.WHITE, shadow = true)
        }
        dim
    }

    init {
        M4State.ensureInstalled()

        on<RenderExtractEvent> {
            if (!stunHelper || !M4State.inF4Boss) return@on
            if (onlyOnHealer && DungeonUtils.currentDungeonPlayer.clazz != DungeonClass.HEALER) return@on
            val thorn = mc.level?.getEntity(M4State.thornEntityId) ?: return@on
            val now = M4State.serverTick()
            val activeLeft = Thorn.stunLeft(now)
            val firstLeft = Thorn.firstStunLeft(now)
            if (activeLeft > 0) {
                renderBoundingBox(thorn.boundingBox.inflate(0.3), Colors.MINECRAFT_AQUA, BoxStyle.OUTLINE, lineWidth = 2.5f, depth = false)
                drawText("§bSTUN ${(activeLeft / 20.0).toFixed(1)}s", thorn.position().add(0.0, thorn.bbHeight + 0.8, 0.0), scale = 1.4f, depth = false)
            } else if (firstLeft in 1..40 && Thorn.hurt < 0) {
                renderBoundingBox(thorn.boundingBox.inflate(0.3), Colors.MINECRAFT_YELLOW, BoxStyle.OUTLINE, lineWidth = 2.5f, depth = false)
                drawText("§eSTUN IN ${(firstLeft / 20.0).toFixed(1)}s", thorn.position().add(0.0, thorn.bbHeight + 0.8, 0.0), scale = 1.4f, depth = false)
            }
        }
    }
}
