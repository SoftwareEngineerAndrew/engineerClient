package adm.ec.features.m4

import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.impl.drawAtHud
import adm.ec.utils.Colors
import adm.ec.utils.render.textDim
import com.engineerclient.thorn.Thorn

object MobCounter : Module(
    name = "Mob Counter",
    category = Category.BOSS,
    description = "Displays the F4/M4 lamp progress and banked spirit animal counts.",
) {
    private val hud = hudElement(
        name = "Mob Counter",
        x = 220,
        y = 140,
        scale = 1f,
        toggleable = true,
        desc = "Shows spirit mob count and lamp progress.",
    ) { g, example ->
        val lines = if (example) {
            listOf("§eLamps: §a22§7/§f30", "§7Mobs: §b14 §8(§fC4 S3 Ch2 B1 W2 R2§8)")
        } else {
            if (!M4State.inF4Boss) return@hudElement 0 to 0
            val lampColor = when {
                Thorn.voids -> "§c"
                Thorn.lit >= Thorn.lamps -> "§a"
                Thorn.lit >= Thorn.lamps - 5 -> "§e"
                else -> "§f"
            }
            val l1 = "§eLamps: $lampColor${Thorn.lit}§7/§f${Thorn.lamps}" + if (Thorn.voids) " §c(HOLD)" else ""
            val c = Thorn.counts
            val l2 = "§7Mobs: §b${Thorn.banked} §8(§fC${c[Thorn.COW]} S${c[Thorn.SHEEP]} Ch${c[Thorn.CHICKEN]} B${c[Thorn.BAT]} W${c[Thorn.WOLF]} R${c[Thorn.RABBIT]}§8)"
            listOf(l1, l2)
        }
        var maxW = 0
        var yOff = 0
        g.drawAtHud(this) {
            for (line in lines) {
                val (w, h) = g.textDim(line, 0, yOff, Colors.WHITE, shadow = true)
                if (w > maxW) maxW = w
                yOff += h + 1
            }
        }
        maxW to yOff
    }

    init {
        M4State.ensureInstalled()
    }
}
