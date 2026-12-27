package adm.ec.features.dungeon

import adm.ec.AdmMod
import adm.ec.events.ContainerContentsEvent
import adm.ec.events.GuiEvent
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.ScreenCloseEvent
import adm.ec.events.SetSlotEvent
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.ActionSetting
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.settings.impl.drawAtHud
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.Island
import adm.ec.skyblock.LocationUtils
import adm.ec.utils.Colors
import adm.ec.utils.customData
import adm.ec.utils.itemId
import adm.ec.utils.lore
import adm.ec.utils.loreString
import adm.ec.utils.modMessage
import adm.ec.utils.noControlCodes
import adm.ec.utils.render.textDim
import adm.ec.utils.romanToInt
import adm.ec.utils.setTitle
import com.engineerclient.gui.SlotPlan
import com.engineerclient.skyblock.ItemWorth
import kotlinx.coroutines.launch
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import net.minecraft.network.chat.Style
import net.minecraft.network.chat.TextColor
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import java.util.IdentityHashMap
import java.util.Locale
import java.util.Optional

/**
 * Clean-room Croesus helper backed by `ItemWorth` (Moulberry LBIN + Hypixel Bazaar + Hypixel items).
 */
object Croesus : Module(
    name = "Croesus",
    category = Category.DUNGEON,
    description = "Highlights profitable dungeon reward chests, tracks claimed runs, and guards against costly rerolls.",
) {
    private val highlightState = +BooleanSetting("Highlight State", true, desc = "Color-codes unopened, opened, and claimed Croesus run icons.")
    private val highlightProfitable = +BooleanSetting("Highlight Profitable", true, desc = "Highlights the best and second-best profitable dungeon chests.")
    private val hideClaimed = +BooleanSetting("Hide Claimed", true, desc = "Hides runs whose chests have already been claimed.")
    private val includeKey = +BooleanSetting("Include Key", false, desc = "Keep opened runs visible if a Dungeon Chest Key can still be used.").withDependency { hideClaimed.value }
    private val minimized = +BooleanSetting("Minimized", false, desc = "Shows only each chest's profit total instead of listing every item.")
    private val includeEssence = +BooleanSetting("Include Essence", true, desc = "Includes Wither/Undead essence value in chest profit calculations.")
    private val slotProfit = +BooleanSetting("Slot Profit", true, desc = "Draws estimated profit tags beneath each chest in the run menu.")
    private val profitBlacklist = +StringSetting("Profit Blacklist", "", length = 256, placeholder = "Mimic Fragment, DUNGEON_DISC_1", desc = "Comma-separated item names or IDs excluded from profit valuation.")
    private val rerollGuard = +BooleanSetting("Reroll Guard", true, desc = "Blocks rerolling a chest worth more than the threshold unless Ctrl is held.")
    private val rerollGuardThreshold = +NumberSetting("Reroll Guard Threshold", 5.0, 0.0..500.0, 0.5, desc = "Minimum chest profit (in millions of coins) that triggers the reroll guard.", unit = "M").withDependency { rerollGuard.value }

    private val openedHud = HUD("Opened Chests HUD", "Shows chests you opened with their profit after closing the menu.", true, 10, 120, 1f) { example ->
        val lines = if (example) SAMPLE_OPENED else openedLines
        if (lines.isEmpty() || (!example && mc.gui.screen() != null)) return@HUD 0 to 0
        var maxW = 0
        for ((i, line) in lines.withIndex()) {
            maxW = maxOf(maxW, textDim(line, 0, i * 9).first)
        }
        maxW to (lines.size * 9)
    }.withStateHash {
        if (openedLines.isEmpty() || mc.gui.screen() != null) 0L else System.identityHashCode(openedLines).toLong()
    }

    private val croesusChestHud = HUD("Croesus Chest HUD", "Displays all chest contents with prices, sorted by profit.", true, 10, 10, 1f) { example ->
        if (!example) return@HUD 0 to 0
        drawChests(sampleChests)
    }.withStateHash { 0L }.also { it.hud.enabled = true }

    private val chestCountHud = HUD("Chest Count HUD", "Displays your unclaimed Croesus chests out of 60.", true, 10, 80, 1f) { example ->
        if (example || DungeonUtils.inDungeons || LocationUtils.currentArea == Island.DungeonHub) {
            textDim(countText(), 0, 0)
        } else 0 to 0
    }.withStateHash {
        if (DungeonUtils.inDungeons || LocationUtils.currentArea == Island.DungeonHub) openedChests + 1L else 0L
    }

    private val chestWarningThreshold = +NumberSetting("Chest Warning Threshold", 55, 0..60, 1, desc = "Alerts once when unclaimed chests pass this count.").withDependency { chestCountHud.hud.enabled }

    private val refreshPrices = +ActionSetting("Refresh Prices", desc = "Fetches fresh bazaar and lowest-BIN price estimates.") {
        AdmMod.scope.launch {
            val ok = ItemWorth.forceRefresh()
            if (ok) modMessage("§aCroesus prices refreshed.")
            else modMessage("§cFailed to refresh Croesus prices.")
        }
    }

    internal enum class View { OTHER, MENU, RUN, REWARD_CHEST }

    internal class Reward(val name: String, val price: Double, val blacklisted: Boolean = false)

    internal class Chest(val title: Component, val rewards: List<Reward>, val profit: Double, val slot: Int) {
        val profitLine = "§8- §6Profit: ${if (profit >= 0) "§2+" else "§c"}${"%,.0f".format(Locale.ROOT, profit)}"
        val slotLabel = when {
            rewards.any { it.blacklisted } -> "§4"
            profit <= 0 -> "§c"
            profit <= 500_000 -> "§e"
            profit <= 10_000_000 -> "§a"
            else -> "§6"
        } + (if (profit < 0) "-" + ItemWorth.coins(-profit) else ItemWorth.coins(profit))
        var labelWidth = -1
        val rewardLines = Array(rewards.size) { "  §7${rewards[it].name}: §a${"%,.0f".format(Locale.ROOT, rewards[it].price)}" }
    }

    private class RunHead(val claimed: Boolean, val keyUsed: Boolean, val stateColor: Int, val kismetUsed: Boolean)
    private val NOT_A_RUN = RunHead(false, false, 0, false)

    private var viewScreen: Screen? = null
    private var view = View.OTHER
    private var scannedPriceEpoch = Int.MIN_VALUE
    private val runHeads = IdentityHashMap<ItemStack, RunHead>()

    private var chests: List<Chest> = emptyList()
    private var bestSlot = -1
    private var secondSlot = -1
    private val runChests = LinkedHashMap<Int, Chest>()
    private val rewardsBySlot = LinkedHashMap<Int, Reward>()
    private val costsBySlot = LinkedHashMap<Int, Double>()

    @Volatile private var openedLines: List<String> = emptyList()
    @Volatile private var openedChests = 0
    @Volatile private var alerted = false
    private var countedThisRun = false
    private var countShown = -1
    private var countLine = ""

    private var blacklistText = ""
    private var blacklistSet: Set<String> = emptySet()

    private const val MAX_CHESTS = 60
    private const val KEY_ID = "DUNGEON_CHEST_KEY"
    private const val KEY_NAME = "Dungeon Chest Key"
    private const val KISMET_NAME = "Kismet Feather"
    private const val OPEN_SLOT = 31
    private const val REROLL_SLOT = 50
    private const val UNCLAIMED_PREFIX = "Unclaimed chests:"
    private const val EXTRA_STATS = "> EXTRA STATS <"
    private const val WIPE_LINE = "Warning! The instance will close in 10s."

    private val MENU_TITLE_RE = Regex("""^(?:\(\d+/\d+\)\s*)?Croesus$""", RegexOption.IGNORE_CASE)
    private val RUN_TITLE_RE = Regex("""^(?:Master\s+(?:Mode\s+)?)?(?:The\s+)?Catacombs\s*-\s*Floor\s*[IVX\d]+$""", RegexOption.IGNORE_CASE)
    private val REWARD_CHEST_TITLE_RE = Regex("""^(?:Master\s+(?:Mode\s+)?)?(Wood|Iron|Gold|Diamond|Emerald|Obsidian|Bedrock)(?:\s+Chest)?$""", RegexOption.IGNORE_CASE)

    private val BOOK_LINE_RE = Regex("""^Enchanted Book\s*\(?([A-Za-z' -]+?)\s+([IVXLCDM]+|\d+)\)?$""", RegexOption.IGNORE_CASE)
    private val PET_LINE_RE = Regex("""^\[Lvl\s+\d+]\s+([A-Za-z ]+)$""", RegexOption.IGNORE_CASE)
    private val ESSENCE_LINE_RE = Regex("""^(\w+)\s+Essence\s*x(\d+)$""", RegexOption.IGNORE_CASE)
    private val SHARD_LINE_RE = Regex("""^([A-Za-z' ]+)\s+Shard(?:\s+x(\d+))?$""", RegexOption.IGNORE_CASE)
    private val COINS_LINE_RE = Regex("""([\d,]+)\s*Coins?""", RegexOption.IGNORE_CASE)

    private val ULTIMATES = setOf(
        "soul eater", "combo", "legion", "one for all", "rend", "bank", "swarm",
        "last stand", "wisdom", "no pain no gain", "ultimate wise", "ultimate jerry",
        "fatal tempo", "duplex", "chimera", "inferno", "flash", "refrigerate",
        "habanero tactics", "bobbin' time", "the one", "flowstate",
    )

    private val TIER_COLORS = mapOf(
        TextColor.WHITE.value to "COMMON",
        TextColor.GREEN.value to "UNCOMMON",
        TextColor.BLUE.value to "RARE",
        TextColor.DARK_PURPLE.value to "EPIC",
        TextColor.GOLD.value to "LEGENDARY",
        TextColor.LIGHT_PURPLE.value to "MYTHIC",
    )

    private val SAMPLE_OPENED = listOf(
        "§fBedrock Chest§7: §2+12,500,000",
        "§fObsidian Chest§7: §c-450,000",
    )

    private val sampleChests by lazy {
        listOf(
            Chest(
                Component.literal("Bedrock"),
                listOf(
                    Reward("Enchanted Book (One For All V)", 85_000_000.0),
                    Reward("Wither Catalyst", 12_000_000.0),
                    Reward("Necron's Handle", 550_000_000.0),
                ),
                632_000_000.0,
                0,
            ),
            Chest(
                Component.literal("Obsidian"),
                listOf(
                    Reward("Enchanted Book (Legion V)", 45_000_000.0),
                    Reward("Wither Blood", 8_500_000.0),
                ),
                46_500_000.0,
                1,
            ),
        )
    }

    init {
        SlotPlan.register(object : SlotPlan.Provider {
            override val name = "Croesus"
            override fun epoch(screen: AbstractContainerScreen<*>): Long {
                if (!enabled) return 0L
                val v = viewOf(screen)
                if (v == View.OTHER) return 0L
                ItemWorth.ensurePricesFresh()
                val pe = ItemWorth.priceEpoch()
                if ((v == View.RUN || v == View.REWARD_CHEST) && (chests.isEmpty() || pe != scannedPriceEpoch)) {
                    scanMenu(screen, v, pe)
                }
                var e = (v.ordinal + 1).toLong()
                e = e * 31L + pe
                e = e * 31L + (if (hideClaimed.value) 1 else 0) +
                    (if (includeKey.value) 2 else 0) +
                    (if (highlightState.value) 4 else 0) +
                    (if (highlightProfitable.value) 8 else 0)
                return (e * 31L + bestSlot) * 31L + secondSlot
            }

            override fun decorate(
                screen: AbstractContainerScreen<*>,
                slot: net.minecraft.world.inventory.Slot,
                stack: ItemStack,
                out: SlotPlan.Deco,
            ) {
                if (!enabled || stack.isEmpty) return
                when (viewOf(screen)) {
                    View.MENU -> {
                        val head = runHeads.getOrPut(stack) { readRunHead(stack) }
                        if (head === NOT_A_RUN) return
                        if (hideClaimed.value && head.claimed && (!includeKey.value || head.keyUsed)) {
                            out.hide = true
                            return
                        }
                        if (highlightState.value) out.fill(0, 0, 16, 16, head.stateColor)
                        if (head.kismetUsed) out.outline(Colors.MINECRAFT_AQUA.rgba)
                    }
                    View.RUN -> {
                        if (!highlightProfitable.value) return
                        val color = when (slot.index) {
                            bestSlot -> Colors.MINECRAFT_DARK_GREEN.rgba
                            secondSlot -> Colors.MINECRAFT_YELLOW.rgba
                            else -> return
                        }
                        out.fill(0, 0, 16, 16, color)
                    }
                    View.REWARD_CHEST -> {
                        if (!highlightProfitable.value || slot.index != OPEN_SLOT) return
                        val chest = chests.singleOrNull() ?: return
                        val color = if (chest.profit > 0.0) Colors.MINECRAFT_DARK_GREEN.rgba else Colors.MINECRAFT_RED.rgba
                        out.fill(0, 0, 16, 16, color)
                    }
                    else -> {}
                }
            }
        })

        on<SetSlotEvent> {
            val screen = mc.gui.screen() ?: return@on
            when (viewOf(screen)) {
                View.REWARD_CHEST -> if (slotIndex <= 40) readRewardSlot(slotIndex, itemStack)
                View.RUN -> if (slotIndex <= 26) readRunSlot(slotIndex, itemStack)
                else -> {}
            }
        }

        on<ContainerContentsEvent> {
            val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return@on
            val v = viewOf(screen)
            if (v == View.RUN || v == View.REWARD_CHEST) {
                scanMenu(screen, v, ItemWorth.priceEpoch())
            }
        }

        on<GuiEvent.DrawTooltip> {
            if (!enabled || (!croesusChestHud.hud.enabled && !slotProfit.value)) return@on
            val v = viewOf(screen)
            if (v != View.RUN && v != View.REWARD_CHEST) return@on
            ItemWorth.ensurePricesFresh()
            val container = screen as? AbstractContainerScreen<*>
            val pe = ItemWorth.priceEpoch()
            if (container != null && (chests.isEmpty() || pe != scannedPriceEpoch)) {
                scanMenu(container, v, pe)
            }
            if (slotProfit.value && (v == View.RUN || v == View.REWARD_CHEST) && container != null) {
                drawSlotLabels(container, guiGraphics)
            }
            if (croesusChestHud.hud.enabled && chests.isNotEmpty()) {
                adm.ec.features.ModuleManager.syncHudPlacement(croesusChestHud)
                guiGraphics.drawAtHud(croesusChestHud.hud) { drawChests(chests) }
            }
        }

        on<GuiEvent.SlotClick> {
            if (!enabled) return@on
            if (viewOf(screen) != View.REWARD_CHEST) return@on
            val container = screen as? AbstractContainerScreen<*> ?: return@on
            val pe = ItemWorth.priceEpoch()
            if (chests.isEmpty() || pe != scannedPriceEpoch) {
                scanMenu(container, View.REWARD_CHEST, pe)
            }
            val chest = chests.singleOrNull() ?: return@on
            val clickedStack = container.menu.slots.getOrNull(slotId)?.item
            val clickedName = clickedStack?.hoverName?.string?.noControlCodes.orEmpty()

            if (slotId == OPEN_SLOT || clickedName.contains("Open Reward Chest", ignoreCase = true)) {
                recordOpened(container.title.string.noControlCodes, chest.profit)
                return@on
            }

            if (slotId == REROLL_SLOT || clickedName.contains("Reroll", ignoreCase = true)) {
                val threshold = rerollGuardThreshold.value * 1_000_000.0
                if (shouldBlockReroll(rerollGuard.value, threshold, chest.profit, mc.hasControlDown())) {
                    val loreLines = clickedStack?.loreString?.map { it.noControlCodes.trim() }.orEmpty()
                    val ready = loreLines.isEmpty() || loreLines.any { it.contains("Click to reroll", ignoreCase = true) }
                    if (ready) {
                        cancel()
                        modMessage("§cReroll blocked: this chest is worth §6${"%,.0f".format(Locale.ROOT, chest.profit)}§c. Hold Ctrl to reroll.")
                    }
                }
            }
        }

        on<ScreenCloseEvent> {
            clearMenuState()
        }

        on<LevelEvent.Load> {
            countedThisRun = false
            openedLines = emptyList()
            clearMenuState()
        }

        onReceive<ClientboundPlayerInfoUpdatePacket> {
            val area = LocationUtils.currentArea
            if (area !== Island.Dungeon && area !== Island.DungeonHub && area !== Island.Unknown && area !== Island.SinglePlayer) return@onReceive
            val acts = actions()
            if (!acts.contains(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME) && !acts.contains(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER)) return@onReceive
            for (entry in entries()) {
                val line = entry.displayName?.string?.noControlCodes?.trim() ?: continue
                val idx = line.indexOf(UNCLAIMED_PREFIX, ignoreCase = true)
                if (idx < 0) continue
                val digits = line.substring(idx + UNCLAIMED_PREFIX.length).trim().takeWhile { it in '0'..'9' }
                val count = digits.toIntOrNull() ?: continue
                setChestCount(count)
            }
        }

        on<MessageEvent.Chat> {
            val clean = text.trim()
            if (clean.endsWith(EXTRA_STATS) && DungeonUtils.inBoss && !countedThisRun) {
                countedThisRun = true
                setChestCount(openedChests + 1)
            } else if (clean == WIPE_LINE && countedThisRun) {
                countedThisRun = false
                setChestCount(openedChests - 1)
            }
        }
    }

    internal fun classifyView(rawTitle: String?): View {
        val title = rawTitle?.noControlCodes?.trim() ?: return View.OTHER
        if (title.isEmpty()) return View.OTHER
        return when {
            REWARD_CHEST_TITLE_RE.matches(title) -> View.REWARD_CHEST
            RUN_TITLE_RE.matches(title) -> View.RUN
            MENU_TITLE_RE.matches(title) -> View.MENU
            else -> View.OTHER
        }
    }

    internal fun shouldBlockReroll(guardOn: Boolean, thresholdCoins: Double, profitCoins: Double, ctrlDown: Boolean): Boolean =
        guardOn && thresholdCoins > 0.0 && !ctrlDown && profitCoins >= thresholdCoins

    internal fun parseBlacklist(raw: String): Set<String> =
        if (raw.isBlank()) emptySet()
        else raw.split(',').map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.toSet()

    private fun currentBlacklist(): Set<String> {
        val raw = profitBlacklist.value
        if (raw != blacklistText) {
            blacklistText = raw
            blacklistSet = parseBlacklist(raw)
        }
        return blacklistSet
    }

    private fun isBlacklisted(name: String, id: String?, set: Set<String> = currentBlacklist()): Boolean {
        if (set.isEmpty()) return false
        val low = name.lowercase(Locale.ROOT)
        return low in set || (id != null && id.lowercase(Locale.ROOT) in set)
    }

    /**
     * Prices a single reward line from a Croesus chest lore.
     * Returns `(price, blacklisted)`.
     */
    internal fun priceContentLine(
        cleanLine: String,
        styled: Component? = null,
        includeEssence: Boolean = this.includeEssence.value,
        blacklist: Set<String> = currentBlacklist(),
    ): Pair<Double, Boolean> {
        val line = cleanLine.trim()
        if (line.isEmpty()) return 0.0 to false
        if (isBlacklisted(line, null, blacklist)) return 0.0 to true

        PET_LINE_RE.matchEntire(line)?.let { m ->
            val petType = m.groupValues[1].trim().uppercase(Locale.ROOT).replace(' ', '_')
            val tier = styled?.let(::petTier) ?: return 0.0 to false
            return (ItemWorth.petPrice(petType, tier) ?: 0.0) to false
        }

        BOOK_LINE_RE.matchEntire(line)?.let { m ->
            val name = m.groupValues[1].trim()
            val lvl = romanToInt(m.groupValues[2].trim())
            if (lvl > 0) {
                val isUlt = name.lowercase(Locale.ROOT) in ULTIMATES
                return (ItemWorth.bookPriceByName(name, lvl, isUlt) ?: 0.0) to false
            }
        }

        ESSENCE_LINE_RE.matchEntire(line)?.let { m ->
            if (!includeEssence) return 0.0 to false
            val ess = m.groupValues[1].uppercase(Locale.ROOT)
            val qty = m.groupValues[2].toDoubleOrNull() ?: 1.0
            val each = ItemWorth.price("ESSENCE_$ess") ?: 0.0
            return (each * qty) to false
        }

        SHARD_LINE_RE.matchEntire(line)?.let { m ->
            val shard = m.groupValues[1].trim().uppercase(Locale.ROOT).replace(' ', '_').replace("'S", "")
            val qty = m.groupValues[2].toDoubleOrNull() ?: 1.0
            val each = ItemWorth.price("SHARD_$shard") ?: 0.0
            return (each * qty) to false
        }

        val stripped = line.removePrefix("Shiny ").trim()
        ItemWorth.idForName(stripped)?.let { id ->
            if (isBlacklisted(line, id, blacklist)) return 0.0 to true
            ItemWorth.price(id)?.let { return it to false }
        }

        val fallbackId = stripped.uppercase(Locale.ROOT).replace("'", "").replace(" -", "").replace(' ', '_')
        if (isBlacklisted(line, fallbackId, blacklist)) return 0.0 to true
        return (ItemWorth.price(fallbackId) ?: 0.0) to false
    }

    private fun clearMenuState() {
        viewScreen = null
        view = View.OTHER
        scannedPriceEpoch = Int.MIN_VALUE
        bestSlot = -1
        secondSlot = -1
        chests = emptyList()
        runChests.clear()
        rewardsBySlot.clear()
        costsBySlot.clear()
        runHeads.clear()
    }

    private fun viewOf(screen: Screen?): View {
        if (screen !== viewScreen) {
            viewScreen = screen
            runHeads.clear()
            scannedPriceEpoch = Int.MIN_VALUE
            bestSlot = -1
            secondSlot = -1
            chests = emptyList()
            runChests.clear()
            rewardsBySlot.clear()
            costsBySlot.clear()
            view = classifyView(screen?.title?.string)
        }
        return view
    }

    private fun scanMenu(screen: AbstractContainerScreen<*>, v: View, pe: Int) {
        scannedPriceEpoch = pe
        runChests.clear()
        rewardsBySlot.clear()
        costsBySlot.clear()
        val slots = screen.menu.slots
        val limit = when (v) {
            View.RUN -> minOf(slots.size, 27)
            View.REWARD_CHEST -> minOf(slots.size, 41)
            else -> return
        }
        for (i in 0 until limit) {
            val stack = slots[i].item
            if (v == View.RUN) readRunSlot(i, stack)
            else readRewardSlot(i, stack)
        }
    }

    private fun readRunHead(stack: ItemStack): RunHead {
        val name = stack.hoverName.string.noControlCodes.trim()
        if (name != "The Catacombs" && name != "Master Mode The Catacombs") return NOT_A_RUN
        val lore = stack.lore
        var noMore = false
        var opened = false
        for (line in lore) {
            val s = line.string.noControlCodes.trim()
            if (s.equals("No more chests to open!", ignoreCase = true)) noMore = true
            else if (s.startsWith("Opened Chest:", ignoreCase = true)) opened = true
        }
        val color = when {
            noMore -> Colors.MINECRAFT_RED.rgba
            opened -> Colors.MINECRAFT_GOLD.rgba
            else -> Colors.MINECRAFT_GREEN.rgba
        }
        return RunHead(
            claimed = noMore || opened,
            keyUsed = struckThrough(KEY_NAME, lore),
            stateColor = color,
            kismetUsed = struckThrough(KISMET_NAME, lore),
        )
    }

    private fun struckThrough(target: String, lore: List<Component>): Boolean {
        for (line in lore) {
            if (line.string.contains("§m") && line.string.noControlCodes.contains(target, ignoreCase = true)) return true
            if (line.style.isStrikethrough && line.string.noControlCodes.contains(target, ignoreCase = true)) return true
            for (part in line.siblings) {
                if (part.style.isStrikethrough && part.string.noControlCodes.contains(target, ignoreCase = true)) return true
            }
        }
        return false
    }

    private fun readRunSlot(slot: Int, stack: ItemStack) {
        val chest = if (stack.isEmpty || (stack.item != Items.PLAYER_HEAD && stack.item != Items.CHEST)) null else readRunChest(slot, stack)
        if (chest == null) runChests.remove(slot) else runChests[slot] = chest
        rebuildRunRanking()
    }

    private fun rebuildRunRanking() {
        val sorted = runChests.values.sortedByDescending { it.profit }
        chests = sorted
        bestSlot = sorted.getOrNull(0)?.takeIf { it.profit > 0.0 }?.slot ?: -1
        secondSlot = sorted.getOrNull(1)?.takeIf { it.profit > 0.0 }?.slot ?: -1
    }

    private fun readRunChest(slot: Int, stack: ItemStack): Chest? {
        val styledLore = stack.lore
        val cleanLore = styledLore.map { it.string.noControlCodes }
        val contentsIdx = cleanLore.indexOfFirst { it.trim().equals("Contents", ignoreCase = true) }
        if (contentsIdx < 0) return null
        val first = contentsIdx + 1
        var end = cleanLore.size
        for (i in first until cleanLore.size) {
            val t = cleanLore[i].trim()
            if (t.isEmpty() || t.equals("Cost", ignoreCase = true)) {
                end = i
                break
            }
        }
        if (end < first) return null

        var cost = 0.0
        for (i in end until minOf(cleanLore.size, end + 8)) {
            val t = cleanLore[i].trim()
            COINS_LINE_RE.find(t)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()?.let { cost += it }
            if (t.equals(KEY_NAME, ignoreCase = true)) cost += ItemWorth.price(KEY_ID) ?: 0.0
        }

        val bl = currentBlacklist()
        var total = 0.0
        val rewards = ArrayList<Reward>(end - first)
        for (i in first until end) {
            val line = cleanLore[i].trim()
            if (line.isEmpty()) continue
            val (price, blacklisted) = priceContentLine(line, styledLore.getOrNull(i), includeEssence.value, bl)
            if (!blacklisted) total += price
            rewards += Reward(line, price, blacklisted)
        }
        return Chest(stack.hoverName, rewards, total - cost, slot)
    }

    private fun readRewardSlot(slot: Int, stack: ItemStack) {
        if (stack.isEmpty || stack.item == Items.CHEST) {
            rewardsBySlot.remove(slot)
            costsBySlot.remove(slot)
            if (!stack.isEmpty) {
                var cost = 0.0
                var found = false
                for (line in stack.loreString) {
                    val clean = line.noControlCodes.trim()
                    COINS_LINE_RE.find(clean)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()?.let {
                        cost += it
                        found = true
                    }
                    if (clean.equals(KEY_NAME, ignoreCase = true)) {
                        cost += ItemWorth.price(KEY_ID) ?: 0.0
                        found = true
                    }
                }
                if (found) costsBySlot[slot] = cost
            }
        } else {
            costsBySlot.remove(slot)
            val reward = if (stack.item == Items.ENCHANTED_BOOK) bookReward(stack) else stackReward(stack)
            if (reward == null) rewardsBySlot.remove(slot) else rewardsBySlot[slot] = reward
        }

        var profit = 0.0
        for (r in rewardsBySlot.values) if (!r.blacklisted) profit += r.price
        chests = if (rewardsBySlot.isEmpty() && costsBySlot.isEmpty()) {
            emptyList()
        } else {
            listOf(Chest(viewScreen?.title ?: Component.literal("§eChest"), rewardsBySlot.values.toList(), profit - costsBySlot.values.sum(), OPEN_SLOT))
        }
    }

    private fun bookReward(stack: ItemStack): Reward? {
        val name = stack.hoverName.string.noControlCodes.trim()
        if (isBlacklisted(name, null)) return Reward(name, 0.0, true)
        val enchants = stack.customData.getCompoundOrEmpty("enchantments")
        if (enchants.size() == 0) return null
        var total = 0.0
        for (ench in enchants.keySet()) {
            val lvl = enchants.getInt(ench).orElse(0)
            if (lvl <= 0) continue
            val isUlt = ench.startsWith("ultimate_", ignoreCase = true) || ench.replace('_', ' ').lowercase(Locale.ROOT) in ULTIMATES
            total += ItemWorth.bookPriceByName(ench, lvl, isUlt) ?: 0.0
        }
        return if (total > 0.0) Reward(name, total) else null
    }

    private fun stackReward(stack: ItemStack): Reward? {
        val name = stack.hoverName.string.noControlCodes.trim()
        val id = stack.itemId
        if (isBlacklisted(name, id)) return Reward(name, 0.0, true)
        if (id == "PET") return ItemWorth.petPrice(stack)?.let { Reward(name, it) }
        ESSENCE_LINE_RE.matchEntire(name)?.let { m ->
            if (!includeEssence.value) return null
            val ess = m.groupValues[1].uppercase(Locale.ROOT)
            val qty = m.groupValues[2].toDoubleOrNull() ?: 1.0
            val each = ItemWorth.price("ESSENCE_$ess") ?: return null
            return Reward(name, each * qty)
        }
        SHARD_LINE_RE.matchEntire(name)?.let { m ->
            val shard = m.groupValues[1].trim().uppercase(Locale.ROOT).replace(' ', '_').replace("'S", "")
            val qty = m.groupValues[2].toDoubleOrNull() ?: 1.0
            val each = ItemWorth.price("SHARD_$shard") ?: return null
            return Reward(name, each * qty)
        }
        val key = id.ifEmpty { ItemWorth.idForName(name.removePrefix("Shiny ").trim()) ?: "" }
        if (key.isEmpty()) return null
        return ItemWorth.price(key)?.let { Reward(name, it) }
    }

    private fun petTier(line: Component): String? {
        var color: Int? = null
        line.visit(FormattedText.StyledContentConsumer<Unit> { style, piece ->
            var current = style.color?.value
            var i = 0
            while (i < piece.length) {
                val c = piece[i]
                if (c == '§' && i + 1 < piece.length) {
                    ChatFormatting.getByCode(piece[i + 1])?.let { TextColor.fromLegacyFormat(it) }?.let { current = it.value }
                    i += 2
                    continue
                }
                if (c.isLetter()) color = current
                i++
            }
            Optional.empty()
        }, Style.EMPTY)
        return TIER_COLORS[color ?: return null]
    }

    private fun recordOpened(title: String, profit: Double) {
        val line = "§f$title§7: ${if (profit >= 0) "§2+" else "§c"}${"%,.0f".format(Locale.ROOT, profit)}"
        openedLines = (openedLines + line).takeLast(10)
    }

    private fun setChestCount(n: Int) {
        openedChests = n.coerceIn(0, MAX_CHESTS)
        if (openedChests <= chestWarningThreshold.value) alerted = false
        else if (!alerted) {
            alerted = true
            setTitle("§cChest limit reached!", "§e$openedChests/$MAX_CHESTS unclaimed", fadeIn = 2, stay = 35, fadeOut = 6)
        }
    }

    private fun countText(): String {
        val n = openedChests
        if (n != countShown) {
            countShown = n
            val color = when {
                n >= MAX_CHESTS * 3 / 4 -> "§4"
                n >= MAX_CHESTS / 2 -> "§c"
                n >= MAX_CHESTS / 4 -> "§e"
                else -> "§a"
            }
            countLine = "§6Chests: $color$n§7/$MAX_CHESTS"
        }
        return countLine
    }

    private fun drawSlotLabels(screen: AbstractContainerScreen<*>, graphics: GuiGraphicsExtractor) {
        val slots = screen.menu.slots
        val pose = graphics.pose()
        val font = mc.font
        val list = chests
        for (chest in list) {
            val slot = slots.getOrNull(chest.slot) ?: continue
            val label = chest.slotLabel
            if (chest.labelWidth < 0) chest.labelWidth = font.width(label)
            pose.pushMatrix()
            try {
                pose.translate(screen.leftPos + slot.x + 8f - chest.labelWidth / 4f, screen.topPos + slot.y + 17f)
                pose.scale(0.5f, 0.5f)
                graphics.text(font, label, 0, 0, -1, true)
            } finally {
                pose.popMatrix()
            }
        }
    }

    private fun GuiGraphicsExtractor.drawChests(list: List<Chest>): Pair<Int, Int> {
        val font = mc.font
        val nameWidth = font.width("Diamond ")
        val full = !minimized.value
        var y = 0
        var width = 0
        for (chest in list) {
            text(font, chest.title.visualOrderText, 0, y, -1, true)
            val w = nameWidth + textDim(chest.profitLine, nameWidth, y).first
            if (w > width) width = w
            y += 9
            if (full) {
                for (line in chest.rewardLines) {
                    val dim = textDim(line, 0, y)
                    if (dim.first > width) width = dim.first
                    y += dim.second
                }
            }
            y += 2
        }
        return width to y
    }
}
