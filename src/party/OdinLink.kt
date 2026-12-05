package com.engineerclient.party

import com.engineerclient.EngineerClient
import com.engineerclient.pov.PoseShare
import com.engineerclient.tpmaze.TeamTpMaze
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.adm.features.impl.boss.MelodyMessage
import com.adm.features.impl.dungeon.map.DungeonMap
import com.adm.utils.network.WebSocketConnection
import com.adm.utils.skyblock.dungeon.DungeonUtils
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

// Sent over ADM's party link first, straight to teammates over TURN; Odin's socket still carries them to anyone the
// link didn't reach, and the handlers take repeats fine.
object OdinLink {
    private const val KIND = 14
    // TURN packets are 300 bytes; less its 16 of header and tag, the reliable seq and kind, and the channel.
    private const val MAX_JSON = 280

    // Index = wire channel.
    private class Channel(val socket: WebSocketConnection, val nameField: String, val also: List<WebSocketConnection> = emptyList())

    private val channels: List<Channel> by lazy {
        listOf(
            Channel(MelodyMessage.melodyWebSocket, "username"),
            Channel(DungeonMap.syncSocket, "playerName"),
            Channel(TeamTpMaze.socket, "from"),
        )
    }

    fun install() {
        channels.forEachIndexed { i, c -> c.socket.bridge = { send(i, it) } }
        PoseShare.onExtra(KIND) { sender, b -> EngineerClient.safely("odin link") { heard(sender, b) } }
    }

    // True when every teammate is linked: then the socket only carries it to whoever didn't ack.
    private fun send(channel: Int, json: String): Boolean {
        val body = json.toByteArray(StandardCharsets.UTF_8)
        if (body.size > MAX_JSON || PoseShare.linkedCount == 0) return false
        val mates = DungeonUtils.dungeonTeammatesNoSelf.map { it.name.lowercase() }
        if (mates.isEmpty()) return false
        val all = PoseShare.linkedNames.containsAll(mates)
        val socket = channels[channel].socket
        PoseShare.shareReliable(byteArrayOf(KIND.toByte(), channel.toByte()) + body) { got -> if (all && !got.containsAll(mates)) socket.sendSocket(json) }
        return all
    }

    private fun heard(sender: String, b: ByteBuffer) {
        if (b.remaining() < 2) return
        val channel = channels.getOrNull(b.get().toInt() and 255) ?: return
        val json = StandardCharsets.UTF_8.decode(b).toString()
        // A teammate may only speak for themselves.
        val name = runCatching { field(json, channel.nameField) }.getOrNull() ?: return
        if (!name.equals(sender, ignoreCase = true)) return
        EngineerClient.mc.execute {
            channel.socket.receive(json)
            for (s in channel.also) s.receive(json)
        }
    }

    // Read without building the tree; null if the key comes twice (the handlers keep the last).
    private fun field(json: String, name: String): String? {
        val r = JsonReader(StringReader(json))
        r.beginObject()
        var found: String? = null
        var seen = false
        while (r.hasNext()) {
            if (r.nextName() != name) { r.skipValue(); continue }
            if (seen) return null
            seen = true
            if (r.peek() == JsonToken.STRING) found = r.nextString() else r.skipValue()
        }
        return found
    }
}
