package com.engineerclient.terminals

import com.engineerclient.EngineerClient.mc
import com.adm.events.LevelEvent
import com.adm.events.core.listen
import com.adm.events.core.on
import com.adm.utils.Colors
import com.adm.utils.playSoundSettings
import com.adm.utils.render.text
import net.minecraft.client.gui.GuiGraphicsExtractor

object GateWarning {
    private var warned = false
    private var shownUntil = 0L
    private var progress = ""

    fun showing() = TerminalSection.gateWarningOn && System.currentTimeMillis() < shownUntil

    fun draw(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val s = when {
            example -> "§c§lGate not blown! §7(5/7)"
            TerminalSection.gateWarningOn && System.currentTimeMillis() < shownUntil -> "§c§lGate not blown! §7($progress)"
            else -> return 0 to 0
        }
        g.text(s, 0, 0, Colors.WHITE, true)
        return mc.font.width(s) to 9
    }

    fun install() = listen({ TerminalSection.gateWarningOn }, ::reset) {
        on<P3Progress.Done> {
            val left = task.total - task.done
            if (P3Progress.section <= 3 && !P3Progress.gate && !warned && left in 1..TerminalSection.gateWarningLeft) {
                warned = true
                progress = "${task.done}/${task.total}"
                shownUntil = System.currentTimeMillis() + (TerminalSection.gateWarningTime * 1000).toLong()
                if (TerminalSection.gateWarningSound) playSoundSettings(TerminalSection.gateSound())
            }
        }
        on<P3Progress.Gate> { shownUntil = 0 }
        on<P3Progress.SectionEnd> { reset() }
        on<P3Progress.Start> { reset() }
        on<P3Progress.Core> { reset() }
        on<LevelEvent.Load> { reset() }
    }

    private fun reset() {
        warned = false; shownUntil = 0
    }
}
