// Derived from the SkyBlockPv mod (MIT with attribution).
package com.engineerclient.skyblock.pv

import com.google.common.collect.ImmutableMultimap
import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.*
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.minecraft.ChatFormatting
import net.minecraft.core.component.*
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.nbt.*
import net.minecraft.network.chat.*
import net.minecraft.resources.Identifier
import net.minecraft.world.item.*
import net.minecraft.world.item.Items.*
import net.minecraft.world.item.alchemy.PotionContents
import net.minecraft.world.item.alchemy.Potions.*
import net.minecraft.world.item.component.*
import net.minecraft.world.level.block.ColorCollection
import java.util.*
import java.util.concurrent.ConcurrentHashMap

val ItemStack.skyblockId: String? get() = get(DataComponents.CUSTOM_DATA)?.tag?.getString("id")?.orElse(null)

object LegacyItems {
    private const val CACHE = 8192
    private val texts = ConcurrentHashMap<String, Component>()
    private val profiles = ConcurrentHashMap<String, ResolvableProfile>()
    private val plain: Style = Style.EMPTY.withItalic(false)

    fun decode(base64: String): List<ItemStack> {
        val list = NbtIo.readCompressed(Base64.getDecoder().decode(base64).inputStream(), NbtAccounter.unlimitedHeap())
            .getList("i").orElseThrow { IllegalArgumentException("no item list") }
        return List(list.size) { stack(list.getCompoundOrEmpty(it)) }
    }

    fun stack(tag: CompoundTag): ItemStack {
        if (tag.isEmpty) return ItemStack.EMPTY
        val id = tag.getIntOr("id", 0); val damage = tag.getIntOr("Damage", 0)
        val patch = DataComponentPatch.builder()
        val item = if (id == 373) {
            patch.set(DataComponents.POTION_CONTENTS, LegacyTable.potion(damage))
            if (damage and 16384 != 0) SPLASH_POTION else POTION
        } else LegacyTable.item(id, damage) ?: BARRIER
        tag.getCompound("tag").ifPresent { apply(it, patch) }
        tag.getCompound("components").ifPresent { c ->
            c.forEach { k, v -> Identifier.tryParse(k)?.let(BuiltInRegistries.DATA_COMPONENT_TYPE::getValue)?.let { decodeInto(patch, it, v) } }
        }
        return ItemStack(BuiltInRegistries.ITEM.wrapAsHolder(item), tag.getIntOr("Count", 1), patch.build())
    }

    private fun apply(tag: CompoundTag, patch: DataComponentPatch.Builder) = tag.forEach { key, value ->
        when (key) {
            "display" -> (value as? CompoundTag)?.forEach { k, v ->
                when (k) {
                    "Name" -> v.asString().ifPresent { patch.set(DataComponents.CUSTOM_NAME, text(it)) }
                    "Lore" -> (v as? ListTag)?.let { l -> val lines = List(l.size) { text(l.getStringOr(it, "")) }; patch.set(DataComponents.LORE, ItemLore(lines, lines)) }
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
        val v = owner.getCompoundOrEmpty("Properties").getListOrEmpty("textures").getCompoundOrEmpty(0).getString("Value").orElse(null) ?: return null
        return profiles[v] ?: run {
            if (profiles.size >= CACHE) profiles.clear()
            ResolvableProfile.createResolved(GameProfile(UUID.nameUUIDFromBytes(v.toByteArray()), "_", PropertyMap(ImmutableMultimap.of("textures", Property("textures", v)))))
                .also { profiles[v] = it }
        }
    }

    private fun text(s: String): Component = texts[s] ?: run {
        if (texts.size >= CACHE) texts.clear()
        parse(s).also { texts[s] = it }
    }

    private fun parse(s: String): Component {
        if ('§' !in s) return Component.literal(s).setStyle(plain)
        val root = Component.empty(); var style = plain; var start = 0; var i = 0
        while (i < s.length) {
            if (s[i] != '§') { i++; continue }
            if (i > start) root.append(Component.literal(s.substring(start, i)).setStyle(style))
            val f = if (i + 1 < s.length) ChatFormatting.getByCode(s[i + 1]) else null
            style = when { f == null -> style; f == ChatFormatting.RESET -> plain; f <= ChatFormatting.WHITE -> plain.withColor(f); else -> style.applyFormat(f) }
            i += 2; start = i
        }
        if (start < s.length) root.append(Component.literal(s.substring(start)).setStyle(style))
        return root
    }
}

object LegacyTable {
    private val map by lazy { build() }
    fun item(id: Int, damage: Int): Item? {
        val d = when (id) { 6, 44, 126, 175, 182 -> damage and 7; 17, 18, 161, 162 -> damage and 3; else -> damage }
        return (if (d in 0..255) map.get((id shl 8) or d) else null) ?: map.get(id shl 8)
    }

    private val potions by lazy {
        arrayOf(
            WATER, REGENERATION, SWIFTNESS, FIRE_RESISTANCE, POISON, HEALING, NIGHT_VISION, WATER, WEAKNESS, STRENGTH, SLOWNESS, LEAPING, HARMING, WATER_BREATHING, INVISIBILITY, WATER,
            AWKWARD, REGENERATION, SWIFTNESS, FIRE_RESISTANCE, POISON, HEALING, NIGHT_VISION, WATER, WEAKNESS, STRENGTH, SLOWNESS, LEAPING, HARMING, WATER_BREATHING, INVISIBILITY, WATER,
            THICK, STRONG_REGENERATION, STRONG_SWIFTNESS, FIRE_RESISTANCE, STRONG_POISON, STRONG_HEALING, NIGHT_VISION, WATER, WEAKNESS, STRONG_STRENGTH, SLOWNESS, STRONG_LEAPING, STRONG_HARMING, WATER_BREATHING, INVISIBILITY, WATER,
            WATER, STRONG_REGENERATION, STRONG_SWIFTNESS, FIRE_RESISTANCE, STRONG_POISON, STRONG_HEALING, NIGHT_VISION, WATER, WEAKNESS, STRONG_STRENGTH, SLOWNESS, STRONG_LEAPING, STRONG_HARMING, WATER_BREATHING, INVISIBILITY, WATER,
            MUNDANE, LONG_REGENERATION, LONG_SWIFTNESS, LONG_FIRE_RESISTANCE, LONG_POISON, HEALING, LONG_NIGHT_VISION, WATER, LONG_WEAKNESS, LONG_STRENGTH, LONG_SLOWNESS, LONG_LEAPING, HARMING, LONG_WATER_BREATHING, LONG_INVISIBILITY, WATER,
            AWKWARD, LONG_REGENERATION, LONG_SWIFTNESS, LONG_FIRE_RESISTANCE, LONG_POISON, HEALING, LONG_NIGHT_VISION, WATER, LONG_WEAKNESS, LONG_STRENGTH, LONG_SLOWNESS, LONG_LEAPING, HARMING, LONG_WATER_BREATHING, LONG_INVISIBILITY, WATER,
            THICK, REGENERATION, SWIFTNESS, LONG_FIRE_RESISTANCE, POISON, STRONG_HEALING, LONG_NIGHT_VISION, WATER, LONG_WEAKNESS, STRENGTH, LONG_SLOWNESS, LEAPING, STRONG_HARMING, LONG_WATER_BREATHING, LONG_INVISIBILITY, WATER,
            WATER, REGENERATION, SWIFTNESS, LONG_FIRE_RESISTANCE, POISON, STRONG_HEALING, LONG_NIGHT_VISION, WATER, LONG_WEAKNESS, STRENGTH, LONG_SLOWNESS, LEAPING, STRONG_HARMING, LONG_WATER_BREATHING, LONG_INVISIBILITY, WATER
        ).map(::PotionContents)
    }
    fun potion(damage: Int): PotionContents = potions[damage and 127]

    private fun build() = Int2ObjectOpenHashMap<Item>(1024).apply {
        fun n(id: Int, vararg items: Item) = items.forEachIndexed { i, it -> put((id + i) shl 8, it) }
        fun c(id: Int, vararg items: Item) = items.forEachIndexed { d, it -> put((id shl 8) or d, it) }
        fun at(id: Int, vararg items: Pair<Int, Item>) = items.forEach { (d, it) -> put((id shl 8) or d, it) }
        fun colors(id: Int, set: ColorCollection<Item>) = c(id, *set.asList().toTypedArray())
        n(2, GRASS_BLOCK); n(4, COBBLESTONE); n(7, BEDROCK, WATER_BUCKET, WATER_BUCKET, LAVA_BUCKET, LAVA_BUCKET); n(13, GRAVEL, GOLD_ORE, IRON_ORE, COAL_ORE)
        n(20, GLASS, LAPIS_ORE, LAPIS_BLOCK, DISPENSER); n(25, NOTE_BLOCK); n(27, POWERED_RAIL, DETECTOR_RAIL, STICKY_PISTON, COBWEB); n(33, PISTON, PISTON)
        n(36, PISTON, DANDELION); n(39, BROWN_MUSHROOM, RED_MUSHROOM, GOLD_BLOCK, IRON_BLOCK, STONE_SLAB)
        n(45, BRICKS, TNT, BOOKSHELF, MOSSY_COBBLESTONE, OBSIDIAN, TORCH, AIR, SPAWNER, OAK_STAIRS, CHEST, REDSTONE, DIAMOND_ORE, DIAMOND_BLOCK, CRAFTING_TABLE, WHEAT, FARMLAND, FURNACE, FURNACE, OAK_SIGN, OAK_DOOR, LADDER, RAIL, COBBLESTONE_STAIRS, OAK_SIGN, LEVER, STONE_PRESSURE_PLATE, IRON_DOOR, OAK_PRESSURE_PLATE, REDSTONE_ORE, REDSTONE_ORE)
        n(76, REDSTONE_TORCH, STONE_BUTTON, SNOW, ICE, SNOW_BLOCK, CACTUS, CLAY, SUGAR_CANE, JUKEBOX, OAK_FENCE, CARVED_PUMPKIN, NETHERRACK, SOUL_SAND, GLOWSTONE, AIR, JACK_O_LANTERN, CAKE, REPEATER, REPEATER); n(96, OAK_TRAPDOOR)
        n(99, BROWN_MUSHROOM_BLOCK, RED_MUSHROOM_BLOCK, IRON_BARS, GLASS_PANE, MELON, MELON, PUMPKIN, VINE, OAK_FENCE_GATE, BRICK_STAIRS, STONE_BRICK_STAIRS, MYCELIUM, LILY_PAD, NETHER_BRICKS, NETHER_BRICK_FENCE, NETHER_BRICK_STAIRS, NETHER_WART, ENCHANTING_TABLE, BREWING_STAND, CAULDRON, AIR, END_PORTAL_FRAME, END_STONE, DRAGON_EGG, REDSTONE_LAMP, REDSTONE_LAMP, OAK_SLAB)
        n(127, COCOA_BEANS, SANDSTONE_STAIRS, EMERALD_ORE, ENDER_CHEST, TRIPWIRE_HOOK, STRING, EMERALD_BLOCK, SPRUCE_STAIRS, BIRCH_STAIRS, JUNGLE_STAIRS, COMMAND_BLOCK, BEACON); n(140, FLOWER_POT, CARROT, POTATO, OAK_BUTTON)
        n(146, TRAPPED_CHEST, LIGHT_WEIGHTED_PRESSURE_PLATE, HEAVY_WEIGHTED_PRESSURE_PLATE, COMPARATOR, COMPARATOR, DAYLIGHT_DETECTOR, REDSTONE_BLOCK, NETHER_QUARTZ_ORE, HOPPER); n(156, QUARTZ_STAIRS, ACTIVATOR_RAIL, DROPPER)
        n(163, ACACIA_STAIRS, DARK_OAK_STAIRS, SLIME_BLOCK, BARRIER, IRON_TRAPDOOR); n(169, SEA_LANTERN, HAY_BLOCK); n(172, TERRACOTTA, COAL_BLOCK, PACKED_ICE); n(178, DAYLIGHT_DETECTOR); n(180, RED_SANDSTONE_STAIRS)
        n(183, SPRUCE_FENCE_GATE, BIRCH_FENCE_GATE, JUNGLE_FENCE_GATE, DARK_OAK_FENCE_GATE, ACACIA_FENCE_GATE, SPRUCE_FENCE, BIRCH_FENCE, JUNGLE_FENCE, DARK_OAK_FENCE, ACACIA_FENCE)
        n(256, IRON_SHOVEL, IRON_PICKAXE, IRON_AXE, FLINT_AND_STEEL, APPLE, BOW, ARROW)
        n(264, DIAMOND, IRON_INGOT, GOLD_INGOT, IRON_SWORD, WOODEN_SWORD, WOODEN_SHOVEL, WOODEN_PICKAXE, WOODEN_AXE, STONE_SWORD, STONE_SHOVEL, STONE_PICKAXE, STONE_AXE, DIAMOND_SWORD, DIAMOND_SHOVEL, DIAMOND_PICKAXE, DIAMOND_AXE, STICK, BOWL, MUSHROOM_STEW, GOLDEN_SWORD, GOLDEN_SHOVEL, GOLDEN_PICKAXE, GOLDEN_AXE, STRING, FEATHER, GUNPOWDER, WOODEN_HOE, STONE_HOE, IRON_HOE, DIAMOND_HOE, GOLDEN_HOE, WHEAT_SEEDS, WHEAT, BREAD, LEATHER_HELMET, LEATHER_CHESTPLATE, LEATHER_LEGGINGS, LEATHER_BOOTS, CHAINMAIL_HELMET, CHAINMAIL_CHESTPLATE, CHAINMAIL_LEGGINGS, CHAINMAIL_BOOTS, IRON_HELMET, IRON_CHESTPLATE, IRON_LEGGINGS, IRON_BOOTS, DIAMOND_HELMET, DIAMOND_CHESTPLATE, DIAMOND_LEGGINGS, DIAMOND_BOOTS, GOLDEN_HELMET, GOLDEN_CHESTPLATE, GOLDEN_LEGGINGS, GOLDEN_BOOTS, FLINT, PORKCHOP, COOKED_PORKCHOP, PAINTING)
        n(323, OAK_SIGN, OAK_DOOR, BUCKET, WATER_BUCKET, LAVA_BUCKET, MINECART, SADDLE, IRON_DOOR, REDSTONE, SNOWBALL, OAK_BOAT, LEATHER, MILK_BUCKET, BRICK, CLAY_BALL, SUGAR_CANE, PAPER, BOOK, SLIME_BALL, CHEST_MINECART, FURNACE_MINECART, EGG, COMPASS, FISHING_ROD, CLOCK, GLOWSTONE_DUST); n(352, BONE, SUGAR, CAKE)
        n(356, REPEATER, COOKIE, FILLED_MAP, SHEARS, MELON_SLICE, PUMPKIN_SEEDS, MELON_SEEDS, BEEF, COOKED_BEEF, CHICKEN, COOKED_CHICKEN, ROTTEN_FLESH, ENDER_PEARL, BLAZE_ROD, GHAST_TEAR, GOLD_NUGGET, NETHER_WART, POTION, GLASS_BOTTLE, SPIDER_EYE, FERMENTED_SPIDER_EYE, BLAZE_POWDER, MAGMA_CREAM, BREWING_STAND, CAULDRON, ENDER_EYE, GLISTERING_MELON_SLICE, POLAR_BEAR_SPAWN_EGG, EXPERIENCE_BOTTLE, FIRE_CHARGE, WRITABLE_BOOK, WRITTEN_BOOK, EMERALD, ITEM_FRAME, FLOWER_POT, CARROT, POTATO, BAKED_POTATO, POISONOUS_POTATO, MAP, GOLDEN_CARROT)
        n(398, CARROT_ON_A_STICK, NETHER_STAR, PUMPKIN_PIE, FIREWORK_ROCKET, FIREWORK_STAR, ENCHANTED_BOOK, COMPARATOR, NETHER_BRICK, QUARTZ, TNT_MINECART, HOPPER_MINECART, PRISMARINE_SHARD, PRISMARINE_CRYSTALS, RABBIT, COOKED_RABBIT, RABBIT_STEW, RABBIT_FOOT, RABBIT_HIDE, ARMOR_STAND, IRON_HORSE_ARMOR, GOLDEN_HORSE_ARMOR, DIAMOND_HORSE_ARMOR, LEAD, NAME_TAG, COMMAND_BLOCK_MINECART, MUTTON, COOKED_MUTTON)
        n(427, SPRUCE_DOOR, BIRCH_DOOR, JUNGLE_DOOR, ACACIA_DOOR, DARK_OAK_DOOR)
        n(501, COPPER_SWORD, COPPER_SHOVEL, COPPER_PICKAXE, COPPER_AXE, COPPER_HOE, COPPER_HELMET, COPPER_CHESTPLATE, COPPER_LEGGINGS, COPPER_BOOTS, NETHERITE_SWORD, NETHERITE_SHOVEL, NETHERITE_PICKAXE, NETHERITE_AXE, NETHERITE_HOE, NETHERITE_HELMET, NETHERITE_CHESTPLATE, NETHERITE_LEGGINGS, NETHERITE_BOOTS)
        n(2256, MUSIC_DISC_13, MUSIC_DISC_CAT, MUSIC_DISC_BLOCKS, MUSIC_DISC_CHIRP, MUSIC_DISC_FAR, MUSIC_DISC_MALL, MUSIC_DISC_MELLOHI, MUSIC_DISC_STAL, MUSIC_DISC_STRAD, MUSIC_DISC_WARD, MUSIC_DISC_11, MUSIC_DISC_WAIT)
        c(1, STONE, GRANITE, POLISHED_GRANITE, DIORITE, POLISHED_DIORITE, ANDESITE, POLISHED_ANDESITE); c(3, DIRT, COARSE_DIRT, PODZOL); c(5, OAK_PLANKS, SPRUCE_PLANKS, BIRCH_PLANKS, JUNGLE_PLANKS, ACACIA_PLANKS, DARK_OAK_PLANKS)
        c(6, OAK_SAPLING, SPRUCE_SAPLING, BIRCH_SAPLING, JUNGLE_SAPLING, ACACIA_SAPLING, DARK_OAK_SAPLING); c(12, SAND, RED_SAND); c(17, OAK_LOG, SPRUCE_LOG, BIRCH_LOG, JUNGLE_LOG)
        c(18, OAK_LEAVES, SPRUCE_LEAVES, BIRCH_LEAVES, JUNGLE_LEAVES); c(19, SPONGE, WET_SPONGE); c(24, SANDSTONE, CHISELED_SANDSTONE, CUT_SANDSTONE); c(31, DEAD_BUSH, SHORT_GRASS, FERN); c(32, DEAD_BUSH)
        c(38, POPPY, BLUE_ORCHID, ALLIUM, AZURE_BLUET, RED_TULIP, ORANGE_TULIP, WHITE_TULIP, PINK_TULIP, OXEYE_DAISY); c(44, STONE_SLAB, SANDSTONE_SLAB, PETRIFIED_OAK_SLAB, COBBLESTONE_SLAB, BRICK_SLAB, STONE_BRICK_SLAB, NETHER_BRICK_SLAB, QUARTZ_SLAB)
        c(97, INFESTED_STONE, INFESTED_COBBLESTONE, INFESTED_STONE_BRICKS, INFESTED_MOSSY_STONE_BRICKS, INFESTED_CRACKED_STONE_BRICKS, INFESTED_CHISELED_STONE_BRICKS); c(98, STONE_BRICKS, MOSSY_STONE_BRICKS, CRACKED_STONE_BRICKS, CHISELED_STONE_BRICKS)
        c(126, OAK_SLAB, SPRUCE_SLAB, BIRCH_SLAB, JUNGLE_SLAB, ACACIA_SLAB, DARK_OAK_SLAB); c(139, COBBLESTONE_WALL, MOSSY_COBBLESTONE_WALL); c(144, SKELETON_SKULL, WITHER_SKELETON_SKULL, ZOMBIE_HEAD, PLAYER_HEAD, CREEPER_HEAD, DRAGON_HEAD)
        c(145, ANVIL, CHIPPED_ANVIL, DAMAGED_ANVIL); c(155, QUARTZ_BLOCK, CHISELED_QUARTZ_BLOCK, QUARTZ_PILLAR, QUARTZ_PILLAR, QUARTZ_PILLAR); c(161, ACACIA_LEAVES, DARK_OAK_LEAVES); c(162, ACACIA_LOG, DARK_OAK_LOG)
        c(168, PRISMARINE, PRISMARINE_BRICKS, DARK_PRISMARINE); c(175, SUNFLOWER, LILAC, TALL_GRASS, LARGE_FERN, ROSE_BUSH, PEONY); c(179, RED_SANDSTONE, CHISELED_RED_SANDSTONE, CUT_RED_SANDSTONE); c(182, RED_SANDSTONE_SLAB)
        c(263, COAL, CHARCOAL); c(322, GOLDEN_APPLE, ENCHANTED_GOLDEN_APPLE); c(349, COD, SALMON, TROPICAL_FISH, PUFFERFISH); c(350, COOKED_COD, COOKED_SALMON)
        at(351, 0 to INK_SAC, 3 to COCOA_BEANS, 4 to LAPIS_LAZULI, 15 to BONE_MEAL)
        at(383, 4 to ELDER_GUARDIAN_SPAWN_EGG, 5 to WITHER_SKELETON_SPAWN_EGG, 6 to STRAY_SPAWN_EGG, 23 to HUSK_SPAWN_EGG, 27 to ZOMBIE_VILLAGER_SPAWN_EGG, 28 to SKELETON_HORSE_SPAWN_EGG, 29 to ZOMBIE_HORSE_SPAWN_EGG, 31 to DONKEY_SPAWN_EGG, 32 to MULE_SPAWN_EGG, 35 to VEX_SPAWN_EGG, 36 to VINDICATOR_SPAWN_EGG, 50 to CREEPER_SPAWN_EGG, 51 to SKELETON_SPAWN_EGG, 52 to SPIDER_SPAWN_EGG, 54 to ZOMBIE_SPAWN_EGG, 55 to SLIME_SPAWN_EGG, 56 to GHAST_SPAWN_EGG, 57 to ZOMBIFIED_PIGLIN_SPAWN_EGG, 58 to ENDERMAN_SPAWN_EGG, 59 to CAVE_SPIDER_SPAWN_EGG, 60 to SILVERFISH_SPAWN_EGG, 61 to BLAZE_SPAWN_EGG, 62 to MAGMA_CUBE_SPAWN_EGG, 63 to ENDER_DRAGON_SPAWN_EGG, 64 to WITHER_SPAWN_EGG, 65 to BAT_SPAWN_EGG, 66 to WITCH_SPAWN_EGG, 67 to ENDERMITE_SPAWN_EGG, 68 to GUARDIAN_SPAWN_EGG, 69 to SHULKER_SPAWN_EGG, 90 to PIG_SPAWN_EGG, 91 to SHEEP_SPAWN_EGG, 92 to COW_SPAWN_EGG, 93 to CHICKEN_SPAWN_EGG, 94 to SQUID_SPAWN_EGG, 95 to WOLF_SPAWN_EGG, 96 to MOOSHROOM_SPAWN_EGG, 97 to SNOW_GOLEM_SPAWN_EGG, 98 to OCELOT_SPAWN_EGG, 99 to IRON_GOLEM_SPAWN_EGG, 100 to HORSE_SPAWN_EGG, 101 to RABBIT_SPAWN_EGG, 102 to POLAR_BEAR_SPAWN_EGG, 103 to LLAMA_SPAWN_EGG, 105 to PARROT_SPAWN_EGG, 120 to VILLAGER_SPAWN_EGG)
        c(397, SKELETON_SKULL, WITHER_SKELETON_SKULL, ZOMBIE_HEAD, PLAYER_HEAD, CREEPER_HEAD, DRAGON_HEAD)
        colors(26, BED); colors(35, WOOL); colors(95, STAINED_GLASS); colors(159, DYED_TERRACOTTA); colors(160, STAINED_GLASS_PANE); colors(171, CARPET); colors(355, BED)
        BANNER.asList().forEachIndexed { i, it -> put((425 shl 8) or (15 - i), it) }; n(176, BANNER.white(), BANNER.white())
        DYE.asList().forEachIndexed { i, it -> if (15 - i in 1..14 && 15 - i !in 3..4) put((351 shl 8) or (15 - i), it) }
    }
}
