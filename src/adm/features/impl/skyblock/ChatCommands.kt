package com.adm.features.impl.skyblock

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.on
import com.adm.features.Module
import com.adm.utils.*
import com.adm.utils.handlers.schedule
import com.adm.utils.skyblock.*
import com.engineerclient.dungeon.DungeonQueue
import com.engineerclient.party.PartyChat
import net.minecraft.network.chat.*
import net.minecraft.sounds.SoundEvents
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

object ChatCommands : Module(name = "Chat Commands", description = "Adds various chat commands (boop, kick, coinFlip, 8ball, etc..).") {
    private val chatEmotes by BooleanSetting("Chat Emotes", false, desc = "Replaces chat emotes with their corresponding emojis.")
    private val partyChatCommands by BooleanSetting("Party Commands", true, "Enables party chat commands.")
    private val guildChatCommands by BooleanSetting("Guild Commands", false, "Enables guild chat commands.")
    private val privateChatCommands by BooleanSetting("Private Commands", true, "Enables private chat commands.")
    private val coopChatCommands by BooleanSetting("Co-op Commands", true, "Enables co-op chat commands.")
    private val delay by NumberSetting("Delay", 6, 0..20, 1, "Delay before executing the command. If your getting 'Woah slow down' messages, try increasing this.")
    private val showSettings by DropdownSetting("Show Settings", desc = "Toggles which chat commands are enabled.")
    private val partyWarp by BooleanSetting("Warp", true, desc = "Executes the /party warp command.").withDependency { showSettings }; private val coords by BooleanSetting("Coords (coords)", true, desc = "Sends your current coordinates.").withDependency { showSettings }
    private val partyAllInvite by BooleanSetting("Allinvite", true, desc = "Executes the /party settings allinvite command.").withDependency { showSettings }; private val boop by BooleanSetting("Boop", true, desc = "Executes the /boop command.").withDependency { showSettings }
    private val kick by BooleanSetting("Kick", true, desc = "Executes the /p kick command.").withDependency { showSettings }; private val coinFlip by BooleanSetting("Coinflip (cf)", true, desc = "Sends the result of a coinflip.").withDependency { showSettings }
    private val eightBall by BooleanSetting("Eightball", true, desc = "Sends a random 8ball response.").withDependency { showSettings }; private val dice by BooleanSetting("Dice", true, desc = "Rolls a dice.").withDependency { showSettings }
    private val partyTransfer by BooleanSetting("Party transfer (pt)", false, desc = "Executes the /party transfer command.").withDependency { showSettings }; private val reinvite by BooleanSetting("Reinvite", false, desc = "Reinvites the player who sent it a few seconds later.").withDependency { showSettings }
    private val ping by BooleanSetting("Ping", true, desc = "Sends your current Ping.").withDependency { showSettings }; private val tps by BooleanSetting("Tps", true, desc = "Sends your server's current TPS.").withDependency { showSettings }
    private val fps by BooleanSetting("FPS", true, desc = "Sends your current FPS.").withDependency { showSettings }; private val dt by BooleanSetting("DT", true, desc = "Sets a reminder for the end of the run.").withDependency { showSettings }
    private val invite by BooleanSetting("Invite", true, desc = "Invites the player to your party.").withDependency { showSettings }; private val autoConfirm by BooleanSetting("Auto Confirm", false, desc = "Removes the need to confirm a party invite with the !invite command.").withDependency { showSettings && invite }
    private val queInstance by BooleanSetting("Queue instance cmds", true, desc = "Queue dungeons commands.").withDependency { showSettings }; private val time by BooleanSetting("Time", false, desc = "Sends the current time.").withDependency { showSettings }
    private val partyDemote by BooleanSetting("Demote", false, desc = "Executes the /party demote command.").withDependency { showSettings }; private val partyPromote by BooleanSetting("Promote", false, desc = "Executes the /party promote command.").withDependency { showSettings }
    private val kickOffline by BooleanSetting("Kick Offline", desc = "Allows you to kick offline players.").withDependency { showSettings && kick }; private val location by BooleanSetting("Location", true, desc = "Sends your current location.").withDependency { showSettings }
    private val holding by BooleanSetting("Holding", true, desc = "Sends the item you are holding.").withDependency { showSettings }
    private val playerFilter by SelectorSetting("Party Action Filter", PlayerFilter.OFF, desc = "Who may run warp, transfer, kick, invite and other party actions.")
    private val filterNames by StringSetting("Filter Names", "", 256, desc = "Names for the filter, separated by commas or spaces.", placeholder = "name1, name2").withDependency { playerFilter != PlayerFilter.OFF }
    private enum class PlayerFilter { OFF, BLACKLIST, WHITELIST }
    private enum class ChatChannel { PARTY, GUILD, PRIVATE, COOP }

    private val partyActions = setOf("warp", "w", "allinvite", "allinv", "pt", "ptme", "transfer", "promote", "demote", "kick", "k", "kickoffline", "ko", "reinv", "reinvite", "invite", "inv", "f1", "f2", "f3", "f4", "f5", "f6", "f7", "m1", "m2", "m3", "m4", "m5", "m6", "m7", "t1", "t2", "t3", "t4", "t5")
    private val messageRegex = Regex("^(?:Party > (\\[[^]]*?])? ?(\\w{1,16})(?: [ቾ⚒])?: ?(.+)$|Guild > (\\[[^]]*?])? ?(\\w{1,16})(?: \\[([^]]*?)])?: ?(.+)$|From (\\[[^]]*?])? ?(\\w{1,16}): ?(.+)$|Co-op > (\\[[^]]*?])? ?(\\w{1,16})(?: [ቾ⚒])?: ?(.+)$)")
    private val endRunRegex = Regex(" {29}> EXTRA STATS <|^\\[NPC] Elle: Good job everyone. A hard fought battle come to an end. Let's get out of here before we run into any more trouble!$")
    private val timeFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z")
    private val emoteCmds = arrayOf("/pc", "/ac", "/gc", "/cc", "/msg", "/w", "/r")
    private val dtReason = mutableListOf<Pair<String, String>>()

    init {
        on<LevelEvent.Load> { dtReason.clear() }
        on<MessageEvent.Chat> {
            if ((message.contains("> EXTRA STATS <") || message.startsWith("[NPC] Elle: ")) && endRunRegex.matches(message) && dt && dtReason.isNotEmpty()) schedule(30) {
                dtReason.find { it.first == mc.player?.name?.string }?.let { PartyChat.say("Downtime needed: ${it.second}") }
                modMessage("DT Reasons: ${dtReason.groupBy({ it.second }, { it.first }).entries.joinToString(", ") { (r, n) -> "${n.joinToString(", ")}: $r" }}")
                alert("§cPlayers need DT"); dtReason.clear()
            }
            if (!message.startsWith("Party > ") && !message.startsWith("Guild > ") && !message.startsWith("From ") && !message.startsWith("Co-op > ")) return@on
            val res = messageRegex.find(message) ?: return@on
            val ch = when (res.value.substringBefore(' ')) {
                "From" -> if (privateChatCommands) ChatChannel.PRIVATE else return@on; "Party" -> if (partyChatCommands) ChatChannel.PARTY else return@on
                "Guild" -> if (guildChatCommands) ChatChannel.GUILD else return@on; "Co-op" -> if (coopChatCommands) ChatChannel.COOP else return@on; else -> return@on
            }
            val ign = res.groups[2]?.value ?: res.groups[5]?.value ?: res.groups[9]?.value ?: res.groups[12]?.value ?: return@on
            val msg = res.groups[3]?.value ?: res.groups[7]?.value ?: res.groups[10]?.value ?: res.groups[13]?.value ?: return@on
            if (msg.startsWith("!")) schedule(delay) { handleChatCommands(msg, ign, ch) }
        }
        on<MessageSentEvent> {
            if (!chatEmotes || (message.startsWith("/") && emoteCmds.none { message.startsWith(it) })) return@on
            var replaced = false; val words = message.split(" ").toMutableList()
            for (i in words.indices) replacements[words[i]]?.let { replaced = true; words[i] = it }
            if (replaced) { cancel(); sendChatMessage(words.joinToString(" ")) }
        }
    }

    private fun mayRunPartyAction(name: String): Boolean {
        if (playerFilter == PlayerFilter.OFF) return true
        val listed = filterNames.split(',', ' ').any { it.isNotBlank() && it.trim().equals(name, true) }
        return if (playerFilter == PlayerFilter.WHITELIST) listed else !listed
    }

    private fun handleChatCommands(message: String, name: String, ch: ChatChannel) {
        val words = message.drop(1).split(" ").map { it.lowercase() }; val cmd = words[0]; val arg = words.getOrNull(1)?.takeIf { it.length <= 16 }
        if (cmd in partyActions && !mayRunPartyAction(name)) return
        val leader = ch == ChatChannel.PARTY && PartyUtils.isLeader()
        fun target() = arg?.let { p -> PartyUtils.members.find { it.startsWith(p, true) } ?: p } ?: name
        when (cmd) {
            "help", "h" -> {
                val base = listOfNotNull("coords".takeIf { coords }, "boop".takeIf { boop }, "cf".takeIf { coinFlip }, "8ball".takeIf { eightBall }, "dice".takeIf { dice }, "tps".takeIf { tps }, "time".takeIf { time }, if (ch != ChatChannel.PARTY && ping) "ping" else null)
                val extra = when (ch) {
                    ChatChannel.PARTY -> listOfNotNull("kick".takeIf { kick }, "warp".takeIf { partyWarp }, "allinvite".takeIf { partyAllInvite }, "pt".takeIf { partyTransfer }, "m?".takeIf { queInstance }, "f?".takeIf { queInstance }, "t?".takeIf { queInstance }, "demote".takeIf { partyDemote }, "promote".takeIf { partyPromote }, "reinvite".takeIf { reinvite }, "kickoffline".takeIf { kickOffline })
                    ChatChannel.PRIVATE -> listOfNotNull("invite".takeIf { invite }, "reinvite".takeIf { reinvite }); else -> emptyList()
                }
                channelMessage("Commands: ${(base + extra).joinToString(", ")}", name, ch)
            }
            "coords", "co" -> if (coords) channelMessage(getPositionString(), name, ch)
            "boop" -> if (boop) arg?.let { sendCommand("boop $it") }
            "cf" -> if (coinFlip) channelMessage(if (Math.random() < 0.5) "heads" else "tails", name, ch)
            "8ball" -> if (eightBall) channelMessage(responses.random(), name, ch)
            "dice" -> if (dice) channelMessage((1..6).random(), name, ch)
            "ping" -> if (ping) channelMessage("Current Ping: ${ServerUtils.currentPing}ms", name, ch)
            "tps" -> if (tps) channelMessage(ServerUtils.getTpsString(), name, ch)
            "fps" -> if (fps) channelMessage("Current FPS: ${mc.fps}", name, ch)
            "time" -> if (time) channelMessage("Current Time: ${ZonedDateTime.now().format(timeFmt)}", name, ch)
            "location" -> if (location) channelMessage("Current Location: ${LocationUtils.currentArea.displayName}", name, ch)
            "holding" -> if (holding) channelMessage("Holding: ${mc.player?.mainHandItem?.hoverName?.string?.noControlCodes ?: "Nothing :("}", name, ch)
            "warp", "w" -> if (leader && partyWarp) sendCommand("party warp")
            "allinvite", "allinv" -> if (leader && partyAllInvite) sendCommand("party settings allinvite")
            "pt", "ptme", "transfer" -> if (leader && partyTransfer) sendCommand("party transfer ${target()}")
            "promote" -> if (leader && partyPromote) sendCommand("party promote ${target()}")
            "demote" -> if (leader && partyDemote) sendCommand("party demote ${target()}")
            "kick", "k" -> if (leader && kick) sendCommand("p kick ${target()}")
            "kickoffline", "ko" -> if (leader && kickOffline) sendCommand("p kickoffline")
            "f1", "f2", "f3", "f4", "f5", "f6", "f7", "m1", "m2", "m3", "m4", "m5", "m6", "m7", "t1", "t2", "t3", "t4", "t5" -> if (queInstance && leader) {
                modMessage("§8Entering -> §e${cmd.capitalizeFirst()}")
                sendCommand("joininstance " + if (cmd[0] == 't') "kuudra_" + arrayOf("normal", "hot", "burning", "fiery", "infernal")[cmd[1] - '1']
                    else "${if (cmd[0] == 'm') "master_" else ""}catacombs_floor_${arrayOf("one", "two", "three", "four", "five", "six", "seven")[cmd[1] - '1']}")
            }
            "downtime", "dt" -> if (dt && ch == ChatChannel.PARTY) {
                if (dtReason.any { it.first == name }) return modMessage("§6$name §calready has a reminder!")
                modMessage("§aReminder set for the end of the run! §7(disabled auto requeue for this run)")
                dtReason.add(name to words.drop(1).joinToString(" ").ifBlank { "No reason given" }); DungeonQueue.disableRequeue = true
            }
            "undowntime", "undt" -> if (dt && ch == ChatChannel.PARTY) {
                if (dtReason.none { it.first == name }) return modMessage("§6$name §chas no reminder set!")
                modMessage("§aReminder removed!"); dtReason.removeIf { it.first == name }; if (dtReason.isEmpty()) DungeonQueue.disableRequeue = false
            }
            "reinv", "reinvite" -> if (reinvite && (ch == ChatChannel.PARTY || ch == ChatChannel.PRIVATE && PartyUtils.isLeader())) {
                modMessage("§aReinviting §6$name §ain 5 seconds..."); schedule(100) { sendCommand("p invite $name") }
            }
            "invite", "inv" -> if (invite && ch == ChatChannel.PRIVATE) {
                if (autoConfirm) return sendCommand("p invite $name")
                modMessage(Component.literal("§aClick on this message to invite $name to your party!").withStyle {
                    it.withClickEvent(ClickEvent.RunCommand("/party invite $name")).withHoverEvent(HoverEvent.ShowText(Component.literal("§6Click to invite $name to your party.")))
                }); playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value())
            }
        }
    }

    private fun channelMessage(msg: Any, name: String, ch: ChatChannel) = when (ch) {
        ChatChannel.GUILD -> sendCommand("gc $msg"); ChatChannel.PARTY -> PartyChat.say(msg.toString()); ChatChannel.PRIVATE -> sendCommand("msg $name $msg"); ChatChannel.COOP -> sendCommand("cc $msg")
    }
    private val responses = arrayOf("It is certain", "It is decidedly so", "Without a doubt", "Yes definitely", "You may rely on it", "As I see it, yes", "Most likely", "Outlook good", "Yes", "Signs point to yes", "Reply hazy try again", "Ask again later", "Better not tell you now", "Cannot predict now", "Concentrate and ask again", "Don't count on it", "My reply is no", "My sources say no", "Outlook not so good", "Very doubtful")
    private val replacements = mapOf("<3" to "❤", "o/" to "( ﾟ◡ﾟ)/", ":star:" to "✮", ":yes:" to "✔", ":no:" to "✖", ":java:" to "☕", ":arrow:" to "➜", ":shrug:" to "¯\\_(\u30c4)_/¯", ":tableflip:" to "(╯°□°）╯︵ ┻━┻", ":totem:" to "☉_☉", ":typing:" to "✎...", ":maths:" to "√(π+x)=L", ":snail:" to "@'-'", "ez" to "ｅｚ", ":thinking:" to "(0.o?)", ":gimme:" to "༼つ◕_◕༽つ", ":wizard:" to "('-')⊃━☆ﾟ.*･｡ﾟ", ":pvp:" to "⚔", ":peace:" to "✌", ":puffer:" to "<('O')>", "h/" to "ヽ(^◇^*)/", ":sloth:" to "(・⊝・)", ":dog:" to "(ᵔᴥᵔ)", ":dj:" to "ヽ(⌐■_■)ノ♬", ":yey:" to "ヽ (◕◡◕) ﾉ", ":snow:" to "☃", ":dab:" to "<o/", ":cat:" to "= ＾● ⋏ ●＾ =", ":cute:" to "(✿◠‿◠)", ":skull:" to "☠", ":bum:" to "♿")
}
