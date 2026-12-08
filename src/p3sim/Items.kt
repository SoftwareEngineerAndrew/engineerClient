package com.engineerclient.p3sim

import com.adm.utils.skyblock.dungeon.DungeonClass
import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.google.common.collect.ImmutableMultimap
import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.*
import it.unimi.dsi.fastutil.ints.IntArrayList
import net.fabricmc.fabric.api.event.player.*
import net.minecraft.ChatFormatting
import net.minecraft.core.*
import net.minecraft.core.component.*
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.core.registries.*
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.*
import net.minecraft.network.protocol.game.*
import net.minecraft.resources.Identifier
import net.minecraft.server.level.*
import net.minecraft.sounds.*
import net.minecraft.util.Unit as McUnit
import net.minecraft.world.*
import net.minecraft.world.effect.*
import net.minecraft.world.entity.*
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.decoration.*
import net.minecraft.world.entity.monster.Creeper
import net.minecraft.world.entity.player.*
import net.minecraft.world.entity.projectile.*
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.inventory.*
import net.minecraft.world.item.*
import net.minecraft.world.item.Item as McItem
import net.minecraft.world.item.component.*
import net.minecraft.world.item.enchantment.*
import net.minecraft.world.level.*
import net.minecraft.world.level.block.*
import net.minecraft.world.level.block.Blocks as McBlocks
import net.minecraft.world.level.block.piston.*
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.*
import net.minecraft.world.level.saveddata.maps.MapId
import net.minecraft.world.phys.*
import net.minecraft.world.phys.shapes.CollisionContext
import java.util.*
import kotlin.collections.ArrayDeque
import kotlin.math.*
import kotlin.random.Random

object ClearItems {
    const val SPIRIT_LEAP = "SPIRIT_LEAP"; const val INFINILEAP = "INFINITE_SPIRIT_LEAP"; const val INERT_NOTE_GAP = 40
    fun leapCooldownTicks(id: String, mage: Boolean = false, doubled: Boolean = false) = if (id == SPIRIT_LEAP) 100 else if (mage) Math.round(40 * (1 - if (doubled) 0.74 else 0.49)).toInt() else 40
    fun leapConsumes(id: String) = id == SPIRIT_LEAP; fun inertNote(name: String) = "The $name ability is not in ADS yet."
    val INERT = mapOf("DUNGEON_DECOY" to "Decoy", "INFLATABLE_JERRY" to "Inflatable Jerry", "DUNGEON_TRAP" to "Trap", "DEFUSE_KIT" to "Defuse Kit", "TRAINING_WEIGHTS" to "Training Weights", "HEALING_VIII_SPLASH_POTION" to "Healing VIII Splash Potion", "POTION" to "Healing VIII Splash Potion")
}

object SimItems {
    internal fun plain(s: String): MutableComponent = Component.literal(s).withStyle { it.withItalic(false) }
    internal fun loreOf(lines: Iterable<String>) = ItemLore(lines.map(::plain))
    internal fun customData(id: String, extra: ((CompoundTag) -> Unit)? = null) = CustomData.of(CompoundTag().apply { putString("id", id); putBoolean("p3sim", true); extra?.invoke(this) })
    internal fun lookVec(yaw: Float, pitch: Float): Vec3 { val y = Math.toRadians(yaw.toDouble()); val p = Math.toRadians(pitch.toDouble()); return Vec3(-sin(y) * cos(p), -sin(p), cos(y) * cos(p)) }
    internal fun yawPitchTo(from: Vec3, to: Vec3): Pair<Float, Float> { val d = to.subtract(from); return Math.toDegrees(atan2(-d.x, d.z)).toFloat() to (-Math.toDegrees(atan2(d.y, hypot(d.x, d.z)))).toFloat() }

    private fun item(base: McItem, id: String, name: String, lore: List<String> = emptyList(), glint: Boolean = false, model: String? = null, style: String? = null, unbreakable: Boolean = true, count: Int = 1, extra: ((CompoundTag) -> Unit)? = null): ItemStack =
        ItemStack(base, count).apply {
            set(DataComponents.CUSTOM_NAME, plain(Lore.u(name))); if (lore.isNotEmpty()) set(DataComponents.LORE, loreOf(lore))
            if (glint) set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true); if (unbreakable) set(DataComponents.UNBREAKABLE, McUnit.INSTANCE)
            set(DataComponents.CUSTOM_DATA, customData(id, extra)); if (style != null) hy(this, model, style, unbreakable)
        }

    object Lore {
        private val GLYPH = Regex("\\{U([0-9A-F]{4})\\}"); fun u(t: String) = GLYPH.replace(t) { it.groupValues[1].toInt(16).toChar().toString() }
        private fun lines(raw: String) = raw.split("\n").map(::u)
        private fun wb(n: Int) = "\n§6Full Set Bonus: Witherborn §7($n/4)\n§7Spawns a wither minion every §e30\n§7seconds up to a maximum §a1 §7wither.\n§7Your withers will travel to and\n§7explode on nearby enemies."
        private fun terror(hp: Int, def: Int, ench: String, kind: String) = lines("§7Health: §c+$hp §9(+8)\n§7Defense: §a+$def §9(+8)\n§7Strength: §c+10 §9(+10)\n§7Crit Chance: §9+10% §9(+10%)\n§7Crit Damage: §9+60% §9(+10%)\n§7Attack Speed: §e+14% §9(+14%)\n§7Intelligence: §b+15 §9(+10)\n§7Speed: §f+13 §9(+1)\n§7Gemstones: §8[§8⚔§8] §8[§8⚔§8]\n\n$ench\n\n§6Tiered Bonus: Hydra Strike ({T}/4)\n§7Every §a0.2s§7, arrow attacks grant §c1§7\n§7stack of §6⁑ Hydra Strike§7. §8Lose 1 stack\n§8after {SEC}s of not gaining a stack.\n§7\n§7Each stack grants §c+{DMG}% Damage§7 and §b+1%\n§bArrow Speed§7.\n§7\n§7At §c10§7 stacks shoot §a+2§7 arrows that deal §c20%\n§cArrow Damage§8.\n\n§6§lLEGENDARY $kind")
        val HIDDEN = listOf("jukebox_playable", "painting/variant", "map_id", "fireworks", "attribute_modifiers", "unbreakable", "written_book_content", "banner_patterns", "trim", "potion_contents", "dyed_color", "charged_projectiles").map { "minecraft:$it" }
        val HIDDEN_BREAKER = HIDDEN + listOf("minecraft:enchantments", "minecraft:stored_enchantments")
        val SUPERBOOM_TNT = lines("§7Blows up cracked brick walls and\n§7crypts, which are typically found in\n§cDungeons §7and the §5Crystal Hollows§7.\n\n§9§lRARE")
        val HYPERION = lines("§7Gear Score: §d5000\n§7Damage: §c+2,195.2 §e(+30)\n§7Strength: §c+1,472 §e(+30) §9(+50)\n§7Crit Damage: §9+448%\n§7Attack Speed: §e+10.85% §9(+7%)\n§7Ferocity: §c+46.5\n§7Intelligence: §b+4,064 §9(+125) §d(+60)\n§7Gemstones: §6[§b{UE003}§6] §6[§b⚔§6]\n\n§d§lSwarm V, §9Bane of Arthropods VI, §9Champion X\n§9Cleave V, §9Critical VI, §9Cubism V\n§9Ender Slayer VI, §9Experience IV, §9Fire Aspect III\n§9First Strike IV, §9Giant Killer VII, §9Impaling III\n§9Lethality VI, §9Life Steal V, §9Looting IV\n§9Luck VI, §9Prosecute VI, §9Scavenger V\n§9Smite VII, §9Tabasco III, §9Thunderlord VI\n§9Vampirism VI, §9Venomous V\n\n§7Deals §c+50% §7damage to §8{UE085} Wither §7mobs.\n§7Grants §c+1 §c{UE050} Damage §7and §a+2 §b{UE003}\n§bIntelligence §7per §cCatacombs §7level.\n\n§aScroll Abilities:\n§b§l⦾ §6Ability: Wither Impact  §e§lRIGHT CLICK\n§7Teleport §a10 blocks§7 ahead of you\n§7dealing §c1,798,815.7 §7damage to nearby\n§7enemies. Also reduces your damage\n§7taken and grants an absorption\n§7shield for §e5 seconds§7.\n§8Mana Cost: §b270{UE003}\n\n§fKills: §61,304,218\n\n§d§la §d§lMYTHIC DUNGEON SWORD §d§la")
        val TERMINATOR = lines("§7Gear Score: §d4947\n§7Damage: §c+2,195.2 §e(+30)\n§7Strength: §c+761.6 §e(+30) §6[+5] §9(+34)\n§7Crit Chance: §9+46.5% §9(+15%)\n§7Crit Damage: §9+2,080% §9(+70%)\n§7Attack Speed: §e+62%\n§7Shot Cooldown: §a0.5s\n\n§d§lSoul Eater V, §9Chance V, §9Cubism V\n§9Flame II, §9Gravity VI, §9Impaling V\n§9Infinite Quiver X, §9Overload V, §9Piercing I\n§9Power VII, §9Snipe IV, §9Tabasco III\n§9Toxophilite X\n\n§7Shoots §b3 §7arrows at once.\n§7Can damage endermen.\n\n§cDivides your §9{UE02C} Crit Chance §cby 4!\n\n§6Ability: Salvation  §e§lLEFT CLICK\n§7Can be cast after landing §63 §7hits.\n§7Shoot a beam, penetrating up to §e5\n§7enemies.\n§7The beam always crits.\n§8Soulflow Cost: §31⸎\n\n§dShortbow: Instantly shoots!\n\n§fKills: §6157,045\n\n§9Precise Bonus\n§7Deal §a+10% §7extra damage when\n§7arrows hit the head of a mob.\n\n§8§l* §8Co-op Soulbound §8§l*\n§d§la §d§lMYTHIC DUNGEON BOW §d§la")
        val WITHER_CLOAK = lines("§7Gear Score: §d4964\n§7Defense: §a+1,475\n§7Damage: §c+1,121\n§7Strength: §c+796.5\n§7Crit Chance: §9+26.25% §9(+25%)\n§7Crit Damage: §9+177% §9(+30%)\n§7Intelligence: §b-295 §9(-50)\n\n§c§l⦾ §6Ability: Creeper Veil  §e§lRIGHT CLICK\n§7Spawns a layered veil that negates\n§7damage for §a10s§7, as follows:\n\n§8➤ §7Lose a layer on hit, consuming\n§430§4{UE028} Vitality §7and block up to §c5,850\n§7damage.\n§8➤ §7The damage blocked scales with\n§7your §5Dungeon Stat Boost §7while in §cThe\n§cCatacombs§7.\n§8➤ §7When the damage exceeds a\n§7layer's limit, another layer is\n§7consumed, until all damage is\n§7accounted for.\n§8➤ §7When you run out of §4{UE028} Vitality§7,\n§7consume all §4{UE028} Vitality §7and take slight\n§7knockback.\n§8➤ §7You cannot attack or regenerate\n§4{UE028} Vitality §7while the veil is up.\n\n§e§lRIGHT CLICK §7while active to\n§7deactivate. Cooldown is halved on\n§7deactivation.\n§8Vitality Cost: §430{UE028}\n§8Cooldown: §a10s\n\n§cThis item can be reclaimed! Use\n§e/reclaim §cto take back what's\n§crightfully yours!\n§6§la §6§lLEGENDARY DUNGEON SWORD §6§la")
        val ASPECT_OF_THE_VOID = lines("§7Damage: §c+120\n§7Strength: §c+140 §9(+40)\n§7Attack Speed: §e+5% §9(+5%)\n§7Intelligence: §b+100 §9(+100)\n§7Gemstones: §8[§7{UE003}§8]\n\n§d§lUltimate Wise V\n§7Reduces the ability mana cost of this\n§7item by §a50%§7.\n\n§b§l⦾ §6Ability: Instant Transmission  §e§lRIGHT CLICK\n§7Teleport §a12 blocks§7 ahead of you and\n§7gain §a+50 §f{UE022} Speed§7 for §a3 seconds§7.\n§8Mana Cost: §b18{UE003}\n\n§6Ability: Ether Transmission  §e§lSNEAK RIGHT CLICK\n§7Teleport to your targeted block up\n§7to §a61 blocks §7away.\n§8Soulflow Cost: §31\n§8Mana Cost: §b73{UE003}\n\n§6§la §6§lLEGENDARY SWORD §6§la")
        val JERRY_STAFF = lines("§7Damage: §c+88\n§7Strength: §c+40 §9(+40)\n§7Attack Speed: §e+5% §9(+5%)\n§7Intelligence: §b+320 §9(+100)\n\n§d§lUltimate Wise V\n§7Reduces the ability mana cost of this\n§7item by §a50%§7.\n\n§c§l⦾ §6Ability: Rapid-fire  §e§lRIGHT CLICK\n§7Shoots a Jerry bullet, dealing\n§c1,347.2 §7damage on impact and\n§7knocking you back.\n\n§7Each shot costs §3+14 mana §7more than\n§7the previous, resetting after §a4s §7of\n§7not firing.\n\n§8§l* §8Co-op Soulbound §8§l*\n§6§la §6§lLEGENDARY SWORD §6§la")
        val MOSQUITO_BOW = lines("§7Damage: §c+319\n§7Strength: §c+151\n§7Crit Damage: §9+39%\n§7Vitality: §4+20\n§7Shot Cooldown: §a0.5s\n\n§d§lDuplex I\n§7Shoot an extra arrow dealing §c4% §7of the\n§7first arrow's damage.\n§7Targets hit take §c1.1x §7fire damage\n§7for §a60s§7.\n§9Flame II\n§7Arrows ignite your enemies for §a4s§7,\n§7dealing §a6% §7of your damage per\n§7second.\n\n§6Ability: Eggsecute \n§7Arrows fired from this weapon deal\n§c3x §7damage to §aEgg Sacs §7spawned by\n§7the §cTarantula Broodfather§7!\n\n§6Ability: Nasty Bite  §e§lLEFT CLICK\n§7Shoot an enhanced shot, healing you\n§7for §c189❤ Health §7on hit.\n§8Vitality Cost: §410{UE028}\n\n§6Shortbow: Instantly shoots!\n\n§8This item can be reforged!\n§6§lLEGENDARY BOW")
        val ENDER_PEARL = lines("§8Collection Item\n\n§f§lCOMMON"); val SKYBLOCK_MENU = lines("§7View all of your SkyBlock progress,\n§7including your Skills, Collections,\n§7Recipes, and more!\n\n§eClick to open!")
        val INFINITE_SPIRIT_LEAP = lines("§c§l⦾ §6Ability: Spirit Leap  §e§lRIGHT CLICK\n§7Allows you to teleport to any teammate! Grants\n§a1 §7second of immunity after teleporting,\n§7immunity is cancelled upon dealing damage.\n§8Cooldown: §a2s\n\n§cDungeons only!\n\n§5§lEPIC DUNGEON ITEM")
        val FISHING_ROD = lines("§7Damage: §c+15\n§7Strength: §c+15\n§7Fishing Speed: §b+5\n§7Sea Creature Chance: §3+1%\n\n§9ථ Hook §8§lNONE\n§9ꨃ Line §8§lNONE\n§9࿉ Sinker §8§lNONE\n\n§7Talk to §2Roddy §7in the §2Backwater\n§2Bayou §7to apply parts to this rod.\n\n§8This item can be reforged!\n§f§lCOMMON FISHING ROD")
        val STARRED_SPIRIT_MASK = lines("§7Gear Score: §d2569\n§7Health: §c+857.6\n§7Defense: §a+480\n§7Intelligence: §b+1,440 §9(+200)\n§7Health Regen: §c+15.75\n§7Speed: §f+160\n§7Respiration: §3+384\n\n§d§lWisdom V, §9Hecatomb VIII, §9Respiration IV\n§9Respite V, §9Transylvanian V, §9Vampiric Vitality X\n\n§6Ability: Second Wind \n§7Instead of dying, gain §f+50{UE022} Speed\n§7and damage immunity for §a3 §7seconds.\n§7Also heals you for §a10% §7of your §c❤\n§cHealth §7over §a5 §7seconds.\n§8Cooldown: §a30s\n\n§d§la §d§lMYTHIC DUNGEON HELMET §d§la")
        val STARRED_BONZO_MASK = lines("§7Gear Score: §d2730\n§7Health: §c+960\n§7Defense: §a+640\n§7Intelligence: §b+960\n§7Health Regen: §c+15.75\n§7Speed: §f+38.4 §9(+6)\n§7Farming Wisdom: §3+6.2 §9(+4)\n\n§d§lWisdom V, §9Hecatomb V, §9Respite V\n§9Transylvanian V, §9Vampiric Vitality X\n\n§6Ability: Clownin' Around \n§7Instead of dying, gain damage\n§7immunity and §a+40 §c{UE00D} Strength §7for §a3s\n§7and fully replenish your health. The\n§7cooldown and Strength bonus you\n§7receive improve based on your\n§aDungeoneering Skill §7level. This ability\n§7only works while in §cThe Catacombs§7!\n§8Cooldown: §a180s\n\n§5§la §5§lEPIC DUNGEON HELMET §5§la")
        val TERROR_CHESTPLATE = terror(238, 73, "§7Mana Regeneration II§7, §7Vitality II", "CHESTPLATE"); val TERROR_LEGGINGS = terror(213, 63, "§7Breeze II§7, §7Speed I", "LEGGINGS"); val TERROR_BOOTS = terror(138, 48, "§7Blazing Resistance I§7, §7Experience I", "BOOTS")
        val SPEED_WITHER_BOOTS = lines("§7Gear Score: §d4935\n§7Health: §c+2,188.8 §e(+60) §c[+40] §9(+7)\n§7Defense: §a+812.8 §e(+30) §9(+7)\n§7Strength: §c+428.8 §9(+35) §d(+32)\n§7Crit Chance: §9+23.25% §9(+15%)\n§7Crit Damage: §9+608% §9(+50%)\n§7Intelligence: §b+224 §9(+25)\n§7Health Regen: §c+15.75\n§7Speed: §f+230.4\n§7Gemstones: §6[§d⚔§6] §6[§d⚔§6]\n\n§d§lLegion V, §9Depth Strider III, §9Feather Falling X\n§9Growth VI, §9Protection VI, §9Respite V\n§9Sugar Rush III, §9Vivacious Vitality VIII\n\n§7Reduces the damage you take from\n§7withers by §c10% §7and increases your\n§7arrow damage by §c5%§7.${wb(0)}\n\n§9Ancient Bonus\n§7Grants §a+1 §9{UE007} Crit Damage §7per\n§cCatacombs §7level.\n\n§d§la §d§lMYTHIC DUNGEON BOOTS §d§la")
        val SPEED_WITHER_LEGGINGS = lines("§7Gear Score: §d4015\n§7Health: §c+1,472\n§7Defense: §a+672\n§7Crit Damage: §9+288%\n§7Intelligence: §b+1,888 §9(+200) §d(+60)\n§7Health Regen: §c+15.75\n§7Speed: §f+192\n§7Gemstones: §6[§b⚔§6] §6[§b⚔§6]\n\n§d§lWisdom V, §9Respite V, §9Smarty Pants V\n§9Vampiric Vitality V\n\n§7Reduces the damage you take from\n§7withers by §c10% §7and increases your\n§7arrow damage by §c5%§7.${wb(0)}\n\n§d§la §d§lMYTHIC DUNGEON LEGGINGS §d§la")
        val MITHRIL_COAT = lines("§7Defense: §a+125\n§7Intelligence: §b+150 §9(+150)\n§7Speed: §f+15\n\n§6Ability: Mithril's Protection \n§7Any damage taken is max §a40% §7of the wearer's\n§c❤ Health§7. Gain §cRegeneration §7when this ability\n§7activates.\n\n§6§la §6§lLEGENDARY CHESTPLATE §6§la")
        val WISE_WITHER_BOOTS = lines("§7Gear Score: §d4175\n§7Health: §c+1,408\n§7Defense: §a+544\n§7Intelligence: §b+3,264 §9(+200) §d(+60)\n§7Health Regen: §c+15.75\n§7Speed: §f+38.4\n§7Gemstones: §6[§b{UE003}§6] §6[§b⚔§6]\n\n§d§lWisdom V, §9Depth Strider III, §9Feather Falling X\n§9Growth V, §9Protection V, §9Respite V\n§9Sugar Rush III, §9Vampiric Vitality V\n\n§7Reduces the damage you take from\n§7withers by §c10%§7.${wb(3)}\n\n§d§la §d§lMYTHIC DUNGEON BOOTS §d§la")
        val WISE_WITHER_LEGGINGS = lines("§7Gear Score: §d5000\n§7Health: §c+2,336 §e(+60)\n§7Defense: §a+992 §e(+30)\n§7Intelligence: §b+3,424 §9(+200) §d(+60)\n§7Health Regen: §c+15.75\n§7Gemstones: §6[§b{UE003}§6] §6[§b⚔§6]\n\n§d§lWisdom V, §9Growth V, §9Protection V\n§9Respite V, §9Smarty Pants V\n\n§7Reduces the damage you take from\n§7withers by §c10%§7.${wb(3)}\n\n§d§la §d§lMYTHIC DUNGEON LEGGINGS §d§la")
        val WISE_WITHER_CHESTPLATE = lines("§7Gear Score: §d5000\n§7Health: §c+2,617.6 §e(+60) §9(+14)\n§7Defense: §a+1,177.6 §e(+30) §9(+14)\n§7True Defense: §f+15.5\n§7Intelligence: §b+2,816 §9(+120) §d(+60)\n§7Health Regen: §c+15.75\n§7Gemstones: §6[§b{UE003}§6] §6[§b⚔§6]\n\n§d§lWisdom V, §9Growth V, §9Protection V\n§9Reflection V, §9Respite V, §9True Protection I\n\n§7Reduces the damage you take from\n§7withers by §c10%§7.${wb(3)}\n\n§9Loving Bonus\n§7Increases ability damage by §a5%§7.\n\n§d§la §d§lMYTHIC DUNGEON CHESTPLATE §d§la")
        val WISE_WITHER_HELMET = lines("§7Gear Score: §d5000\n§7Health: §c+1,932.8 §9(+7)\n§7Defense: §a+684.8 §9(+7)\n§7Strength: §c+224 §9(+35)\n§7Crit Chance: §9+23.25% §9(+15%)\n§7Crit Damage: §9+396.8% §9(+50%) §d(+12%)\n§7Intelligence: §b+3,072 §9(+25) §d(+30)\n§7Health Regen: §c+5.25\n§7Gemstones: §6[§b{UE003}§6] §6[§8⚔§6]\n\n§d§lLegion V, §9Big Brain V, §9Growth V\n§9Hecatomb X, §9Protection V, §9Rejuvenate V\n§9Strong Vitality V\n\n§7Reduces the damage you take from\n§7withers by §c10%§7.${wb(3)}\n\n§9Ancient Bonus\n§7Grants §a+1 §9{UE007} Crit Damage §7per\n§cCatacombs §7level.\n\n§d§la §d§lSHINY MYTHIC DUNGEON HELMET §d§la")
        val RACING_HELMET = lines("§7Health: §c+47 §9(+10)\n§7Defense: §a+10 §9(+10)\n§7Strength: §c+12 §9(+12)\n§7Crit Chance: §9+12% §9(+12%)\n§7Crit Damage: §9+12% §9(+12%)\n§7Attack Speed: §e+15% §9(+15%)\n§7Intelligence: §b+12 §9(+12)\n§7Speed: §f+400 §9(+1)\n\n§d§lWisdom V\n§7Gain §b5 §7Intelligence for every §b5\n§7levels of exp you have on you.\n§7Capped at §b100 §7Intelligence.\n§9Hecatomb IX §894\n§7Gain §a+0.92% §cCatacombs §7XP & §a+1.84% §3Class §7XP,\n§7doubled §7on §b§lS+ §7runs.\n§7Grants §c+7.4{UE010} §7per 10 §cCatacombs §7levels.\n§8100 S runs to tier up!\n\n§7Grants §f+100{UE022} Speed Cap§7.\n\n§8When horses are not fast enough,\n§8use a Racing Helmet instead.\n\n§7Purchased by: §6[MVP§9++§6] Player§f\n§7Purchased for: §64,545,454,545 Coins\n\n§8Auction #18\n§8Bid #2\n§8September 2025\n\n§9Renowned Bonus\n§7Increases all §cCombat §7stats and §b{UE01A}\n§bMagic Find §7by §a+1%§7.\n\n§d§la §d§lMYTHIC HELMET §d§la")
    }

    fun hy(s: ItemStack, model: String?, style: String, unbreakable: Boolean = true, hidden: List<String> = Lore.HIDDEN): ItemStack {
        if (model != null) s.set(DataComponents.ITEM_MODEL, Identifier.parse("hypixel_skyblock:item/$model"))
        s.set(DataComponents.TOOLTIP_STYLE, Identifier.parse("hypixel_skyblock:$style"))
        val types = LinkedHashSet<DataComponentType<*>>(); for (h in hidden) BuiltInRegistries.DATA_COMPONENT_TYPE.getValue(Identifier.parse(h))?.let(types::add)
        s.set(DataComponents.TOOLTIP_DISPLAY, TooltipDisplay(false, types)); if (!unbreakable) s.remove(DataComponents.UNBREAKABLE); return s
    }

    fun rankColour(name: String) = Math.floorMod(name.hashCode(), 100).let { if (it < 63) "§a" else if (it < 96) "§b" else "§6" }
    fun etherPuff(at: Vec3) = Sim.level.sendParticles(ParticleTypes.WITCH, at.x, at.y + 1.0, at.z, 25, 0.25, 1.0, 0.25, 0.0)
    fun gatePuffs(centre: Vec3, box: AABB) {
        val alongX = box.xsize >= box.zsize
        repeat(8 + Random.nextInt(8) + Random.nextInt(8)) {
            val a = if (alongX) Random.nextInt(box.minX.toInt() + 2, box.maxX.toInt() - 2) else Random.nextInt(box.minZ.toInt() + 2, box.maxZ.toInt() - 2); val b = Random.nextInt(-1, 2)
            val c = Vec3(if (alongX) a.toDouble() else floor(centre.x) + b, floor(centre.y - 3 + Random.nextInt(0, 19)), if (alongX) floor(centre.z) + b else a.toDouble())
            Sim.level.sendParticles(ParticleTypes.EXPLOSION, c.x, c.y, c.z, 3, 1.0, 1.0, 1.0, 0.0); Sim.sound(SoundEvents.GENERIC_EXPLODE, 0.5f, 0.49206f, c, SoundSource.BLOCKS)
        }
    }
    fun ghostStack(base: McItem, id: String?, name: String, count: Int = 1): ItemStack = if (id != null) item(base, id, name, unbreakable = false, count = count) else ItemStack(base, count).apply { set(DataComponents.CUSTOM_NAME, plain(name)) }
    fun idOf(s: ItemStack): String? = s.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getStringOr("id", "")?.takeIf { it.isNotEmpty() }

    internal fun texHash(hash: String): String = Base64.getEncoder().encodeToString("""{"textures":{"SKIN":{"url":"http://textures.minecraft.net/texture/$hash"}}}""".toByteArray())
    fun head(tex: String, name: String) = ItemStack(Items.PLAYER_HEAD).apply {
        set(DataComponents.PROFILE, ResolvableProfile.createResolved(GameProfile(UUID.nameUUIDFromBytes(tex.toByteArray()), "p3sim", PropertyMap(ImmutableMultimap.of("textures", com.mojang.authlib.properties.Property("textures", tex))))))
        set(DataComponents.CUSTOM_NAME, plain(name))
    }
    private fun headFromHash(hash: String) = head(texHash(hash), "x").apply { remove(DataComponents.CUSTOM_NAME) }
    internal fun headItem(tex: String, id: String, name: String, lore: List<String>, style: String, glint: Boolean = false, unbreakable: Boolean = true) =
        head(tex, name).apply { set(DataComponents.LORE, loreOf(lore)); if (glint) set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true); set(DataComponents.CUSTOM_DATA, customData(id)); hy(this, null, style, unbreakable) }

    val SUPERBOOM get() = item(Items.PAPER, "SUPERBOOM_TNT", "§9Superboom TNT", Lore.SUPERBOOM_TNT, glint = true, model = "uncategorized/superboom_tnt", style = "rare", unbreakable = false, count = 64)
    val HYPERION get() = item(Items.IRON_SWORD, "HYPERION", "§dHeroic Hyperion §6✪✪✪✪✪", Lore.HYPERION, glint = true, model = "uncategorized/hyperion", style = "mythic")
    val BONZO get() = item(Items.BLAZE_ROD, "STARRED_BONZO_STAFF", "§5\uE068 Heroic Bonzo's Staff §6✪✪✪✪✪", listOf("§7Gear Score: §d845 §8(1,213)", "§7Damage: §c+250 §8(+1,350)", "§7Strength: §c+185 §8(+550)", "§7Intelligence: §a+300 §8(+700)", "", "§9Ferocity: §a+10", "", "§7§8This item can be reforged!", "", "§6Ability: Showtime  §e§lRIGHT CLICK", "§7Shoots balloons that create a large explosion", "§7on impact, dealing up to §c16,956.3 §7damage.", "§8Mana Cost: §341", "", "§5§lEPIC DUNGEON SWORD"), glint = true).apply { set(DataComponents.ITEM_MODEL, Identifier.parse("hypixel_skyblock:item/island_relevant/dungeons/bonzos_staff_fragged")); set(DataComponents.TOOLTIP_STYLE, Identifier.parse("hypixel_skyblock:epic")) }
    val SPIRIT_BOW get() = item(Items.BOW, "ITEM_SPIRIT_BOW", "§5Spirit Shortbow", listOf("§7Shortbow: instantly shoots!"), glint = true)
    val DUNGEONBREAKER get() = item(Items.DIAMOND_PICKAXE, "DUNGEONBREAKER", "§cDungeonbreaker", breakerLore(charges), glint = true).apply {
        hy(this, null, "special", unbreakable = false, hidden = Lore.HIDDEN_BREAKER); set(DataComponents.TOOL, Tool(emptyList(), 1024f, 1, true))
        SimServer.level?.registryAccess()?.lookup(Registries.ENCHANTMENT)?.orElse(null)?.let { reg -> val e = ItemEnchantments.Mutable(ItemEnchantments.EMPTY); reg.get(Enchantments.EFFICIENCY).ifPresent { e.set(it, 10) }; reg.get(Enchantments.UNBREAKING).ifPresent { e.set(it, 10) }; set(DataComponents.ENCHANTMENTS, e.toImmutable()) }
    }
    val PEARLS get() = item(Items.ENDER_PEARL, "ENDER_PEARL", "§fEnder Pearl", Lore.ENDER_PEARL, style = "common", unbreakable = false, count = 12)
    val LEAP get() = headItem(texHash("377d4a206d7757f479f332ec1a2bbbee57cef97568dd88df81f4864aee7d3d98"), "INFINITE_SPIRIT_LEAP", "§5Infinileap", Lore.INFINITE_SPIRIT_LEAP, "epic", unbreakable = false)
    val JERRY get() = item(Items.GOLDEN_HORSE_ARMOR, "JERRY_STAFF", "§6Heroic Jerry-chine Gun §6✪✪✪✪✪", Lore.JERRY_STAFF, glint = true, model = "community_center/mayor/jerry/jerrychine_gun", style = "legendary", unbreakable = false)
    val CLOAK get() = item(Items.STONE_SWORD, "WITHER_CLOAK", "§6Odd Wither Cloak Sword", Lore.WITHER_CLOAK, model = "uncategorized/wither_cloak_sword", style = "legendary")
    val MENU get() = item(Items.NETHER_STAR, "SKYBLOCK_MENU", "§aSkyBlock Menu §7(Click)", Lore.SKYBLOCK_MENU, style = "common", unbreakable = false)
    val AOTV get() = item(Items.DIAMOND_SHOVEL, "ASPECT_OF_THE_VOID", "§6Heroic Aspect of the Void", Lore.ASPECT_OF_THE_VOID, glint = true, model = "slayer/enderman/aspect_of_the_void", style = "legendary") { it.putInt("ethermerge", 1); it.putInt("tuned_transmission", 4) }
    val PET_ROD get() = item(Items.FISHING_ROD, "PET_ROD", "§fFishing Rod", Lore.FISHING_ROD, style = "common")
    val TERMINATOR get() = item(Items.BOW, "TERMINATOR", "§dPrecise Terminator §6✪✪✪✪✪§c➎", Lore.TERMINATOR, glint = true, model = "slayer/enderman/weapons/terminator", style = "mythic")
    val MOSQUITO get() = item(Items.BOW, "MOSQUITO_BOW", "§6Mosquito Shortbow", Lore.MOSQUITO_BOW, glint = true, model = "slayer/spider/weapons/mosquito_shortbow", style = "legendary")
    val LAST_BREATH get() = item(Items.BOW, Bows.LAST_BREATH, "§6Last Breath", listOf("§9Duplex I", "§7Shoot an extra arrow dealing §a4%§7 of the", "§7first arrow's damage.", "", "§7Draw and release, like a vanilla bow.", "", "§6§lLEGENDARY BOW"), glint = true)
    val EXPLOSIVE_BOW get() = item(Items.BOW, Bows.EXPLOSIVE, "§5Explosive Bow", listOf("§7Damage: §c+100", "§7Strength: §c+20", "", "§6Ability: Explosive Shot", "§7Your arrows explode on impact, dealing", "§7damage to nearby enemies.", "", "§7Draw and release, like a vanilla bow.", "", "§5§lEPIC BOW"))

    private fun breakerLore(n: Int) = listOf("§7Speed: §f+20", "", "§6Ability: Dungeon Breaker §e§lDIG", "§7While in §cThe Catacombs§7, consume §e1§c\u2e15", "§7charge to break a block. §320§7 blocks can", "§7be broken at a time, and re-appear after", "§a10s§7. §e2§c\u2e15§7 charges are regenerated each", "§7second.", "", "§7Charges: §e$n§7/§e$MAX_CHARGES§c\u2e15", "", "§8§l* §8Co-op Soulbound §8§l*", "§c§lSPECIAL DUNGEON PICKAXE")
    private fun refreshBreakerLore() { val inv = Sim.player?.inventory ?: return; val lore = loreOf(breakerLore(charges)); for (i in 0 until inv.containerSize) inv.getItem(i).let { if (!it.isEmpty && idOf(it) == "DUNGEONBREAKER") it.set(DataComponents.LORE, lore) } }
    private var breakerHeld: Boolean? by perPlayer { null }
    fun miningEffects(p: ServerPlayer, force: Boolean = false) {
        val held = idOf(p.mainHandItem) == "DUNGEONBREAKER"; if (!force && held == breakerHeld && (held || p.hasEffect(MobEffects.HASTE))) return; breakerHeld = held
        if (held) { p.removeEffect(MobEffects.HASTE); p.removeEffect(MobEffects.MINING_FATIGUE) } else { p.addEffect(MobEffectInstance(MobEffects.HASTE, -1, 0, true, true, false)); p.addEffect(MobEffectInstance(MobEffects.MINING_FATIGUE, -1, 255, true, true, false)) }
    }

    private var quiverArrows by perPlayer { QUIVER_START }; private const val QUIVER_START = 2769; fun quiverShot() { if (quiverArrows > 0) quiverArrows-- }; private var quiverCache: Pair<Int, ItemStack>? = null
    private fun quiverPreview(): ItemStack {
        quiverCache?.let { (n, s) -> if (n == quiverArrows) return s }
        val lore = listOf("§7Damage: §c+1", "", "§8Stats added when shot!", "§f§lCOMMON ARROW", "§8§m                                ", "§7Arrows Remaining: §a" + "%,d".format(Locale.ROOT, quiverArrows), "", "§8This item is a preview of your", "§8currently selected arrow.")
        return ItemStack(Items.FEATHER, quiverArrows.coerceIn(1, 64)).apply {
            set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true); set(DataComponents.ITEM_MODEL, Identifier.parse("hypixel_skyblock:item/uncategorized/flint_arrow"))
            set(DataComponents.CUSTOM_NAME, Component.literal("Flint Arrow").withStyle { it.withItalic(false).withColor(ChatFormatting.WHITE) })
            set(DataComponents.LORE, ItemLore(lore.map { l -> Sim.legacy(l).copy().withStyle { it.withItalic(false) } }))
            set(DataComponents.CUSTOM_DATA, CustomData.of(CompoundTag().apply { putString("quiver_arrow", "true") })); quiverCache = quiverArrows to this
        }
    }
    private val MAGICAL_MAP by lazy { ItemStack(Items.FILLED_MAP).apply { set(DataComponents.CUSTOM_NAME, Component.literal("Magical Map").withStyle { it.withItalic(false).withColor(ChatFormatting.AQUA) }); set(DataComponents.LORE, ItemLore(listOf("Shows the layout of the Dungeon as", "it is explored and completed.").map { l -> Component.literal(l).withStyle { it.withItalic(false).withColor(ChatFormatting.GRAY) } })); set(DataComponents.MAP_ID, MapId(1024)); set(DataComponents.CUSTOM_DATA, CustomData.of(CompoundTag().apply { putString("id", "MAP"); putInt("dontSaveToProfile", 1); putInt("dontUpdateStack", 1) })) } }
    fun isSlot9(s: ItemStack) = s.get(DataComponents.CUSTOM_DATA)?.copyTag()?.let { t -> val id = t.getStringOr("id", ""); id == "SKYBLOCK_MENU" || t.getStringOr("quiver_arrow", "") == "true" || (id == "MAP" && t.contains("dontUpdateStack")) } == true
    private fun tickSlot9(p: ServerPlayer) {
        if (Masks.ghost) return; val inv = p.inventory; val cur = inv.getItem(8); if (!isSlot9(cur)) return; val held = inv.getItem(inv.selectedSlot); val heldId = idOf(held)
        val want = when { heldId != null && held.item is BowItem -> quiverPreview(); heldId == "INFINITE_SPIRIT_LEAP" -> MAGICAL_MAP; else -> if (idOf(cur) == "SKYBLOCK_MENU") return else MENU }
        if (!ItemStack.isSameItemSameComponents(cur, want) || cur.count != want.count) inv.setItem(8, want.copy())
    }

    enum class ArmorSet { MAXOR, TERROR, WISE }
    private fun piece(base: McItem, id: String, name: String, lore: List<String>, rgb: Int?, style: String) = item(base, id, name, lore, style = style).apply { if (rgb != null) set(DataComponents.DYED_COLOR, DyedItemColor(rgb)) }
    private fun terror(base: McItem, id: String, rgb: Int): ItemStack {
        val n = 3 + (if (terrorHelmet) 1 else 0); val sec = if (n >= 4) 10 else if (n == 3) 7 else 4; val dmg = if (n >= 4) 6 else if (n == 3) 4 else 2
        val (name, raw) = when (id) { "TERROR_CHESTPLATE" -> "§6Spiked Terror Chestplate" to Lore.TERROR_CHESTPLATE; "TERROR_LEGGINGS" -> "§6Spiked Terror Leggings" to Lore.TERROR_LEGGINGS; else -> "§6Spiked Terror Boots" to Lore.TERROR_BOOTS }
        return piece(base, id, name, raw.map { it.replace("{T}", "$n").replace("{SEC}", "$sec").replace("{DMG}", "$dmg") }, rgb, "legendary")
    }
    private var terrorHelmet = false
    fun equipArmor(p: ServerPlayer, set: ArmorSet? = null, terrorHelm: Boolean? = null) { terrorHelmet = terrorHelm ?: (idOf(p.getItemBySlot(EquipmentSlot.HEAD)) == "TERROR_HELMET"); val (c, l, f) = armorStacks(set); wear(p, EquipmentSlot.CHEST, c); wear(p, EquipmentSlot.LEGS, l); wear(p, EquipmentSlot.FEET, f); terrorHelmet = false }
    fun armorPiece(id: String): ItemStack? = ArmorSet.entries.firstNotNullOfOrNull { s -> armorStacks(s).toList().firstOrNull { idOf(it) == id } }
    private fun armorStacks(set: ArmorSet?) = when (set ?: ArmorSet.MAXOR) {
        ArmorSet.TERROR -> Triple(terror(Items.LEATHER_CHESTPLATE, "TERROR_CHESTPLATE", 4064687), terror(Items.LEATHER_LEGGINGS, "TERROR_LEGGINGS", 6104017), terror(Items.LEATHER_BOOTS, "TERROR_BOOTS", 8144108))
        ArmorSet.MAXOR -> Triple(piece(Items.CHAINMAIL_CHESTPLATE, "MITHRIL_COAT", "§6Necrotic Mithril Coat", Lore.MITHRIL_COAT, null, "legendary"), piece(Items.LEATHER_LEGGINGS, "SPEED_WITHER_LEGGINGS", "§dNecrotic Maxor's Leggings §6✪✪✪✪✪", Lore.SPEED_WITHER_LEGGINGS, 6107065, "mythic"), piece(Items.LEATHER_BOOTS, "SPEED_WITHER_BOOTS", "§dAncient Maxor's Boots §6✪✪✪✪✪§c➎", Lore.SPEED_WITHER_BOOTS, 9005512, "mythic"))
        ArmorSet.WISE -> Triple(piece(Items.LEATHER_CHESTPLATE, "WISE_WITHER_CHESTPLATE", "§dLoving Storm's Chestplate §6✪✪✪✪✪", Lore.WISE_WITHER_CHESTPLATE, 1545156, "mythic"), piece(Items.LEATHER_LEGGINGS, "WISE_WITHER_LEGGINGS", "§dNecrotic Storm's Leggings §6✪✪✪✪✪", Lore.WISE_WITHER_LEGGINGS, 1550532, "mythic"), piece(Items.LEATHER_BOOTS, "WISE_WITHER_BOOTS", "§dNecrotic Storm's Boots §6✪✪✪✪✪", Lore.WISE_WITHER_BOOTS, 1889508, "mythic"))
    }
    fun equipHelmet(p: ServerPlayer, wise: Boolean) = wear(p, EquipmentSlot.HEAD,
        if (wise) headItem(texHash("9ca6ac8396ba2fa64b0f2711dca20232c7a529126b96db6efaa8d7f2e1840d1"), "WISE_WITHER_HELMET", "§dShiny Ancient Storm's Helmet §6✪✪✪✪✪§c➊", Lore.WISE_WITHER_HELMET, "mythic", glint = true)
        else headItem(texHash("2ce0746b12ee4053958e140ba29593272bd84ca34baf50d0d80b5bc3c615e9c6"), "RACING_HELMET", "§dRenowned Racing Helmet", Lore.RACING_HELMET, "mythic", glint = true))
    fun wear(p: ServerPlayer, slot: EquipmentSlot, s: ItemStack) = p.inventory.setItem(slot.getIndex(36), s)

    fun giveHotbar(p: ServerPlayer, p3: Boolean = true, start: Boolean = false) {
        val inv = p.inventory; HotbarLayout.keep(p); val pet = P3Sim.phoenix; inv.clearContent()
        val bar = listOf(if (p3) SUPERBOOM else HYPERION, BONZO, TERMINATOR, DUNGEONBREAKER, PET_ROD, LEAP, JERRY, CLOAK, MENU)
        val extras = listOf(10 to (if (p3) HYPERION else SUPERBOOM), 11 to AOTV, 12 to SPIRIT_BOW, 13 to PEARLS, 14 to MOSQUITO, 15 to LAST_BREATH, 16 to EXPLOSIVE_BOW)
        val (items, held) = HotbarLayout.arrange(bar.mapIndexed { i, s -> i to s } + extras, p3); items.forEach { (slot, s) -> inv.setItem(slot, s) }
        Loadouts.applySaved(p, p3); if (!start && P3Sim.phoenix != pet) { P3Sim.setPhoenix(pet); Fight.applySpeed(p) }; if (p3 && P3Sim.terrorAtTerms) Loadouts.wearTerror(p); HotbarLayout.gave(p3, held)
        inv.selectedSlot = held; p.connection.send(ClientboundSetHeldSlotPacket(held)); p.containerMenu.broadcastChanges(); p.inventoryMenu.broadcastChanges()
    }

    const val SCEPTRE = "STARRED_BAT_WAND"; private const val SCEPTRE_RANGE = 24.0
    private fun sceptre(p: ServerPlayer) {
        val eye = p.eyePosition; val look = p.lookAngle; val wall = p.level().clip(ClipContext(eye, eye.add(look.scale(SCEPTRE_RANGE)), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p))
        val at = eye.add(look.scale(if (wall.type == HitResult.Type.MISS) SCEPTRE_RANGE else wall.location.distanceTo(eye)))
        Sim.level.sendParticles(ParticleTypes.EXPLOSION, at.x, at.y, at.z, 1, 0.0, 0.0, 0.0, 0.0); Sim.sound(SoundEvents.GENERIC_EXPLODE, 0.5f, 1.2f, at, SoundSource.PLAYERS)
    }
    private fun simServer(level: Level) = !level.isClientSide && level is ServerLevel && level.server === SimServer.server && SimServer.server != null
    private fun simClient(level: Level) = level.isClientSide && P3Sim.inSim
    private fun openMenuIfClient(level: Level, id: String?): InteractionResult = if (simClient(level) && id == "SKYBLOCK_MENU") { mc.execute { mc.gui.setScreen(SimRestartScreen()) }; InteractionResult.FAIL } else InteractionResult.PASS
    private inline fun onServerMainHand(player: Player, level: Level, hand: InteractionHand, what: String, crossinline fn: (ServerPlayer) -> InteractionResult): InteractionResult {
        if (hand != InteractionHand.MAIN_HAND || !simServer(level) || player !is ServerPlayer) return InteractionResult.PASS
        var res: InteractionResult = InteractionResult.PASS; EngineerClient.safely(what) { res = Sim.asPlayer(player) { fn(player) } }; return res
    }

    fun register() {
        UseItemCallback.EVENT.register { player, level, hand ->
            if (hand != InteractionHand.MAIN_HAND) return@register InteractionResult.PASS; val id = idOf(player.getItemInHand(hand)) ?: return@register InteractionResult.PASS
            if (simClient(level)) return@register openMenuIfClient(level, id)
            onServerMainHand(player, level, hand, "p3sim use $id") { p -> blockFired?.let { (bid, t) -> if (bid == id && Fight.serverTick - t in 0..1) { blockFired = null; return@onServerMainHand InteractionResult.SUCCESS } }; use(p, id) }
        }
        UseBlockCallback.EVENT.register { player, level, hand, hit ->
            if (hand != InteractionHand.MAIN_HAND) return@register InteractionResult.PASS; val id = idOf(player.getItemInHand(hand))
            if (simClient(level)) return@register openMenuIfClient(level, id)
            onServerMainHand(player, level, hand, "p3sim use block") { p -> useBlock(p, hit.blockPos, id, hit.direction).also { if (p.mainHandItem.item is BlockItem) p.connection.send(ClientboundSetPlayerInventoryPacket(p.inventory.selectedSlot, p.mainHandItem.copy())) } }
        }
        UseEntityCallback.EVENT.register { player, level, hand, entity, _ -> onServerMainHand(player, level, hand, "p3sim use entity") { p -> useEntity(p, entity) } }
        AttackEntityCallback.EVENT.register { player, level, _, entity, _ ->
            if (simClient(level)) return@register if (entity is ItemFrame) InteractionResult.FAIL else InteractionResult.PASS
            onServerMainHand(player, level, InteractionHand.MAIN_HAND, "p3sim hit entity") { p -> useEntity(p, entity, left = true) }
        }
    }

    private var hitHeld: BlockPos? = null; private val predicted = HashMap<BlockPos, Pair<Int, String>>(); private var clientTicks = 0
    private fun watchPredicted() {
        clientTicks++; if (predicted.isEmpty()) return; val level = mc.level ?: run { predicted.clear(); return }; val it = predicted.entries.iterator()
        while (it.hasNext()) { val (pos, v) = it.next(); val age = clientTicks - v.first; val now = level.getBlockState(pos); if (!now.isAir) { EngineerClient.logger.info("[p3sim] breaker: {},{},{} ({}) back in the game {} ticks after the hit as {}", pos.x, pos.y, pos.z, v.second, age, now.block.descriptionId.substringAfterLast('.')); it.remove() } else if (age > 40) it.remove() }
    }

    @JvmStatic fun clientTick() {
        EngineerClient.safely("p3sim breaker watch") { watchPredicted() }; if (!mc.options.keyAttack.isDown) { hitHeld = null; return }
        val player = mc.player ?: return; val level = mc.level ?: return
        if (mc.gui.screen() != null || player.isUsingItem || !simClient(level) || idOf(player.mainHandItem) != "DUNGEONBREAKER") return
        if (mc.hitResult?.type == HitResult.Type.BLOCK) player.swing(InteractionHand.MAIN_HAND, player.mainHandItem.attackAnimation, false)
    }

    @JvmStatic fun clientHitBlock(pos: BlockPos, face: Direction): Boolean {
        val player = mc.player ?: return false; val level = mc.level ?: return false; if (!simClient(level)) return false
        val at = pos.immutable(); val again = at == hitHeld; hitHeld = at; val held = idOf(player.mainHandItem); if (held == "DUNGEONBREAKER" && Practice.noBreaking()) return true
        val state = level.getBlockState(at); if (!again || held == "DUNGEONBREAKER") SimNet.send("hit", "${at.x},${at.y},${at.z},${face.ordinal},${if (again) 1 else 0}")
        if (held == "SUPERBOOM_TNT" || (state.block is LeverBlock && held != "DUNGEONBREAKER")) return true; if (held != "DUNGEONBREAKER") return false
        if (!state.isAir && state.getDestroySpeed(level, at) >= 0) { predicted[at] = clientTicks to state.block.descriptionId.substringAfterLast('.'); level.destroyBlock(at, false) }; return true
    }

    fun serverHit(p: ServerPlayer, data: String) {
        val v = data.split(','); if (v.size < 5) return; val at = BlockPos(v[0].toIntOrNull() ?: return, v[1].toIntOrNull() ?: return, v[2].toIntOrNull() ?: return)
        val face = Direction.entries.getOrNull(v[3].toIntOrNull() ?: return) ?: return; val again = v[4] == "1"; Blocks.clientHit(at); val held = idOf(p.mainHandItem)
        fun sendBack() { if (!p.isRemoved) p.connection.send(ClientboundBlockUpdatePacket(Sim.level, at)) }
        if (p.position().distanceTo(Vec3.atCenterOf(at)) > 12.0) { if (held == "DUNGEONBREAKER") sendBack(); return }
        (Fight.phase as? GoldorPhase)?.let { ph -> if (ph.leverAt(at) != null || ph.devices.lights.isLever(at)) { if (!again) ph.devices.leftClick(at); if (held != "DUNGEONBREAKER") return } }
        if (held == "SUPERBOOM_TNT") { if (!again) Fight.afterPing("superboom") { Fight.later(1, "superboom") { superboom(p, at, face) } }; return }
        if (held == "DUNGEONBREAKER") mine(p, at) else Fight.afterPing("hit ignored") { sendBack() }
    }

    @JvmStatic fun quiverArrow(p: Player, weapon: ItemStack): ItemStack? { if (idOf(weapon) !in Bows.DRAWN) return null; val level = p.level(); return if (if (level.isClientSide) P3Sim.inSim else SimServer.isSimLevel(level)) ItemStack(Items.ARROW) else null }
    @JvmStatic fun releaseBow(stack: ItemStack, level: Level, entity: LivingEntity, remainingTime: Int): Boolean? {
        val bow = idOf(stack)?.takeIf { it in Bows.DRAWN } ?: return null; if (!simServer(level) || entity !is ServerPlayer) return null
        val power = BowItem.getPowerForTime(stack.getUseDuration(entity) - remainingTime); if (power < 0.1f) return false; Bows.release(entity, bow, power); return true
    }
    @JvmStatic fun clientLeftClick() { val player = mc.player ?: return; val level = mc.level ?: return; if (!simClient(level)) return; val id = idOf(player.mainHandItem); if (id != null || Practice.active || Practice.clickRestarts()) SimNet.send("left", id ?: "") }
    fun serverLeftClick(p: ServerPlayer, held: String = "") {
        val id = idOf(p.mainHandItem); if (Sim.isHost(p) && (Practice.clickRestarts() || Practice.active && (id == "INFINITE_SPIRIT_LEAP" || held == "INFINITE_SPIRIT_LEAP"))) { Practice.restart(); return }
        if (Fight.phase == null && id == "STARRED_BONZO_STAFF") { val sneak = p.isShiftKeyDown; asClicked(p, "bonzo aotv") { if (sneak) etherwarp(p) else blink(p, 12) }; return }
        if (Mage.isMage() && Mage.beamItem(id)) { Fight.afterPing("mage beam") { Mage.click(p) }; return }; if (id in Bows.SHORTBOWS) Bows.click(p, id!!, left = true)
    }
    @JvmStatic fun clientDrop(fullStack: Boolean): Boolean { val level = mc.level ?: return false; if (mc.player == null || !simClient(level)) return false; SimNet.send("drop", if (fullStack) "1" else "0"); return true }
    fun serverDrop(p: ServerPlayer, fullStack: Boolean) { if (fullStack) { if (P3Sim.myClass == DungeonClass.ARCHER) asClicked(p, "archer ability") { volley(p) } else if (Mage.isMage()) Fight.afterPing("guided sheep") { Mage.ability(p) } } }

    private fun asClicked(p: ServerPlayer, what: String, prior: Boolean = false, run: () -> Unit) {
        val xRot = if (prior) Fight.lastRot.first else p.xRot; val yRot = if (prior) Fight.lastRot.second else p.yRot; val pos = p.position(); val at = Fight.serverTick
        Fight.afterPing(what) { if (p.isRemoved) return@afterPing; val nowX = p.xRot; val nowY = p.yRot; p.xRot = xRot; p.yRot = yRot; clickPos = if ((itemTpAt[p.uuid] ?: Int.MIN_VALUE) >= at) p.position() else pos; try { run() } finally { p.xRot = nowX; p.yRot = nowY; clickPos = null } }
    }
    private var clickPos: Vec3? = null; private val itemTpAt = HashMap<UUID, Int>()
    private fun tpKeepLook(p: ServerPlayer, x: Double, y: Double, z: Double) { itemTpAt[p.uuid] = Fight.serverTick; p.teleportTo(Sim.level, x, y, z, Relative.ROTATION, 0f, 0f, false); p.deltaMovement = Vec3.ZERO; p.fallDistance = 0.0 }

    fun reset() {
        itemTpAt.clear(); Mage.reset(); rapidLast = -1000; resetBreaker(); cloakUntil = 0; cloakReady = 0; vitality = 0; discardVeil()
        lastHype = -100; lastCure = -1000; bonzoLast = -100; jerryTick = -1; leapReady = 0; pearlLeapReady = 0; volleyReady = 0; blockFired = null; quiverArrows = QUIVER_START; breakerHeld = null; Bows.reset()
    }
    fun resetShared() { arrows.clear(); pendingMotion.clear(); if (liveRockets.isNotEmpty()) { val ids = IntArrayList(liveRockets); Sim.players().forEach { it.connection.send(ClientboundRemoveEntitiesPacket(ids)) }; liveRockets.clear() } }

    private fun use(p: ServerPlayer, id: String, fromBlock: Boolean = false): InteractionResult {
        (Fight.phase as? P1Maxor)?.let { if (it.usePylon(p.position())) return InteractionResult.SUCCESS }; if (id == "HYPERION") (Fight.phase as? P2Storm)?.beam()
        when (id) {
            "ASPECT_OF_THE_VOID" -> { val sneak = p.isShiftKeyDown; asClicked(p, "aotv") { if (sneak) etherwarp(p) else blink(p, 12) } }
            "HYPERION" -> { val cast = replayCast?.invoke(); asClicked(p, "hype") { if (cast?.also { if (it) lastHype = Fight.serverTick } ?: hypeReady()) implode(p) } }
            "ENDER_PEARL" -> { p.mainHandItem.shrink(1); Sim.chat("§cA mystical force in this room prevents you from using that ability!") }
            "STARRED_BONZO_STAFF" -> asClicked(p, "bonzo") { bonzo(p) }; "JERRY_STAFF" -> asClicked(p, "jerry", prior = !fromBlock) { jerry(p) }
            "WITHER_CLOAK" -> asClicked(p, "cloak") { cloak(p) }; SCEPTRE -> asClicked(p, "sceptre") { sceptre(p) }
            ClearItems.INFINILEAP, ClearItems.SPIRIT_LEAP -> openLeap(p, id); in ClearItems.INERT -> inertItem(p, id)
            "HAUNT_ABILITY" -> openHaunt(p); "SUPERBOOM_TNT" -> {}; in Bows.SHORTBOWS -> Bows.click(p, id, left = false)
            "PET_ROD" -> Fight.afterPing("pet rod") { Fight.later(1, "pet rod cast") { if (!p.isRemoved) castRod(p) } }
            else -> return InteractionResult.PASS
        }
        p.containerMenu.broadcastChanges(); return InteractionResult.SUCCESS
    }
    private fun resyncHeld(p: ServerPlayer) = p.connection.send(ClientboundContainerSetSlotPacket(0, p.inventoryMenu.incrementStateId(), 36 + p.inventory.selectedSlot, p.mainHandItem.copy()))
    private var inertNoteAt: Map<String, Int> by perPlayer { emptyMap() }
    private fun inertItem(p: ServerPlayer, id: String) { resyncHeld(p); val now = Fight.serverTick; if (now - (inertNoteAt[id] ?: -ClearItems.INERT_NOTE_GAP) >= ClearItems.INERT_NOTE_GAP) { inertNoteAt = inertNoteAt + (id to now); ClearItems.INERT[id]?.let { Sim.note(ClearItems.inertNote(it)) } } }
    fun vanillaLeverToggle(pos: BlockPos) {
        val st = (Blocks.get(pos) ?: Sim.level.getBlockState(pos)).takeIf { it.hasProperty(LeverBlock.POWERED) } ?: return
        val on = !st.getValue(LeverBlock.POWERED); Blocks.set(pos, st.setValue(LeverBlock.POWERED, on)); Sim.sound(SoundEvents.LEVER_CLICK, 0.3f, if (on) 0.5873016f else 0.4920635f, Vec3.atCenterOf(pos), SoundSource.BLOCKS)
    }
    private fun useBlock(p: ServerPlayer, pos: BlockPos, id: String?, hitFace: Direction): InteractionResult {
        val phase = Fight.phase; if (phase is P1Maxor && phase.usePylon(Vec3.atCenterOf(pos))) return InteractionResult.SUCCESS
        if (phase is GoldorPhase) {
            phase.leverAt(pos)?.let { st -> Fight.afterPing("lever") { phase.pullLever(st, Sim.me) }; return InteractionResult.SUCCESS }
            if (phase.devices.use(pos)) return InteractionResult.SUCCESS
            if (id == "SUPERBOOM_TNT") { Fight.afterPing("superboom") { Fight.later(1, "superboom") { superboom(p, pos, hitFace) } }; blockFired = id to Fight.serverTick; return InteractionResult.SUCCESS }
        }
        val state = Sim.level.getBlockState(pos); if (state.block is LeverBlock) { Fight.afterPing("lever") { vanillaLeverToggle(pos) }; return InteractionResult.SUCCESS }
        if (state.block is ButtonBlock || id == null || state.block.let { it is ChestBlock || it is HopperBlock || it is CraftingTableBlock || it is AnvilBlock || it is AbstractCauldronBlock }) return InteractionResult.SUCCESS
        return use(p, id, fromBlock = true).also { r -> if (r != InteractionResult.PASS && p.mainHandItem.item !is BlockItem) blockFired = id to Fight.serverTick }
    }
    private var blockFired: Pair<String, Int>? by perPlayer { null }; private val termClickTick: WeakHashMap<Station, Int> by perPlayer { WeakHashMap() }
    private fun useEntity(p: ServerPlayer, e: Entity, left: Boolean = false): InteractionResult {
        if (e is EndCrystal || (e is ArmorStand && (Fight.phase as? P1Maxor)?.useCrystal(e) == true)) { if (e is EndCrystal) (Fight.phase as? P1Maxor)?.useCrystal(e); return InteractionResult.SUCCESS }
        if (left && idOf(p.mainHandItem) == "HYPERION") (Fight.phase as? P2Storm)?.beam()
        (Fight.phase as? GoldorPhase)?.let { ph ->
            if (e is ItemFrame && ph.devices.arrows.owns(e)) { if (!left) ph.devices.arrows.use(e); return InteractionResult.SUCCESS }
            if (e is ArmorStand) { val st = ph.stations.firstOrNull { it.owns(e) }; if (st != null && st.kind == Station.Kind.TERMINAL && termClickTick[st] != Fight.serverTick) { termClickTick[st] = Fight.serverTick; Fight.afterPing("terminal") { ph.useTerminal(st) } }; return InteractionResult.SUCCESS }
        }
        return if (e is ItemFrame || e is ArmorStand || e.entityTags().contains(Sim.TAG)) InteractionResult.SUCCESS else InteractionResult.PASS
    }

    private fun state(x: Int, y: Int, z: Int) = Sim.level.getBlockState(BlockPos(x, y, z))
    private fun collides(s: BlockState, pos: BlockPos) = !s.getCollisionShape(Sim.level, pos, CollisionContext.empty()).isEmpty
    private fun top(x: Int, y: Int, z: Int): Double {
        val pos = BlockPos(x, y, z); val shape = state(x, y, z).getCollisionShape(Sim.level, pos, CollisionContext.empty()); if (shape.isEmpty) return 0.0
        var best = 0.0; for (b in shape.toAabbs()) if (b.minX <= 0.5 && b.maxX >= 0.5 && b.minZ <= 0.5 && b.maxZ >= 0.5) best = maxOf(best, b.maxY); return if (best > 0) best else shape.max(Direction.Axis.Y)
    }
    private fun passThrough(s: BlockState) = s.block.let { it is SkullBlock || it is WallSkullBlock || it is LadderBlock || it is FlowerPotBlock || it is ButtonBlock || it is LeverBlock }
    private fun stopsAnyway(s: BlockState) = s.block.let { it is SignBlock || it is AbstractBannerBlock || it is TripWireHookBlock }
    private fun rayStops(x: Int, y: Int, z: Int) = state(x, y, z).let { s -> !passThrough(s) && (stopsAnyway(s) || collides(s, BlockPos(x, y, z))) }
    private fun bodyPasses(x: Int, y: Int, z: Int) = state(x, y, z).let { s -> stopsAnyway(s) || !(s.block is SkullBlock || s.block is WallSkullBlock || s.block is LadderBlock || s.block is FlowerPotBlock || collides(s, BlockPos(x, y, z))) }

    fun etherwarp(p: ServerPlayer, range: Double = 61.0) {
        val seen = clickPos ?: p.position(); val eye = Vec3(seen.x, seen.y + 1.27, seen.z)
        val (x, y, z) = dda(eye, lookVec(p.yRot, p.xRot), range) ?: run { etherwarpRefused?.invoke("no block within ${range.toInt()}"); return }
        val s = state(x, y, z); val above = state(x, y + 1, z); val banner = s.block is BannerBlock
        val bad = (stopsAnyway(s) && !banner) || s.block is SkullBlock || s.block is LadderBlock || s.block is FlowerPotBlock || above.block is SkullBlock || above.block is WallSkullBlock || above.block is LadderBlock || above.block is FlowerPotBlock || (top(x, y, z) < 0.03 && !banner)
        val need = if (top(x, y, z) > 1.0) 3 else 2; fun room(cy: Int) = bodyPasses(x, cy, z) || state(x, cy, z).block is ChestBlock
        val why = when {
            bad -> "the target ${s.block.descriptionId.substringAfterLast('.')} or above it ${above.block.descriptionId.substringAfterLast('.')}"
            (1..need).any { !room(y + it) } -> "no room above ${s.block.descriptionId.substringAfterLast('.')}: " + (1..need).joinToString { state(x, y + it, z).block.descriptionId.substringAfterLast('.') }
            rayStops(floor(eye.x).toInt(), floor(eye.y).toInt(), floor(eye.z).toInt()) -> "your eye in a block"; else -> null
        }
        if (why != null) { etherwarpRefused?.invoke("$why at $x $y $z"); return }
        etherPuff(p.position()); tpKeepLook(p, x + 0.5, y + 1.05, z + 0.5); Sim.sound(SoundEvents.ENDER_DRAGON_HURT, 1f, 0.54f, p.position(), SoundSource.HOSTILE)
    }

    private fun dda(eye: Vec3, dir: Vec3, range: Double): Triple<Int, Int, Int>? {
        var bx = floor(eye.x).toInt(); var by = floor(eye.y).toInt(); var bz = floor(eye.z).toInt()
        val sx = sign(dir.x).toInt(); val sy = sign(dir.y).toInt(); val sz = sign(dir.z).toInt()
        val dx = if (dir.x != 0.0) abs(1 / dir.x) else Double.MAX_VALUE; val dy = if (dir.y != 0.0) abs(1 / dir.y) else Double.MAX_VALUE; val dz = if (dir.z != 0.0) abs(1 / dir.z) else Double.MAX_VALUE
        fun first(o: Double, b: Int, s: Int, d: Double) = if (s > 0) (b + 1 - o) * d else if (s < 0) (o - b) * d else Double.MAX_VALUE
        var tx = first(eye.x, bx, sx, dx); var ty = first(eye.y, by, sy, dy); var tz = first(eye.z, bz, sz, dz)
        repeat(250) {
            val t = minOf(tx, ty, tz); if (t > range) return null
            val cx = tx <= t + 1e-4; val cy = ty <= t + 1e-4; val cz = tz <= t + 1e-4
            if ((if (cx) 1 else 0) + (if (cy) 1 else 0) + (if (cz) 1 else 0) >= 2) {
                if (cx && rayStops(bx + sx, by, bz)) return Triple(bx + sx, by, bz); if (cy && rayStops(bx, by + sy, bz)) return Triple(bx, by + sy, bz); if (cz && rayStops(bx, by, bz + sz)) return Triple(bx, by, bz + sz)
            }
            if (cx) { bx += sx; tx += dx }; if (cy) { by += sy; ty += dy }; if (cz) { bz += sz; tz += dz }; if (rayStops(bx, by, bz)) return Triple(bx, by, bz)
        }; return null
    }

    private fun blinkBlocks(x: Int, y: Int, z: Int) = state(x, y, z).block.let { it !is SignBlock && it !is AbstractBannerBlock } && ((rayStops(x, y, z) && top(x, y, z) >= 0.5) || top(x, y - 1, z) > 1.0)
    private fun feetPass(x: Int, y: Int, z: Int) = (bodyPasses(x, y, z) || top(x, y, z) < 0.5) && top(x, y - 1, z) <= 1.0

    fun blink(p: ServerPlayer, range: Int) {
        val eye = (clickPos ?: p.position()).add(0.0, p.eyeHeight.toDouble(), 0.0); val dir = lookVec(p.yRot, p.xRot)
        var last = 0; var px = floor(eye.x).toInt(); var pz = floor(eye.z).toInt(); var cut = false
        loop@ for (i in 1..range) {
            for (k in 1..4) { val q = eye.add(dir.scale((i - 1) + k * 0.25)); if (blinkBlocks(floor(q.x).toInt(), floor(q.y).toInt(), floor(q.z).toInt())) { cut = true; break@loop } }
            val c = eye.add(dir.scale(i.toDouble())); val cx = floor(c.x).toInt(); val cy = floor(c.y).toInt(); val cz = floor(c.z).toInt()
            if (cx != px && cz != pz && blinkBlocks(px, cy, cz) && blinkBlocks(cx, cy, pz)) { cut = true; break }; last = i; px = cx; pz = cz
        }
        fun feetAt(i: Int): Int { val c = eye.add(dir.scale(i.toDouble())); val cy = floor(c.y).toInt(); return if (feetPass(floor(c.x).toInt(), cy - 1, floor(c.z).toInt())) cy - 1 else cy }
        fun roomy(i: Int): Boolean { val c = eye.add(dir.scale(i.toDouble())); val cx = floor(c.x).toInt(); val cz = floor(c.z).toInt(); val f = feetAt(i); return Sim.level.noCollision(p, AABB(cx + 0.2, f + 1.0, cz + 0.2, cx + 0.8, f + 1.8, cz + 0.8).deflate(1e-3)) }
        while (last > 0 && !roomy(last)) { last--; cut = true }; if (last == 0) { Sim.chat("§cThere are blocks in the way!"); return }
        val c = eye.add(dir.scale(last.toDouble())); val cx = floor(c.x).toInt(); val cz = floor(c.z).toInt(); val feetY = feetAt(last)
        if (cx == floor(p.x).toInt() && cz == floor(p.z).toInt() && (feetY == floor(p.y + 0.05).toInt() || Vec3(cx + 0.5, feetY.toDouble(), cz + 0.5).distanceTo(p.position()) < 1.5)) { Sim.chat("§cThere are blocks in the way!"); return }
        if (cut) Sim.chat("§cThere are blocks in the way!"); tpKeepLook(p, cx + 0.5, feetY.toDouble(), cz + 0.5); Sim.sound(SoundEvents.ENDERMAN_TELEPORT, 1f, 1f, p.position(), SoundSource.HOSTILE)
    }

    private var lastHype by perPlayer { -100 }; @Volatile var replayCast: (() -> Boolean?)? = null; @Volatile var etherwarpRefused: ((String) -> Unit)? = null
    private fun hypeReady() = (Fight.serverTick - lastHype >= 2).also { if (it) lastHype = Fight.serverTick }
    private const val IMPLOSION_DAMAGE = 34_000_000.0; private var lastCure by perPlayer { -1000 }

    private fun witherShield(p: ServerPlayer) {
        Fight.later(2, "wither shield") { if (!p.isRemoved) { p.getAttribute(Attributes.MAX_ABSORPTION)?.let { if (it.baseValue < 16.0) it.baseValue = 16.0 }; p.absorptionAmount = 16f } }
        val now = Fight.serverTick; if (now - lastCure < 100) return; lastCure = now; Sim.sound(SoundEvents.ZOMBIE_VILLAGER_CURE, 1f, 0.6984127f, p.position(), SoundSource.HOSTILE)
        val look = p.lookAngle; var right = Vec3(-look.z, 0.0, look.x); right = if (right.lengthSqr() < 1e-6) Vec3(1.0, 0.0, 0.0) else right.normalize()
        val up = look.cross(right).normalize(); val c = Vec3(p.x, p.y + 1.5, p.z).add(look.scale(0.5))
        for (i in 0 until 16) { val a = i * Math.PI * 2 / 16; val q = c.add(right.scale(0.7 * cos(a))).add(up.scale(0.7 * sin(a))); Fight.later(Random.nextInt(0, 5), "shield ring") { Sim.level.sendParticles(ParticleTypes.WITCH, q.x, q.y, q.z, 1, 0.0, 0.0, 0.0, 0.0) } }
    }
    private fun implode(p: ServerPlayer) {
        Sim.level.sendParticles(ParticleTypes.EXPLOSION, true, true, p.x, p.y, p.z, 8, 0.0, 0.0, 0.0, 8.0); Sim.sound(SoundEvents.GENERIC_EXPLODE, 1f, 1f, p.position(), SoundSource.BLOCKS); witherShield(p)
        if (Fight.phase is GoldorPhase) return; val n = Sim.level.getEntitiesOfClass(WitherBoss::class.java, AABB(p.x - 6, p.eyeY - 6, p.z - 6, p.x + 6, p.eyeY + 7, p.z + 6)) { it.isAlive }.size; if (n == 0) return
        Sim.sound(SoundEvents.EXPERIENCE_ORB_PICKUP, 1f, 1.492f, p.position(), SoundSource.PLAYERS)
        Sim.chat("§7Your Implosion hit §r§c$n §r§7${if (n == 1) "enemy" else "enemies"} for §r§c${"%,.1f".format(Locale.ROOT, (1..n).sumOf { IMPLOSION_DAMAGE * (0.9 + Random.nextDouble() * 0.25) }).removeSuffix(".0")} §r§7damage.")
    }

    private val pendingMotion = LinkedHashMap<ServerPlayer, Vec3>(); private fun push(p: ServerPlayer, v: Vec3) { p.deltaMovement = v; pendingMotion[p] = v }
    fun flushMotion() { if (pendingMotion.isEmpty()) return; pendingMotion.forEach { (p, v) -> if (!p.isRemoved) p.connection.send(ClientboundSetEntityMotionPacket(p.id, v)) }; pendingMotion.clear() }
    private fun markerStand(stand: ArmorStand, yaw: Float, pitch: Float, head: ItemStack, leverFlags: Boolean = true): ArmorStand = stand.apply { isInvisible = true; isSilent = true; setNoGravity(true); Station.setMarker(this); if (leverFlags) Station.setLeverFlags(this); yRot = yaw; xRot = pitch; setItemSlot(EquipmentSlot.HEAD, head) }

    private fun bonzo(p: ServerPlayer) {
        val gap = Fight.serverTick - bonzoLast; if (gap < 4) { EngineerClient.logger.info("[ec] bonzo: refused, {} ticks after the last (4-tick gate)", gap); return }
        bonzoLast = Fight.serverTick; if (Random.nextDouble() < when { gap < 8 -> 0.5; gap > 10 -> 0.81; else -> 0.65 }) resyncHeld(p)
        val pos = clickPos ?: p.position(); val dir = lookVec(p.yRot, p.xRot); val o = pos.add(0.0, 1.0, 0.0).add(dir.scale(0.2)); val s0 = floor32(pos.add(dir.scale(0.2)).add(0.0, -0.5, 0.0))
        val stand = Sim.spawn(markerStand(ArmorStand(Sim.level, s0.x, s0.y, s0.z), p.yRot, p.xRot, headFromHash(BALLOON_HASHES.random())))
        Sim.sound(SoundEvents.GHAST_AMBIENT, 1f, (88 + Random.nextInt(26)) / 63f, pos, SoundSource.HOSTILE); val startsInside = bonzoSolid(o)
        fun fly(j: Int) { Fight.later(1, "bonzo flight") { if (stand.isRemoved) return@later; val k = j - 1; if (k in 1..BONZO_STEPS && (if (startsInside) k == 2 else bonzoSolid(o.add(dir.scale(BONZO_SPEED * k))))) { bonzoBurst(p, o.add(dir.scale(BONZO_SPEED * k)), stand); return@later }; if (j > BONZO_STEPS) { EngineerClient.logger.info("[ec] bonzo: no block within reach, no burst"); stand.discard(); return@later }; val q = o.add(dir.scale(BONZO_SPEED * j)); stand.setPos(q.x, q.y - 1.5, q.z); fly(j + 1) } }
        fly(1)
    }
    private fun bonzoBurst(p: ServerPlayer, bTrue: Vec3, stand: ArmorStand) {
        val rocket = ItemStack(Items.FIREWORK_ROCKET).apply { set(DataComponents.FIREWORKS, Fireworks(0, listOf(FireworkExplosion(FireworkExplosion.Shape.SMALL_BALL, IntArrayList(intArrayOf(Random.nextInt(0x1000000), Random.nextInt(0x1000000))), IntArrayList(), false, false)))) }
        val b32 = floor32(bTrue); val fw = FireworkRocketEntity(Sim.level, b32.x, b32.y, b32.z, rocket); val conn = p.connection
        conn.send(ClientboundAddEntityPacket(fw.id, fw.uuid, b32.x, b32.y, b32.z, 0f, 0f, EntityTypes.FIREWORK_ROCKET, 0, Vec3.ZERO, 0.0))
        fw.entityData.nonDefaultValues?.let { conn.send(ClientboundSetEntityDataPacket(fw.id, it)) }; conn.send(ClientboundEntityEventPacket(fw, 17.toByte())); liveRockets += fw.id
        Fight.later(1, "bonzo cleanup") { liveRockets.rem(fw.id); conn.send(ClientboundRemoveEntitiesPacket(fw.id)); stand.discard() }
        val pos = Fight.seenPos(p); val dist = bTrue.distanceTo(pos.add(0.0, 1.5, 0.0))
        EngineerClient.logger.info("[ec] bonzo: burst at {} {} {}, {} from you (seen {} {} {}, live {} {} {}): {}", "%.2f".format(bTrue.x), "%.2f".format(bTrue.y), "%.2f".format(bTrue.z), "%.2f".format(dist), "%.2f".format(pos.x), "%.2f".format(pos.y), "%.2f".format(pos.z), "%.2f".format(p.x), "%.2f".format(p.y), "%.2f".format(p.z), if (dist > 3.5) "no boost (over 3.5)" else "boost")
        if (dist > 3.5) return; val dx = pos.x - bTrue.x; val dz = pos.z - bTrue.z; val h = sqrt(dx * dx + dz * dz); push(p, if (h > 0.0) Vec3(1.5 * dx / h, 0.5, 1.5 * dz / h) else Vec3(0.0, 0.5, 0.0))
    }
    private fun floor32(v: Vec3) = Vec3(floor(v.x * 32) / 32, floor(v.y * 32) / 32, floor(v.z * 32) / 32)
    private fun bonzoSolid(at: Vec3) = state(floor(at.x).toInt(), floor(at.y).toInt(), floor(at.z).toInt()).let { s -> when (s.block) { is LiquidBlock, is BaseFireBlock, is LeverBlock, is ButtonBlock, is SignBlock, is BaseTorchBlock, is TripWireBlock, is TripWireHookBlock, is BasePressurePlateBlock, is CarpetBlock, is AbstractSkullBlock, is TallGrassBlock, is LightBlock, is LadderBlock, is VineBlock -> false; else -> !s.isAir } }
    private fun isGlassPane(s: BlockState) = s.block is IronBarsBlock && BuiltInRegistries.BLOCK.getKey(s.block).path.endsWith("glass_pane")
    private val BALLOON_HASHES = listOf("f1f99e7c394e13d199d1d22cb082d209068cd7a4de6ca09edff3fc61660ae5cf", "52dd11da04252f76b6934bc26612f54f264f30eed74df89941209e191bebc0a2", "7c6cc5aed49056977d89348978c0aaaaa54c968a3b411bbaba5c9970b405297", "7399ff9c40fdfb7b115addddff59c344eaa11acb0c64c6839b5f8407e36d239d", "a2dd1389a97fd4c86b11a1a2abad61389404d837d2caf097c91d27768363dc5a", "ac96d34a3cced4e4bba25119f74ea31f50f43f90cca2fbcbc6bae8625d60dede", "28c544b288f899d494f953ace7743a15fdb22d24f58f9ca298f35429fdc27b63", "cc5ec2dfbf2cf4e21bd011c784d9fc4ad7a88182bed27afd91b53b4513ce0aba", "3491c8fb426979da2d6327b3705a4cb9c91c2d5536223233addde21d5f58c940")
    private var bonzoLast by perPlayer { -100 }; private val liveRockets = IntArrayList(); private const val BONZO_SPEED = 0.75; private const val BONZO_STEPS = 170

    private fun jerry(p: ServerPlayer) {
        if (jerryTick != Fight.serverTick) { jerryTick = Fight.serverTick; jerryShots = 0 }; if (++jerryShots > 3) return
        val f = clickPos ?: p.position(); val u = lookVec(p.yRot, p.xRot); val o = f.add(0.0, 1.1, 0.0); fun bullet(k: Int) = o.add(u.scale(0.25 + 0.75 * k))
        val stand = Sim.spawn(markerStand(JerryStand(Sim.level, f.x + u.x, f.y + u.y - 0.5, f.z + u.z), p.yRot, p.xRot, headFromHash("41b830eb4082acec836bc835e40a11282bb51193315f91184337e8d3555583")).apply { setSharedFlagOnFire(true); setHeadPose(Rotations(p.xRot, 0f, 0f)) })
        Sim.sound(SoundEvents.VILLAGER_TRADE, 0.5f, (88 + Random.nextInt(26)) / 63f, f, SoundSource.NEUTRAL); rapidFire(p)
        fun fly(k: Int) { Fight.later(1, "jerry bullet") { if (p.isRemoved) { stand.discard(); return@later }; val b = bullet(k); if (k < JERRY_LIFE && !jerrySolid(b)) { val next = bullet(k + 1); stand.setPos(next.x, next.y - 1.6, next.z); fly(k + 1); return@later }; jerryBurst(p, b); Fight.later(1, "jerry stand gone") { stand.discard() } } }
        fly(1)
    }
    private fun jerryBurst(p: ServerPlayer, b: Vec3) {
        p.connection.send(ClientboundSoundPacket(BuiltInRegistries.SOUND_EVENT.wrapAsHolder(SoundEvents.VILLAGER_YES), SoundSource.MASTER, floor(b.x) + 0.5, floor(b.y) + 0.5, floor(b.z) + 0.5, 0.35f, 1f, Random.nextLong()))
        val d = Fight.seenPos(p).add(0.0, 1.62, 0.0).subtract(b); val len = d.length(); if (len in 0.0001..4.0) push(p, Vec3(0.5 * d.x / len, 0.6, 0.5 * d.z / len))
        Sim.level.sendParticles(ParticleTypes.POOF, true, true, b.x, b.y, b.z, 1, 0.0, 0.0, 0.0, 0.0)
    }
    private fun jerrySolid(b: Vec3): Boolean { val pos = BlockPos.containing(b); val s = Sim.level.getBlockState(pos); if (isGlassPane(s)) return true; val shape = s.getCollisionShape(Sim.level, pos, CollisionContext.empty()); return !shape.isEmpty && shape.toAabbs().any { it.move(pos).contains(b) } }
    private var jerryTick by perPlayer { -1 }; private var jerryShots by perPlayer { 0 }; private const val JERRY_LIFE = 30; private var rapidShots by perPlayer { 0 }; private var rapidLast by perPlayer { -1000 }
    private fun rapidFire(p: ServerPlayer) { val now = Fight.serverTick; if (now - rapidLast > 80) rapidShots = 0; rapidShots++; rapidLast = now; p.connection.send(ClientboundSystemChatPacket(Component.literal("§b-${14 * rapidShots} Mana (§6Rapid-fire§b)"), true)) }
    class JerryStand(level: Level, x: Double, y: Double, z: Double) : ArmorStand(level, x, y, z) { override fun setSharedFlagOnFire(onFire: Boolean) = super.setSharedFlagOnFire(true) }

    var cloakUntil by perPlayer { 0 }; private set; private var cloakReady by perPlayer { 0 }; val cloaked get() = Fight.serverTick < cloakUntil
    private var vitality by perPlayer { 0 }; private const val VEIL_VITALITY = 122; private const val VEIL_HIT = 30; private const val VEIL_COOLDOWN = 100
    private val veil: ArrayList<Creeper> by perPlayer { ArrayList() }; private var veilAngle by perPlayer { 0.0 }
    class VeilCreeper(level: Level) : Creeper(EntityTypes.CREEPER, level) { override fun checkDespawn() {}; override fun isPickable() = false; override fun isPushable() = false; override fun canBeCollidedWith(other: Entity?) = false }
    private fun veilPos(p: ServerPlayer, i: Int) = Math.toRadians(veilAngle + 60.0 * i).let { Vec3(p.x + 1.5 * cos(it), p.y, p.z + 1.5 * sin(it)) }
    private fun spawnVeil(p: ServerPlayer) {
        discardVeil(); veilAngle = 0.0
        for (i in 0 until 6) veil += Sim.spawn(VeilCreeper(Sim.level).apply { setNoAi(true); isSilent = true; isPermanentlyInvulnerable = true; setNoGravity(true); isInvisible = true; addEffect(MobEffectInstance(MobEffects.INVISIBILITY, -1, 0, false, false)); thunderHit(Sim.level, LightningBolt(EntityTypes.LIGHTNING_BOLT, Sim.level)); clearFire(); val g = veilPos(p, i); snapTo(g.x, g.y, g.z, 0f, 0f) })
    }
    private fun discardVeil() { veil.forEach { it.discard() }; veil.clear() }
    private fun endVeil(chat: String?, soundNow: Boolean = false) {
        val now = Fight.serverTick; cloakUntil = now; cloakReady = now + VEIL_COOLDOWN; vitality = 0; if (chat != null) Sim.chat(chat)
        val snd = { Sim.sound(SoundEvents.SKELETON_HURT, 4f, 1.1904762f, null, SoundSource.HOSTILE) }; if (soundNow) snd() else Fight.later(1, "veil end sound") { snd() }
        val gone = ArrayList(veil); veil.clear(); Fight.later(2, "veil gone") { gone.forEach { it.discard() } }
    }
    fun veilAbsorbs(): Boolean { if (!cloaked) return false; if (vitality >= VEIL_HIT) { vitality -= VEIL_HIT; return true }; endVeil("§cNot enough vitality! §r§dCreeper Veil §r§cDe-activated!"); return true }
    private fun tickVeil(p: ServerPlayer) { if (!cloaked) { if (veil.isNotEmpty() && veil.none { !it.isRemoved }) veil.clear(); return }; if (Masks.ghost) { endVeil(null, soundNow = true); return }; veilAngle += 3.0; veil.forEachIndexed { i, e -> val g = veilPos(p, i); e.snapTo(g.x, g.y, g.z, 0f, 0f) } }
    private fun cloak(p: ServerPlayer) { val now = Fight.serverTick; if (cloaked) { endVeil("§dCreeper Veil §r§cDe-activated!"); return }; if (now < cloakReady) { Sim.chat("§cThis ability is on cooldown for ${(cloakReady - now + 19) / 20}s."); return }; cloakUntil = Int.MAX_VALUE; vitality = VEIL_VITALITY; Sim.chat("§dCreeper Veil §r§aActivated!"); spawnVeil(p) }

    private fun castRod(p: ServerPlayer) {
        val hook = FishingHook(p, Sim.level, 0, 0).apply { deltaMovement = p.lookAngle.scale(1.5) }
        val stand = Sim.spawn(markerStand(ArmorStand(Sim.level, hook.x, hook.y, hook.z), 0f, 0f, ItemStack.EMPTY, leverFlags = false))
        p.connection.send(ClientboundSoundPacket(BuiltInRegistries.SOUND_EVENT.wrapAsHolder(SoundEvents.PLAYER_SPLASH), SoundSource.PLAYERS, 200.0, 300.0, 400.0, 0f, 0f, Random.nextLong()))
        Masks.swapPet(p); Sim.spawn(hook); p.connection.send(ClientboundSetEntityMotionPacket(hook.id, hook.deltaMovement)); Fight.later(6, "pet bobber gone") { hook.discard(); stand.discard() }
    }
    private fun superboom(p: ServerPlayer, on: BlockPos?, face: Direction) { val phase = Fight.phase as? GoldorPhase ?: return; val at = on?.let { Vec3.atCenterOf(it) } ?: return; boomFx(Vec3.atCenterOf(on.relative(face))); val gate = phase.gateNear(at, 1.5); if (gate > 0) phase.blowGate(gate, Sim.me) }
    private fun boomFx(at: Vec3) { Sim.level.sendParticles(ParticleTypes.EXPLOSION_EMITTER, at.x, at.y, at.z, 1, 0.0, 0.0, 0.0, 0.0); Sim.level.sendParticles(ParticleTypes.EXPLOSION, at.x, at.y, at.z, 3, 1.0, 1.0, 1.0, 0.0); Sim.sound(SoundEvents.GENERIC_EXPLODE, 1f, (floor((0.81 + Random.nextDouble() * 0.174) * 63) / 63).toFloat(), at) }

    private const val THAT_BLOCK = "§cA mystical force prevents you from digging that block!"; private const val THERE = "§cA mystical force prevents you digging there!"
    private const val NO_CHARGES = "§cYou don't have enough charges to break this block right now!"; const val MAX_CHARGES = 20
    private val CORE_DOOR = AABB(52.0, 115.0, 54.0, 57.0, 122.0, 55.0); private val S4_DEVICE = AABB(55.0, 132.0, 142.0, 65.0, 137.0, 148.0); private val SS_DEVICE = AABB(109.0, 119.0, 90.0, 112.0, 125.0, 96.0)
    private fun holdsSomething(pos: BlockPos): Boolean {
        val level = Sim.level; if (level.getBlockState(pos).getCollisionShape(level, pos).isEmpty) return false
        val face = FaceAttachedHorizontalDirectionalBlock.FACE; val facing = BlockStateProperties.HORIZONTAL_FACING; val up = level.getBlockState(pos.above()); val ub = up.block
        val onTop = when (ub) { is CarpetBlock, is BasePressurePlateBlock, is BaseFireBlock, is SkullBlock, is StandingSignBlock, is BannerBlock, is BaseRailBlock, is RedstoneWireBlock, is SnowLayerBlock, is DoorBlock, is TripWireBlock, is VegetationBlock, is FlowerPotBlock -> true; is FaceAttachedHorizontalDirectionalBlock -> up.getValue(face) == AttachFace.FLOOR; is BaseTorchBlock -> ub !is WallTorchBlock && ub !is RedstoneWallTorchBlock; else -> false }
        if (onTop || (level.getBlockState(pos.below()).let { it.block is FaceAttachedHorizontalDirectionalBlock && it.getValue(face) == AttachFace.CEILING })) return true
        for (d in Direction.Plane.HORIZONTAL) {
            val n = level.getBlockState(pos.relative(d)); val nb = n.block
            val wall = nb is WallTorchBlock || nb is RedstoneWallTorchBlock || nb is WallSkullBlock || nb is WallSignBlock || nb is WallBannerBlock || nb is LadderBlock || nb is TripWireHookBlock || (nb is FaceAttachedHorizontalDirectionalBlock && n.getValue(face) == AttachFace.WALL)
            if (wall && n.hasProperty(facing) && n.getValue(facing) == d) return true
            val side = PipeBlock.PROPERTY_BY_DIRECTION[d.opposite]; if ((nb is FireBlock || nb is VineBlock) && side != null && n.hasProperty(side) && n.getValue(side)) return true
        }; return false
    }
    private fun refusal(p: ServerPlayer, pos: BlockPos, s: BlockState): String? {
        val b = s.block; val c = Vec3.atCenterOf(pos)
        if (SS_DEVICE.contains(c) && (b is ButtonBlock || b == McBlocks.EMERALD_BLOCK || b == McBlocks.REDSTONE_LAMP || b == McBlocks.SEA_LANTERN)) return THERE
        if (S4_DEVICE.contains(c) && (b is LeverBlock || b is ButtonBlock || b == McBlocks.REDSTONE_LAMP || b == McBlocks.BEDROCK)) return THERE
        if (s.getDestroySpeed(Sim.level, pos) < 0 || b == McBlocks.BARRIER || b == McBlocks.BEDROCK || b is CommandBlock || (b == McBlocks.GOLD_BLOCK && !CORE_DOOR.contains(c)) || b is LeverBlock || b is ButtonBlock || b is PistonBaseBlock || b is PistonHeadBlock || b is MovingPistonBlock || b == McBlocks.GRANITE || b == McBlocks.POLISHED_GRANITE || holdsSomething(pos)) return THAT_BLOCK
        return if (b == McBlocks.REDSTONE_LAMP) THERE else if (b == McBlocks.EMERALD_BLOCK) THAT_BLOCK else if (p.eyePosition.distanceTo(c) > 5.2) "" else null
    }

    private var chargesNow by perPlayer { MAX_CHARGES }; var charges: Int get() = chargesNow; private set(v) { if (chargesNow != v) { chargesNow = v; refreshBreakerLore() } }
    private var refillStep by perPlayer { 0 }; private val refillRng = java.util.Random()
    private class Broken(val pos: BlockPos, val state: BlockState, val at: Int) { var restoreAt = Int.MAX_VALUE }
    private val brokenBy = perPlayer { ArrayDeque<Broken>() }; private val broken: ArrayDeque<Broken> by brokenBy; private val window: ArrayDeque<Broken> by perPlayer { ArrayDeque() }; private var refusedSaidAt by perPlayer { -100 }
    private fun resetBreaker() { charges = MAX_CHARGES; refillStep = 0; window.clear(); refusedSaidAt = -100; if (!P3Sim.breakerPerma) broken.clear() }
    fun rebreak() { if (P3Sim.breakerPerma) brokenBy.values().forEach { l -> l.forEach { Blocks.set(it.pos, McBlocks.AIR.defaultBlockState()) } } }
    fun unbreakAll() { if (!P3Sim.breakerPerma) { brokenBy.values().forEach { l -> l.forEach(::restore); l.clear() }; Sim.forEachPlayer { window.clear() } } }
    fun unPerma() { broken.forEach(::restore); broken.clear(); window.clear() }
    private fun mine(p: ServerPlayer, pos: BlockPos) {
        val level = Sim.level; val s = level.getBlockState(pos); if (s.isAir) return; if (Practice.noBreaking()) { p.connection.send(ClientboundBlockUpdatePacket(level, pos)); return }
        val now = Fight.serverTick; val why = refusal(p, pos, s)
        EngineerClient.logger.info("[p3sim] breaker: server hit {},{},{} ({}) at tick {}: {}", pos.x, pos.y, pos.z, s.block.descriptionId.substringAfterLast('.'), now, when { why != null -> "refused (${why.ifEmpty { "quietly" }})"; charges <= 0 -> "refused (no charges)"; else -> "broken, ${charges - (if (P3Sim.breakerInfinite) 0 else 1)} charges left" })
        if (why != null || charges <= 0) { p.connection.send(ClientboundBlockUpdatePacket(level, pos)); if (now - refusedSaidAt >= 20) (if (why == null) NO_CHARGES else why.takeIf { it.isNotEmpty() })?.let { refusedSaidAt = now; Sim.chat(it) }; return }
        if (!P3Sim.breakerInfinite) charges--; Blocks.set(pos, McBlocks.AIR.defaultBlockState()); val b = Broken(pos, s, now); broken.addLast(b); window.addLast(b)
        if (window.size > MAX_CHARGES) { val o = window.removeFirst(); if (!P3Sim.breakerPerma) o.restoreAt = minOf(o.restoreAt, now + 41) }
    }
    private fun restore(b: Broken) { EngineerClient.logger.info("[p3sim] breaker: {},{},{} back on the server (regen) at tick {}", b.pos.x, b.pos.y, b.pos.z, Fight.serverTick); Blocks.set(b.pos, b.state) }
    private fun restoreBroken() { if (!P3Sim.breakerPerma) { val now = Fight.serverTick; val regen = Math.round(P3Sim.breakerRegen * 20).toInt(); brokenBy.values().forEach { l -> l.removeAll { if (now - it.at >= regen || now >= it.restoreAt) { restore(it); true } else false } } } }
    private fun tickBreaker() { val now = Fight.serverTick; if (charges >= MAX_CHARGES) refillStep = 0 else { if (refillStep == 0) refillStep = now + 1 + refillRng.nextInt(2 * maxOf(1, 36 / P3Sim.breakerRefill) - 1); if (now >= refillStep) { charges = (charges + (if (refillRng.nextInt(5) == 0) 1 else 2)).coerceAtMost(MAX_CHARGES); refillStep = 0 } } }

    private var volleyReady by perPlayer { 0 }
    private fun volley(p: ServerPlayer) {
        val now = Fight.serverTick; if (now < volleyReady) { Sim.chat("§cYour Regular Ability is currently on cooldown for ${(volleyReady - now + 19) / 20} more seconds."); return }
        volleyReady = now + 440; volleyArrows(p); Sim.chat("§aUsed §6Explosive Shot§a!"); Fight.later(1, "explosive shot summary") { Sim.chat("§7Your Explosive Shot hit §c0 §7enemies for §c0 §7damage.") }
    }
    internal fun volleyArrows(p: ServerPlayer) {
        val mid = Vec3(p.x, p.y + p.bbHeight / 2, p.z)
        for (dy in listOf(-5.5f, 0f, 5.5f)) Bows.launch(mid, mid, lookVec(p.yRot + dy, p.xRot).scale(3.0), owner = p) { h -> if (h is BlockHitResult) { boomFx(Vec3.atCenterOf(h.blockPos.relative(h.direction))); (Fight.phase as? GoldorPhase)?.let { g -> g.gateNear(h.location, 2.0).takeIf { it > 0 }?.let { g.blowGate(it, Sim.me) } } } }?.isCritArrow = true
        Sim.sound(SoundEvents.ARROW_SHOOT, 1f, 0.8f, p.position())
    }

    private class TrackedArrow(val a: AbstractArrow, var motion: Vec3? = null, var pos: Vec3? = null); private val arrows = ArrayList<TrackedArrow>()
    fun tick() {
        val level = SimServer.level ?: return; Sim.forEachPlayer { p -> tickBreaker(); EngineerClient.safely("p3sim veil") { tickVeil(p) }; EngineerClient.safely("p3sim mage") { Mage.tick() }; EngineerClient.safely("p3sim slot 9") { tickSlot9(p) }; EngineerClient.safely("p3sim mining effects") { miningEffects(p) } }; restoreBroken()
        level.getEntitiesOfClass(AbstractArrow::class.java, AABB(-20.0, 0.0, -20.0, 160.0, 256.0, 160.0)) { it.owner is Player && it !is SimArrow && arrows.none { t -> t.a === it } }.forEach { arrows += TrackedArrow(it) }
        val it = arrows.iterator(); while (it.hasNext()) {
            val t = it.next(); val a = t.a; if (a.isRemoved) { it.remove(); continue }; val v = a.deltaMovement; if (v.lengthSqr() > 1e-3) t.motion = v
            val dir = (t.motion ?: v).let { if (it.lengthSqr() < 1e-6) Vec3.ZERO else it.normalize() }; val from = t.pos ?: a.position().subtract(dir); val to = a.position().add(dir.scale(0.6)); t.pos = a.position()
            val hit = level.clip(ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, a)); if (hit.type == HitResult.Type.BLOCK) { (Fight.phase as? GoldorPhase)?.devices?.target?.hit(hit.blockPos); a.discard(); it.remove(); continue }
            if (a.tickCount > 100 || v.lengthSqr() < 1e-3) { a.discard(); it.remove() }
        }
    }

    private var leapReady by perPlayer { 0 }; private var pearlLeapReady by perPlayer { 0 }; private fun leapReadyAt(id: String) = if (id == ClearItems.SPIRIT_LEAP) pearlLeapReady else leapReady
    private fun openLeap(p: ServerPlayer, id: String = ClearItems.INFINILEAP) {
        if (id == ClearItems.SPIRIT_LEAP) resyncHeld(p); val now = Fight.serverTick; val ready = leapReadyAt(id)
        if (now < ready) { Sim.sound(SoundEvents.ENDERMAN_TELEPORT, 8f, 0f, p.position(), SoundSource.HOSTILE); Sim.chat("§cThis ability is on cooldown for ${(ready - now + 19) / 20}s."); return }
        val mates = Party.mates(p).filter { Practice.active || it.here }.map { LeapRow.of(it) }; Fight.afterPing("leapOpen") { p.openMenu(SimpleMenuProvider({ wid, inv, _ -> LeapMenu(wid, inv, mates, id) }, Component.literal("Spirit Leap"))) }
    }
    class LeapRow(val name: String, val clazz: DungeonClass?, val profile: GameProfile, val posNow: () -> Vec3, val yaw: Float, val pitch: Float, val colour: String? = null) {
        val pos: Vec3 get() = posNow(); val nameColour: String get() = colour ?: rankColour(name); companion object { fun of(m: Party.Mate) = LeapRow(m.name, m.clazz, m.profile, { m.pos }, m.yaw, m.pitch) }
    }
    private fun openHaunt(p: ServerPlayer) { val mates = Party.mates(p).filter { it.here }.map { LeapRow.of(it) }; Fight.afterPing("hauntOpen") { if (Masks.ghost) p.openMenu(SimpleMenuProvider({ id, inv, _ -> HauntMenu(id, inv, mates) }, Component.literal("Teleport to Player"))) } }
    private val HEAD_SLOTS = intArrayOf(11, 12, 14, 15, 16)
    abstract class HeadMenu(id: Int, inv: Inventory, val bots: List<LeapRow>, fill: ItemStack, setup: (ItemStack, LeapRow) -> Unit) : ChestMenu(MenuType.GENERIC_9x4, id, inv, SimpleContainer(36), 4) {
        init { for (i in 0 until 36) container.setItem(i, fill); bots.forEachIndexed { i, b -> val h = ItemStack(Items.PLAYER_HEAD).apply { set(DataComponents.PROFILE, ResolvableProfile.createResolved(b.profile)) }; setup(h, b); container.setItem(HEAD_SLOTS[i.coerceAtMost(HEAD_SLOTS.lastIndex)], h) } }
        protected fun findHead(slot: Int): LeapRow? = if (slot !in 11..16) null else ChatFormatting.stripFormatting(container.getItem(slot).hoverName.string)?.let { name -> bots.firstOrNull { it.name == name } }
        override fun quickMoveStack(p: Player, slot: Int) = ItemStack.EMPTY; override fun stillValid(p: Player) = true
    }
    class HauntMenu(id: Int, inv: Inventory, bots: List<LeapRow>) : HeadMenu(id, inv, bots, ItemStack.EMPTY, { h, b -> h.set(DataComponents.CUSTOM_NAME, plain("${b.nameColour}${b.name}")); h.set(DataComponents.LORE, loreOf(listOf("§7Click to teleport to this player!", "", "§7Health: §a100%", "", "§eClick to teleport!"))) }) {
        override fun clicked(slot: Int, button: Int, input: ContainerInput, p: Player) { val bot = findHead(slot) ?: return; val sp = p as ServerPlayer; Fight.afterPing("haunt") { sp.closeContainer(); val e = bot.pos; Sim.tp(sp, e.x, e.y, e.z, bot.yaw, bot.pitch); Sim.sound(SoundEvents.ENDERMAN_TELEPORT, 1f, 1.095f, sp.position(), SoundSource.HOSTILE); Sim.chatStyled("§aTeleported you to ${bot.name}!") } }
    }
    class LeapMenu(id: Int, inv: Inventory, bots: List<LeapRow>, private val item: String = ClearItems.INFINILEAP) : HeadMenu(id, inv, bots, Terminals.FILLER, { h, b -> val col = ChatFormatting.getByCode(b.nameColour[1]) ?: ChatFormatting.GREEN; h.set(DataComponents.CUSTOM_NAME, Component.literal(b.name).withStyle { it.withItalic(false).withColor(col) }); h.set(DataComponents.LORE, ItemLore(listOf(Component.literal("Click to teleport!").withStyle { it.withItalic(false).withColor(ChatFormatting.YELLOW) }))) }) {
        private val owner = inv.player; private var inClick = false; private var leapt = false
        override fun setSynchronizer(synchronizer: ContainerSynchronizer) = super.setSynchronizer((owner as? ServerPlayer)?.let { PerSlotSync(synchronizer, it) } ?: synchronizer)
        override fun clicked(slot: Int, button: Int, input: ContainerInput, p: Player) { val bot = findHead(slot) ?: return; val sp = p as ServerPlayer; inClick = true; try { Fight.afterPing("leap") { if (inClick) Fight.later(0, "leap") { leap(sp, bot) } else leap(sp, bot) } } finally { inClick = false } }
        private fun leap(sp: ServerPlayer, bot: LeapRow) {
            if (sp.isRemoved || leapt) return; leapt = true; if (sp.containerMenu === this) sp.closeContainer()
            val cdEnd = Fight.serverTick + ClearItems.leapCooldownTicks(item, mage = false, doubled = false); if (item == ClearItems.SPIRIT_LEAP) pearlLeapReady = cdEnd else leapReady = cdEnd
            if (ClearItems.leapConsumes(item)) (0 until sp.inventory.containerSize).firstOrNull { idOf(sp.inventory.getItem(it)) == ClearItems.SPIRIT_LEAP }?.let { sp.inventory.getItem(it).shrink(1); sp.inventoryMenu.broadcastChanges() }
            val ps = if (Practice.active && bot.clazz != null) Practice.leapWaypoint(P3Plan.botOrder().indexOf(bot.clazz)) ?: Practice.leapSpot(bot.clazz) else null
            val e = bot.pos; if (ps != null) Sim.tp(sp, ps.x, ps.y, ps.z, ps.yaw, ps.pitch) else Sim.tp(sp, e.x, e.y, e.z, bot.yaw, bot.pitch)
            Sim.sound(SoundEvents.ENDERMAN_TELEPORT, 1f, 1f, sp.position(), SoundSource.HOSTILE); Sim.chatStyled("§aYou have teleported to §r${bot.nameColour}${bot.name}§r§a!")
            sp.connection.send(ClientboundContainerClosePacket(0)); if (Sim.isHost(sp)) GhostCapture.event("leap", bot.clazz?.name ?: bot.name)
        }
    }
    class PerSlotSync(private val base: ContainerSynchronizer, private val sp: ServerPlayer) : ContainerSynchronizer by base {
        override fun sendInitialData(container: AbstractContainerMenu, slotItems: List<ItemStack>, carried: ItemStack, dataSlots: IntArray) { for ((i, s) in slotItems.withIndex()) sp.connection.send(ClientboundContainerSetSlotPacket(container.containerId, container.incrementStateId(), i, s)); for ((i, v) in dataSlots.withIndex()) base.sendDataChange(container, i, v) }
    }
}
