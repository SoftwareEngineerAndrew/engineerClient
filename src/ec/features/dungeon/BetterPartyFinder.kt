package adm.ec.features.dungeon

import adm.ec.AdmMod
import adm.ec.events.GuiEvent
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.GateState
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
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.Island
import adm.ec.skyblock.LocationUtils
import adm.ec.skyblock.PartyUtils
import adm.ec.utils.handlers.schedule
import adm.ec.utils.loreString
import adm.ec.utils.modMessage
import adm.ec.utils.network.hypixelapi.HypixelData
import adm.ec.utils.network.hypixelapi.RequestUtils
import adm.ec.utils.noControlCodes
import adm.ec.utils.romanToInt
import adm.ec.utils.sendCommand
import adm.ec.utils.setTitle
import adm.kit.BossPhase
import adm.kit.Feature
import adm.kit.HudElement
import adm.kit.HudEngine
import adm.kit.HudPhase
import com.engineerclient.gui.SlotPlan
import io.github.aeterna.gui.TooltipCache
import kotlinx.coroutines.launch
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.chat.Component
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import java.util.concurrent.ConcurrentHashMap

object BetterPartyFinder : Module(
    name = "Better Party Finder",
    category = Category.DUNGEON,
    description = "Enhances Party Finder listings, member tooltips, join alerts, and automatic kick checks.",
) {
    private val showLevelReq = +BooleanSetting("Show Level Req", true, desc = "Displays the required Catacombs level on listing icons.")
    private val showMissingClasses = +BooleanSetting("Show Missing Classes", true, desc = "Highlights missing classes in party listings.")
    private val showMemberCount = +BooleanSetting("Show Member Count", true, desc = "Shows the current member count (e.g. 4/5) on each listing.")
    private val canJoinHighlight = +BooleanSetting("Can Join Highlight", true, desc = "Highlights joinable non-duplicate parties in green.")
    private val highlightUnjoinable = +BooleanSetting("Highlight Unjoinable", false, desc = "Also tints unjoinable or duplicate-class parties in red.")
    private val ignoreCataLevel = +BooleanSetting("Ignore Cata Level", false, desc = "Ignores Catacombs level requirement when highlighting joinable parties.")
    private val ignoreClassLevel = +BooleanSetting("Ignore Class Level", false, desc = "Ignores class level requirement when highlighting joinable parties.")
    private val ignoreOwnClass = +BooleanSetting("Ignore Own Class", false, desc = "Ignores duplicate class checks for your own class.")
    private val ownClassOverride = +StringSelectorSetting(
        "Own Class",
        "Auto",
        listOf("Auto", "Archer", "Berserk", "Healer", "Mage", "Tank"),
        desc = "Class used for duplicate-class checks in Party Finder (Auto detects from Mort, tab list, chat, and dungeons).",
    )
    private val persistedOwnClass = +StringSetting("Detected Own Class", "", length = 24, desc = "Saved dungeon class used for duplicate checks inside Party Finder.")
    private val showMissingList = +BooleanSetting("Show Missing List", true, desc = "Appends missing class initials to the party tooltip.")
    private val tooltipCataLevel = +BooleanSetting("Tooltip Cata Level", true, desc = "Shows cached Catacombs level on player tooltips.")
    private val tooltipSecrets = +BooleanSetting("Tooltip Secrets", true, desc = "Shows cached total secrets on player tooltips.")
    private val tooltipMagicalPower = +BooleanSetting("Tooltip Magical Power", true, desc = "Shows cached Magical Power on player tooltips.")
    private val tooltipPB = +BooleanSetting("Tooltip PB", true, desc = "Shows cached floor personal best on player tooltips.")
    internal val statsDisplay = +BooleanSetting("Stats display", false, desc = "Shows a summary HUD of recent Party Finder stats.")
    internal val joinStatsChat = +BooleanSetting("Join Stats Message", true, desc = "Displays a compact player stats card (Cata, secrets, MP, PBs, and clickable [PV]/[Kick] buttons) in chat when someone joins via Party Finder.")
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
    private val kickFromListing = +BooleanSetting("Kick From Listing", true, desc = "Takes the floor and a time in the note from the party you list.").withDependency { autoKick.value }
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
        val pbByFloor: Map<String, Int> = emptyMap(),
        val apiDisabled: Boolean = false,
        val fetchedAtMs: Long = System.currentTimeMillis(),
    )

    private val statsCache = ConcurrentHashMap<String, PlayerStats>()
    private val inFlightStats = ConcurrentHashMap.newKeySet<String>()
    private val kickedPlayers = ConcurrentHashMap.newKeySet<String>()
    private val hudFeature = object : Feature("ec_bpf_hud", enabled) {}
    @Volatile private var lastJoinedName: String = ""
    @Volatile private var lastPartySize: Int = 0
    @Volatile private var slotEpochCounter: Long = 1L

    private val JOIN_RE = Regex("""Party Finder > (\S+) joined the dungeon group! \((.+?) Level (\d+)\)""", RegexOption.IGNORE_CASE)
    private val PARTY_WITH_RE = Regex("""^You'll be partying with:\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val CATA_REQ_RE = Regex("""(?:Dungeon|Catacombs)\s+Level\s+Required:\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val CLASS_REQ_RE = Regex("""Class\s+Level\s+Required:\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val MEMBER_LINE_RE = Regex("""^\s*(?:[•\-\*]\s*)?(?:\[[^\]]+\]\s*)?([A-Za-z0-9_]{1,16})\s*:\s*(Archer|Berserk(?:er)?|Healer|Mage|Tank)\s*\((?:Level\s+)?(\d+)\)""", RegexOption.IGNORE_CASE)
    private val SELECTED_CLASS_RE = Regex("""(?:Currently Selected|Selected Class|Your Class|Dungeon Class|Selected|Class):\s*(Archer|Berserk(?:er)?|Healer|Mage|Tank)""", RegexOption.IGNORE_CASE)
    private val CLASS_ICON_NAME_RE = Regex("""\b(Archer|Berserk(?:er)?|Healer|Mage|Tank)\b""", RegexOption.IGNORE_CASE)
    private val CLASS_SELECTED_CHAT_RE = Regex("""You have selected the (Archer|Berserk(?:er)?|Healer|Mage|Tank) Dungeon Class!""", RegexOption.IGNORE_CASE)
    private val NOTE_SUB_RE = Regex("""(?i)\bsub\s*(\d{1,2})(?:[:.]([0-5]\d))?\b""")
    private val NOTE_TIME_RE = Regex("""\b(\d{1,2}):([0-5]\d)\b""")
    private val CORE_CLASSES = listOf(DungeonClass.ARCHER, DungeonClass.BERSERK, DungeonClass.HEALER, DungeonClass.MAGE, DungeonClass.TANK)

    internal fun syncPartySizeFromApi(count: Int) {
        lastPartySize = count.coerceIn(0, 5)
    }

    internal fun currentPartySize(): Int {
        val apiCount = PartyUtils.memberCount
        return if (PartyUtils.isInParty && apiCount > 0) apiCount.coerceIn(0, 5)
        else maxOf(apiCount, lastPartySize).coerceIn(0, 5)
    }

    internal fun isInPfOrDungeonHub(): Boolean =
        runCatching { mc.gui.screen() }.getOrNull()?.let { it is AbstractContainerScreen<*> && isPartyFinderMenu(it) } == true ||
            LocationUtils.currentArea == Island.DungeonHub

    internal fun shouldShowStatsHud(
        inDungeons: Boolean = DungeonUtils.inDungeons,
        inPfContext: Boolean? = null,
    ): Boolean =
        enabled && statsDisplay.value && !inDungeons && (inPfContext ?: isInPfOrDungeonHub()) && (currentPartySize() > 0 || lastJoinedName.isNotEmpty())

    internal fun effectiveOwnClass(): DungeonClass {
        if (!ownClassOverride.value.equals("Auto", ignoreCase = true)) {
            val forced = normalizeDungeonClass(ownClassOverride.value)
            if (forced in CORE_CLASSES) return forced
        }
        val cur = DungeonUtils.currentDungeonPlayer.clazz
        if (cur in CORE_CLASSES) return cur
        val last = DungeonUtils.lastKnownClass
        if (last in CORE_CLASSES) return last
        val saved = DungeonClass.fromName(persistedOwnClass.value)
        return if (saved in CORE_CLASSES) saved else DungeonClass.UNKNOWN
    }

    private fun recordOwnClass(found: DungeonClass) {
        if (found !in CORE_CLASSES) return
        val changed = DungeonUtils.lastKnownClass != found || !persistedOwnClass.value.equals(found.name, ignoreCase = true)
        if (!changed) return
        DungeonUtils.lastKnownClass = found
        persistedOwnClass.value = found.name
        slotEpochCounter++
        TooltipCache.bumpEpoch()
        runCatching { adm.ec.features.ModuleManager.saveConfig() }
    }

    private fun normalizeDungeonClass(raw: String): DungeonClass =
        DungeonClass.fromName(if (raw.equals("Berserker", ignoreCase = true)) "Berserk" else raw)

    internal fun detectOwnClassFromLore(lines: List<String>, itemName: String = ""): DungeonClass? {
        for (line in lines) {
            SELECTED_CLASS_RE.find(line)?.groupValues?.get(1)?.let { name ->
                val cls = normalizeDungeonClass(name)
                if (cls in CORE_CLASSES) return cls
            }
        }
        val iconClass = CLASS_ICON_NAME_RE.find(itemName)?.groupValues?.get(1)?.let(::normalizeDungeonClass)
        if (iconClass != null && iconClass in CORE_CLASSES) {
            val isSelected = lines.any { line ->
                val l = line.trim()
                l.contains("SELECTED", ignoreCase = true) && !l.contains("Click to select", ignoreCase = true)
            }
            if (isSelected) return iconClass
        }
        return null
    }

    private fun detectOwnClassFromTabList(): DungeonClass? {
        val conn = runCatching { mc.connection }.getOrNull() ?: return null
        for (info in conn.onlinePlayers) {
            val display = info.tabListDisplayName?.string?.noControlCodes ?: continue
            SELECTED_CLASS_RE.find(display)?.groupValues?.get(1)?.let { name ->
                val cls = normalizeDungeonClass(name)
                if (cls in CORE_CLASSES) {
                    recordOwnClass(cls)
                    return cls
                }
            }
        }
        return null
    }

    private fun isClassDetectMenu(screen: AbstractContainerScreen<*>): Boolean {
        val title = screen.title.string.noControlCodes
        return title.contains("Party Finder", ignoreCase = true) ||
            title.contains("Catacombs", ignoreCase = true) ||
            title.contains("Dungeon Class", ignoreCase = true) ||
            title.contains("Mort", ignoreCase = true) ||
            title.contains("Select Class", ignoreCase = true)
    }

    internal fun detectOwnClassFromMenu(screen: AbstractContainerScreen<*>): DungeonClass {
        if (!ownClassOverride.value.equals("Auto", ignoreCase = true)) {
            return effectiveOwnClass()
        }
        val menu = screen.menu ?: return effectiveOwnClass()
        val size = minOf(menu.slots.size, 54)
        val searchOrder = (45 until size) + (0 until minOf(45, size))
        for (idx in searchOrder) {
            val stack = menu.getSlot(idx).item
            if (stack.isEmpty) continue
            val itemName = stack.hoverName.string.noControlCodes
            val lines = ArrayList<String>(stack.loreString.size + 1)
            lines.add(itemName)
            for (l in stack.loreString) lines.add(l.noControlCodes)
            val found = detectOwnClassFromLore(lines, itemName)
            if (found != null) {
                recordOwnClass(found)
                return found
            }
        }
        val current = effectiveOwnClass()
        if (current == DungeonClass.UNKNOWN) {
            detectOwnClassFromTabList()?.let { return it }
        }
        return current
    }

    internal fun resolveListingHighlightArgb(canJoin: Boolean, showUnjoinable: Boolean = highlightUnjoinable.value): Int? =
        when {
            canJoin -> 0x8055FF55.toInt()
            showUnjoinable -> 0x80FF5555.toInt()
            else -> null
        }

    private fun isPartyFinderMenu(screen: AbstractContainerScreen<*>): Boolean {
        val title = screen.title.string.noControlCodes
        if (!title.contains("Party Finder", ignoreCase = true)) return false
        val menu = screen.menu ?: return false
        return if (menu.slots.size > 50) {
            menu.getSlot(50).item.`is`(Items.NETHER_STAR) || title.equals("Party Finder", ignoreCase = true)
        } else true
    }

    init {
        onToggle {
            hudFeature.enabled = it
            slotEpochCounter++
        }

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
            stateHash = {
                if (!shouldShowStatsHud()) return@HudElement 0L
                val size = currentPartySize()
                val s = statsCache[lastJoinedName.lowercase()]
                var h = size.toLong()
                h = h * 31L + lastJoinedName.hashCode()
                h = h * 31L + (s?.secrets ?: -1)
                h = h * 31L + (s?.magicalPower ?: -1)
                h = h * 31L + ((s?.cataLevel ?: -1.0) * 10).toInt()
                h = h * 31L + (s?.fetchedAtMs ?: 0L)
                h
            },
            bake = { canvas, example ->
                val text = if (example) "PF: 4/5 | Player (Cata 42, 42k, PB 5:12, 1100 MP)" else {
                    val size = currentPartySize()
                    val s = if (lastJoinedName.isNotEmpty()) statsCache[lastJoinedName.lowercase()] else null
                    val statParts = ArrayList<String>(4)
                    if (s != null) {
                        if (s.cataLevel > 0.0) statParts.add("Cata ${"%.1f".format(s.cataLevel)}")
                        if (s.secrets > 0) statParts.add("${s.secrets}s")
                        if (s.pbSeconds > 0) statParts.add("PB ${formatPb(s.pbSeconds)}")
                        if (s.magicalPower > 0) statParts.add("${s.magicalPower} MP")
                    }
                    buildString {
                        append("PF: ").append(size).append("/5")
                        if (lastJoinedName.isNotEmpty()) {
                            append(" | ").append(lastJoinedName)
                            if (statParts.isNotEmpty()) {
                                append(" (").append(statParts.joinToString(", ")).append(')')
                            }
                        }
                    }
                }
                val w = canvas.width(text)
                canvas.text(text, 0, 0, 0xFF55FFFF.toInt())
                w to (canvas.line + 2)
            },
        )
        runCatching { HudEngine.register(hud) }

        SlotPlan.register(object : SlotPlan.Provider {
            override val name = "BetterPartyFinder"

            override fun epoch(screen: AbstractContainerScreen<*>): Long {
                if (!enabled) return 0L
                if (!isPartyFinderMenu(screen)) {
                    if (isClassDetectMenu(screen)) detectOwnClassFromMenu(screen)
                    return 0L
                }
                val own = detectOwnClassFromMenu(screen)
                var e = slotEpochCounter
                e = e * 31L + (if (canJoinHighlight.value) 1 else 0)
                e = e * 31L + (if (highlightUnjoinable.value) 2 else 0)
                e = e * 31L + (if (showLevelReq.value) 4 else 0)
                e = e * 31L + (if (showMemberCount.value) 8 else 0)
                e = e * 31L + (if (showMissingClasses.value) 16 else 0)
                e = e * 31L + (if (ignoreCataLevel.value) 32 else 0)
                e = e * 31L + (if (ignoreClassLevel.value) 64 else 0)
                e = e * 31L + (if (ignoreOwnClass.value) 128 else 0)
                e = e * 31L + own.ordinal
                return e
            }

            override fun decorate(
                screen: AbstractContainerScreen<*>,
                slot: Slot,
                stack: ItemStack,
                out: SlotPlan.Deco,
            ) {
                if (!enabled || stack.isEmpty || !isPartyFinderMenu(screen)) return
                val own = detectOwnClassFromMenu(screen)
                val info = parseListing(stack, own) ?: return

                if (canJoinHighlight.value) {
                    val fillCol = resolveListingHighlightArgb(info.canJoin, highlightUnjoinable.value)
                    if (fillCol != null) out.fill(0, 0, 16, 16, fillCol)
                }
                if (showLevelReq.value && info.cataReq > 0) {
                    out.textOver("${info.cataReq}", 0.5f, 0.5f, 0.6f, 0xFFFFFF55.toInt())
                }
                if (showMemberCount.value && info.members.isNotEmpty()) {
                    out.textOver("${info.members.size}/5", 0.5f, 10.5f, 0.6f, 0xFF55FFFF.toInt())
                }
                if (showMissingClasses.value && info.missing.isNotEmpty()) {
                    val init = info.missing.joinToString("") { it.initial.toString() }
                    val tx = (15.5f - init.length * 3.5f).coerceAtLeast(0.5f)
                    out.textOver(init, tx, 0.5f, 0.55f, 0xFFFFAA00.toInt())
                }
            }
        })

        on<LevelEvent.Unload> {
            // Keep party size across dungeon <-> hub transfers; only reset on actual party leave/disband.
        }

        on<TickEvent.End>(gate = GateState.DUNGEON) {
            if (!DungeonUtils.inDungeons) return@on
            val cur = DungeonUtils.currentDungeonPlayer.clazz
            if (cur in CORE_CLASSES) recordOwnClass(cur)
        }

        on<MessageEvent> {
            val clean = text.noControlCodes.trim()
            CLASS_SELECTED_CHAT_RE.find(clean)?.groupValues?.get(1)?.let { cls ->
                recordOwnClass(normalizeDungeonClass(cls))
            }
            PARTY_WITH_RE.matchEntire(clean)?.let { m ->
                val count = m.groupValues[1].split(',').count { it.trim().isNotEmpty() }
                if (count > 0) lastPartySize = (count + 1).coerceIn(1, 5)
                return@on
            }
            if (clean.contains("left the party.", ignoreCase = true) || clean.contains("has been removed from the party", ignoreCase = true)) {
                lastPartySize = (currentPartySize() - 1).coerceAtLeast(0)
                return@on
            }
            if (clean.contains("disbanded the party", ignoreCase = true) ||
                clean.equals("You left the party.", ignoreCase = true) ||
                clean.contains("You have been kicked from the party", ignoreCase = true)
            ) {
                lastPartySize = 0
                lastJoinedName = ""
                return@on
            }
            val match = JOIN_RE.find(clean) ?: return@on
            val playerName = match.groupValues[1]
            val clazz = match.groupValues[2]
            val classLvl = match.groupValues[3].toIntOrNull() ?: 0
            if (playerName.equals(mc.user.name, ignoreCase = true)) {
                recordOwnClass(normalizeDungeonClass(clazz))
            }
            lastJoinedName = playerName
            lastPartySize = maxOf(PartyUtils.memberCount, lastPartySize + 1).coerceIn(1, 5)

            if (joinTitle.value) {
                setTitle("§a$playerName joined", "§7$clazz $classLvl", fadeIn = 2, stay = 30, fadeOut = 6)
            }
            if (partyFullTitle.value && currentPartySize() >= 5) {
                setTitle("§6Party Full!", "§a5/5 Ready", fadeIn = 2, stay = 35, fadeOut = 8)
            }
            fetchAndCheck(playerName, kickAllowed = true, joinClass = clazz, joinClassLvl = classLvl)
        }

        on<GuiEvent.SlotClick> {
            if (!autoKick.value || !kickFromListing.value) return@on
            val container = screen as? AbstractContainerScreen<*> ?: return@on
            if (!container.title.string.noControlCodes.trim().equals("Group Builder", ignoreCase = true)) return@on
            val clicked = container.menu.slots.getOrNull(slotId)?.item?.hoverName?.string?.noControlCodes?.trim() ?: return@on
            if (clicked.equals("Confirm Group", ignoreCase = true) ||
                clicked.equals("Queue Party", ignoreCase = true) ||
                clicked.equals("Update Group", ignoreCase = true)
            ) {
                readGroupBuilderListing(container)
            }
        }
    }

    fun decorateTooltip(stack: ItemStack, original: List<Component>): List<Component>? {
        if (!enabled) return null
        val info = parseListing(stack) ?: return null
        val out = ArrayList<Component>(original)
        if (showMissingList.value && info.missing.isNotEmpty()) {
            out.add(Component.literal("§7Missing: §e${info.missing.joinToString(", ") { it.name.lowercase().replaceFirstChar(Char::uppercase) }}"))
        }
        val own = effectiveOwnClass()
        if (!ignoreOwnClass.value && own in CORE_CLASSES && own !in info.missing) {
            out.add(Component.literal("§cDupe Class: ${own.name.lowercase().replaceFirstChar(Char::uppercase)}"))
        } else if (!ignoreOwnClass.value && own !in CORE_CLASSES && info.members.isNotEmpty()) {
            out.add(Component.literal("§eOwn class unknown — open Dungeon Classes or set Own Class in BPF"))
        }
        val canFetch = HypixelData.isConfigured()
        for (member in info.members) {
            val stats = statsCache[member.lowercase()]
            if (stats == null) {
                if (canFetch) fetchAndCheck(member, kickAllowed = false)
                continue
            }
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

    internal data class ListingInfo(
        val cataReq: Int,
        val classReq: Int,
        val members: List<String>,
        val missing: List<DungeonClass>,
        val canJoin: Boolean,
    )

    internal fun parseListingLines(
        loreLines: List<String>,
        ownClass: DungeonClass = effectiveOwnClass(),
        ignoreCata: Boolean = ignoreCataLevel.value,
        ignoreClass: Boolean = ignoreClassLevel.value,
        ignoreOwn: Boolean = ignoreOwnClass.value,
    ): ListingInfo? {
        if (loreLines.none {
                it.contains("Members:", ignoreCase = true) ||
                    it.contains("Catacombs Level Required", ignoreCase = true) ||
                    it.contains("Dungeon Level Required", ignoreCase = true)
            }
        ) return null

        var cataReq = 0
        var classReq = 0
        val members = ArrayList<String>()
        val takenClasses = HashSet<DungeonClass>()
        var canJoin = true

        for (line in loreLines) {
            CATA_REQ_RE.find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { cataReq = it }
            CLASS_REQ_RE.find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { classReq = it }
            MEMBER_LINE_RE.find(line)?.let { m ->
                members.add(m.groupValues[1])
                takenClasses.add(normalizeDungeonClass(m.groupValues[2]))
            }
            if (line.contains("Complete previous floor first", ignoreCase = true)) canJoin = false
            if (line.contains("Party Full", ignoreCase = true)) canJoin = false
            if (!ignoreCata && (line.contains("Requires Catacombs", ignoreCase = true) || line.contains("You need Catacombs", ignoreCase = true))) canJoin = false
            if (!ignoreClass && ((line.contains("Requires", ignoreCase = true) && line.contains("Class", ignoreCase = true)) || line.contains("Requires a higher", ignoreCase = true))) canJoin = false
            if (!ignoreCata && !ignoreClass && line.contains("You do not meet", ignoreCase = true)) canJoin = false
        }
        if (members.size >= 5) canJoin = false
        if (!ignoreOwn) {
            if (ownClass in CORE_CLASSES && ownClass in takenClasses) canJoin = false
            else if (ownClass !in CORE_CLASSES && takenClasses.isNotEmpty()) canJoin = false
        }
        val missing = CORE_CLASSES.filter { it !in takenClasses }
        return ListingInfo(cataReq, classReq, members, missing, canJoin)
    }

    private fun parseListing(stack: ItemStack, ownClass: DungeonClass = effectiveOwnClass()): ListingInfo? {
        val lore = stack.loreString.map { it.noControlCodes }
        return parseListingLines(lore, ownClass = ownClass)
    }

    internal fun parseNoteTimeSeconds(note: String): Int? {
        val seconds = NOTE_SUB_RE.find(note)?.let { m ->
            m.groupValues[1].toInt() * 60 + (m.groupValues[2].toIntOrNull() ?: 0)
        } ?: NOTE_TIME_RE.find(note)?.let { m ->
            m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
        } ?: return null
        return seconds.takeIf { it in 30..900 }
    }

    internal fun applyGroupBuilderListing(
        dungeonType: String?,
        floorText: String?,
        noteText: String?,
        notify: Boolean = true,
    ): Boolean {
        val parsedFloor = floorText?.trim()?.let { raw ->
            when {
                raw.equals("Entrance", ignoreCase = true) -> "E"
                else -> {
                    val token = raw.replaceFirst(Regex("""(?i)^Floor\s+"""), "").trim()
                    val num = token.toIntOrNull() ?: romanToInt(token)
                    if (num in 1..7) "F$num" else null
                }
            }
        }
        if (parsedFloor != null) floorSetting.value = parsedFloor
        if (parsedFloor == "E") {
            masterMode.value = false
        } else if (dungeonType != null) {
            masterMode.value = dungeonType.contains("Master Mode", ignoreCase = true)
        }
        val noteSeconds = noteText?.let(::parseNoteTimeSeconds)
        if (noteSeconds != null) {
            minimumPB.value = "%02d:%02d".format(noteSeconds / 60, noteSeconds % 60)
        }
        val changed = parsedFloor != null || dungeonType != null || noteSeconds != null
        if (!changed) return false
        runCatching { adm.ec.features.ModuleManager.saveConfig() }
        if (notify) {
            val pbSec = parsePbSeconds(minimumPB.value)
            val pbLabel = if (pbSec > 0) formatPb(pbSec) else minimumPB.value
            modMessage("§aAuto Kick set to §e${activeFloorCode()}§a, PB §e$pbLabel§a.")
        }
        return true
    }

    private fun selectedFromGroupBuilder(screen: AbstractContainerScreen<*>, itemName: String): String? =
        screen.menu.slots.firstOrNull {
            it.item.hoverName.string.noControlCodes.trim().equals(itemName, ignoreCase = true)
        }?.item?.loreString?.firstNotNullOfOrNull { line ->
            val clean = line.noControlCodes
            if (clean.contains("Currently Selected:", ignoreCase = true)) {
                clean.substringAfter("Currently Selected:").trim().takeIf(String::isNotEmpty)
            } else null
        }

    private fun readGroupBuilderListing(screen: AbstractContainerScreen<*>) {
        val type = selectedFromGroupBuilder(screen, "Select Dungeon Type")
        val floor = selectedFromGroupBuilder(screen, "Select Floor")
        val note = screen.menu.slots.firstOrNull {
            it.item.hoverName.string.noControlCodes.trim().equals("Set Group Note", ignoreCase = true)
        }?.item?.loreString?.joinToString(" ") { it.noControlCodes }
        applyGroupBuilderListing(type, floor, note, notify = true)
    }

    internal fun formatJoinStatsLine(
        playerName: String,
        joinClass: String?,
        joinClassLvl: Int,
        stats: PlayerStats,
        activeFloor: String = activeFloorCode(),
    ): String {
        val header = buildString {
            append("§8[§6PF§8] §b").append(playerName)
            if (!joinClass.isNullOrBlank()) {
                append(" §7(§e").append(joinClass)
                if (joinClassLvl > 0) append(' ').append(joinClassLvl)
                append("§7)")
            }
            if (stats.apiDisabled) {
                append(" §8| §cAPI Off")
            } else {
                if (stats.cataLevel > 0.0) append(" §8| §6Cata ").append("%.1f".format(stats.cataLevel))
                if (stats.secrets > 0) append(" §8| §a").append(formatCount(stats.secrets)).append(" Secrets")
                if (stats.magicalPower > 0) append(" §8| §d").append(stats.magicalPower).append(" MP")
            }
        }
        val pbOrder = buildList {
            add(activeFloor)
            for (f in listOf("M7", "F7", "M6", "M5", "M4", "F6", "F5")) if (f !in this) add(f)
        }
        val pbs = pbOrder.mapNotNull { f ->
            val sec = stats.pbByFloor[f] ?: (if (f == activeFloor) stats.pbSeconds else 0)
            if (sec > 0) {
                val color = if (f == activeFloor) "§e" else "§7"
                "$color$f §f${formatPb(sec)}"
            } else null
        }.take(4)
        return if (pbs.isEmpty()) header else "$header\n§8  └ §7PBs: ${pbs.joinToString(" §8| ")}"
    }

    private fun postJoinStatsMessage(playerName: String, joinClass: String?, joinClassLvl: Int, stats: PlayerStats) {
        if (!joinStatsChat.value) return
        val base = formatJoinStatsLine(playerName, joinClass, joinClassLvl, stats)
        val comp = Component.literal(base)
        comp.append(
            Component.literal(" §a[PV]").withStyle {
                it.withClickEvent(net.minecraft.network.chat.ClickEvent.RunCommand("/pv $playerName"))
                    .withHoverEvent(net.minecraft.network.chat.HoverEvent.ShowText(Component.literal("§7Open Profile Viewer for §f$playerName")))
            },
        )
        if (!playerName.equals(mc.user.name, ignoreCase = true)) {
            comp.append(
                Component.literal(" §c[Kick]").withStyle {
                    it.withClickEvent(net.minecraft.network.chat.ClickEvent.RunCommand("/party kick $playerName"))
                        .withHoverEvent(net.minecraft.network.chat.HoverEvent.ShowText(Component.literal("§cClick to kick §f$playerName §cfrom the party")))
                },
            )
        }
        modMessage(comp, chatStyle = false)
    }

    private fun formatCount(n: Int): String = when {
        n >= 1_000_000 -> "%.2fM".format(n / 1_000_000.0)
        n >= 10_000 -> "%.1fk".format(n / 1_000.0)
        else -> "%,d".format(n)
    }

    private fun fetchAndCheck(
        playerName: String,
        kickAllowed: Boolean,
        joinClass: String? = null,
        joinClassLvl: Int = 0,
    ) {
        val key = playerName.lowercase()
        val isJoin = joinClass != null
        if (kickAllowed && kickCache.value && key in kickedPlayers && autoKick.value) {
            executeKick(playerName, "cached kick")
            return
        }
        val cached = statsCache[key]
        if (isJoin && cached != null && System.currentTimeMillis() - cached.fetchedAtMs < 60_000L) {
            postJoinStatsMessage(playerName, joinClass, joinClassLvl, cached)
            if (kickAllowed && autoKick.value) evaluateKick(playerName, cached)
            return
        }
        if (!inFlightStats.add(key)) return
        val floor = activeFloorCode()
        AdmMod.scope.launch {
            try {
                val summary = RequestUtils.fetchPlayerSummary(playerName).getOrNull()
                val updated = if (summary != null) {
                    PlayerStats(
                        cataLevel = summary.cataLevel,
                        secrets = summary.secrets,
                        magicalPower = summary.magicalPower,
                        pbSeconds = summary.pbByFloor[floor] ?: 0,
                        pbByFloor = summary.pbByFloor,
                        apiDisabled = summary.apiDisabled,
                        fetchedAtMs = summary.fetchedAtMs,
                    )
                } else {
                    val secrets = RequestUtils.pullSecrets(playerName).getOrElse { -1 }
                    val current = statsCache[key] ?: PlayerStats()
                    current.copy(
                        secrets = if (secrets >= 0) secrets else current.secrets,
                        apiDisabled = secrets < 0,
                        fetchedAtMs = System.currentTimeMillis(),
                    )
                }
                statsCache[key] = updated
                TooltipCache.bumpEpoch()
                if (isJoin) postJoinStatsMessage(playerName, joinClass, joinClassLvl, updated)
                if (kickAllowed && autoKick.value) evaluateKick(playerName, updated)
            } finally {
                inFlightStats.remove(key)
            }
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
                val maxPb = parsePbSeconds(minimumPB.value)
                if (maxPb > 0 && stats.pbSeconds > 0 && stats.pbSeconds > maxPb) {
                    "${activeFloorCode()} PB ${formatPb(stats.pbSeconds)} > ${formatPb(maxPb)}"
                } else null
            }
        } ?: return

        val self = runCatching { mc.user.name }.getOrNull()
        if (self != null && PartyUtils.partyLeader != null && !PartyUtils.isLeader(self)) return
        executeKick(playerName, reason)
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
