package com.engineerclient.terminals.roles

import com.engineerclient.ClassDetect
import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.engineerclient.misc.MelodyChat
import com.engineerclient.mixin.HudTitleAccessor
import com.engineerclient.party.TermProgress
import com.engineerclient.terminals.P3Terminals
import com.engineerclient.terminals.TerminalSection
import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.features.impl.boss.MelodyMessage
import com.adm.utils.playSoundSettings
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.network.chat.Component

object StackAlert : StackTracker.Done, MelodyStack.ClassOf {
    private val tracker = StackTracker()
    private var section = 0
    private var title: Component? = null
    private var titleLeft = 0

    private fun reset() {
        tracker.reset(); section = 0; title = null; titleLeft = 0
    }

    fun install() {
        on<TickEvent.End> { EngineerClient.safely("stack alert") { tick() } }
        on<LevelEvent.Load> { reset() }
        SubscribeWhile.add(this, ::reset) { TerminalSection.stackAlertOn }
    }

    private fun tick() {
        // Backed by the world, so a rejoin mid-P3 doesn't leave it a section behind.
        val sec = P3Terminals.liveSection()
        section = sec
        val find = if (sec != 0 && tracker.needsFind(sec)) findMelody(sec) else null
        val mine = (TerminalSection.stackClass.clazz ?: ClassDetect.myClass())?.let { TerminalSection.stackSet.set.role(it, sec) }
        tracker.tick(sec, find, mine, this, TerminalSection.stackRepeat)?.let(::fire)
        holdTitle()
    }

    private fun findMelody(sec: Int): MelodyStack.Found? {
        val self = mc.user.name
        val link = TermProgress.melodyTerminal()
        if (link != null && !link.first.equals(self, true)) {
            val t = P3Terminals.all.getOrNull(link.second)
            if (t != null && t.section == sec) return MelodyStack.pick(MelodyStack.numberOf(t.label), null, null)
        }
        val set = TerminalSection.stackSet.set
        // Chat from another section can still be there for a tick until it clears.
        val chat = MelodyChat.section == sec
        val strong = MelodyStack.byRole(MelodyMessage.socketMelody(), self, this, set, sec, this)
            ?: if (chat) MelodyStack.byRole(MelodyChat.going(), self, this, set, sec, this) else null
        val bare = if (strong == null && chat) MelodyStack.byRole(MelodyChat.called(), self, this, set, sec, this) else null
        return MelodyStack.pick(null, strong, bare)
    }

    override fun of(name: String): DungeonClass? {
        for (p in DungeonUtils.dungeonTeammates) if (p.name.equals(name, true)) return p.clazz
        return null
    }

    override fun done(n: Int): Boolean {
        val all = P3Terminals.all
        for (i in all.indices) {
            val t = all[i]
            if (t.section == section && MelodyStack.numberOf(t.label) == n) return P3Terminals.isDone(i)
        }
        return false
    }

    private fun fire(s: String) {
        if (TerminalSection.stackTitle) {
            val repeat = TerminalSection.stackRepeat
            // Lasts until the next repeat, so a slow repeat doesn't leave gaps.
            titleLeft = if (repeat > 0) maxOf(repeat + TITLE_FADE, TITLE_STAY) else TITLE_STAY
            title = Component.literal("§6Stack §f$s").also { show(it, titleLeft) }
        }
        if (TerminalSection.stackSound) playSoundSettings(TerminalSection.stackSoundSettings(), loud = true)
    }

    // Terminal completion titles can take its place; it comes back while it should still show.
    private fun holdTitle() {
        if (titleLeft <= 0) return
        titleLeft--
        val t = title ?: return
        val hud = mc.gui.hud as HudTitleAccessor
        // Done: take it off at once rather than let it sit out its time.
        if (!tracker.up) { titleLeft = 0; if (hud.`ec$title`() === t) hud.`ec$setTitleTime`(0); return }
        if (hud.`ec$title`() !== t) show(t, titleLeft)
    }

    private fun show(t: Component, stay: Int) {
        mc.gui.hud.setTimes(0, stay, TITLE_FADE)
        mc.gui.hud.setTitle(t)
    }

    private const val TITLE_STAY = 20
    private const val TITLE_FADE = 5
}
