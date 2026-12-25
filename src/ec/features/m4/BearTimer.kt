package adm.ec.features.m4

import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.drawAtHud
import adm.ec.utils.Colors
import adm.ec.utils.render.textDim
import adm.ec.utils.toFixed
import com.engineerclient.thorn.BearTrail
import com.engineerclient.thorn.Thorn

object BearTimer : Module(
    name = "Bear Timer",
    category = Category.BOSS,
    description = "Shows the Spirit Bear spawn countdown and alive timer in F4/M4.",
) {
    private val showAlive by BooleanSetting("Show Alive", true, desc = "Displays how long the Spirit Bear has been alive.")

    private val hud = hudElement(
        name = "Bear Timer",
        x = 220,
        y = 110,
        scale = 1f,
        toggleable = true,
        desc = "Spirit Bear spawn and alive timer HUD.",
    ) { g, example ->
        val txt = if (example) {
            "§fBear: §e2.4s"
        } else {
            if (!M4State.inF4Boss) return@hudElement 0 to 0
            val now = M4State.serverTick()
            when {
                Thorn.spawning -> {
                    val pred = BearTrail.prediction
                    val left = if (pred != null) (pred.tick - now).coerceAtLeast(0) else Thorn.spawnLeft(now)
                    if (left < 0) return@hudElement 0 to 0
                    val color = if (left <= 20) "§a" else "§e"
                    "§fBear: $color${(left / 20.0).toFixed(2)}s"
                }
                showAlive && Thorn.alive && M4State.bearSpawnedTick >= 0 -> {
                    val aliveTicks = (now - M4State.bearSpawnedTick).coerceAtLeast(0)
                    "§fBear Alive: §c${(aliveTicks / 20.0).toFixed(1)}s"
                }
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
    }
}
