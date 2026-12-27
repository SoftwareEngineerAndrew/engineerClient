package adm.ec.features.player

import adm.ec.events.MessageEvent
import adm.ec.events.MessageSentEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.skyblock.LocationUtils
import adm.ec.skyblock.PartyUtils
import adm.ec.utils.ServerUtils
import adm.ec.utils.handlers.schedule
import adm.ec.utils.noControlCodes
import adm.ec.utils.sendCommand
import adm.ec.utils.toFixed
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * Handles chat emotes and automated Party/Guild/Private/Co-op chat commands.
 */
object ChatCommands : Module(
    name = "ChatCommands",
    category = Category.COMMANDS,
    description = "Expands chat emotes and responds to configurable party, guild, private, and co-op commands.",
) {
    val chatEmotes by BooleanSetting("Chat Emotes", true, desc = "Replace shorthand emote tokens such as :shrug: in outgoing chat messages.")
    val partyCommands by BooleanSetting("Party Commands", true, desc = "Listen for commands in party chat.")
    val guildCommands by BooleanSetting("Guild Commands", false, desc = "Listen for commands in guild chat.")
    val privateCommands by BooleanSetting("Private Commands", false, desc = "Listen for commands in private messages.")
    val coopCommands by BooleanSetting("Co-op Commands", false, desc = "Listen for commands in co-op chat.")
    val delay by NumberSetting("Delay", 250, 0..2000, 50, unit = "ms", desc = "Minimum delay between outgoing command responses.")

    val showSettings by DropdownSetting("Show Settings", false, desc = "Toggle individual chat commands and moderation filters.")
    val warp by BooleanSetting("Warp", true, desc = "Enable !w / !warp command.").withDependency { showSettings }
    val coords by BooleanSetting("Coords", true, desc = "Enable !coords command.").withDependency { showSettings }
    val allinvite by BooleanSetting("Allinvite", true, desc = "Enable !allinv / !allinvite command.").withDependency { showSettings }
    val boop by BooleanSetting("Boop", true, desc = "Enable !boop command.").withDependency { showSettings }
    val kick by BooleanSetting("Kick", false, desc = "Enable !kick command.").withDependency { showSettings }
    val coinflip by BooleanSetting("Coinflip", true, desc = "Enable !cf / !coinflip command.").withDependency { showSettings }
    val eightball by BooleanSetting("Eightball", true, desc = "Enable !8ball command.").withDependency { showSettings }
    val dice by BooleanSetting("Dice", true, desc = "Enable !dice command.").withDependency { showSettings }
    val partyTransfer by BooleanSetting("Party transfer", true, desc = "Enable !pt / !transfer command.").withDependency { showSettings }
    val reinvite by BooleanSetting("Reinvite", false, desc = "Enable !reinv / !reinvite command.").withDependency { showSettings }
    val ping by BooleanSetting("Ping", true, desc = "Enable !ping command.").withDependency { showSettings }
    val tps by BooleanSetting("Tps", true, desc = "Enable !tps command.").withDependency { showSettings }
    val fps by BooleanSetting("FPS", true, desc = "Enable !fps command.").withDependency { showSettings }
    val dt by BooleanSetting("DT", true, desc = "Enable !dt downtime reminder command.").withDependency { showSettings }
    val invite by BooleanSetting("Invite", false, desc = "Enable !inv / !invite command.").withDependency { showSettings }
    val autoConfirm by BooleanSetting("Auto Confirm", false, desc = "Automatically confirm instance/party prompts when supported.").withDependency { showSettings }
    val queueInstanceCmds by BooleanSetting("Queue instance cmds", false, desc = "Enable !f1-!f7, !m1-!m7, and !t1-!t5 queue commands.").withDependency { showSettings }
    val time by BooleanSetting("Time", false, desc = "Enable !time command.").withDependency { showSettings }
    val demote by BooleanSetting("Demote", false, desc = "Enable !demote command.").withDependency { showSettings }
    val promote by BooleanSetting("Promote", false, desc = "Enable !promote command.").withDependency { showSettings }
    val kickOffline by BooleanSetting("Kick Offline", false, desc = "Enable !ko / !kickoffline command.").withDependency { showSettings }
    val location by BooleanSetting("Location", true, desc = "Enable !loc / !location command.").withDependency { showSettings }
    val holding by BooleanSetting("Holding", true, desc = "Enable !holding command.").withDependency { showSettings }
    val partyActionFilter by BooleanSetting("Party Action Filter", true, desc = "Restrict destructive party commands using Filter Names.").withDependency { showSettings }
    val filterNames by StringSetting("Filter Names", "", length = 256, placeholder = "name1,name2", desc = "Comma-separated usernames ignored/blocked by Party Action Filter.")
        .withDependency { showSettings && partyActionFilter }

    private val PARTY_RE = Regex("^Party > (?:\\[[^]]+]\\s+)?([A-Za-z0-9_]+):\\s+(.+)$")
    private val GUILD_RE = Regex("^Guild > (?:\\[[^]]+]\\s+)?([A-Za-z0-9_]+)(?:\\s+\\[[^]]+])?:\\s+(.+)$")
    private val PRIVATE_RE = Regex("^From (?:\\[[^]]+]\\s+)?([A-Za-z0-9_]+):\\s+(.+)$")
    private val COOP_RE = Regex("^Co-op > (?:\\[[^]]+]\\s+)?([A-Za-z0-9_]+):\\s+(.+)$")
    private val INSTANCE_RE = Regex("^[fmtFMT][1-7]$")
    private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss")

    private val EMOTES = mapOf(
        "<3" to "❤",
        ":star:" to "✮",
        ":yes:" to "✔",
        ":no:" to "✖",
        ":java:" to "☕",
        ":arrow:" to "➜",
        ":shrug:" to "¯\\_(ツ)_/¯",
        ":tableflip:" to "(╯°□°）╯︵ ┻━┻",
        ":o/" to "( ﾟ◡ﾟ)/",
        ":totem:" to "☉_☉",
        ":typing:" to "✎...",
        ":maths:" to "√(π+x)=L",
        ":snail:" to "@'-'",
        ":thinking:" to "(0.o?)",
        ":gimme:" to "༼つ ◕_◕ ༽つ",
        ":wizard:" to "('-')⊃━☆ﾟ.*･｡ﾟ",
        ":pvp:" to "⚔",
        ":peace:" to "✌",
        ":oof:" to "OOF",
        ":puffer:" to "<('O')>",
    )

    private val EIGHTBALL_REPLIES = arrayOf(
        "It is certain.",
        "Without a doubt.",
        "Yes, definitely.",
        "Signs point to yes.",
        "Reply hazy, try again.",
        "Ask again later.",
        "Better not tell you now.",
        "Don't count on it.",
        "My reply is no.",
        "Very doubtful.",
    )

    private val INSTANCE_COMMANDS = mapOf(
        "f1" to "joininstance CATACOMBS_FLOOR_ONE",
        "f2" to "joininstance CATACOMBS_FLOOR_TWO",
        "f3" to "joininstance CATACOMBS_FLOOR_THREE",
        "f4" to "joininstance CATACOMBS_FLOOR_FOUR",
        "f5" to "joininstance CATACOMBS_FLOOR_FIVE",
        "f6" to "joininstance CATACOMBS_FLOOR_SIX",
        "f7" to "joininstance CATACOMBS_FLOOR_SEVEN",
        "m1" to "joininstance MASTER_CATACOMBS_FLOOR_ONE",
        "m2" to "joininstance MASTER_CATACOMBS_FLOOR_TWO",
        "m3" to "joininstance MASTER_CATACOMBS_FLOOR_THREE",
        "m4" to "joininstance MASTER_CATACOMBS_FLOOR_FOUR",
        "m5" to "joininstance MASTER_CATACOMBS_FLOOR_FIVE",
        "m6" to "joininstance MASTER_CATACOMBS_FLOOR_SIX",
        "m7" to "joininstance MASTER_CATACOMBS_FLOOR_SEVEN",
        "t1" to "joininstance KUUDRA_NORMAL",
        "t2" to "joininstance KUUDRA_HOT",
        "t3" to "joininstance KUUDRA_BURNING",
        "t4" to "joininstance KUUDRA_FIERY",
        "t5" to "joininstance KUUDRA_INFERNAL",
    )

    private val lastReplyMs = AtomicLong(0L)
    private val reSendingChat = AtomicBoolean(false)
    @Volatile private var downtimeReason: String? = null

    private enum class Channel(val prefix: String) {
        PARTY("pc"),
        GUILD("gc"),
        PRIVATE("r"),
        COOP("cc"),
    }

    init {
        on<MessageEvent.Chat> {
            val clean = text.noControlCodes.trim()
            if (clean.isEmpty()) return@on

            val parsed = parseChannelMessage(clean) ?: return@on
            val (channel, sender, body) = parsed
            if (!body.startsWith("!") && !body.startsWith("?")) return@on

            val parts = body.drop(1).trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (parts.isEmpty()) return@on
            val cmd = parts[0].lowercase()
            val args = parts.drop(1)

            handleCommand(channel, sender, cmd, args)
        }

        on<MessageSentEvent> {
            if (!chatEmotes || message.startsWith("/") || reSendingChat.get()) return@on
            val replaced = replaceEmotes(message)
            if (replaced != message) {
                cancel()
                val conn = mc.connection ?: return@on
                mc.execute {
                    reSendingChat.set(true)
                    try { conn.sendChat(replaced) } finally { reSendingChat.set(false) }
                }
            }
        }
    }

    /** Replaces configured chat emote tokens inside plain chat text. */
    fun replaceEmotes(input: String): String {
        var out = input
        for ((token, glyph) in EMOTES) {
            if (out.contains(token)) out = out.replace(token, glyph)
        }
        return out
    }

    private fun parseChannelMessage(clean: String): Triple<Channel, String, String>? {
        if (partyCommands) {
            PARTY_RE.matchEntire(clean)?.let {
                return Triple(Channel.PARTY, it.groupValues[1], it.groupValues[2])
            }
        }
        if (guildCommands) {
            GUILD_RE.matchEntire(clean)?.let {
                return Triple(Channel.GUILD, it.groupValues[1], it.groupValues[2])
            }
        }
        if (privateCommands) {
            PRIVATE_RE.matchEntire(clean)?.let {
                return Triple(Channel.PRIVATE, it.groupValues[1], it.groupValues[2])
            }
        }
        if (coopCommands) {
            COOP_RE.matchEntire(clean)?.let {
                return Triple(Channel.COOP, it.groupValues[1], it.groupValues[2])
            }
        }
        return null
    }

    private fun isFiltered(name: String): Boolean {
        if (!partyActionFilter || filterNames.isBlank()) return false
        return filterNames.split(',').any { it.trim().equals(name, ignoreCase = true) }
    }

    private fun reply(channel: Channel, message: String) {
        val now = System.currentTimeMillis()
        var waitMs = 0L
        while (true) {
            val prev = lastReplyMs.get()
            waitMs = (delay.toLong() - (now - prev)).coerceAtLeast(0L)
            if (lastReplyMs.compareAndSet(prev, now + waitMs)) break
        }
        val cmd = if (channel == Channel.PRIVATE) "r $message" else "${channel.prefix} $message"
        val ticks = ((waitMs + 49L) / 50L).toInt()
        schedule(ticks) { sendCommand(cmd) }
    }

    private fun runDelayed(command: String) {
        val now = System.currentTimeMillis()
        var waitMs = 0L
        while (true) {
            val prev = lastReplyMs.get()
            waitMs = (delay.toLong().coerceAtLeast(150L) - (now - prev)).coerceAtLeast(0L)
            if (lastReplyMs.compareAndSet(prev, now + waitMs)) break
        }
        val ticks = ((waitMs + 49L) / 50L).toInt().coerceAtLeast(1)
        schedule(ticks) { sendCommand(command) }
    }

    private fun handleCommand(channel: Channel, sender: String, cmd: String, args: List<String>) {
        when (cmd) {
            "w", "warp" -> if (warp && channel == Channel.PARTY && !isFiltered(sender)) {
                runDelayed("p warp")
            }
            "coords", "coord" -> if (coords) {
                val p = mc.player ?: return
                reply(channel, "x: ${p.blockX}, y: ${p.blockY}, z: ${p.blockZ}")
            }
            "allinv", "allinvite" -> if (allinvite && channel == Channel.PARTY && !isFiltered(sender)) {
                runDelayed("p settings allinvite")
            }
            "boop" -> if (boop) {
                val target = args.firstOrNull() ?: sender
                runDelayed("boop $target")
            }
            "kick" -> if (kick && channel == Channel.PARTY && !isFiltered(sender)) {
                val target = args.firstOrNull() ?: return
                if (!isFiltered(target)) runDelayed("p kick $target")
            }
            "cf", "coinflip" -> if (coinflip) {
                reply(channel, if (Random.nextBoolean()) "Heads!" else "Tails!")
            }
            "8ball" -> if (eightball) {
                reply(channel, EIGHTBALL_REPLIES[Random.nextInt(EIGHTBALL_REPLIES.size)])
            }
            "dice" -> if (dice) {
                reply(channel, "Rolled a ${Random.nextInt(1, 7)}!")
            }
            "pt", "transfer" -> if (partyTransfer && channel == Channel.PARTY && !isFiltered(sender)) {
                val target = args.firstOrNull() ?: sender
                if (!isFiltered(target)) runDelayed("p transfer $target")
            }
            "reinv", "reinvite" -> if (reinvite && channel == Channel.PARTY && !isFiltered(sender)) {
                val target = args.firstOrNull() ?: sender
                if (!isFiltered(target)) {
                    val baseTicks = ((delay.toLong() + 49L) / 50L).toInt()
                    runDelayed("p kick $target")
                    schedule(baseTicks + 15) { sendCommand("p invite $target") }
                }
            }
            "ping" -> if (ping) {
                val ms = ServerUtils.currentPing.takeIf { it > 0 } ?: ServerUtils.ping.toInt()
                reply(channel, "Ping: ${ms}ms")
            }
            "tps" -> if (tps) {
                reply(channel, "TPS: ${ServerUtils.averageTps.toFixed(1)}")
            }
            "fps" -> if (fps) {
                reply(channel, "FPS: ${mc.fps}")
            }
            "dt" -> if (dt) {
                val reason = args.joinToString(" ").ifBlank { "unspecified" }
                downtimeReason = "$sender: $reason"
                com.engineerclient.dungeon.DungeonQueue.setDowntime(downtimeReason ?: reason)
                reply(channel, "DT noted by $sender ($reason)")
            }
            "inv", "invite" -> if (invite && !isFiltered(sender)) {
                val target = args.firstOrNull() ?: sender
                if (!isFiltered(target)) runDelayed("p invite $target")
            }
            "time" -> if (time) {
                reply(channel, "Time: ${LocalTime.now().format(TIME_FMT)}")
            }
            "demote" -> if (demote && channel == Channel.PARTY && !isFiltered(sender)) {
                val target = args.firstOrNull() ?: return
                if (!isFiltered(target)) runDelayed("p demote $target")
            }
            "promote" -> if (promote && channel == Channel.PARTY && !isFiltered(sender)) {
                val target = args.firstOrNull() ?: return
                if (!isFiltered(target)) runDelayed("p promote $target")
            }
            "ko", "kickoffline" -> if (kickOffline && channel == Channel.PARTY && !isFiltered(sender)) {
                if (!PartyUtils.isInParty) return
                runDelayed("p kickoffline")
            }
            "loc", "location" -> if (location) {
                reply(channel, "Location: ${LocationUtils.currentArea.displayName}")
            }
            "holding" -> if (holding) {
                val held = mc.player?.mainHandItem
                val itemName = if (held == null || held.isEmpty) "Nothing" else held.hoverName.string.noControlCodes
                reply(channel, "Holding: $itemName")
            }
            else -> {
                if (queueInstanceCmds && (INSTANCE_COMMANDS.containsKey(cmd) || INSTANCE_RE.matches(cmd))) {
                    val targetCmd = INSTANCE_COMMANDS[cmd] ?: return
                    if (!isFiltered(sender)) {
                        runDelayed(targetCmd)
                    }
                }
            }
        }
    }

    /** Returns and clears any recorded downtime request. */
    fun consumeDowntime(): String? = downtimeReason.also { downtimeReason = null }
}
