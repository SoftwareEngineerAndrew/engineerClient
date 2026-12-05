package com.engineerclient.misc

import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.engineerclient.mixin.ChatCopyAccessor
import com.engineerclient.terminals.P3Terminals
import com.engineerclient.terminals.TerminalSection
import com.engineerclient.terminals.Terminals
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.events.LevelEvent
import com.adm.events.MessageEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.features.impl.boss.MelodyMessage
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
import net.minecraft.ChatFormatting
import java.util.concurrent.ConcurrentHashMap

/**
 * Melody progress from the party chat ("Melody 33%", "Melody terminal is at 67%", "Melody 2/3"): the furthest percent heard per teammate
 * in P3 ([heard], read by Term Progress too), and Melody Message's row for teammates neither the link nor Odin's socket covers.
 */
object MelodyChat {

    private val chatRows = BooleanSetting("Chat Melody", true, desc = "Teammates who only post melody in party chat get a row too.")
    private val compactChat = BooleanSetting("Compact Melody Chat", false, desc = "Keeps only each teammate's latest melody line in chat.")

    /** A teammate's furthest percent heard, and when ([at], System.nanoTime) the last percent message came. */
    class Heard(val percent: Int, val at: Long)

    private val PARTY = Regex("""^Party > (?:\[[^]]*] )?(\w{1,16}): (.*)$""")
    private val PERCENT = Regex("""(?i)melody\D*?(\d{1,3})%""")
    private val ROWS = Regex("""(?i)melody.*?\b([0-3])/3\b""")
    private val DONE = Regex("""(?i)\b(done|completed?|finished)\b""")
    private val TERMINAL = Regex("""^(\w{1,16}) activated a terminal! \(\d+/\d+\)$""")

    private val chat = ConcurrentHashMap<String, Heard>()
    private val called = ConcurrentHashMap.newKeySet<String>()
    private val going = ConcurrentHashMap.newKeySet<String>()
    private val lastLine = HashMap<String, String>()
    /** The P3 section the lines below were heard in, 0 outside. */
    @Volatile var section = 0
        private set
    private var p3 = false

    /** Teammates whose melody progress is known from the party chat right now (name as sent, percent, time). */
    internal fun heard(): Map<String, Heard> = chat

    /** Teammates who said melody in the party chat this section, any wording, and haven't said it's done. */
    internal fun called(): Set<String> = called

    /** Teammates whose melody percent this section is still under 100. */
    internal fun going(): Set<String> = going

    private fun clear() {
        chat.clear()
        called.clear()
        going.clear()
        MelodyMessage.chatDone()
    }

    private fun onChat(message: String) {
        if (!p3 || !message.startsWith("Party > ") && !message.endsWith(")")) return
        TERMINAL.matchEntire(message)?.let {
            val name = it.groupValues[1]
            chat.keys.removeIf { k -> k.equals(name, ignoreCase = true) }
            called.removeIf { k -> k.equals(name, ignoreCase = true) }
            going.removeIf { k -> k.equals(name, ignoreCase = true) }
            MelodyMessage.chatDone(name)
            return
        }
        val party = PARTY.matchEntire(message) ?: return
        val sender = party.groupValues[1]
        if (sender.equals(mc.user.name, ignoreCase = true)) return
        val said = party.groupValues[2]
        val percent = PERCENT.find(said)?.groupValues?.get(1)?.toIntOrNull()?.coerceAtMost(100)
            ?: ROWS.find(said)?.groupValues?.get(1)?.toIntOrNull()?.let { (it * 100 + 1) / 3 }
        // A done line can come after the terminal line: it isn't a call.
        val over = percent != null && percent >= 100 || DONE.containsMatchIn(said)
        if (said.contains("melody", ignoreCase = true)) { if (over) called -= sender else called += sender }
        if (percent == null) return
        if (over) going -= sender else going += sender
        // The furthest progress wins, so a stray number doesn't move it back; the time is of the latest message.
        val heard = Heard(maxOf(percent, chat[sender]?.percent ?: 0), System.nanoTime())
        chat[sender] = heard
        if (chatRows.value) MelodyMessage.chatProgress(sender, heard.percent)
        if (compactChat.value && MelodyMessage.enabled) {
            lastLine.put(sender, message)?.let { removeLine(it) }
        }
    }

    private fun removeLine(text: String) {
        val chat = mc.gui.hud.chat as ChatCopyAccessor
        val all = chat.`ec$messages`()
        for (i in 0 until minOf(COMPACT_RANGE, all.size)) {
            val old = all[i]
            if (ChatFormatting.stripFormatting(old.content().string) != text) continue
            all.removeAt(i)
            chat.`ec$lines`().removeIf { it.parent() === old }
            return
        }
    }

    private const val COMPACT_RANGE = 100

    fun install() {
        MelodyMessage.registerSetting(chatRows)
        MelodyMessage.registerSetting(compactChat)
        on<MessageEvent.Chat> { EngineerClient.safely("chat melody") { onChat(message) } }
        on<TickEvent.End> {
            EngineerClient.safely("chat melody section") {
                p3 = DungeonUtils.inBoss && DungeonUtils.getF7Phase() == M7Phases.P3
                val sec = if (p3) P3Terminals.liveSection() else 0
                if (sec != section) { section = sec; clear() }
            }
        }
        on<LevelEvent.Load> { chat.clear(); called.clear(); going.clear(); lastLine.clear(); section = 0; p3 = false }
        SubscribeWhile.add(this, { clear(); lastLine.clear(); section = 0; p3 = false }) {
            MelodyMessage.enabled && (chatRows.value || compactChat.value) || TerminalSection.progressOn && TerminalSection.progressChatMelody || TerminalSection.stackAlertOn
        }
    }
}
