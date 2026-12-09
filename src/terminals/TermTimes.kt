package com.engineerclient.terminals

import com.engineerclient.EngineerClient.mc
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.terminals.sim.TermSimGUI
import com.adm.events.LevelEvent
import com.adm.events.MessageEvent
import com.adm.events.TickEvent
import com.adm.events.core.listen
import com.adm.events.core.on
import com.adm.utils.modMessage
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import java.util.Locale
import java.util.Optional

object TermTimes {
    private val decimal = Regex("\\d+\\.\\d+")
    private val legacyPrefix = Regex("^(§.)+")

    private val times = mutableListOf<Float>()
    private var sectionTimer = 0L
    private var currentTick = 0L
    private var phaseTimer = 0L
    private var lastSplit = ""

    @JvmStatic
    fun format(message: Any?): Any? {
        if (!TerminalSection.twoDecimals || message !is String) return message
        return decimal.replace(message) { String.format(Locale.ROOT, "%.2f", it.value.toDouble()) }
    }

    fun install() {
        listen({ TerminalSection.timesOn }) {
            on<TerminalEvent.Solve> {
                if (!TerminalSection.timesOn) return@on
                val sim = mc.gui.screen() is TermSimGUI
                val pbs = if (sim) Terminals.termSimPBs else TerminalSection.terminalPBs
                pbs.time(terminal.type.name, (System.currentTimeMillis() - terminal.timeOpened) / 1000f, "s§7!",
                    "§a${terminal.type.termName}${if (sim) " §7(termsim)" else ""} §7solved in §6", sendMessage = TerminalSection.chatTimes)
            }

            on<P3Progress.Done> { if (splitsOn()) lastSplit = split() }
            on<P3Progress.Gate> { if (splitsOn()) lastSplit = split() }
            on<P3Progress.SectionEnd> { if (splitsOn() && section < 4) resetSection() }
            on<P3Progress.Start> { if (splitsOn()) resetSection(true) }
            on<P3Progress.Core> {
                if (!splitsOn()) return@on
                resetSection()
                modMessage(format("§bTimes: §a${times.joinToString(" §8| ") { "§a${it}s" }}§8, §bTotal: §a${phaseTimer.seconds}s") as String)
            }

            on<LevelEvent.Load> { resetSection(true) }
        }
        // P3 lines + tick clock only matter where P3 runs
        Boss.listen({ TerminalSection.timesOn && P3Terminals.inF7Boss() }) {
            on<MessageEvent.ModifyChat> {
                if (!splitsOn()) return@on
                F7Boss.drain()
                if (message == F7Boss.GATE) {
                    component = component.copy().append(" $lastSplit")
                    return@on
                }
                val t = P3Progress.taskOf(message) ?: return@on
                component = Component.empty().append(nameOf(component, t.name))
                    .append("§a ${t.action} a ${t.kind.word}! (§c${t.done}§a/${t.total}) $lastSplit")
            }

            on<TickEvent.Server> { if (!TerminalSection.realTime) currentTick += 50 }
        }
    }

    private object Boss

    private fun splitsOn() = TerminalSection.timesOn && TerminalSection.sectionSplits

    private fun split() = format("§8(§7${sectionTimer.seconds}s §8| §7${phaseTimer.seconds}s§8)") as String

    // style as Hypixel sent: first piece's style, or its leading § codes
    private fun nameOf(original: Component, name: String): Component {
        val (style, text) = original.visit({ style, text -> if (text.isEmpty()) Optional.empty() else Optional.of(style to text) }, Style.EMPTY)
            .orElse(null) ?: return Component.literal("§6$name")
        val codes = legacyPrefix.find(text)?.value.orEmpty()
        return Component.literal(codes + name).setStyle(style)
    }

    private val Long.seconds get() = ((if (TerminalSection.realTime) System.currentTimeMillis() else currentTick) - this) / 1000f

    private fun resetSection(full: Boolean = false) {
        if (full) {
            times.clear()
            phaseTimer = if (TerminalSection.realTime) System.currentTimeMillis() else currentTick
        } else times.add(sectionTimer.seconds)
        sectionTimer = if (TerminalSection.realTime) System.currentTimeMillis() else currentTick
    }
}
