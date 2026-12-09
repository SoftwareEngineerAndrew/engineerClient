package com.engineerclient.terminals

import com.engineerclient.EngineerClient.mc
import com.engineerclient.p3sim.Station
import com.engineerclient.practice.TermInfo
import com.adm.events.TickEvent
import com.adm.events.core.listen
import com.adm.events.core.on
import com.adm.utils.Colors
import com.adm.utils.playSoundSettings
import com.adm.utils.render.text
import net.minecraft.client.gui.GuiGraphicsExtractor

object LastWarning {
    // Done terminal's stand can take 20t to update.
    private const val WAIT = 25

    private val devices by lazy { Station.all().filter { it.kind == Station.Kind.DEVICE }.associate { it.section to it.label } }
    private var waited = 0
    private var warned = false
    private var shown = ""
    private var shownUntil = 0L

    fun showing() = TerminalSection.lastWarningOn && System.currentTimeMillis() < shownUntil

    fun draw(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val s = when {
            example -> "§e§lLast: S2 T4"
            TerminalSection.lastWarningOn && System.currentTimeMillis() < shownUntil -> "§e§lLast: $shown"
            else -> return 0 to 0
        }
        g.text(s, 0, 0, Colors.WHITE, true)
        return mc.font.width(s) to 9
    }

    fun install() = listen({ TerminalSection.lastWarningOn && P3Terminals.inF7Boss() }, ::reset) {
        on<TickEvent.End> { check() }
    }

    private fun check() {
        val left = TermInfo.left()
        if (left == null || left.terminals + (if (left.device) 1 else 0) != 1) return reset()
        val open = if (left.device) emptyList() else P3Terminals.all.indices
            .filter { P3Terminals.all[it].section == left.section && !P3Terminals.isDone(it) }.map { P3Terminals.all[it].label }
        if (!left.device && open.size != 1 && waited++ < WAIT) return
        shown = name(left.section, devices[left.section].takeIf { left.device }, open)
        if (warned) return
        warned = true
        shownUntil = System.currentTimeMillis() + (TerminalSection.lastWarningTime * 1000).toLong()
        if (TerminalSection.lastWarningSound) playSoundSettings(TerminalSection.lastSound())
    }

    // open has >1 when which are done is unknown.
    internal fun name(section: Int, device: String?, open: List<String>) =
        "S$section " + (device?.let { "$it device" } ?: open.joinToString(" or ").ifEmpty { "terminal" })

    private fun reset() {
        waited = 0; warned = false; shownUntil = 0
    }
}
