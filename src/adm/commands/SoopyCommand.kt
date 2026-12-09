package com.adm.commands

import com.github.stivais.commodore.Commodore
import com.github.stivais.commodore.utils.SyntaxException
import com.adm.AdmMod.mc
import com.adm.AdmMod.scope
import com.adm.utils.modMessage
import com.adm.utils.network.WebUtils.fetchString
import com.engineerclient.skyblock.pv.PvChat
import com.engineerclient.skyblock.pv.PvSource
import com.engineerclient.skyblock.pv.Skills
import kotlinx.coroutines.launch

private val commands = sortedSetOf(
    "auctions", "bestiary", "bank", "classaverage", "currdungeon", "dojo", "dungeon", "essence", "faction",
    "guildof", "kuudra", "nucleus", "nw", "overflowskillaverage", "overflowskills", "pet", "rtca", "sblvl",
    "secrets", "skillaverage", "skills"
)

val soopyCommand = Commodore("soopycmd", "spcmd", "spc") {
    literal("help").runs {
        modMessage("§7Worked out here: §f${PvChat.commands.joinToString()}\n§7Asked of Soopy: §f${(commands - PvChat.commands).joinToString()}\n§7/spcmd soopy <command> [player] asks Soopy for any of them.")
    }

    literal("soopy").executable {
        param("command") {
            parser { s: String -> if (s !in commands) throw SyntaxException("Invalid command.") else s }
            suggests { commands }
        }
        runs { command: String, user: String? -> soopy(command, user ?: mc.user.name) }
    }

    executable {
        param("command") {
            parser { s: String -> if (s !in commands) throw SyntaxException("Invalid command.") else s }
            suggests { commands }
        }
        runs { command: String, user: String? ->
            val player = user ?: mc.user.name
            if (command in PvChat.commands) local(command, player) else soopy(command, player)
        }
    }
}

private fun local(command: String, player: String) {
    PvSource.load(player) { r ->
        r.fold({ p ->
            scope.launch {
                val tables = if (command.startsWith("skill")) Skills.tables() else emptyMap()
                mc.execute { modMessage(PvChat.text(command, p.name, p.profiles[0], tables)) }
            }
        }, { modMessage("§c${it.message}") })
    }
}

private fun soopy(command: String, player: String) {
    modMessage("Running command...")
    scope.launch {
        fetchString("https://soopy.dev/api/soopyv2/botcommand?m=$command&u=$player").fold(
            { modMessage(it) },
            { e -> modMessage("Failed to fetch data: ${e.message}") }
        )
    }
}
