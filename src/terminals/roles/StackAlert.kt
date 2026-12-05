package com.engineerclient.terminals.roles

import com.engineerclient.ClassDetect
import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.engineerclient.misc.MelodyChat
import com.engineerclient.party.TermProgress
import com.engineerclient.terminals.P3Terminals
import com.engineerclient.terminals.TerminalSection
import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.features.impl.boss.MelodyMessage
import com.adm.utils.playSoundSettings
import com.adm.utils.setTitle
import com.adm.utils.skyblock.dungeon.DungeonUtils

object StackAlert {
    private var section = 0
    private var found: MelodyStack.Found? = null
    private var stack: String? = null
    private var ticks = 0

    private fun reset() {
        section = 0; found = null; stack = null; ticks = 0
    }

    fun install() {
        on<TickEvent.End> { EngineerClient.safely("stack alert") { tick() } }
        on<LevelEvent.Load> { reset() }
        SubscribeWhile.add(this, ::reset) { TerminalSection.stackAlertOn }
    }

    private fun tick() {
        // Backed by the world, so a rejoin mid-P3 doesn't leave it a section behind.
        val sec = P3Terminals.liveSection()
        if (sec == 0) return reset()
        if (sec != section) { reset(); section = sec }
        if (found?.strong != true) {
            val f = findMelody(sec)
            if (f != null) {
                val moved = f.terminal != found?.terminal
                found = f
                if (moved) decide(sec, f.terminal)
            }
        }
        val s = stack ?: return
        val m = found?.terminal ?: return
        if (done(sec, m) || !MelodyStack.stillUp(s) { done(sec, it) }) { stack = null; return }
        val repeat = TerminalSection.stackRepeat
        if (repeat > 0 && ++ticks % repeat == 0) fire(s)
    }

    private fun decide(sec: Int, melody: Int) {
        val mine = (TerminalSection.stackClass.clazz ?: ClassDetect.myClass())?.let { TerminalSection.stackSet.set.role(it, sec) }
        stack = MelodyStack.stackFor(mine, melody)?.also { ticks = 0; fire(it) }
    }

    private fun findMelody(sec: Int): MelodyStack.Found? {
        val self = mc.user.name
        var linked: Int? = null
        TermProgress.melodyTerminal()?.let { (name, i) ->
            val t = P3Terminals.all.getOrNull(i)
            if (!name.equals(self, true) && t != null && t.section == sec) linked = t.label.drop(1).toIntOrNull()
        }
        if (linked != null) return MelodyStack.pick(linked, null, null)
        val strong = byRole(sec, self, MelodyMessage.socketMelody()) ?: byRole(sec, self, MelodyChat.heard().keys)
        return MelodyStack.pick(null, strong, if (strong == null) byRole(sec, self, MelodyChat.called()) else null)
    }

    private fun byRole(sec: Int, self: String, names: Collection<String>): Int? {
        val set = TerminalSection.stackSet.set
        for (name in names) {
            if (name.equals(self, true)) continue
            val clazz = DungeonUtils.dungeonTeammates.firstOrNull { it.name.equals(name, true) }?.clazz ?: continue
            MelodyStack.melodyTerminal(null, set.role(clazz, sec)) { done(sec, it) }?.let { return it }
        }
        return null
    }

    private fun done(sec: Int, n: Int): Boolean {
        val all = P3Terminals.all
        for (i in all.indices) {
            val t = all[i]
            if (t.section == sec && t.label.length == 2 && t.label[1].digitToIntOrNull() == n) return P3Terminals.isDone(i)
        }
        return false
    }

    private fun fire(s: String) {
        if (TerminalSection.stackTitle) setTitle("§6Stack §f$s")
        if (TerminalSection.stackSound) playSoundSettings(TerminalSection.stackSoundSettings(), loud = true)
    }
}
