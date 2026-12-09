package com.engineerclient.terminals

import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.engineerclient.party.PartyChat
import com.engineerclient.pov.PoseShare
import com.adm.events.LevelEvent
import com.adm.events.core.listen
import com.adm.events.core.on
import com.adm.utils.Colors
import com.adm.utils.playSoundSettings
import com.adm.utils.render.text
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
import net.minecraft.client.gui.GuiGraphicsExtractor
import java.nio.ByteBuffer

// Warn when chosen P3 terminal done. Hypixel chat says who, not which: which = party link event from finisher ([KIND]: [15][1][terminal 0-16]), else terminal their Term Progress last reported open.
object TermDoneWarning {
    const val KIND = 15
    private const val TERMINAL_DONE = 1
    const val MIMIC = 2

    enum class Pick(private val label: String, val n: Int) {
        Off("Off", -1), Any("Any", 0), T1("T1", 1), T2("T2", 2), T3("T3", 3), T4("T4", 4), T5("T5", 5);
        override fun toString() = label
    }

    private var shown = ""
    private var shownUntil = 0L

    fun showing() = TerminalSection.doneWarningOn && System.currentTimeMillis() < shownUntil

    fun draw(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val s = when {
            example -> "§a§lS2 T4 done §7(Player)"
            TerminalSection.doneWarningOn && System.currentTimeMillis() < shownUntil -> shown
            else -> return 0 to 0
        }
        g.text(s, 0, 0, Colors.WHITE, true)
        return mc.font.width(s) to 9
    }

    fun install() {
        PoseShare.onExtra(KIND) { sender, b -> EngineerClient.safely("term done") { heard(sender, b) } }
        // Always sent (warning on or off): teammates learn which terminal you finished.
        listen {
            on<P3Terminals.DoneBy> {
                if (!name.equals(mc.user.name, ignoreCase = true)) warn(terminal, name)
                else if (inP3()) PoseShare.shareReliable(byteArrayOf(KIND.toByte(), TERMINAL_DONE.toByte(), terminal.toByte()))
            }
            on<LevelEvent.Load> { shownUntil = 0 }
        }
    }

    private fun inP3() = DungeonUtils.inBoss && DungeonUtils.getF7Phase() == M7Phases.P3

    private fun heard(sender: String, b: ByteBuffer) {
        if (!b.hasRemaining()) return
        when (b.get().toInt()) {
            MIMIC -> { com.engineerclient.mimic.MimicFinder.heard(b); return }
            com.engineerclient.lcm.LockedChests.LOCKED -> { com.engineerclient.lcm.LockedChests.heard(b); return }
            PartyChat.LINE -> { PartyChat.heard(sender, b); return }
            com.adm.features.impl.boss.DragonDamage.DAMAGE -> { com.adm.features.impl.boss.DragonDamage.heard(sender, b); return }
            TERMINAL_DONE -> if (b.remaining() != 1) return
            else -> return
        }
        val t = b.get().toInt() and 255
        if (t >= P3Terminals.all.size) return
        val name = DungeonUtils.dungeonTeammatesNoSelf.firstOrNull { it.name.equals(sender, ignoreCase = true) }?.name ?: return
        mc.execute { if (inP3()) P3Terminals.mark(t, name) }
    }

    private fun warn(t: Int, name: String) {
        if (!TerminalSection.doneWarningOn || !inP3()) return
        val st = P3Terminals.all[t]
        val pick = TerminalSection.donePick(st.section)
        if (pick == Pick.Off || (pick != Pick.Any && st.label != "T${pick.n}")) return
        shown = "§a§lS${st.section} ${st.label} done §7($name)"
        shownUntil = System.currentTimeMillis() + (TerminalSection.doneWarningTime * 1000).toLong()
        if (TerminalSection.doneWarningSound) playSoundSettings(TerminalSection.doneSound())
    }
}
