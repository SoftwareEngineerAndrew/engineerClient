package com.engineerclient.skyblock.pv

import com.adm.utils.texture
import net.minecraft.ChatFormatting
import net.minecraft.SharedConstants
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.data.registries.VanillaRegistries
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.IntTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.NbtIo
import net.minecraft.nbt.StringTag
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.TextColor
import net.minecraft.resources.Identifier
import net.minecraft.server.Bootstrap
import net.minecraft.world.item.Items
import net.minecraft.world.item.alchemy.Potions
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LegacyItemsTest {
    @BeforeTest fun boot() {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(VanillaRegistries.createWorldLookup()).forEach { it.apply() }
    }

    private fun item(id: Int, damage: Int = 0, tag: CompoundTag.() -> Unit = {}) = CompoundTag().apply {
        putShort("id", id.toShort())
        putShort("Damage", damage.toShort())
        putByte("Count", 1)
        put("tag", CompoundTag().apply(tag))
    }

    private fun CompoundTag.sub(key: String, f: CompoundTag.() -> Unit) = put(key, CompoundTag().apply(f))
    private fun list(vararg tags: net.minecraft.nbt.Tag) = ListTag().apply { tags.forEach { add(it) } }
    private fun Component.has(c: ChatFormatting) = toFlatList().any { it.style.color == TextColor.fromLegacyFormat(c) }

    @Test fun skull() {
        val s = LegacyItems.stack(item(397, 3) {
            sub("SkullOwner") { sub("Properties") { put("textures", list(CompoundTag().apply { putString("Value", "abc") })) } }
        })
        assertEquals(Items.PLAYER_HEAD, s.item)
        assertEquals("abc", s.texture)
    }

    @Test fun dyedLeather() {
        val s = LegacyItems.stack(item(298) { sub("display") { putInt("color", 0x123456) } })
        assertEquals(Items.LEATHER_HELMET, s.item)
        assertEquals(0x123456, s.get(DataComponents.DYED_COLOR)?.rgb)
    }

    @Test fun nameAndLore() {
        val s = LegacyItems.stack(item(267) {
            sub("display") {
                putString("Name", "§6Hyperion")
                put("Lore", list(StringTag.valueOf("§7Damage: §c+260")))
            }
        })
        val name = s.get(DataComponents.CUSTOM_NAME)!!
        assertEquals("Hyperion", name.string)
        assertTrue(name.has(ChatFormatting.GOLD))
        val line = s.get(DataComponents.LORE)!!.lines()[0]
        assertEquals("Damage: +260", line.string)
        assertTrue(line.has(ChatFormatting.RED))
    }

    @Test fun glint() {
        val s = LegacyItems.stack(item(267) { put("ench", list(CompoundTag().apply { putShort("id", 16); putShort("lvl", 1) })) })
        assertEquals(true, s.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE))
        assertEquals(true, LegacyItems.stack(item(264) { put("ench", ListTag()) }).get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE))
    }

    @Test fun potion() {
        val s = LegacyItems.stack(item(373, 8193))
        assertEquals(Items.POTION, s.item)
        assertEquals(Potions.REGENERATION, s.get(DataComponents.POTION_CONTENTS)?.potion()?.get())
        assertEquals(Items.SPLASH_POTION, LegacyItems.stack(item(373, 16385)).item)
    }

    @Test fun skyblockId() {
        val s = LegacyItems.stack(item(267) { sub("ExtraAttributes") { putString("id", "HYPERION") } })
        assertEquals("HYPERION", s.skyblockId)
    }

    @Test fun itemModel() {
        val s = LegacyItems.stack(item(9999) { putString("ItemModel", "minecraft:diamond") })
        assertEquals(Identifier.parse("minecraft:diamond"), s.get(DataComponents.ITEM_MODEL))
    }

    @Test fun components() {
        val t = item(267).apply { sub("components") { put("minecraft:max_stack_size", IntTag.valueOf(1)) } }
        assertEquals(1, LegacyItems.stack(t).get(DataComponents.MAX_STACK_SIZE))
    }

    @Test fun unknown() {
        val s = LegacyItems.stack(item(9999) { sub("display") { putString("Name", "§aThing") } })
        assertEquals(Items.BARRIER, s.item)
        assertEquals("Thing", s.get(DataComponents.CUSTOM_NAME)?.string)
    }

    @Test fun damageFallback() {
        assertEquals(Items.WOOL.red(), LegacyItems.stack(item(35, 14)).item)
        assertEquals(Items.WOOL.white(), LegacyItems.stack(item(35, 99)).item)
    }

    @Test fun metaBits() {
        assertEquals(Items.STONE_BRICK_SLAB, LegacyItems.stack(item(44, 13)).item)
        assertEquals(Items.OAK_SLAB, LegacyItems.stack(item(126, 8)).item)
        assertEquals(Items.SPRUCE_LOG, LegacyItems.stack(item(17, 5)).item)
        assertEquals(Items.DARK_OAK_LOG, LegacyItems.stack(item(162, 13)).item)
        assertEquals(Items.SPRUCE_LEAVES, LegacyItems.stack(item(18, 9)).item)
        assertEquals(Items.QUARTZ_PILLAR, LegacyItems.stack(item(155, 3)).item)
        assertEquals(Items.CHISELED_QUARTZ_BLOCK, LegacyItems.stack(item(155, 1)).item)
        assertEquals(Items.PEONY, LegacyItems.stack(item(175, 13)).item)
        assertEquals(Items.DAMAGED_ANVIL, LegacyItems.stack(item(145, 2)).item)
    }

    @Test fun decodeRoundTrip() {
        val root = CompoundTag().apply { put("i", list(item(267), CompoundTag(), item(298))) }
        val out = ByteArrayOutputStream().also { NbtIo.writeCompressed(root, it) }
        val stacks = LegacyItems.decode(Base64.getEncoder().encodeToString(out.toByteArray()))
        assertEquals(3, stacks.size)
        assertTrue(stacks[1].isEmpty)
        assertEquals(Items.LEATHER_HELMET, stacks[2].item)
    }

    @Test fun decodeCorrupt() {
        assertFailsWith<Exception> { LegacyItems.decode("not base64!") }
    }
}
