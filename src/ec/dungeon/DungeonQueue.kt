package com.engineerclient.dungeon

import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.party.PartyChat
import com.engineerclient.EngineerClient
import com.mojang.blaze3d.platform.InputConstants
import com.mojang.brigadier.arguments.StringArgumentType
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.KeybindSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.PartyEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.listen
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.features.ModuleManager
import adm.ec.skyblock.DungeonScan
import adm.ec.utils.Colors
import adm.ec.utils.handlers.schedule
import adm.ec.utils.noControlCodes
import adm.ec.utils.sendCommand
import adm.ec.skyblock.PartyUtils
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.Floor
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal

object DungeonQueue : Module(
    name = "Dungeon Queue",
    category = Category.DUNGEON,
    description = "Requeuing, warp cooldowns and the kicked timer.",
    toggled = true,
) {
    private val warpCooldownHud by HUD("Warp Cooldown", "Time left until you can warp again.", true, 420, 70, 1f) { example ->
        val left = if (example) 2140L else endTime - System.currentTimeMillis()
        if (left <= 0) return@HUD 0 to 0
        val line = cooldownLine.at((left + 50) / 100)
        text(mc.font, line.text, 0, 0, Colors.WHITE.rgba, true)
        line.size
    }.withStateHash {
        val left = if (endTime == 0L) 0L else endTime - EngineerHudCache.wallMillis()
        if (left <= 0) 0L else (left + 50) / 100 + 1
    }
    private val kickedHud by HUD("Kicked Timer", "Time since the kick, for a minute.", false, 10, 10, 1f) { example ->
        val elapsed = if (example) 12340L else System.currentTimeMillis() - kickedAt
        if (!example && (kickedAt == 0L || elapsed > 60_000)) return@HUD 0 to 0
        val line = kickedLine.at((elapsed + 5) / 10)
        text(mc.font, line.text, 0, 0, -1)
        line.size
    }.withStateHash { EngineerHudCache.countWhile(kickedAt != 0L && EngineerHudCache.wallMillis() - kickedAt <= 60_000) { 0L } }
    private val warpCooldownPrefix by BooleanSetting("Warp Cooldown Prefix", true, desc = "\"Warp Cooldown:\" in front of its time.")
    private val kickedPrefix by BooleanSetting("Kicked Timer Prefix", true, desc = "\"Time kicked:\" in front of its time.")
    private val announceKick by BooleanSetting("Announce Kick", false, desc = "Announce when you get kicked from skyblock.")

    private val autoRequeue by BooleanSetting("Auto Requeue", false, desc = "Automatically starts a new dungeon at the end of a dungeon.")
    private val requeueDelay by NumberSetting("Requeue Delay", 2, 0..30, 1, desc = "The delay in seconds before requeuing, skipped on alpha.", unit = "s").withDependency { autoRequeue }
    private val disablePartyLeave by BooleanSetting("Disable on leave/kick", true, desc = "Disables the requeue on party leave message.").withDependency { autoRequeue }
    private val requeueMinParty by NumberSetting("Requeue Min Party Size", 1, 1..5, 1, desc = "Skips the requeue when the party is smaller.").withDependency { autoRequeue }

    private val soloClear by BooleanSetting("Solo Clear Queue", false, desc = "Requeues a solo F7 or M7 run that isn't worth finishing.")
    private val autoSend by BooleanSetting("Auto Send", true, desc = "Sends /joininstance when a trigger fires; off only alerts.").withDependency { soloClear }
    private val requeueKey by KeybindSetting("Requeue Key", InputConstants.UNKNOWN, "Sends /joininstance for this floor.").onPress { manualRequeue() }
    private val fivePuzzles by BooleanSetting("Five Puzzle Trigger", true, desc = "Fires on a 5 puzzle map.").withDependency { soloClear }
    private val mapCycler by BooleanSetting("Map Cycler", false, desc = "At 19.5s, fires on too many secrets or a blacklisted room.").withDependency { soloClear }
    private val max2 by NumberSetting("2 Puzzle Max Secrets", 0, 0..120, 1, desc = "Most total secrets on a 2 puzzle map, 0 for no limit.").withDependency { soloClear && mapCycler }
    private val max3 by NumberSetting("3 Puzzle Max Secrets", 0, 0..120, 1, desc = "Most total secrets on a 3 puzzle map, 0 for no limit.").withDependency { soloClear && mapCycler }
    private val max4 by NumberSetting("4 Puzzle Max Secrets", 0, 0..120, 1, desc = "Most total secrets on a 4 puzzle map, 0 for no limit.").withDependency { soloClear && mapCycler }
    private val max5 by NumberSetting("5 Puzzle Max Secrets", 0, 0..120, 1, desc = "Most total secrets on a 5 puzzle map, 0 for no limit.").withDependency { soloClear && mapCycler }
    private val blacklist by StringSetting("Room Blacklist", "", 256, desc = "Room names, comma separated.", placeholder = "").withDependency { soloClear && mapCycler }
    private val blacklistMin by NumberSetting("Blacklist Min Secrets", 0, 0..120, 1, desc = "Ignore the blacklist on maps with fewer secrets, 0 to always use it.").withDependency { soloClear && mapCycler }
    private val pbTrigger by BooleanSetting("PB Trigger", false, desc = "Fires when the run time passes your PB.").withDependency { soloClear }
    private var pbF7 by StringSetting("F7 PB Time", "", 8, desc = "m:ss, or /scq pb.", placeholder = "5:00").withDependency { soloClear && pbTrigger }
    private var pbM7 by StringSetting("M7 PB Time", "", 8, desc = "m:ss, or /scq pb.", placeholder = "5:00").withDependency { soloClear && pbTrigger }
    private val maxRetries by NumberSetting("Max Retries", 3, 0..10, 1, desc = "Resends after a cooldown reply.").withDependency { soloClear }
    private val retryDelay by NumberSetting("Retry Delay", 2, 1..15, 1, desc = "Wait before a resend.", unit = "s").withDependency { soloClear }
    private val chatMessages by BooleanSetting("Chat Messages", true, desc = "A chat line for each trigger and send.").withDependency { soloClear }
    private val sound = SoundOption(this, "block.note_block.pling")

    private const val MORT = "[NPC] Mort: Here, I found this map when I first entered the dungeon."
    private val TIME_PART = Regex("""(\d+)([hms])""")
    private val SECONDS = Regex("""(\d{1,3})\s*s(?:ec|econds?)?\b""")
    private val PB_TIME = Regex("""^\s*(\d{1,2}):([0-5]\d)\s*$""")
    private val QUEUED = Regex("^You are already queued(?: for (?:this|that) instance)?[.!]?$")
    private val COOLDOWNS = listOf(
        Regex("^Command Failed: This command is on cooldown! Try again in about a second!$"),
        Regex("^(?:You (?:must|need to|have to) wait|Please wait) .*\\b(?:instance|queue|dungeon|join)\\w*\\b.*[.!]$"),
        Regex("^You (?:can't|cannot) (?:join|queue|start) .*\\b(?:instance|dungeon)\\b.*(?:so soon|again|cooldown).*[.!]$"),
    )

    private val timeoutExeceptionRegex = Regex("^Exception Connecting:ReadTimeoutException : null$")
    private const val KICKED_INSTANCE = "You are no longer allowed to access this instance!"
    private const val KICKED_JOINING = "You were kicked while joining that server!"
    private const val EXTRA_STATS_MARKER = "> EXTRA STATS <"
    private val instanceRegex = Regex("(?:\\[[^]]+] )?\\w+ entered (?:MM )?\\w+ Catacombs, (?:Floor \\w+|Entrance)!")
    private val warpRegex = Regex("^Sending to server .+")

    private val cooldownLine = TimerLine("§bWarp Cooldown: §f", 10) { warpCooldownPrefix }
    private val kickedLine = TimerLine("§5Time kicked: §f", 100) { kickedPrefix }

    private class TimerLine(private val prefix: String, private val scale: Int, private val shown: () -> Boolean) {
        private var units = Long.MIN_VALUE
        private var prefixed = true
        var text = ""
        var size = 0 to 9

        fun at(value: Long): TimerLine {
            val withPrefix = adm.ec.features.impl.render.ClickGUIModule.timerPrefixes && shown()
            if (value == units && withPrefix == prefixed) return this
            units = value
            prefixed = withPrefix
            val fraction = (value % scale).toString()
            text = buildString {
                if (withPrefix) append(prefix)
                append(value / scale).append('.')
                repeat(scale.toString().length - 1 - fraction.length) { append('0') }
                append(fraction).append('s')
            }
            size = mc.font.width(text) to 9
            return this
        }
    }

    var disableRequeue = false
    @Volatile var downtimeReason: String = ""
        private set

    fun setDowntime(reason: String = "") {
        disableRequeue = true
        downtimeReason = reason.trim()
        val msg = if (downtimeReason.isNotEmpty()) "§eAuto-requeue paused (§f$downtimeReason§e)." else "§eAuto-requeue paused."
        EngineerClient.msg(msg)
    }

    fun clearDowntime() {
        disableRequeue = false
        downtimeReason = ""
        EngineerClient.msg("§aAuto-requeue resumed.")
    }
    private var endTime = 0L
    private var kickedAt = 0L

    private var fired = false
    private var mapChecked = false
    private var startedAt = 0L
    private var command: String? = null
    private var attempts = 0
    private var retryAt = 0L

    init {
        on<LevelEvent.Load> { reset(); disableRequeue = false }

        on<PartyEvent.Leave> {
            if (autoRequeue && disablePartyLeave) disableRequeue = true
        }

        on<MessageEvent.Chat> {
            val clean = text.noControlCodes
            val kicked = clean == KICKED_JOINING || clean == KICKED_INSTANCE
            if (kicked && System.currentTimeMillis() - kickedAt > 60_000) kickedAt = System.currentTimeMillis()
            // entering a run restarts 30 s, even inside a warp's 4 s
            if (clean.contains(" Catacombs, ") && instanceRegex.containsMatchIn(clean)) endTime = System.currentTimeMillis() + 30_000L
            else if (endTime <= System.currentTimeMillis() && clean.startsWith("Sending to server ") && warpRegex.containsMatchIn(clean)) endTime = System.currentTimeMillis() + 4_000L
            when {
                announceKick && (kicked || clean.matches(timeoutExeceptionRegex)) -> if (PartyUtils.isInParty) PartyChat.say("I was kicked!")
                autoRequeue && clean.trim() == EXTRA_STATS_MARKER -> {
                    if (!disableRequeue.also { disableRequeue = false; downtimeReason = "" }) {
                        if (onAlpha()) { if (canRequeue()) sendCommand("instancerequeue") }
                        else schedule(requeueDelay * 20) {
                            if (!disableRequeue && canRequeue()) sendCommand("instancerequeue")
                        }
                    }
                }
            }
            if (!soloClear) return@on
            if (clean.trim() == MORT) startedAt = System.currentTimeMillis()
            else if (command != null) onReply(clean)
        }

        SoloClearTicks.listen({ enabled && soloClear }) { on<TickEvent.End> {
            retry()
            if (fired || !soloSeven() || DungeonUtils.inBoss) return@on
            if (fivePuzzles && puzzles() >= 5) return@on trigger("5 Puzzles")
            val cycle = mapCycler && !mapChecked
            if (!cycle && !pbTrigger) return@on
            val t = elapsed() ?: return@on
            if (cycle && t >= 19.5) {
                mapChecked = true
                checkMap()?.let { return@on trigger(it) }
            }
            if (pbTrigger) {
                val pb = pbSeconds(if (DungeonUtils.floor == Floor.M7) pbM7 else pbF7)
                if (pb >= 0 && t > pb) trigger("PB Pace Lost")
            }
        } }

        ClientCommandRegistrationCallback.EVENT.register { d, _ ->
            d.register(literal("scq").then(literal("pb").then(argument("time", StringArgumentType.word()).executes { c ->
                setPb(StringArgumentType.getString(c, "time")); 1
            })))
        }
    }

    private object SoloClearTicks

    private fun reset() {
        fired = false; mapChecked = false; startedAt = 0L
        command = null; attempts = 0; retryAt = 0L
    }

    private fun soloSeven() = DungeonUtils.inDungeons && DungeonUtils.dungeonTeammates.size == 1 &&
        (DungeonUtils.floor == Floor.F7 || DungeonUtils.floor == Floor.M7)

    private val floorWords = arrayOf("one", "two", "three", "four", "five", "six", "seven")

    private fun joinCommand(): String? {
        val floor = DungeonUtils.floor ?: return null
        if (floor == Floor.E) return "joininstance catacombs_entrance"
        return "joininstance ${if (floor.isMM) "master_" else ""}catacombs_floor_${floorWords[floor.floorNumber - 1]}"
    }

    private fun puzzles() = maxOf(DungeonUtils.puzzleCount, DungeonUtils.puzzles.size)

    private var tabTime = ""
    private var tabSeconds = 0

    private var pbInput = ""
    private var pbParsed = -1

    private fun pbSeconds(input: String): Int {
        if (input != pbInput) {
            pbInput = input
            pbParsed = parse(input) ?: -1
        }
        return pbParsed
    }

    private fun elapsed(): Double? {
        val time = DungeonUtils.dungeonTime
        if (time != tabTime) {
            tabTime = time
            tabSeconds = TIME_PART.findAll(time).sumOf { m ->
                m.groupValues[1].toInt() * when (m.groupValues[2]) { "h" -> 3600; "m" -> 60; else -> 1 }
            }
        }
        val tab = tabSeconds
        val own = if (startedAt > 0) (System.currentTimeMillis() - startedAt) / 1000.0 else 0.0
        return maxOf(tab.toDouble(), own).takeIf { it > 0 }
    }

    private fun totalSecrets(): Int =
        DungeonUtils.totalSecrets.takeIf { it > 0 } ?: DungeonScan.rooms.sumOf { it.data?.maxSecrets ?: 0 }

    private fun checkMap(): String? {
        val total = totalSecrets()
        val limit = when (puzzles()) { 2 -> max2; 3 -> max3; 4 -> max4; 5 -> max5; else -> 0 }
        if (limit > 0 && total > limit) return "Too Many Secrets ($total)"
        if (blacklistMin > 0 && total < blacklistMin) return null
        val names = blacklist.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        if (names.isEmpty()) return null
        val hit = DungeonScan.rooms.firstNotNullOfOrNull { r -> r.data?.name?.takeIf { it.lowercase() in names } }
        return hit?.let { "Blacklisted Room: $it" }
    }

    private fun trigger(reason: String) {
        fired = true
        showTitle("&c$reason", 2.0)
        sound.play()
        if (!autoSend) { say("§c$reason"); return }
        val cmd = joinCommand() ?: return
        say("§c$reason§7, sending /$cmd")
        command = cmd; attempts = 1; retryAt = 0L
        sendCommand(cmd)
    }

    // Unknown leader (joined before launch) still requeues.
    private fun canRequeue(): Boolean {
        if (!PartyUtils.isInParty) return requeueMinParty <= 1
        if (PartyUtils.partyLeader != null && !PartyUtils.isLeader(mc.user.name)) return false
        val size = maxOf(PartyUtils.memberCount, if (DungeonUtils.inDungeons) DungeonUtils.dungeonTeammates.size else 0)
        return size >= requeueMinParty
    }

    // alpha.hypixel.net: no requeue cooldown
    private fun onAlpha(): Boolean {
        if (mc.hasSingleplayerServer()) return false
        val host = mc.currentServer?.ip?.trim()?.lowercase()?.substringBefore(':')?.trimEnd('.') ?: return false
        return host == "alpha.hypixel.net" || host.endsWith(".alpha.hypixel.net")
    }

    private fun manualRequeue() {
        if (!DungeonUtils.inDungeons) return
        val cmd = joinCommand() ?: return
        say("§7Sending /$cmd")
        sendCommand(cmd)
    }

    private fun onReply(msg: String) {
        if (command == null) return
        // player lines contain "name: "; Hypixel replies never do
        if (msg.contains(": ") && !msg.startsWith("Command Failed: ")) return
        if (QUEUED.matches(msg)) {
            command = null; retryAt = 0L
            return
        }
        if (COOLDOWNS.none { it.matches(msg) }) return
        if (attempts > maxRetries) {
            say("§cGave up after $attempts tries")
            command = null; retryAt = 0L
            return
        }
        val wait = SECONDS.find(msg)?.groupValues?.get(1)?.toLongOrNull()?.let { it * 1000 + 250 } ?: 0L
        retryAt = System.currentTimeMillis() + maxOf(retryDelay * 1000L, wait)
    }

    private fun retry() {
        val cmd = command ?: return
        if (retryAt == 0L || System.currentTimeMillis() < retryAt) return
        retryAt = 0L
        attempts++
        say("§7Retrying /$cmd ($attempts)")
        sendCommand(cmd)
    }

    private fun setPb(input: String) {
        val secs = parse(input)
        if (secs == null) { EngineerClient.msg("§cUse m:ss, like 5:30"); return }
        val m7 = DungeonUtils.inDungeons && DungeonUtils.floor == Floor.M7
        val text = "%d:%02d".format(secs / 60, secs % 60)
        if (m7) pbM7 = text else pbF7 = text
        ModuleManager.saveConfigurations()
        EngineerClient.msg("§7${if (m7) "M7" else "F7"} PB set to §a$text")
    }

    private fun parse(s: String): Int? {
        val m = PB_TIME.find(s) ?: return null
        return m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
    }

    private fun say(text: String) { if (chatMessages) EngineerClient.msg(text) }
}
