package com.engineerclient.skyblock.pv

import com.adm.AdmMod
import com.adm.utils.magicalPower
import com.adm.utils.network.hypixelapi.HypixelData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import net.minecraft.core.component.DataComponents
import net.minecraft.world.item.ItemStack
import java.util.concurrent.ConcurrentHashMap

sealed interface ItemsState {
    object Loading : ItemsState
    class Ready(val items: List<ItemStack>) : ItemsState
    object Off : ItemsState
    class Failed(val msg: String) : ItemsState
}

class PvItems(
    private val member: PvMember,
    private val run: (() -> Unit) -> Unit = { f -> AdmMod.scope.launch(Dispatchers.Default) { f() } },
) {
    @Volatile var onReady: () -> Unit = {}
    @Volatile var onDecoded: (key: Any, ms: Long) -> Unit = { _, _ -> }

    private val states = ConcurrentHashMap<Any, ItemsState>()
    @Volatile private var mp: Int? = null

    fun get(blob: Blob): ItemsState {
        val data = member.blobs[blob]?.takeIf { it.isNotEmpty() } ?: return ItemsState.Off
        return load(blob) { LegacyItems.decode(data).also { if (blob == Blob.TALISMAN) mp = power(it) } }
    }

    fun backpack(n: Int): ItemsState {
        val data = member.backpacks[n]?.takeIf { it.isNotEmpty() } ?: return ItemsState.Off
        return load("bp$n") { LegacyItems.decode(data) }
    }

    fun wardrobePage(page: Int): ItemsState {
        val sets = (page * 9 + 1..page * 9 + 9).map { member.wardrobe[it] }
        val armor = member.blobs[Blob.ARMOR]
        val worn = (member.worn - 1 - page * 9).takeIf { it in 0..8 && sets[it] == null && armor != null } ?: -1
        if (worn < 0 && sets.all { it == null }) return ItemsState.Off
        return load("wd$page") {
            val wornItems = if (worn < 0) emptyList() else LegacyItems.decode(armor!!).asReversed()
            slots.flatMapIndexed { row, slot ->
                sets.mapIndexed { i, set ->
                    if (i == worn) wornItems.getOrNull(row) ?: ItemStack.EMPTY
                    else set?.get(slot)?.let { LegacyItems.decode(it).firstOrNull() } ?: ItemStack.EMPTY
                }
            }
        }
    }

    private fun load(key: Any, decode: () -> List<ItemStack>): ItemsState {
        states[key]?.let { return it }
        if (states.putIfAbsent(key, ItemsState.Loading) != null) return states.getValue(key)
        run {
            val t = System.nanoTime()
            states[key] = runCatching { ItemsState.Ready(decode()) }.getOrElse { ItemsState.Failed("Couldn't read items") }
            onDecoded(key, (System.nanoTime() - t) / 1_000_000)
            onReady()
        }
        return states.getValue(key)
    }

    fun magicalPower(): Int? = mp ?: if (get(Blob.TALISMAN) == ItemsState.Off) 0 else mp

    // Same rules as HypixelData.MemberData.calculateMagicalPower; lore matched as plain text.
    private fun power(items: List<ItemStack>): Int {
        val best = HashMap<String, Int>()
        for (item in items) {
            if (item.isEmpty) continue
            val lore = item.get(DataComponents.LORE)?.lines?.map { it.string }.orEmpty()
            if (lore.any { requires.matches(it) }) continue
            val id = item.skyblockId ?: ""
            val v = HypixelData.ItemData(id, lore).magicalPower + if (id == "ABICASE") member.abiContacts / 2 else 0
            best.merge(if (id.startsWith("PARTY_HAT") || id.startsWith("BALLOON_HAT")) "PARTY_HAT" else id, v, ::maxOf)
        }
        return best.values.sum() + if (member.consumedPrism) 11 else 0
    }

    private companion object {
        val slots = listOf("HELMET", "CHESTPLATE", "LEGGINGS", "BOOTS")
        val requires = Regex("☠ Requires .+\\.")
    }
}
