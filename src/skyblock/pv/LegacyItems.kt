// Derived from the SkyBlockPv mod (MIT with attribution).
package com.engineerclient.skyblock.pv

import com.google.common.collect.ImmutableMultimap
import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.Property
import com.mojang.authlib.properties.PropertyMap
import net.minecraft.ChatFormatting
import net.minecraft.core.component.DataComponentPatch
import net.minecraft.core.component.DataComponentType
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.NbtAccounter
import net.minecraft.nbt.NbtIo
import net.minecraft.nbt.NbtOps
import net.minecraft.nbt.Tag
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import net.minecraft.resources.Identifier
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.item.component.DyedItemColor
import net.minecraft.world.item.component.ItemLore
import net.minecraft.world.item.component.ResolvableProfile
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

val ItemStack.skyblockId: String?
    get() = get(DataComponents.CUSTOM_DATA)?.tag?.getString("id")?.orElse(null)

object LegacyItems {
    private const val CACHE = 8192
    private val texts = ConcurrentHashMap<String, Component>()
    private val profiles = ConcurrentHashMap<String, ResolvableProfile>()
    private val plain: Style = Style.EMPTY.withItalic(false)

    fun decode(base64: String): List<ItemStack> {
        val root = NbtIo.readCompressed(Base64.getDecoder().decode(base64).inputStream(), NbtAccounter.unlimitedHeap())
        val list = root.getList("i").orElseThrow { IllegalArgumentException("no item list") }
        return List(list.size) { stack(list.getCompoundOrEmpty(it)) }
    }

    fun stack(tag: CompoundTag): ItemStack {
        if (tag.isEmpty) return ItemStack.EMPTY
        val id = tag.getIntOr("id", 0)
        val damage = tag.getIntOr("Damage", 0)
        val patch = DataComponentPatch.builder()
        val item = if (id == 373) {
            patch.set(DataComponents.POTION_CONTENTS, LegacyTable.potion(damage))
            if (damage and 16384 != 0) Items.SPLASH_POTION else Items.POTION
        } else LegacyTable.item(id, damage) ?: Items.BARRIER
        tag.getCompound("tag").ifPresent { apply(it, patch) }
        tag.getCompound("components").ifPresent { comps ->
            comps.forEach { key, value ->
                val type = Identifier.tryParse(key)?.let(BuiltInRegistries.DATA_COMPONENT_TYPE::getValue) ?: return@forEach
                decodeInto(patch, type, value)
            }
        }
        return ItemStack(BuiltInRegistries.ITEM.wrapAsHolder(item), tag.getIntOr("Count", 1), patch.build())
    }

    private fun apply(tag: CompoundTag, patch: DataComponentPatch.Builder) = tag.forEach { key, value ->
        when (key) {
            "display" -> (value as? CompoundTag)?.forEach { k, v ->
                when (k) {
                    "Name" -> v.asString().ifPresent { patch.set(DataComponents.CUSTOM_NAME, text(it)) }
                    "Lore" -> (v as? ListTag)?.let { l ->
                        val lines = List(l.size) { text(l.getStringOr(it, "")) }
                        patch.set(DataComponents.LORE, ItemLore(lines, lines))
                    }
                    "color" -> v.asInt().ifPresent { patch.set(DataComponents.DYED_COLOR, DyedItemColor(it)) }
                }
            }
            "SkullOwner" -> (value as? CompoundTag)?.let(::profile)?.let { patch.set(DataComponents.PROFILE, it) }
            "ench" -> if (value is ListTag) patch.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true)
            "ExtraAttributes" -> (value as? CompoundTag)?.let { patch.set(DataComponents.CUSTOM_DATA, CustomData.of(it)) }
            "ItemModel" -> value.asString().ifPresent { s -> Identifier.tryParse(s)?.let { patch.set(DataComponents.ITEM_MODEL, it) } }
        }
    }

    private fun <T : Any> decodeInto(patch: DataComponentPatch.Builder, type: DataComponentType<T>, value: Tag) {
        type.codec()?.parse(NbtOps.INSTANCE, value)?.result()?.ifPresent { patch.set(type, it) }
    }

    private fun profile(owner: CompoundTag): ResolvableProfile? {
        val value = owner.getCompoundOrEmpty("Properties").getListOrEmpty("textures").getCompoundOrEmpty(0)
            .getString("Value").orElse(null) ?: return null
        profiles[value]?.let { return it }
        if (profiles.size >= CACHE) profiles.clear()
        val props = PropertyMap(ImmutableMultimap.of("textures", Property("textures", value)))
        return ResolvableProfile.createResolved(GameProfile(UUID.nameUUIDFromBytes(value.toByteArray()), "_", props))
            .also { profiles[value] = it }
    }

    private fun text(s: String): Component {
        texts[s]?.let { return it }
        if (texts.size >= CACHE) texts.clear()
        return parse(s).also { texts[s] = it }
    }

    // 1.8 rules: a colour code resets formatting, §r resets to plain, unknown codes are swallowed.
    private fun parse(s: String): Component {
        if (s.indexOf('§') < 0) return Component.literal(s).setStyle(plain)
        val root = Component.empty()
        var style = plain
        var start = 0
        var i = 0
        while (i < s.length) {
            if (s[i] != '§') { i++; continue }
            if (i > start) root.append(Component.literal(s.substring(start, i)).setStyle(style))
            val f = if (i + 1 < s.length) ChatFormatting.getByCode(s[i + 1]) else null
            style = when {
                f == null -> style
                f == ChatFormatting.RESET -> plain
                f <= ChatFormatting.WHITE -> plain.withColor(f)
                else -> style.applyFormat(f)
            }
            i += 2
            start = i
        }
        if (start < s.length) root.append(Component.literal(s.substring(start)).setStyle(style))
        return root
    }
}
