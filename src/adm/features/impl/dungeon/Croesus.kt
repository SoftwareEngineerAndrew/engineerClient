package com.adm.features.impl.dungeon

import com.adm.AdmMod
import com.adm.AdmMod.scope
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.Module
import com.adm.utils.*
import com.adm.utils.network.WebUtils.fetchJson
import com.adm.utils.render.*
import com.adm.utils.skyblock.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.skyblock.ItemWorth
import kotlinx.coroutines.launch
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.chat.*
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.world.item.*
import java.util.*

object Croesus : Module("Croesus", description = "Enhances the Croesus chest menu with profit calculations and highlights.") {
    private val highlightState by BooleanSetting("Highlight State", true, desc = "Highlights chests in the Croesus menu based on their claim status.")
    private val highlightProfitable by BooleanSetting("Highlight Profitable", true, desc = "Highlights the most and 2nd most profitable chests.")
    private val hideClaimed by BooleanSetting("Hide Claimed", true, desc = "Hides chests that have already been claimed.")
    private val includeKey by BooleanSetting("Include Key", desc = "Count Dungeon Chest Key as unclaimed.").withDependency { hideClaimed }
    private val minimized by BooleanSetting("Minimized", false, desc = "Only display profit for each chest instead of all items.")
    private val includeEssence by BooleanSetting("Include Essence", true, desc = "Counts essence in chest profit.")
    private val slotProfit by BooleanSetting("Slot Profit", false, desc = "Shows each chest's profit under it in the run's chest menu.")
    private val blacklist by StringSetting("Profit Blacklist", "", 256, desc = "Item names or ids counted as worth nothing, comma separated.", placeholder = "Mimic Fragment, DUNGEON_DISC_1")
    private val rerollGuard by NumberSetting("Reroll Guard", 5, 0..100, desc = "Blocks rerolling a chest worth more than this; hold Ctrl to reroll anyway. 0 is off.", unit = "M")

    private val openedHud by HUD("Opened Chests HUD", "The chests you opened, with their profit, after the menu closes.") { ex ->
        val lines = if (ex) sampleOpened else openedLines; if (lines.isEmpty() || !ex && mc.gui.screen() != null) return@HUD 0 to 0
        var w = 0; for (i in lines.indices) w = maxOf(w, textDim(lines[i], 0, i * 9).first); w to lines.size * 9
    }.withStateHash { if (openedLines.isEmpty() || mc.gui.screen() != null) 0L else System.identityHashCode(openedLines).toLong() }

    private val croesusHud by HUD("Croesus Chest HUD", "Displays all chest contents with prices, sorted by profit.") { if (!it) 0 to 0 else drawChests(sampleChests) }.withStateHash { 0L }
    private val chestCount by HUD("Chest Count HUD", "Displays the number of chests opened in the current Croesus session.") {
        if (it || DungeonUtils.inDungeons || LocationUtils.currentArea == Island.DungeonHub) textDim(countText(), 0, 0) else 0 to 0
    }.withStateHash { if (DungeonUtils.inDungeons || LocationUtils.currentArea == Island.DungeonHub) openedChests + 1L else 0L }
    private val chestWarning by NumberSetting("Chest Warning Threshold", 55, 0..60, desc = "Alerts once when your unclaimed chests pass this count.").withDependency { chestCount.enabled }
    private val refresh by ActionSetting("Refresh Prices", desc = "Manually refresh the cached prices used for profit calculations.") { scope.launch { loadPrices(); modMessage("§aCroesus prices refreshed.") } }

    var cachedPrices = emptyMap<String, Double>()
    private const val KEY = "Dungeon Chest Key"; private const val KEY_ID = "DUNGEON_CHEST_KEY"; private const val UNCLAIMED = " Unclaimed chests: "
    private val EXTRA_STATS = " ".repeat(29) + "> EXTRA STATS <"
    private val rewardChestTitle = Regex("^(Wood|Iron|Gold|Diamond|Emerald|Obsidian|Bedrock)(?: Chest)?$")
    private val menuTitle = Regex("^(?:\\(\\d+/\\d+\\) )?Croesus$")
    private val runTitle = Regex("^(?:Master )?Catacombs - ([FloorVI\\d ]*)$")
    private val bookLine = Regex("^Enchanted Book \\(?([\\w ]+) (\\w+)\\)$"); private val bookData = Regex("^\\{([a-zA-Z0-9_]+):(\\d+)}$")
    private val essenceLine = Regex("^(\\w+) Essence x(\\d+)$"); private val shardLine = Regex("^([A-Za-z ]+) Shard(?: x1)?$")
    private val coinsLine = Regex("^([\\d,]+) Coins$"); private val petLine = Regex("^\\[Lvl \\d+] ([A-Za-z ]+)$")
    private val ultimates = setOf("Soul Eater", "Combo", "Legion", "One For All", "Rend", "Bank", "Swarm", "Last Stand", "Wisdom", "No Pain No Gain")

    private class Reward(val name: String, val price: Double, val blacklisted: Boolean = false)
    private class Chest(val title: Component, val rewards: List<Reward>, val profit: Double, val slot: Int) {
        val profitLine = "§8- §6Profit: ${if (profit >= 0) "§2" else "§c"}${"%,.0f".format(profit)}"
        val slotLabel = when { rewards.any { it.blacklisted } -> "§4"; profit <= 0 -> "§c"; profit <= 500_000 -> "§e"; profit <= 10_000_000 -> "§a"; else -> "§6" } +
            (if (profit < 0) "-" + ItemWorth.coins(-profit) else ItemWorth.coins(profit))
        var labelWidth = -1; val rewardLines = Array(rewards.size) { "  §7${rewards[it].name}: §a${"%,.0f".format(rewards[it].price)}" }
    }
    private class RunHead(val claimed: Boolean, val keyUsed: Boolean, val stateColor: Int, val kismetUsed: Boolean)
    private val NOT_A_RUN = RunHead(false, false, 0, false); private enum class View { OTHER, MENU, RUN, REWARD_CHEST }

    private var viewScreen: Screen? = null; private var view = View.OTHER; private val runHeads = IdentityHashMap<ItemStack, RunHead>()
    private var chests = emptyList<Chest>(); private var bestSlot = -1; private var secondSlot = -1
    private val runChests = linkedMapOf<Int, Chest>(); private val rewardsBySlot = linkedMapOf<Int, Reward>(); private val costsBySlot = linkedMapOf<Int, Double>()
    @Volatile private var openedLines = emptyList<String>(); private val sampleOpened = listOf("§fBedrock Chest§7: §2+12,500,000", "§fObsidian Chest§7: §c-450,000")
    @Volatile private var openedChests = 0; @Volatile private var alerted = false; private var countedThisRun = false
    private var countShown = -1; private var countLine = ""; private var blacklistText = ""; private var blacklistSet = emptySet<String>()

    private fun countText(): String {
        val n = openedChests; if (n != countShown) { countShown = n; countLine = "§6Chests: ${when { n >= 45 -> "§4"; n >= 30 -> "§c"; n >= 15 -> "§e"; else -> "§a" }}$n§7/60" }; return countLine
    }
    private suspend fun loadPrices() { cachedPrices = fetchJson<Map<String, Double>>("https://lb.odtheking.com/averages/7day").getOrElse { AdmMod.logger.error("Failed to fetch lowest bin prices for Croesus module.", it); emptyMap() } }
    private fun viewOf(s: Screen?): View {
        if (s !== viewScreen) { viewScreen = s; runHeads.clear(); val t = s?.title?.string; view = when { t == null -> View.OTHER; rewardChestTitle.matches(t) -> View.REWARD_CHEST; runTitle.matches(t) -> View.RUN; menuTitle.matches(t) -> View.MENU; else -> View.OTHER } }
        return view
    }
    private fun setChestCount(n: Int) { openedChests = n.coerceIn(0, 60); if (n <= chestWarning) alerted = false else if (!alerted) { alerted = true; mc.execute { alert("§cChest limit reached!") } } }

    init {
        scope.launch { loadPrices() }
        on<GuiEvent.DrawTooltip> {
            if (!croesusHud.enabled && !slotProfit) return@on; val v = viewOf(screen)
            if (slotProfit && v == View.RUN) (screen as? AbstractContainerScreen<*>)?.let { drawSlotLabels(it, guiGraphics) }
            if (croesusHud.enabled && (v == View.REWARD_CHEST || v == View.RUN)) guiGraphics.drawAtHud(croesusHud) { drawChests(chests) }
        }
        on<GuiEvent.RenderSlot> {
            when (viewOf(screen)) {
                View.MENU -> {
                    val h = runHeads.getOrPut(slot.item) { readRunHead(slot.item) }; if (h === NOT_A_RUN) return@on
                    if (hideClaimed && h.claimed && (!includeKey || h.keyUsed)) return@on cancel()
                    if (highlightState) guiGraphics.fill(slot.x, slot.y, slot.x + 16, slot.y + 16, h.stateColor)
                    if (h.kismetUsed) guiGraphics.roundedOutline(slot.x, slot.y, slot.x + 16, slot.y + 16, Colors.MINECRAFT_AQUA.rgba, 1f)
                }
                View.RUN -> if (highlightProfitable) when (slot.index) { bestSlot -> Colors.MINECRAFT_DARK_GREEN.rgba; secondSlot -> Colors.MINECRAFT_YELLOW.rgba; else -> null }?.let { guiGraphics.fill(slot.x, slot.y, slot.x + 16, slot.y + 16, it) }
                else -> {}
            }
        }
        on<SetSlotEvent> { when (viewOf(mc.gui.screen())) { View.REWARD_CHEST -> if (slotIndex <= 40) readRewardSlot(slotIndex, itemStack); View.RUN -> if (slotIndex <= 16) readRunSlot(slotIndex, itemStack); else -> {} } }
        on<ScreenCloseEvent> { bestSlot = -1; secondSlot = -1; chests = emptyList(); runChests.clear(); rewardsBySlot.clear(); costsBySlot.clear(); runHeads.clear() }
        onReceive<ClientboundPlayerInfoUpdatePacket> {
            val a = LocationUtils.currentArea; if (a !== Island.Dungeon && a !== Island.DungeonHub && a !== Island.Unknown && a !== Island.SinglePlayer) return@onReceive
            val act = actions(); if (!act.contains(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME) && !act.contains(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER)) return@onReceive
            for (e in entries()) e.displayName?.string?.takeIf { it.startsWith(UNCLAIMED) }?.substring(UNCLAIMED.length)?.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toIntOrNull()?.let(::setChestCount)
        }
        on<MessageEvent.Chat> {
            if (message == EXTRA_STATS && DungeonUtils.inBoss && !countedThisRun) { countedThisRun = true; setChestCount(openedChests + 1) }
            else if (message == "Warning! The instance will close in 10s." && countedThisRun) { countedThisRun = false; setChestCount(openedChests - 1) }
        }
        on<LevelEvent.Load> { countedThisRun = false }; on<FloorEnterEvent> { openedLines = emptyList() }
        on<GuiEvent.SlotClick> {
            if (viewOf(screen) != View.REWARD_CHEST) return@on; val chest = chests.singleOrNull() ?: return@on
            if (slotIndex == 31) openedLines = (openedLines + "§f${screen.title.string}§7: ${if (chest.profit >= 0) "§2+" else "§c"}${"%,.0f".format(chest.profit)}").takeLast(10)
            else if (slotIndex == 50 && rerollGuard > 0 && !mc.hasControlDown() && chest.profit > rerollGuard * 1_000_000.0) {
                val menu = (screen as? AbstractContainerScreen<*>)?.menu ?: return@on
                if (slotIndex < menu.slots.size && menu.getSlot(slotIndex).item.loreString.lastOrNull() == "Click to reroll this chest!") { cancel(); modMessage("§cReroll blocked: this chest is worth §6${"%,.0f".format(chest.profit)}§c. Hold Ctrl to reroll.") }
            }
        }
    }

    private fun priceOf(id: String) = cachedPrices[id] ?: ItemWorth.price(id)
    private fun readRunHead(stack: ItemStack): RunHead {
        val name = stack.hoverName.string; if (name != "The Catacombs" && name != "Master Mode The Catacombs") return NOT_A_RUN
        val lore = stack.lore; var noMore = false; var opened = false
        for (l in lore) { val s = l.string; if (s == "No more chests to open!") noMore = true else if (s.length > 13 && s.startsWith("Opened Chest: ") && s.indexOf('\n') < 0) opened = true }
        val color = if (noMore) Colors.MINECRAFT_RED.rgba else if (opened) Colors.MINECRAFT_GOLD.rgba else Colors.MINECRAFT_GREEN.rgba
        fun struck(n: String) = lore.any { l -> l.siblings.any { it.style.isStrikethrough && it.string == n } }
        return RunHead(noMore || opened, struck(KEY), color, struck("Kismet Feather"))
    }
    private fun readRunSlot(slot: Int, stack: ItemStack) {
        val chest = if (stack.isEmpty || stack.item != Items.PLAYER_HEAD) null else readRunChest(slot, stack)
        if (chest == null) runChests.remove(slot) else runChests[slot] = chest
        val sorted = runChests.values.sortedByDescending { it.profit }; chests = sorted
        bestSlot = sorted.getOrNull(0)?.takeIf { it.profit > 0 }?.slot ?: -1; secondSlot = sorted.getOrNull(1)?.takeIf { it.profit > 0 }?.slot ?: -1
    }
    private fun readRunChest(slot: Int, stack: ItemStack): Chest? {
        val lore = stack.loreString; val first = lore.indexOf("Contents") + 1; val end = lore.indexOfFirst { it.isEmpty() }; if (first == 0 || end < first) return null
        var cost = lore.getOrNull(end + 2)?.let { coinsLine.find(it)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() } ?: 0.0
        for (i in end + 1 until minOf(lore.size, end + 6)) if (lore[i] == KEY) cost += priceOf(KEY_ID) ?: 0.0
        var total = 0.0; val rewards = ArrayList<Reward>(end - first); val styled = stack.lore
        for (i in first until end) { val line = lore[i]; if (isBlacklisted(line, null)) { rewards += Reward(line, 0.0, true); continue }; val p = priceOfLine(line, styled.getOrNull(i)) ?: 0.0; total += p; rewards += Reward(line, p) }
        return Chest(stack.hoverName, rewards, total - cost, slot)
    }
    private fun essencePrice(line: String) = essenceLine.find(line)?.let { if (!includeEssence) 0.0 else priceOf("ESSENCE_${it.groupValues[1].uppercase()}")?.times(it.groupValues[2].toDouble()) }
    private fun shardPrice(line: String) = shardLine.find(line)?.let { priceOf("SHARD_${it.groupValues[1].uppercase().replace(" ", "_").replace("'s", "")}") }
    private fun priceOfLine(line: String, styled: Component?): Double? {
        petLine.find(line)?.let { return ItemWorth.petPrice(it.groupValues[1].trim().uppercase(Locale.ROOT).replace(' ', '_'), styled?.let(::petTier) ?: return null) }
        bookLine.find(line)?.destructured?.let { (n, l) -> return cachedPrices["ENCHANTED_BOOK-${if (n in ultimates) "ULTIMATE_" else ""}${n.uppercase().replace(" ", "_")}-${romanToInt(l)}"] }
        essencePrice(line)?.let { return it }; shardPrice(line)?.let { return it }
        ItemWorth.idForName(line.removePrefix("Shiny "))?.let { id -> if (isBlacklisted(line, id)) return 0.0; priceOf(id)?.let { return it } }
        return cachedPrices[line.uppercase().replace("'", "").replace(" -", "").replace(" ", "_")]
    }
    private fun readRewardSlot(slot: Int, stack: ItemStack) {
        if (stack.isEmpty || stack.item == Items.CHEST) {
            rewardsBySlot.remove(slot); costsBySlot.remove(slot)
            if (!stack.isEmpty) { var cost = 0.0; var found = false; for (l in stack.loreString) { coinsLine.find(l)?.let { cost += it.groupValues[1].replace(",", "").toDouble(); found = true }; if (l == KEY) { cost += priceOf(KEY_ID) ?: 0.0; found = true } }; if (found) costsBySlot[slot] = cost }
        } else {
            costsBySlot.remove(slot); val n = stack.hoverName.string
            val reward = when {
                stack.item == Items.ENCHANTED_BOOK -> if (isBlacklisted(n, null)) Reward(n, 0.0, true) else bookData.find(stack.customData.get("enchantments").toString())?.destructured?.let { (en, lv) -> cachedPrices["ENCHANTED_BOOK-${en.uppercase()}-$lv"]?.let { Reward(n, it) } }
                isBlacklisted(n, stack.itemId) -> Reward(n, 0.0, true); stack.itemId == "PET" -> ItemWorth.petPrice(stack)?.let { Reward(n, it) }
                else -> (essencePrice(n)?.takeIf { includeEssence } ?: shardPrice(n) ?: priceOf(stack.itemId))?.let { Reward(n, it) }
            }
            if (reward == null) rewardsBySlot.remove(slot) else rewardsBySlot[slot] = reward
        }
        chests = listOf(Chest(Component.literal("§eChest"), rewardsBySlot.values.toList(), rewardsBySlot.values.sumOf { it.price } - costsBySlot.values.sum(), -1))
    }
    private fun isBlacklisted(name: String, id: String?): Boolean {
        val text = blacklist; if (text.isBlank()) return false
        if (text != blacklistText) { blacklistText = text; blacklistSet = text.split(',').mapNotNull { it.trim().lowercase(Locale.ROOT).ifEmpty { null } }.toSet() }
        return name.lowercase(Locale.ROOT) in blacklistSet || (id != null && id.lowercase(Locale.ROOT) in blacklistSet)
    }
    private fun petTier(line: Component): String? {
        var color = -1
        line.visit(FormattedText.StyledContentConsumer<Unit> { style, piece ->
            var cur = style.color?.value ?: -1; var i = 0
            while (i < piece.length) { val c = piece[i]; if (c == '§' && i + 1 < piece.length) { ChatFormatting.getByCode(piece[i + 1])?.let { TextColor.fromLegacyFormat(it) }?.let { cur = it.value }; i += 2; continue }; if (c.isLetter()) color = cur; i++ }
            Optional.empty()
        }, Style.EMPTY)
        return when (color) { TextColor.WHITE.value -> "COMMON"; TextColor.GREEN.value -> "UNCOMMON"; TextColor.BLUE.value -> "RARE"; TextColor.DARK_PURPLE.value -> "EPIC"; TextColor.GOLD.value -> "LEGENDARY"; TextColor.LIGHT_PURPLE.value -> "MYTHIC"; else -> null }
    }
    private fun drawSlotLabels(screen: AbstractContainerScreen<*>, g: GuiGraphicsExtractor) {
        val slots = screen.menu.slots; val pose = g.pose()
        for (c in chests) { val s = slots.getOrNull(c.slot) ?: continue; if (c.labelWidth < 0) c.labelWidth = mc.font.width(c.slotLabel); pose.pushMatrix(); pose.translate(screen.leftPos + s.x + 8 - c.labelWidth / 4f, screen.topPos + s.y + 17f); pose.scale(0.5f); g.text(mc.font, c.slotLabel, 0, 0, -1, true); pose.popMatrix() }
    }
    private fun GuiGraphicsExtractor.drawChests(list: List<Chest>): Pair<Int, Int> {
        val nw = getStringWidth("Diamond "); var y = 0; var w = 0
        for (c in list) { text(c.title.visualOrderText, 0, y); w = maxOf(w, nw + textDim(c.profitLine, nw, y).first); y += 9; if (!minimized) for (l in c.rewardLines) { val d = textDim(l, 0, y); w = maxOf(w, d.first); y += d.second }; y += 2 }
        return w to y
    }
    private val sampleChests by lazy { listOf(Chest(Component.literal("Bedrock"), listOf(Reward("Enchanted Book (One For All V)", 85e6), Reward("Wither Catalyst", 12e6), Reward("Necron's Handle", 550e6)), 632e6, 0), Chest(Component.literal("Obsidian"), listOf(Reward("Enchanted Book (Legion V)", 45e6), Reward("Wither Blood", 8.5e6)), 46.5e6, 1), Chest(Component.literal("Diamond"), listOf(Reward("Wither Essence x10", 2e6), Reward("Recombobulator 3000", 6.5e6)), 5e6, 2)) }
}
