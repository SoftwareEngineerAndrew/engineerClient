package com.engineerclient.misc

import com.engineerclient.EngineerClient
import adm.ec.AdmMod.mc
import com.engineerclient.mixin.ChatCopyAccessor
import com.engineerclient.terminals.P3Terminals
import com.engineerclient.terminals.TerminalSection
import com.engineerclient.terminals.Terminals
import adm.ec.settings.impl.BooleanSetting
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.SubscribeWhile
import adm.ec.events.core.on
import adm.ec.features.impl.boss.MelodyMessage
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.M7Phases
import net.minecraft.ChatFormatting
import java.util.concurrent.ConcurrentHashMap

// Melody progress from party chat ("Melody 33%", "Melody terminal is at 67%", "Melody 2/3"): furthest % per teammate in P3 (heard(), also read by TermProgress) + Melody Message row for teammates neither link nor Odin socket covers.
object MelodyChat {

    private val chatRows = BooleanSetting("Chat Melody", true, desc = "Teammates who only post melody in party chat get a row too.")
    private val compactChat = BooleanSetting("Compact Melody Chat", false, desc = "Keeps only each teammate's latest melody line in chat.")

    // at = System.nanoTime of latest % message.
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
    @Volatile var section = 0
        private set
    private var p3 = false

    internal fun heard(): Map<String, Heard> = chat

    // Said melody this section (any wording), not yet done.
    internal fun called(): Set<String> = called

    // % this section still < 100.
    internal fun going(): Set<String> = going

    private fun clear() {
        chat.clear()
        called.clear()
        going.clear()
        // Note: MelodyMessage.chatDone() is not exposed in BossImplBridge.kt.
    }

    private fun onChat(message: String) {
        if (!p3 || !message.startsWith("Party > ") && !message.endsWith(")")) return
        TERMINAL.matchEntire(message)?.let {
            val name = it.groupValues[1]
            chat.keys.removeIf { k -> k.equals(name, ignoreCase = true) }
            called.removeIf { k -> k.equals(name, ignoreCase = true) }
            going.removeIf { k -> k.equals(name, ignoreCase = true) }
            // Note: MelodyMessage.chatDone(name) is not exposed in BossImplBridge.kt.
            return
        }
        val party = PARTY.matchEntire(message) ?: return
        val sender = party.groupValues[1]
        if (sender.equals(mc.user.name, ignoreCase = true)) return
        val said = party.groupValues[2]
        val percent = PERCENT.find(said)?.groupValues?.get(1)?.toIntOrNull()?.coerceAtMost(100)
            ?: ROWS.find(said)?.groupValues?.get(1)?.toIntOrNull()?.let { (it * 100 + 1) / 3 }
        // done line may follow terminal line: not a call
        val over = percent != null && percent >= 100 || DONE.containsMatchIn(said)
        if (said.contains("melody", ignoreCase = true)) { if (over) called -= sender else called += sender }
        if (percent == null) return
        if (over) going -= sender else going += sender
        // Furthest % wins (stray number can't regress); time = latest message.
        val heard = Heard(maxOf(percent, chat[sender]?.percent ?: 0), System.nanoTime())
        chat[sender] = heard
        // Note: MelodyMessage.chatProgress(sender, heard.percent) is not exposed in BossImplBridge.kt.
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
        on<MessageEvent.Chat> { EngineerClient.safely("chat melody") { onChat(text) } }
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
