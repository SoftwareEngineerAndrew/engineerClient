package adm.ec.features.m4

import adm.ec.events.RenderExtractEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.drawAtHud
import adm.ec.utils.Colors
import adm.ec.utils.render.BoxStyle
import adm.ec.utils.render.drawText
import adm.ec.utils.render.renderBoundingBox
import adm.ec.utils.render.textDim
import adm.ec.utils.toFixed
import com.engineerclient.thorn.Thorn
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

object Rabbits : Module(
    name = "Rabbits",
    category = Category.BOSS,
    description = "Tracks M4 rabbit spawn countdown and highlights rabbit hutches.",
) {
    private val hutches by BooleanSetting("Hutches", true, desc = "Highlights rabbit spawn hutch positions in M4.")

    private val HUTCH_POSITIONS = listOf(
        Vec3(-16.5, 69.0, 5.5),
        Vec3(27.5, 69.0, 5.5),
        Vec3(5.5, 69.0, -16.5),
        Vec3(5.5, 69.0, 27.5),
    )

    private val hud = hudElement(
        name = "Rabbits",
        x = 220,
        y = 165,
        scale = 1f,
        toggleable = true,
        desc = "Countdown until rabbits spawn in M4.",
    ) { g, example ->
        val txt = if (example) {
            "§dRabbits: §e12.5s"
        } else {
            if (!M4State.inF4Boss || !Thorn.master) return@hudElement 0 to 0
            val left = Thorn.rabbitsLeft(M4State.serverTick())
            if (left <= 0) "§dRabbits: §aACTIVE"
            else "§dRabbits: §e${(left / 20.0).toFixed(1)}s"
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
            if (!hutches || !M4State.inF4Boss || !Thorn.master) return@on
            val left = Thorn.rabbitsLeft(M4State.serverTick())
            val color = if (left <= 0) Colors.MINECRAFT_RED else Colors.MINECRAFT_LIGHT_PURPLE
            for (pos in HUTCH_POSITIONS) {
                val box = AABB(pos.x - 1.0, pos.y, pos.z - 1.0, pos.x + 1.0, pos.y + 2.0, pos.z + 1.0)
                renderBoundingBox(box, color, BoxStyle.FILLED_OUTLINE, lineWidth = 2.0f, depth = false)
                val label = if (left <= 0) "§cHutch" else "§d${(left / 20.0).toFixed(1)}s"
                drawText(label, pos.add(0.0, 2.3, 0.0), scale = 1.1f, depth = false)
            }
        }
    }
}
