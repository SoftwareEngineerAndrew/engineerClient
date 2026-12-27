package adm.ec.features.dungeon

import adm.ec.AdmMod
import adm.ec.events.GuiEvent
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.ActionSetting
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.StringSelectorSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.skyblock.DungeonClass
import adm.ec.utils.handlers.schedule
import adm.ec.utils.loreString
import adm.ec.utils.modMessage
import adm.ec.utils.network.hypixelapi.RequestUtils
import adm.ec.utils.noControlCodes
import adm.ec.utils.sendCommand
import adm.ec.utils.setTitle
import adm.kit.BossPhase
import adm.kit.Feature
import adm.kit.HudElement
import adm.kit.HudEngine
import adm.kit.HudPhase
import kotlinx.coroutines.launch
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import java.util.concurrent.ConcurrentHashMap

object BetterPartyFinder : Module(
    name = "Better Party Finder",
    category = Category.DUNGEON,
    description = "Enhances Party Finder listings, member tooltips, join alerts, and automatic kick checks.",
) {
    private val showLevelReq = +BooleanSetting("Show Level Req", true, desc = "Displays the required Catacombs level on listing icons.")
    private val showMissingClasses = +BooleanSetting("Show Missing Classes", true, desc = "Highlights missing classes in party listings.")
    private val showMemberCount = +BooleanSetting("Show Member Count", true, desc = "Shows the current member count (e.g. 4/5) on each listing.")
    private val canJoinHighlight = +BooleanSetting("Can Join Highlight", true, desc = "Highlights listings that match your filter criteria.")
    private val ignoreCataLevel = +BooleanSetting("Ignore Cata Level", false, desc = "Ignores Catacombs level requirement when highlighting joinable parties.")
    private val ignoreClassLevel = +BooleanSetting("Ignore Class Level", false, desc = "Ignores class level requirement when highlighting joinable parties.")
    private val ignoreOwnClass = +BooleanSetting("Ignore Own Class", false, desc = "Ignores duplicate class checks for your own class.")
    private val showMissingList = +BooleanSetting("Show Missing List", true, desc = "Appends missing class initials to the party tooltip.")
    private val tooltipCataLevel = +BooleanSetting("Tooltip Cata Level", true, desc = "Shows cached Catacombs level on player tooltips.")
    private val tooltipSecrets = +BooleanSetting("Tooltip Secrets", true, desc = "Shows cached total secrets on player tooltips.")
    private val tooltipMagicalPower = +BooleanSetting("Tooltip Magical Power", true, desc = "Shows cached Magical Power on player tooltips.")
    private val tooltipPB = +BooleanSetting("Tooltip PB", true, desc = "Shows cached floor personal best on player tooltips.")
    private val statsDisplay = +BooleanSetting("Stats display", true, desc = "Shows a summary HUD of recent Party Finder stats.")
    private val joinTitle = +BooleanSetting("Join Title", true, desc = "Displays a title when a player joins your party.")
    private val partyFullTitle = +BooleanSetting("Party Full Title", true, desc = "Displays a title when your party reaches 5/5 members.")
    private val sendKickLine = +BooleanSetting("Send Kick Line", false, desc = "Prints the reason when auto-kick removes a player.")
    private val autoKick = +BooleanSetting("Auto Kick", false, desc = "Automatically kicks players who do not meet your requirements.")
    private val floorSetting = +StringSelectorSetting(
        "Floor",
        "F7",
        listOf("E", "F1", "F2", "F3", "F4", "F5", "F6", "F7"),
        desc = "Target floor used for PB and requirement checks.",
    )
    private val masterMode = +BooleanSetting("Master Mode", false, desc = "Checks Master Mode stats instead of normal floor stats.")
    private val informKicked = +BooleanSetting("Inform Kicked", true, desc = "Sends a brief party chat message explaining why a player was kicked.").withDependency { autoKick.value }
    private val minimumPB = +StringSetting("Minimum PB", "06:00", length = 12, placeholder = "mm:ss", desc = "Maximum allowed personal best time (mm:ss) before kicking.").withDependency { autoKick.value }
    private val bufferPB = +StringSetting("PB Buffer", "0", length = 12, placeholder = "mm:ss", desc = "How many seconds allowed onto given PB without kicking").withDependency { autoKick.value }
    private val kickFromListing = +BooleanSetting("Kick From Listing", false, desc = "Allows kicking players directly if listed stats fail checks.").withDependency { autoKick.value }
    private val minimumSecrets = +NumberSetting("Minimum Secrets", 0, 0..100000, 500, desc = "Minimum required total secrets before kicking.").withDependency { autoKick.value }
    private val magicalPower = +NumberSetting("Magical Power", 0, 0..2000, 50, desc = "Minimum required Magical Power before kicking.").withDependency { autoKick.value }
    private val apiOffKick = +BooleanSetting("Api Off Kick", false, desc = "Kicks players whose SkyBlock API appears disabled.").withDependency { autoKick.value }
    private val kickCache = +BooleanSetting("Kick Cache", true, desc = "Caches previously kicked players to avoid repeated checks.")
    private val clearCache = +ActionSetting("Clear Cache", desc = "Clears cached player stats and kicked-player records.") {
        clearAllCaches()
        modMessage("§aCleared Better Party Finder cache.")
    }

    data class PlayerStats(
        val cataLevel: Double = 0.0,
        val secrets: Int = 0,
        val magicalPower: Int = 0,
        val pbSeconds: Int = 0,
        val apiDisabled: Boolean = false,
        val fetchedAtMs: Long = System.currentTimeMillis(),
    )

    private val statsCache = ConcurrentHashMap<String, PlayerStats>()
    private val kickedPlayers = ConcurrentHashMap.newKeySet<String>()
    private val hudFeature = object : Feature("ec_bpf_hud", enabled) {}
    @Volatile private var lastJoinedName: String = ""
    @Volatile private var lastPartySize: Int = 0

    private val JOIN_RE = Regex("""Party Finder > (\S+) joined the dungeon group! \((.+?) Level (\d+)\)""", RegexOption.IGNORE_CASE)
    private val CATA_REQ_RE = Regex("""Catacombs Level Required:\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val CLASS_REQ_RE = Regex("""Class Level Required:\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val MEMBER_LINE_RE = Regex("""^\s*(\S+):\s*(Archer|Berserk|Healer|Mage|Tank)\s*\((\d+)\)""", RegexOption.IGNORE_CASE)

    init {
        onToggle { hudFeature.enabled = it }

        val hud = HudElement(
            feature = hudFeature,
            id = "bpf_stats",
            label = "Party Finder Stats",
            phase = HudPhase.CLEAR,
            defaultX = 10,
            defaultY = 280,
            defaultScale = 1f,
            bossPhase = BossPhase.ALL,
            enabledWhen = { enabled && statsDisplay.value },
            stateHash = { if (!enabled || !statsDisplay.value || lastJoinedName.isEmpty()) 0L else (lastJoinedName.hashCode() * 31L + statsCache.size) },
            bake = { canvas, example ->
                val text = if (example) "PF: 4/5 | Last: Player (4200 sec)" else {
                    val s = statsCache[lastJoinedName.lowercase()]
                    if (s != null) "PF: $lastPartySize/5 | $lastJoinedName (${s.secrets}s, ${s.magicalPower} MP)"
                    else "PF: $lastPartySize/5 | $lastJoinedName"
                }
                val w = canvas.width(text)
                canvas.text(text, 0, 0, 0xFF55FFFF.toInt())
                w to (canvas.line + 2)
            },
        )
        runCatching { HudEngine.register(hud) }

        on<LevelEvent.Load> {
            lastPartySize = 0
            lastJoinedName = ""
        }
        on<LevelEvent.Unload> {
            lastPartySize = 0
            lastJoinedName = ""
        }

        on<MessageEvent> {
            val clean = text.noControlCodes.trim()
            if (clean.contains("left the party.", ignoreCase = true) || clean.contains("has been removed from the party", ignoreCase = true)) {
                lastPartySize = (lastPartySize - 1).coerceAtLeast(0)
                return@on
            }
            if (clean.contains("disbanded the party", ignoreCase = true) || clean.equals("You left the party.", ignoreCase = true)) {
                lastPartySize = 0
                lastJoinedName = ""
                return@on
            }
            val match = JOIN_RE.find(clean) ?: return@on
            val playerName = match.groupValues[1]
            val clazz = match.groupValues[2]
            val classLvl = match.groupValues[3].toIntOrNull() ?: 0
            lastJoinedName = playerName
            lastPartySize = (lastPartySize + 1).coerceIn(1, 5)

            if (joinTitle.value) {
                setTitle("§a$playerName joined", "§7$clazz $classLvl", fadeIn = 2, stay = 30, fadeOut = 6)
            }
            if (partyFullTitle.value && lastPartySize >= 5) {
                setTitle("§6Party Full!", "§a5/5 Ready", fadeIn = 2, stay = 35, fadeOut = 8)
            }
            fetchAndCheck(playerName)
        }

        on<GuiEvent.DrawSlot> {
            val container = screen as? AbstractContainerScreen<*> ?: return@on
            if (!container.title.string.noControlCodes.contains("Party Finder", ignoreCase = true)) return@on
            val stack = slot.item
            if (stack.isEmpty) return@on

            val info = parseListing(stack) ?: return@on
            val x = slot.x
            val y = slot.y

            if (canJoinHighlight.value && info.canJoin) {
                graphics.fill(x, y, x + 16, y + 16, 0x4455FF55)
            }
            if (showLevelReq.value && info.cataReq > 0) {
                graphics.text(mc.font, "${info.cataReq}", x + 1, y + 1, 0xFFFFFF55.toInt(), true)
            }
            if (showMemberCount.value && info.members.isNotEmpty()) {
                graphics.text(mc.font, "${info.members.size}/5", x + 1, y + 9, 0xFF55FFFF.toInt(), true)
            }
            if (showMissingClasses.value && info.missing.isNotEmpty()) {
                val init = info.missing.joinToString("") { it.initial.toString() }
                val mx = (x + 16 - mc.font.width(init)).coerceAtLeast(x)
                graphics.text(mc.font, init, mx, y + 1, 0xFFFFAA00.toInt(), true)
            }
        }
    }

    fun decorateTooltip(stack: ItemStack, original: List<Component>): List<Component>? {
        val info = parseListing(stack) ?: return null
        val out = ArrayList<Component>(original)
        if (showMissingList.value && info.missing.isNotEmpty()) {
            out.add(Component.literal("§7Missing: §e${info.missing.joinToString(", ") { it.name.lowercase().replaceFirstChar(Char::uppercase) }}"))
        }
        for (member in info.members) {
            val stats = statsCache[member.lowercase()] ?: continue
            val parts = ArrayList<String>(4)
            if (tooltipCataLevel.value && stats.cataLevel > 0) parts.add("§cCata ${"%.1f".format(stats.cataLevel)}")
            if (tooltipSecrets.value && stats.secrets > 0) parts.add("§b${stats.secrets}s")
            if (tooltipMagicalPower.value && stats.magicalPower > 0) parts.add("§d${stats.magicalPower} MP")
            if (tooltipPB.value && stats.pbSeconds > 0) parts.add("§aPB ${formatPb(stats.pbSeconds)}")
            if (parts.isNotEmpty()) {
                out.add(Component.literal("§8• §f$member: ${parts.joinToString(" §8| ")}"))
            }
        }
        return out
    }

    private data class ListingInfo(
        val cataReq: Int,
        val classReq: Int,
        val members: List<String>,
        val missing: List<DungeonClass>,
        val canJoin: Boolean,
    )

    private fun parseListing(stack: ItemStack): ListingInfo? {
        val lore = stack.loreString.map { it.noControlCodes }
        if (lore.none { it.contains("Members:", ignoreCase = true) || it.contains("Catacombs Level Required", ignoreCase = true) }) {
            return null
        }
        var cataReq = 0
        var classReq = 0
        val members = ArrayList<String>()
        val takenClasses = HashSet<DungeonClass>()
        var canJoin = true

        for (line in lore) {
            CATA_REQ_RE.find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { cataReq = it }
            CLASS_REQ_RE.find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { classReq = it }
            MEMBER_LINE_RE.find(line)?.let { m ->
                members.add(m.groupValues[1])
                takenClasses.add(DungeonClass.fromName(m.groupValues[2]))
            }
            if (!ignoreCataLevel.value && line.contains("Requires Catacombs", ignoreCase = true)) canJoin = false
            if (!ignoreClassLevel.value && line.contains("Requires", ignoreCase = true) && line.contains("Class", ignoreCase = true)) canJoin = false
        }
        val coreClasses = listOf(DungeonClass.ARCHER, DungeonClass.BERSERK, DungeonClass.HEALER, DungeonClass.MAGE, DungeonClass.TANK)
        if (!ignoreOwnClass.value) {
            val own = adm.ec.skyblock.DungeonUtils.currentDungeonPlayer.clazz
            if (own in coreClasses && own in takenClasses) canJoin = false
        }
        val missing = coreClasses.filter { it !in takenClasses }
        return ListingInfo(cataReq, classReq, members, missing, canJoin)
    }

    private fun fetchAndCheck(playerName: String) {
        val key = playerName.lowercase()
        if (kickCache.value && key in kickedPlayers && autoKick.value) {
            executeKick(playerName, "cached kick")
            return
        }
        AdmMod.scope.launch {
            val secrets = RequestUtils.pullSecrets(playerName).getOrElse { -1 }
            val current = statsCache[key] ?: PlayerStats()
            val updated = current.copy(
                secrets = if (secrets >= 0) secrets else current.secrets,
                apiDisabled = secrets < 0,
                fetchedAtMs = System.currentTimeMillis(),
            )
            statsCache[key] = updated
            if (autoKick.value) evaluateKick(playerName, updated)
        }
    }

    private fun evaluateKick(playerName: String, stats: PlayerStats) {
        val reason = when {
            apiOffKick.value && stats.apiDisabled -> "API disabled"
            minimumSecrets.value > 0 && !stats.apiDisabled && stats.secrets < minimumSecrets.value ->
                "secrets ${stats.secrets} < ${minimumSecrets.value}"
            magicalPower.value > 0 && stats.magicalPower > 0 && stats.magicalPower < magicalPower.value ->
                "MP ${stats.magicalPower} < ${magicalPower.value}"
            else -> {
                val maxPb = parsePbSeconds(minimumPB.value)+parsePbSeconds(bufferPB.value)
                if (maxPb > 0 && stats.pbSeconds > 0 && stats.pbSeconds > maxPb) {
                    "${activeFloorCode()} PB ${formatPb(stats.pbSeconds)} > ${formatPb(maxPb)}"
                } else null
            }
        } ?: return

        if (kickFromListing.value) {
            executeKick(playerName, reason)
        }
    }

    private fun executeKick(playerName: String, reason: String) {
        if (playerName.equals(mc.user.name, ignoreCase = true)) return
        if (kickCache.value) kickedPlayers.add(playerName.lowercase())
        if (sendKickLine.value) modMessage("§eAuto-kicking §f$playerName §7($reason)")
        if (informKicked.value) {
            sendCommand("pc Kicking $playerName ($reason)")
            schedule(5) { sendCommand("party kick $playerName") }
        } else {
            sendCommand("party kick $playerName")
        }
    }

    private fun activeFloorCode(): String {
        val base = floorSetting.value
        return if (masterMode.value && base.startsWith("F")) "M${base.drop(1)}" else base
    }

    private fun parsePbSeconds(raw: String): Int {
        val s = raw.trim()
        if (s.isEmpty()) return 0
        val parts = s.split(':')
        return when (parts.size) {
            2 -> (parts[0].toIntOrNull() ?: 0) * 60 + (parts[1].toIntOrNull() ?: 0)
            1 -> parts[0].toIntOrNull() ?: 0
            else -> 0
        }
    }

    private fun formatPb(seconds: Int): String = "%d:%02d".format(seconds / 60, seconds % 60)

    fun clearAllCaches() {
        statsCache.clear()
        kickedPlayers.clear()
        lastJoinedName = ""
        lastPartySize = 0
    }
}
