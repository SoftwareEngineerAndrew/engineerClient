package com.engineerclient.skyblock.pv

import com.adm.utils.capitalizeWords
import com.adm.utils.formatNumber
import com.google.common.collect.ImmutableMultimap
import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.Property
import com.mojang.authlib.properties.PropertyMap
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemLore
import net.minecraft.world.item.component.ResolvableProfile
import java.util.UUID
import java.util.WeakHashMap

internal object PvInv {
    private const val PAGE_Y = 16
    private const val PREV_X = 0
    private const val NEXT_X = 100
    private val paged = setOf(Sub.ENDER, Sub.BACKPACK, Sub.WARDROBE)
    private val rarity = mapOf("COMMON" to "§f", "UNCOMMON" to "§a", "RARE" to "§9", "EPIC" to "§5", "LEGENDARY" to "§6", "MYTHIC" to "§d")
    private val tiers = rarity.keys.toList()
    // Render thread only; kept while the profile's Pet objects live.
    private val icons = WeakHashMap<Pet, ItemStack>()

    fun subAt(x: Int, y: Int): Sub? {
        if (y !in 0 until 13) return null
        var bx = 0
        for (s in Sub.entries) {
            if (x in bx until bx + s.w) return s
            bx += s.w + 2
        }
        return null
    }

    fun arrowAt(x: Int, y: Int): Int = when {
        y !in PAGE_Y until PAGE_Y + 12 -> 0
        x in PREV_X until PREV_X + 12 -> -1
        x in NEXT_X until NEXT_X + 12 -> 1
        else -> 0
    }

    fun pages(sub: Sub, m: PvMember, items: PvItems): Int = when (sub) {
        Sub.ENDER -> (items.get(Blob.ENDER) as? ItemsState.Ready)?.let { (it.items.size + 44) / 45 } ?: 1
        Sub.BACKPACK -> m.backpacks.size
        Sub.WARDROBE -> (maxOf(m.wardrobe.keys.maxOrNull() ?: 0, m.worn) + 8) / 9
        else -> 1
    }.coerceAtLeast(1)

    fun inventories(o: Out, sub: Sub, page: Int, m: PvMember, items: PvItems) {
        var bx = 0
        for (s in Sub.entries) {
            o.rect(bx, 0, s.w, 13, if (s == sub) PvLayout.SELECTED else PvLayout.BUTTON)
            o.text(bx + 4, 3, s.label)
            bx += s.w + 2
        }
        val p = page.coerceIn(0, pages(sub, m, items) - 1)
        o.y = if (sub in paged) 32 else 18
        if (sub in paged) {
            val keys = m.backpacks.keys.sorted()
            val label = if (sub == Sub.BACKPACK) keys.getOrNull(p)?.let { "Backpack ${it + 1}" } ?: "No backpacks"
                else "Page ${p + 1}/${pages(sub, m, items)}"
            o.rect(PREV_X, PAGE_Y, 12, 12, PvLayout.BUTTON)
            o.text(PREV_X + 3, PAGE_Y + 2, "<")
            o.text(18, PAGE_Y + 2, label, PvLayout.GREY)
            o.rect(NEXT_X, PAGE_Y, 12, 12, PvLayout.BUTTON)
            o.text(NEXT_X + 4, PAGE_Y + 2, ">")
        }
        val top = o.y
        when (sub) {
            Sub.INV -> {
                val s = items.get(Blob.INV)
                o.state(s, "Inventory API off")
                if (s is ItemsState.Ready) {
                    o.grid(0, top, s.items.drop(9), 9)
                    o.grid(0, top + 54, s.items.take(9), 9)
                }
                gear(o, 9 * 18 + 6, top, items.get(Blob.ARMOR), true)
                gear(o, 9 * 18 + 24, top, items.get(Blob.EQUIPMENT), false)
            }
            Sub.ENDER -> show(o, items.get(Blob.ENDER), "Empty") { it.drop(p * 45).take(45) }
            Sub.BACKPACK -> m.backpacks.keys.sorted().getOrNull(p)?.let { show(o, items.backpack(it), "Empty") { l -> l } }
            Sub.WARDROBE -> show(o, items.wardrobePage(p), "Empty") { it }
            Sub.VAULT -> show(o, items.get(Blob.VAULT), "Vault API off") { it }
        }
    }

    private inline fun show(o: Out, s: ItemsState, off: String, pick: (List<ItemStack>) -> List<ItemStack>) {
        o.state(s, off)
        if (s is ItemsState.Ready) o.grid(0, o.y, pick(s.items), 9)
    }

    // Armor blob is boots first.
    private fun gear(o: Out, x: Int, y: Int, s: ItemsState, armor: Boolean) {
        val list = (s as? ItemsState.Ready)?.items?.let { if (armor) it.reversed() else it }
        for (i in 0 until 4) o.slot(x, y + i * 18, list?.getOrNull(i))
    }

    fun accessories(o: Out, m: PvMember, items: PvItems, w: Int) {
        o.line("§7Magical Power: " + mp(m, items))
        o.line("§7Power: §a" + (m.power?.replace('_', ' ')?.capitalizeWords() ?: "None"))
        val tunings = m.tunings.filterValues { it > 0 }
        if (tunings.isNotEmpty()) o.line("§7Tunings:")
        for ((stat, v) in tunings) o.line("§e${stat.replace('_', ' ').capitalizeWords()}§7: §f$v", 6)
        o.y += 4
        val s = items.get(Blob.TALISMAN)
        o.state(s, "No accessory bag")
        if (s is ItemsState.Ready) o.grid(0, o.y, s.items.filter { !it.isEmpty }, maxOf(1, w / 18))
    }

    fun mp(m: PvMember, items: PvItems): String {
        if (!m.inventoryApi) return "§d~${m.tunings.values.sum() * 10} §8(API off)"
        val s = items.get(Blob.TALISMAN)
        if (s is ItemsState.Failed) return "§c" + s.msg
        return items.magicalPower()?.let { "§d$it" } ?: "§8Loading..."
    }

    fun pets(o: Out, m: PvMember, w: Int) {
        if (m.pets.isEmpty()) return o.line("No pets", color = PvLayout.GREY)
        val cols = maxOf(1, w / 20)
        val sorted = m.pets.sortedWith(compareByDescending<Pet> { it.active }.thenByDescending { tiers.indexOf(it.tier) }.thenByDescending { it.exp })
        sorted.forEachIndexed { i, pet ->
            val x = i % cols * 20
            val y = i / cols * 28
            o.slot(x, y, icon(pet), if (pet.active) PvLayout.ACTIVE else PvLayout.SLOT)
            o.text(x + 1, y + 19, "${Levels.pet(pet.exp, pet.tier, pet.type).level}", PvLayout.GREY)
        }
    }

    private fun icon(p: Pet): ItemStack = icons.getOrPut(p) {
        val stack = PvData.petTexture(p.type, p.tier)?.let(::skull) ?: ItemStack(Items.BONE)
        val color = rarity[p.tier.uppercase()] ?: "§f"
        stack.set(DataComponents.CUSTOM_NAME, plain("§7[Lvl ${Levels.pet(p.exp, p.tier, p.type).level}] $color${pretty(p.type)}"))
        val lore = listOfNotNull(
            "$color§l${p.tier.uppercase()}",
            p.held?.let { "§7Held: §a" + pretty(it.removePrefix("PET_ITEM_")) },
            "§7XP: §b" + formatNumber(p.exp.toString()),
            if (p.active) "§6Active" else null,
        )
        stack.set(DataComponents.LORE, ItemLore(lore.map(::plain)))
        stack
    }

    private fun plain(s: String): Component = Component.literal(s).withStyle { it.withItalic(false) }

    private fun pretty(id: String) = id.lowercase().replace('_', ' ').capitalizeWords()

    private fun skull(value: String): ItemStack = ItemStack(Items.PLAYER_HEAD).also {
        val props = PropertyMap(ImmutableMultimap.of("textures", Property("textures", value)))
        it.set(DataComponents.PROFILE, ResolvableProfile.createResolved(GameProfile(UUID.nameUUIDFromBytes(value.toByteArray()), "_", props)))
    }
}
