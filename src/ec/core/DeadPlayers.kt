package com.engineerclient

import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.core.on
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.noControlCodes
import java.util.concurrent.ConcurrentHashMap

object DeadPlayers {
    private val deadNames = ConcurrentHashMap.newKeySet<String>()
    private var installed = false

    private val DEATH_RE = Regex("""^☠\s+([A-Za-z0-9_]{1,16})\s+.*became a ghost\.?""", RegexOption.IGNORE_CASE)
    private val REVIVE_RE = Regex("""^([A-Za-z0-9_]{1,16})\s+was revived(?: by .*?)?!""", RegexOption.IGNORE_CASE)
    private val REVIVE_ALT_RE = Regex("""revived\s+([A-Za-z0-9_]{1,16})!""", RegexOption.IGNORE_CASE)

    fun install() {
        if (installed) return
        installed = true
        on<LevelEvent.Load> { clear() }
        on<LevelEvent.Unload> { clear() }
        on<MessageEvent.Chat> {
            val clean = text.noControlCodes.trim()
            if (clean.startsWith("☠")) {
                DEATH_RE.find(clean)?.groupValues?.get(1)?.let(::markDead)
            } else if (clean.contains("revived", ignoreCase = true)) {
                (REVIVE_RE.find(clean) ?: REVIVE_ALT_RE.find(clean))?.groupValues?.get(1)?.let(::markAlive)
            }
        }
    }

    @JvmStatic
    fun markDead(name: String) {
        val k = name.trim().lowercase()
        if (k.isNotEmpty()) deadNames.add(k)
    }

    @JvmStatic
    fun markAlive(name: String) {
        val k = name.trim().lowercase()
        if (k.isNotEmpty()) deadNames.remove(k)
    }

    @JvmStatic
    fun isDead(name: String): Boolean {
        val k = name.trim().lowercase()
        if (k.isEmpty()) return false
        if (k in deadNames) return true
        return runCatching {
            DungeonUtils.dungeonTeammates.any { it.name.equals(name, ignoreCase = true) && it.isDead }
        }.getOrDefault(false)
    }

    @JvmStatic
    fun clear() {
        deadNames.clear()
    }
}
