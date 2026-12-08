package com.engineerclient

import com.adm.events.LevelEvent
import com.adm.events.core.*
import com.adm.utils.skyblock.dungeon.*
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket

object DeadPlayers {
    private val DIED = Regex("""^ ☠ (\w{1,16}) (?:.*became a ghost\.|was killed by .*)$""")
    private val REVIVED = Regex("""^ ❣ (\w{1,16}) was revived\b.*""")
    private val SELF_REVIVED = Regex("""^(?:Your .* revived you\b.*| ❣ You were revived\b.*)""")
    private val dead = HashSet<String>()

    fun register() {
        onReceive<ClientboundSystemChatPacket> {
            if (overlay) return@onReceive
            val line = content.string
            if (line.startsWith(" ☠ ") || line.startsWith(" ❣ ") || line.startsWith("Your ")) EngineerClient.mc.execute { onChat(line) }
        }
        on<LevelEvent.Load> { dead.clear() }
        EventBus.subscribe(this)
    }

    private fun onChat(line: String) {
        val me = EngineerClient.mc.player?.gameProfile?.name()?.lowercase()
        fun who(m: MatchResult) = (if (m.groupValues[1] == "You") me else m.groupValues[1].lowercase())
        DIED.find(line)?.let { who(it)?.let(dead::add); return }
        REVIVED.find(line)?.let { who(it)?.let(dead::remove); return }
        if (SELF_REVIVED.matches(line)) me?.let(dead::remove)
    }

    @JvmStatic fun isDead(name: String): Boolean =
        name.lowercase() in dead || DungeonUtils.dungeonTeammates.any { it.isDead && it.name.equals(name, ignoreCase = true) }
    fun isDead(p: DungeonPlayer): Boolean = p.isDead || p.name.lowercase() in dead
}
