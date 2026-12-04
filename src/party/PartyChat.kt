package com.engineerclient.party

import com.engineerclient.EngineerClient.mc
import com.engineerclient.pov.PoseShare
import com.engineerclient.terminals.TermDoneWarning
import com.adm.events.MessageEvent
import com.adm.events.core.listen
import com.adm.events.core.on
import com.adm.utils.sendCommand
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.network.chat.Component
import java.nio.ByteBuffer
import kotlin.random.Random

/** What the mod says in party chat by itself. What a mute refuses goes over the party link: [TermDoneWarning.KIND], [LINE], an id, the text. */
object PartyChat {
    const val LINE = 4
    // A TURN packet's room, less the header and id.
    private const val MAX_BYTES = 240
    private const val MAX_CHARS = 100
    private const val FLOOD = 8
    private const val FLOOD_MS = 5000L
    private val MUTED = Regex("^(?:You are (?:currently )?muted\\b|Your mute will expire in )")
    private val CODES = Regex("§.?")

    /** What was just said, until Hypixel has had time to refuse it. */
    internal class Unanswered {
        private val sent = ArrayDeque<Pair<String, Long>>()

        fun sent(text: String, now: Long) {
            sent += text to now
            while (now - sent.first().second > ANSWER_MS) sent.removeFirst()
        }

        fun refused(now: Long): List<String> =
            sent.filter { now - it.second <= ANSWER_MS }.map { it.first }.also { sent.clear() }

        private companion object {
            const val ANSWER_MS = 3000L
        }
    }

    private val unanswered = Unanswered()
    private val seen = LinkedHashSet<Int>()
    private val heardAt = HashMap<String, ArrayDeque<Long>>()

    fun say(text: String) = mc.execute {
        unanswered.sent(text, System.currentTimeMillis())
        sendCommand("pc $text")
    }

    fun install() = listen {
        on<MessageEvent.Chat> {
            if (refusal(message)) unanswered.refused(System.currentTimeMillis()).forEach(::link)
        }
    }

    internal fun refusal(message: String) = message.lineSequence().any { MUTED.containsMatchIn(it.trim()) }

    private fun link(text: String) {
        val line = clean(text) ?: return
        if (PoseShare.linkedCount == 0) return
        val body = line.toByteArray()
        PoseShare.shareReliable(ByteBuffer.allocate(6 + body.size).put(TermDoneWarning.KIND.toByte()).put(LINE.toByte()).putInt(Random.nextInt()).put(body).array())
        show(mc.user.name, line)
    }

    /** A linked teammate's frame (after its kind and subtype). */
    fun heard(sender: String, b: ByteBuffer) {
        if (b.remaining() !in 5..MAX_BYTES + 4) return
        val id = b.int
        val line = clean(Charsets.UTF_8.decode(b).toString()) ?: return
        mc.execute {
            val name = DungeonUtils.dungeonTeammatesNoSelf.firstOrNull { it.name.equals(sender, ignoreCase = true) }?.name ?: return@execute
            if (!seen.add(id)) return@execute
            if (seen.size > 256) seen.remove(seen.first())
            val now = System.currentTimeMillis()
            val times = heardAt.getOrPut(name) { ArrayDeque() }
            while (times.isNotEmpty() && now - times.first() > FLOOD_MS) times.removeFirst()
            if (times.size >= FLOOD) return@execute
            times += now
            show(name, line)
        }
    }

    /** Plain text in a packet's size; null for nothing, or a chat command (!kick). */
    internal fun clean(text: String): String? {
        var line = CODES.replace(text, "").filterNot { it.isISOControl() || it == '\u2028' || it == '\u2029' }.trim().take(MAX_CHARS)
        while (line.toByteArray().size > MAX_BYTES) line = line.dropLast(1)
        return line.takeIf { it.isNotEmpty() && it[0] != '!' }
    }

    // As Hypixel's own party chat comes, so whatever reads that reads this.
    private fun show(name: String, line: String) =
        mc.schedule { mc.gui.chatListener().handleSystemMessage(Component.literal("§9Party §8> §7$name§f: $line"), false) }
}
