package com.engineerclient.skyblock

import com.adm.AdmMod
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.features.impl.dungeon.Croesus
import com.adm.utils.*
import com.adm.utils.network.WebUtils.fetchJson
import com.adm.utils.network.WebUtils.fetchString
import com.adm.utils.skyblock.LocationUtils
import com.google.gson.JsonParser
import com.google.gson.stream.*
import kotlinx.coroutines.launch
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback
import net.minecraft.client.Minecraft
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.CustomData
import java.io.StringReader
import java.util.*

object ItemWorth {
    private val dropdown = DropdownSetting("Prices", desc = "Shows settings for item price tooltips.")
    private val showLbin = BooleanSetting("Show Lowest BIN", true, desc = "The item's lowest BIN in its tooltip.").withDependency { dropdown.value }
    private val showBazaar = BooleanSetting("Show Bazaar", true, desc = "Bazaar buy and sell prices in the tooltip.").withDependency { dropdown.value }
    private val showWorth = BooleanSetting("Show Item Worth", true, desc = "Estimated worth: the base item plus what's applied to it.").withDependency { dropdown.value }
    private val showNpc = BooleanSetting("Show NPC Sell", true, desc = "What an NPC pays for the item.").withDependency { dropdown.value }
    private val onlyShift = BooleanSetting("Only While Shift", false, desc = "Price lines only while you hold shift.").withDependency { dropdown.value }

    @Volatile private var lbin: Map<String, Double> = emptyMap(); @Volatile private var bazaarBuy: Map<String, Double> = emptyMap()
    @Volatile private var bazaarSell: Map<String, Double> = emptyMap(); @Volatile private var npcSell: Map<String, Double> = emptyMap()
    @Volatile private var idsByName: Map<String, String> = emptyMap()
    @Volatile private var fetching = false; @Volatile private var lastFetch = 0L
    val fetchedAt: Long get() = lastFetch

    fun install() {
        for (s in listOf(dropdown, showLbin, showBazaar, showWorth, showNpc, onlyShift)) Croesus.registerSetting(s)
        ItemTooltipCallback.EVENT.register { stack, _, _, lines ->
            if (!Croesus.enabled || !LocationUtils.isInSkyblock || (onlyShift.value && !Minecraft.getInstance().hasShiftDown())) return@register
            ensureFresh(); for (text in tooltipText(stack, lines)) lines.add(Component.literal(text))
        }
    }

    private fun ensureFresh(always: Boolean = false) {
        if (fetching || System.currentTimeMillis() - lastFetch < 300_000L) return
        if ((!always && !Croesus.enabled) || !LocationUtils.isInSkyblock) return
        fetching = true
        AdmMod.scope.launch { try { refresh() } finally { lastFetch = System.currentTimeMillis(); fetching = false } }
    }

    private suspend fun refresh() {
        if (idsByName.isEmpty()) loadItems()
        fetchJson<Map<String, Double>>("https://lb.odtheking.com/lowestbins.json").getOrNull()?.let { lbin = it }
        val body = fetchString("https://api.hypixel.net/v2/skyblock/bazaar").getOrNull() ?: return
        val buy = HashMap<String, Double>(2048); val sell = HashMap<String, Double>(2048)
        runCatching {
            JsonReader(StringReader(body)).obj { key ->
                if (key != "products") return@obj skipValue()
                obj { id -> obj { f -> if (f != "quick_status") skipValue() else obj { p -> when (p) { "buyPrice" -> buy[id] = nextDouble(); "sellPrice" -> sell[id] = nextDouble(); else -> skipValue() } } } }
            }
        }.onFailure { return }
        bazaarBuy = buy; bazaarSell = sell
    }

    private suspend fun loadItems() {
        val body = fetchString("https://api.hypixel.net/v2/resources/skyblock/items").getOrNull() ?: return
        val npc = HashMap<String, Double>(8192); val names = HashMap<String, String>(8192)
        runCatching {
            JsonReader(StringReader(body)).obj { key ->
                if (key != "items") return@obj skipValue()
                beginArray()
                while (hasNext()) {
                    var id: String? = null; var sellPrice: Double? = null; var name: String? = null
                    obj { f -> when (f) { "id" -> id = nextString(); "npc_sell_price" -> sellPrice = nextDouble(); "name" -> name = nextString(); else -> skipValue() } }
                    val itemId = id ?: continue; sellPrice?.let { npc[itemId] = it }; name?.noControlCodes?.let { names.putIfAbsent(it, itemId) }
                }
                endArray()
            }
        }.onFailure { return }
        npcSell = npc; idsByName = names
    }

    private inline fun JsonReader.obj(field: JsonReader.(String) -> Unit) {
        if (peek() == JsonToken.NULL) return nextNull()
        beginObject(); while (hasNext()) field(nextName()); endObject()
    }

    fun price(id: String): Double? { ensureFresh(); return bazaarSell[id]?.takeIf { it > 0 } ?: lbin[id] }
    fun idForName(name: String): String? { ensureFresh(); return idsByName[name] }

    private class Estimate(val count: Int, val lbin: Map<String, Double>, val sell: Map<String, Double>, val value: Double?)
    private val estimates = IdentityHashMap<CustomData, Estimate>()

    fun estimate(stack: ItemStack): Double? {
        val data = stack.get(DataComponents.CUSTOM_DATA) ?: return null; ensureFresh(true)
        val lb = lbin; val sell = bazaarSell
        estimates[data]?.let { if (it.count == stack.count && it.lbin === lb && it.sell === sell) return it.value }
        val value = worth(stack)?.first ?: when (stack.itemId) { "ENCHANTED_BOOK" -> bookPrice(stack); "PET" -> petPrice(stack); else -> null }
        if (estimates.size >= 1024) estimates.clear()
        estimates[data] = Estimate(stack.count, lb, sell, value); return value
    }

    private fun bookPrice(stack: ItemStack): Double? {
        val enchants = stack.customData.getCompoundOrEmpty("enchantments"); var total = 0.0
        for (name in enchants.keySet()) total += price("ENCHANTMENT_${name.uppercase(Locale.ROOT)}_${enchants.getInt(name).orElse(0)}") ?: return null
        return total.takeIf { enchants.size() > 0 }
    }

    fun petPrice(type: String, tier: String): Double? { ensureFresh(); return lbin["PET-$type-$tier"] }
    fun petPrice(stack: ItemStack): Double? {
        val info = stack.customData.getString("petInfo").orElse(null) ?: return null
        val json = runCatching { JsonParser.parseString(info).asJsonObject }.getOrNull() ?: return null
        return petPrice(json.get("type")?.asString ?: return null, json.get("tier")?.asString ?: return null)
    }

    private class TooltipKey(val data: CustomData, val count: Int, val lbin: Map<String, Double>, val buy: Map<String, Double>, val sell: Map<String, Double>, val npc: Map<String, Double>, val flags: Int) {
        fun same(o: TooltipKey) = data === o.data && count == o.count && lbin === o.lbin && buy === o.buy && sell === o.sell && npc === o.npc && flags == o.flags
    }
    @Volatile private var lastTooltip: Pair<TooltipKey, List<String>>? = null

    private fun tooltipText(stack: ItemStack, lines: List<Component>): List<String> {
        val flags = (if (showLbin.value) 1 else 0) or (if (showBazaar.value) 2 else 0) or (if (showWorth.value) 4 else 0) or (if (showNpc.value) 8 else 0)
        val count = ownedShards(stack, lines) ?: stack.count
        val key = TooltipKey(stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY), count, lbin, bazaarBuy, bazaarSell, npcSell, flags)
        lastTooltip?.let { (k, text) -> if (k.same(key)) return text }
        return tooltip(stack, count).also { lastTooltip = key to it }
    }

    private fun ownedShards(stack: ItemStack, lines: List<Component>): Int? {
        if (!stack.itemId.startsWith("SHARD_")) return null
        for (line in lines) { val s = line.string; if (s.startsWith("Owned: ") && (s.endsWith(" Shards") || s.endsWith(" Shard"))) return s.substring(7).substringBefore(' ').replace(",", "").toIntOrNull() }
        return null
    }

    private fun tooltip(stack: ItemStack, count: Int): List<String> {
        val id = stack.itemId.ifEmpty { return emptyList() }; val out = ArrayList<String>()
        if (showLbin.value) lbin[id]?.let { out += line("Lowest BIN", it, count) }
        if (showBazaar.value) { bazaarBuy[id]?.let { out += line("Bazaar Buy", it, count) }; bazaarSell[id]?.let { out += line("Bazaar Sell", it, count) } }
        if (showNpc.value) npcSell[id]?.takeIf { it > 0 }?.let { out += line("NPC Sell", it, count) }
        if (showWorth.value) worth(stack)?.takeIf { it.second.isNotEmpty() }?.let { (total, _) -> out += line("Item Worth", total, 1) }
        return out
    }

    private fun line(label: String, each: Double, count: Int) = "§7$label: " + if (count > 1) "§6${coins(each * count)} §7(${coins(each)} each)" else "§6${coins(each)}"

    fun worth(stack: ItemStack): Pair<Double, List<Pair<String, Double>>>? {
        val id = stack.itemId.ifEmpty { return null }; val data = stack.customData; val base = price(id) ?: return null
        val parts = LinkedHashMap<String, Double>()
        fun add(name: String, item: String, n: Int = 1) { if (n > 0) price(item)?.let { parts[name] = (parts[name] ?: 0.0) + it * n } }
        parts["Base"] = base * stack.count
        if (data.getInt("rarity_upgrades").orElse(0) > 0) add("Recombobulator", "RECOMBOBULATOR_3000")
        val hpb = data.getInt("hot_potato_count").orElse(0)
        add("Hot Potato Books", "HOT_POTATO_BOOK", minOf(hpb, 10)); add("Fuming Potato Books", "FUMING_POTATO_BOOK", maxOf(0, hpb - 10))
        for ((name, key, item) in INT_MODS) add(name, item, data.getInt(key).orElse(0))
        if (data.getInt("ethermerge").orElse(0) > 0) add("Etherwarp", "ETHERWARP_CONDUIT")
        for ((name, key) in STR_MODS) data.getString(key).orElse(null)?.let { add(name, it) }
        data.getString("talisman_enrichment").orElse(null)?.let { add("Enrichment", "TALISMAN_ENRICHMENT_" + it.uppercase(Locale.ROOT)) }
        for (scroll in data.getListOrEmpty("ability_scroll")) scroll.asString().orElse(null)?.let { add("Scroll", it) }
        for (i in 6..minOf(data.getInt("upgrade_level").orElse(0), 10)) add("Master Star", MASTER_STARS[i - 6])
        val enchants = data.getCompoundOrEmpty("enchantments")
        for (name in enchants.keySet()) add("Enchants", "ENCHANTMENT_${name.uppercase(Locale.ROOT)}_${enchants.getInt(name).orElse(0)}")
        val gems = data.getCompoundOrEmpty("gems")
        for (slot in gems.keySet()) {
            if (slot.endsWith("_gem") || slot == "unlocked_slots") continue
            val quality = gems.getString(slot).orElse(null) ?: gems.getCompoundOrEmpty(slot).getString("quality").orElse(null) ?: continue
            val type = gems.getString("${slot}_gem").orElse(null) ?: slot.substringBeforeLast('_')
            add("Gemstones", "${quality.uppercase(Locale.ROOT)}_${type.uppercase(Locale.ROOT)}_GEM")
        }
        val merged = parts.entries.map { it.key to it.value }
        return merged.sumOf { it.second } to merged
    }

    fun coins(v: Double): String = when {
        v >= 1e9 -> String.format(Locale.ROOT, "%.2fB", v / 1e9); v >= 1e6 -> String.format(Locale.ROOT, "%.2fM", v / 1e6)
        v >= 1e3 -> String.format(Locale.ROOT, "%.1fk", v / 1e3); else -> String.format(Locale.ROOT, "%.0f", v)
    }

    private val INT_MODS = arrayOf(
        Triple("Art of War", "art_of_war_count", "THE_ART_OF_WAR"), Triple("Farming for Dummies", "farming_for_dummies_count", "FARMING_FOR_DUMMIES"),
        Triple("Jalapeno Book", "jalapeno_count", "JALAPENO_BOOK"), Triple("Wood Singularity", "wood_singularity_count", "WOOD_SINGULARITY"),
        Triple("Mana Disintegrator", "mana_disintegrator_count", "MANA_DISINTEGRATOR"), Triple("Transmission Tuners", "tuned_transmission", "TRANSMISSION_TUNER"),
        Triple("Polarvoid Books", "polarvoid", "POLARVOID_BOOK"), Triple("Bookworm Books", "bookworm_books", "BOOKWORM_BOOK"),
    )
    private val STR_MODS = arrayOf("Power Scroll" to "power_ability_scroll", "Dye" to "dye_item", "Skin" to "skin")
    private val MASTER_STARS = arrayOf("FIRST_MASTER_STAR", "SECOND_MASTER_STAR", "THIRD_MASTER_STAR", "FOURTH_MASTER_STAR", "FIFTH_MASTER_STAR")
}
