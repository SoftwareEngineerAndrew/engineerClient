package adm.ec.features.dungeon

import adm.ec.AdmMod
import adm.ec.events.GuiEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.impl.ActionSetting
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.utils.formatNumber
import adm.ec.utils.loreString
import adm.ec.utils.modMessage
import adm.ec.utils.network.WebUtils
import adm.ec.utils.noControlCodes
import kotlinx.coroutines.launch
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.item.ItemStack
import java.util.concurrent.ConcurrentHashMap

object Croesus : Module(
    name = "Croesus",
    category = Category.DUNGEON,
    description = "Highlights profitable dungeon reward chests, tracks claimed runs, and guards against costly rerolls.",
) {
    private val highlightState = +BooleanSetting("Highlight State", true, desc = "Color-codes unopened, opened, and claimed Croesus run icons.")
    private val highlightProfitable = +BooleanSetting("Highlight Profitable", true, desc = "Highlights the most profitable dungeon chest in the reward view.")
    private val hideClaimed = +BooleanSetting("Hide Claimed", false, desc = "Dims or hides runs whose chests have already been claimed.")
    private val includeKey = +BooleanSetting("Include Key", true, desc = "Subtracts Kismet Feather / Dungeon Chest Key cost when calculating profit.")
    private val minimized = +BooleanSetting("Minimized", false, desc = "Uses compact formatting for chest profit overlays.")
    private val includeEssence = +BooleanSetting("Include Essence", true, desc = "Includes Wither/Undead essence value in chest profit calculations.")
    private val slotProfit = +BooleanSetting("Slot Profit", true, desc = "Draws estimated profit tags directly onto chest slots.")
    private val profitBlacklist = +StringSetting("Profit Blacklist", "", length = 256, placeholder = "comma-separated item names", desc = "Comma-separated items excluded from profit valuation.")
    private val rerollGuard = +BooleanSetting("Reroll Guard", true, desc = "Warns before rerolling a chest that exceeds the warning threshold.")
    private val chestWarningThreshold = +NumberSetting("Chest Warning Threshold", 5.0, 0.0..500.0, 0.5, desc = "Minimum chest profit (in millions of coins) that triggers the reroll guard.", unit = "M")
    private val refreshPrices = +ActionSetting("Refresh Prices", desc = "Fetches fresh bazaar and auction price estimates.") {
        refreshMarketPrices(manual = true)
    }

    private val bazaarSellPrices = ConcurrentHashMap<String, Double>()
    @Volatile private var refreshing = false
    @Volatile private var lastRefreshMs = 0L

    private const val BAZAAR_ENDPOINT = "https://api.hypixel.net/v2/skyblock/bazaar"
    private const val DEFAULT_CHEST_KEY_COST = 1_100_000.0
    private const val DEFAULT_ESSENCE_PRICE = 1_500.0

    init {
        on<GuiEvent.DrawSlot> {
            val container = screen as? AbstractContainerScreen<*> ?: return@on
            val title = container.title.string.noControlCodes
            if (!isCroesusScreen(title) && !isChestScreen(title)) return@on
            val stack = slot.item
            if (stack.isEmpty) return@on

            val x = slot.x
            val y = slot.y

            if (isCroesusScreen(title)) {
                val lore = stack.loreString.map { it.noControlCodes }
                val state = parseRunState(lore)
                if (highlightState.value) {
                    val overlay = when (state) {
                        RunState.UNOPENED -> 0x5555FF55
                        RunState.OPENED -> 0x55FFAA00
                        RunState.CLAIMED -> if (hideClaimed.value) 0xCC111111.toInt() else 0x44888888
                        RunState.NONE -> 0
                    }
                    if (overlay != 0) graphics.fill(x, y, x + 16, y + 16, overlay)
                }
            } else if (isChestScreen(title) && (highlightProfitable.value || slotProfit.value)) {
                val profit = estimateChestProfit(stack) ?: return@on
                if (highlightProfitable.value) {
                    val col = when {
                        profit >= chestWarningThreshold.value * 1_000_000.0 -> 0x66FF55FF
                        profit > 0 -> 0x5555FF55
                        else -> 0x44FF5555
                    }
                    graphics.fill(x, y, x + 16, y + 16, col)
                }
                if (slotProfit.value) {
                    val text = if (minimized.value) formatCompact(profit) else formatNumber(profit)
                    val color = if (profit >= 0) 0xFF55FF55.toInt() else 0xFFFF5555.toInt()
                    graphics.text(mc.font, text, x, y + 8, color, true)
                }
            }
        }

        on<GuiEvent.SlotClick> {
            if (!rerollGuard.value) return@on
            val container = screen as? AbstractContainerScreen<*> ?: return@on
            val title = container.title.string.noControlCodes
            if (!isChestScreen(title)) return@on
            val clicked = container.menu.slots.getOrNull(slotId)?.item ?: return@on
            if (!clicked.hoverName.string.noControlCodes.contains("Reroll", ignoreCase = true)) return@on

            val bestProfit = container.menu.slots
                .mapNotNull { estimateChestProfit(it.item) }
                .maxOrNull() ?: 0.0
            val threshold = chestWarningThreshold.value * 1_000_000.0
            if (bestProfit >= threshold && threshold > 0.0) {
                cancel()
                modMessage("§cReroll Guard blocked reroll: chest has ${formatNumber(bestProfit)} profit!")
            }
        }
    }

    private enum class RunState { UNOPENED, OPENED, CLAIMED, NONE }

    private fun isCroesusScreen(title: String): Boolean =
        title.equals("Croesus", ignoreCase = true) || title.contains("The Catacombs", ignoreCase = true) && title.contains("Croesus", ignoreCase = true)

    private fun isChestScreen(title: String): Boolean =
        (title.contains("Catacombs", ignoreCase = true) && title.contains("Chest", ignoreCase = true)) ||
            title.equals("Wood Chest", ignoreCase = true) ||
            title.equals("Gold Chest", ignoreCase = true) ||
            title.equals("Diamond Chest", ignoreCase = true) ||
            title.equals("Emerald Chest", ignoreCase = true) ||
            title.equals("Obsidian Chest", ignoreCase = true) ||
            title.equals("Bedrock Chest", ignoreCase = true)

    private fun parseRunState(lore: List<String>): RunState {
        if (lore.any { it.contains("No more chests", ignoreCase = true) || it.contains("Claimed", ignoreCase = true) }) {
            return RunState.CLAIMED
        }
        if (lore.any { it.contains("Opened Chest:", ignoreCase = true) }) {
            return RunState.OPENED
        }
        if (lore.any { it.contains("Click to view", ignoreCase = true) || it.contains("Unopened", ignoreCase = true) }) {
            return RunState.UNOPENED
        }
        return RunState.NONE
    }

    private fun estimateChestProfit(stack: ItemStack): Double? {
        val lore = stack.loreString.map { it.noControlCodes }
        if (lore.none { it.contains("Cost", ignoreCase = true) }) return null
        val blacklist = profitBlacklist.value
            .split(',')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()

        var cost = 0.0
        var value = 0.0
        var inContents = false

        for (line in lore) {
            val trimmed = line.trim()
            if (trimmed.equals("Contents", ignoreCase = true)) {
                inContents = true
                continue
            }
            if (trimmed.equals("Cost", ignoreCase = true)) {
                inContents = false
                continue
            }
            val coinMatch = COIN_RE.find(trimmed)
            if (!inContents && coinMatch != null) {
                cost += coinMatch.groupValues[1].replace(",", "").toDoubleOrNull() ?: 0.0
                continue
            }
            if (inContents && trimmed.isNotEmpty()) {
                val lower = trimmed.lowercase()
                if (blacklist.any { lower.contains(it) }) continue
                if (trimmed.contains("Essence", ignoreCase = true)) {
                    if (includeEssence.value) {
                        val qty = ESSENCE_RE.find(trimmed)?.groupValues?.get(1)?.toDoubleOrNull() ?: 1.0
                        value += qty * DEFAULT_ESSENCE_PRICE
                    }
                    continue
                }
                val key = lower.replace(Regex("[^a-z0-9]+"), "_").trim('_')
                val bz = bazaarSellPrices[key]
                if (bz != null) value += bz
            }
        }

        if (includeKey.value && lore.any { it.contains("Dungeon Chest Key", ignoreCase = true) }) {
            cost += bazaarSellPrices["dungeon_chest_key"] ?: DEFAULT_CHEST_KEY_COST
        }
        return value - cost
    }

    private fun formatCompact(v: Double): String {
        val abs = kotlin.math.abs(v)
        val sign = if (v < 0) "-" else ""
        return when {
            abs >= 1_000_000 -> "${sign}${(abs / 1_000_000).toInt()}M"
            abs >= 1_000 -> "${sign}${(abs / 1_000).toInt()}K"
            else -> "${sign}${abs.toInt()}"
        }
    }

    fun refreshMarketPrices(manual: Boolean = false) {
        val now = System.currentTimeMillis()
        if (refreshing || (!manual && now - lastRefreshMs < 60_000L)) return
        refreshing = true
        lastRefreshMs = now
        AdmMod.scope.launch {
            try {
                val result = WebUtils.fetchJson(BAZAAR_ENDPOINT)
                result.onSuccess { root ->
                    val products = root.takeIf { it.isJsonObject }?.asJsonObject?.get("products")?.takeIf { it.isJsonObject }?.asJsonObject
                    if (products != null) {
                        var count = 0
                        for ((id, elem) in products.entrySet()) {
                            val quick = elem.takeIf { it.isJsonObject }?.asJsonObject?.get("quick_status")?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                            val sellPrice = quick.get("sellPrice")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble ?: continue
                            bazaarSellPrices[id.lowercase()] = sellPrice
                            count++
                        }
                        if (manual) modMessage("§aCroesus refreshed $count bazaar prices.")
                    }
                }.onFailure {
                    if (manual) modMessage("§cFailed to refresh Croesus prices: ${it.message}")
                }
            } finally {
                refreshing = false
            }
        }
    }

    private val COIN_RE = Regex("""([\d,]+)\s*Coins?""", RegexOption.IGNORE_CASE)
    private val ESSENCE_RE = Regex("""x(\d+)""", RegexOption.IGNORE_CASE)
}
