package com.engineerclient.terminals

import com.engineerclient.EngineerClient.mc
import com.adm.events.LevelEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.utils.Colors
import com.adm.utils.playSoundSettings
import com.adm.utils.render.text
import net.minecraft.client.gui.GuiGraphicsExtractor

/** Warns when a gated section (1-3) is close to done and its gate is still up. */
object GateWarning {
    private var warned = false
    private var shownUntil = 0L
    private var progress = ""

    fun draw(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val s = when {
            example -> "§c§lGate not blown! §7(5/7)"
            Terminals.gateWarningOn && System.currentTimeMillis() < shownUntil -> "§c§lGate not blown! §7($progress)"
            else -> return 0 to 0
        }
        g.text(s, 0, 0, Colors.WHITE, true)
        return mc.font.width(s) to 9
    }

    fun install() {
        on<P3Progress.Done> {
            val left = task.total - task.done
            if (P3Progress.section <= 3 && !P3Progress.gate && !warned && left in 1..Terminals.gateWarningLeft) {
                warned = true
                progress = "${task.done}/${task.total}"
                shownUntil = System.currentTimeMillis() + (Terminals.gateWarningTime * 1000).toLong()
                if (Terminals.gateWarningSound) playSoundSettings(Terminals.gateSound())
            }
        }
        on<P3Progress.Gate> { shownUntil = 0 }
        on<P3Progress.SectionEnd> { reset() }
        on<P3Progress.Start> { reset() }
        on<P3Progress.Core> { reset() }
        on<LevelEvent.Load> { reset() }
        SubscribeWhile.add(this, ::reset) { Terminals.gateWarningOn }
    }

    private fun reset() {
        warned = false; shownUntil = 0
    }
}
