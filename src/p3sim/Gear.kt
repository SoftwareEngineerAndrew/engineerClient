package com.engineerclient.p3sim

import com.adm.utils.skyblock.dungeon.DungeonClass
import com.engineerclient.*
import com.google.gson.*
import net.minecraft.core.component.DataComponents
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.*
import net.minecraft.world.*
import net.minecraft.world.effect.*
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.player.*
import net.minecraft.world.inventory.*
import net.minecraft.world.item.*
import net.minecraft.world.item.Item as McItem
import net.minecraft.world.item.component.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

object Masks {
    private class Item(val id: String, val name: String, val cooldown: Int, val line: String) { var readyAt = 0 }
    private val items: List<Item> by perPlayer { listOf(Item("SPIRIT_MASK", "Spirit Mask", 600, "§6Second Wind Activated§r§a! Your Spirit Mask saved your life!"), Item("BONZO_MASK", "Bonzo's Mask", 3600, "§aYour §r§9\ue068 Bonzo's Mask §r§asaved your life!"), Item("PHOENIX", "Phoenix", 1200, "§eYour §r§cPhoenix Pet §r§esaved you from certain death!")) }
    private const val SAFE = 58; const val SPARE_SLOT = 9
    private val BONZO_TEX = SimItems.texHash("12716ecbf5b8da00b05f316ec6af61e8bd02805b21eb8e440151468dc656549c"); private val SPIRIT_TEX = SimItems.texHash("9bbe721d7ad8ab965f08cbec0b834f779b5197f79da4aea3d13d253ece9dec2")
    private val NECKLACE_TEX = SimItems.texHash("1a361a67b63d045a0a63b525c1a70128f6909ef1ac7bcc6e4631eb895f07502d"); private val CLOAK_TEX = SimItems.texHash("fa2431148572fed7bc1eacf0d229ddb2115d1a2ca181d323d3fca5226e516a1d")
    private val BELT_TEX = SimItems.texHash("f1d2b036dd664bb90c9d443c1998fb526398ab4dddeb79b8401b16b9a4d10ba3"); private val GLOVES_TEX = SimItems.texHash("a5228677212be43eaad23d47ed843e15fb1e68384594c09b58b23f82427e549a")
    private val BLACK_CAT_TEX = SimItems.texHash("8282b5a9bbe2cd3223724023cd4f6ad413f5bb9e0edef81700b8afc3072d04a5"); val PHOENIX_TEX = SimItems.texHash("66b1b59bc890c9c97527787dde20600c8b86f6b9912d51a6bfcdb0e4c2aa3c97")
    val SPIRIT_MASK get() = SimItems.headItem(SPIRIT_TEX, "STARRED_SPIRIT_MASK", "§d\uE068 Necrotic Spirit Mask §6✪✪✪✪✪", SimItems.Lore.STARRED_SPIRIT_MASK, "mythic", glint = true)
    val BONZO_MASK get() = SimItems.headItem(BONZO_TEX, "STARRED_BONZO_MASK", "§5\uE068 Sunny Bonzo's Mask §6✪✪✪✪✪", SimItems.Lore.STARRED_BONZO_MASK, "epic", glint = true)

    fun equip(p: ServerPlayer) {
        val inv = p.inventory
        if (!P3Sim.realMasks) { if (SimItems.idOf(p.getItemBySlot(EquipmentSlot.HEAD))?.endsWith("_MASK") == true) SimItems.wear(p, EquipmentSlot.HEAD, ItemStack.EMPTY); if (SimItems.idOf(inv.getItem(SPARE_SLOT))?.endsWith("_MASK") == true) inv.setItem(SPARE_SLOT, ItemStack.EMPTY) }
        else { val spirit = P3Sim.wornMask == 0; SimItems.wear(p, EquipmentSlot.HEAD, if (spirit) SPIRIT_MASK else BONZO_MASK); inv.setItem(SPARE_SLOT, if (spirit) BONZO_MASK else SPIRIT_MASK) }
        p.inventoryMenu.broadcastChanges()
    }
    fun openStats(p: ServerPlayer) { p.openMenu(SimpleMenuProvider({ id, inv, _ -> StatsMenu(id, inv, p) }, Component.literal("Stats & Equipment"))) }

    private val STATS_LORE = mapOf(
        10 to "§7Defense: §a+288\n§7Crit Chance: §9+7.75%\n§7Farming Fortune: §6+32 §9(+5)\n§7Speed: §f+38.4 §9(+6)\n\n§6Ability: Gladiator's Will \n§7Gain §a+3\ue008 Defense §7for each enemy\n§7within §e10 §7blocks up to §a+30\ue008 Defense§7.\n§7Range increases to §e30 §7blocks and\n§7the cap increases to §a+60\ue008 Defense\n§7when you play as a §aTank §7in dungeons.\n\n§7Increases the range of your\n§aDiversion §7passive by §e15 §7blocks.\n\n§6§l§ka §6§lLEGENDARY DUNGEON NECKLACE §6§l§ka",
        19 to "§7Strength: §c+160\n§7Farming Fortune: §6+38.4 §9(+6)\n§7Speed: §f+70.4 §9(+6)\n\n§6Piece Bonus: Bloodrush\n§7On teleport: Your next melee hit\n§7within §a5s §7deals §c10% §7more damage.\n§8Cooldown: §a3s\n\n§d§l§ka §d§lMYTHIC DUNGEON CLOAK §d§l§ka",
        28 to "§7Defense: §a+70\n§7Farming Fortune: §6+5 §9(+5)\n§7Speed: §f+6 §9(+6)\n\n§6Ability: Consolidated \n§7Increases all explosion damage dealt by §a25%§7.\n\n§6§l§ka §6§lLEGENDARY BELT §6§l§ka",
        37 to "§7Strength: §c+64\n§7Crit Damage: §9+64%\n§7Farming Fortune: §6+32 §9(+5)\n§7Speed: §f+38.4 §9(+6)\n\n§7While in §cThe Catacombs§7, summon a\n§cHaunted Skull §7that slowly revolves\n§7around you every §a15 §7seconds or\n§7when you kill a mob with melee damage.\n\n§7When an enemy is hit by a §cHaunted\n§cSkull§7, they are stunned for §b2\n§7seconds and deal §c5% §7less damage.\n\n§6§l§ka §6§lLEGENDARY DUNGEON GLOVES §6§l§ka",
        14 to "§7Stats that influence how much\n§7damage you take and deal when in\n§7combat.\n\n §c\ue010 Health §f6,870.74\n §a\ue008 Defense §f1,345.4\n §f\ue027 True Defense §f8\n §c\ue00d Strength §f1,301.96\n §9\ue02c Crit Chance §f97.75%\n §9\ue007 Crit Damage §f972.78%\n §e\ue001 Attack Speed §f100%\n §c\ue00b Ferocity §f0\n §e\ue024 Swing Range §f8.38\n §b\ue003 Intelligence §f1,074.56\n §c\ue002 Ability Damage §f36%\n §c\ue011 Health Regen §f284.34\n §4\ue028 Vitality §f122\n §a\ue014 Mending §f110\n\n§eClick for details!",
        15 to "§7Stats that influence what you can\n§7break, how quickly you can break it,\n§7and how many drops you receive\n§7when mining.\n\n §2\ue005 Breaking Power §f0\n §6\ue015 Mining Speed §f256\n §e\ue016 Mining Spread §f0\n §e\ue00f Gemstone Spread §f0\n §5\ue01c Pristine §f0\n §6\ue053 Mining Fortune §f232\n §6\ue053 Ore Fortune §f0\n §6\ue053 Block Fortune §f0\n §6\ue053 Dwarven Metal Fortune §f0\n §6\ue053 Gemstone Fortune §f10\n\n§eClick for details!",
        16 to "§7Stats that influence how many drops\n§7you receive and how many pests\n§7spawn when farming.\n\n §2\ue019 Bonus Pest Chance §f80%\n §e\ue02b Overbloom §f0\n §6\ue051 Farming Fortune §f455.8\n §6\ue051 Wheat Fortune §f0\n §6\ue051 Carrot Fortune §f0\n §6\ue051 Potato Fortune §f0\n §6\ue051 Pumpkin Fortune §f0\n §6\ue051 Sugar Cane Fortune §f0\n §6\ue051 Melon Slice Fortune §f0\n §6\ue051 Cactus Fortune §f0\n §6\ue051 Cocoa Beans Fortune §f25\n §6\ue051 Mushroom Fortune §f0\n §6\ue051 Nether Wart Fortune §f0\n §6\ue051 Sunflower Fortune §f0\n §6\ue051 Moonflower Fortune §f0\n §6\ue051 Wild Rose Fortune §f0\n\n§eClick for details!",
        23 to "§7Stat that includes how many drops\n§7you receive when foraging.\n\n §7§m\ue023 Sweep 0\n §6\ue054 Foraging Fortune §f105\n §6\ue054 Fig Fortune §f15\n §6\ue054 Mangrove Fortune §f15\n §6\ue054 Helix Fortune §f0\n §4\ue02e Timber §f0%\n\n§eClick for details!",
        24 to "§7Stats that influence what you catch\n§7and how quickly you catch it while\n§7fishing.\n\n §b\ue00c Fishing Speed §f15\n §3\ue021 Sea Creature Chance §f22.8%\n §9\ue009 Double Hook Chance §f0%\n §6\ue02a Trophy Chance §f1%\n §6\ue025 Treasure Chance §f3.2%\n\n§eClick for details!",
        25 to "§7Stats that augment various aspects\n§7of your gameplay.\n\n §f\ue022 Speed §f550\n §b\ue01a Magic Find §f40\n §d\ue013 Pet Luck §f66\n §c\ue012 Heat Resistance §f1\n §b\ue006 Cold Resistance §f1\n §3\ue01d Respiration §f45\n §9\ue01b Pressure Resistance §f30\n §5\ue00a Fear §f6\n §d\ue077 Tracking §f0\n\n§eClick for details!",
        32 to "§7Stats that influence how quickly you\n§7hunt mobs and how many shards you\n§7get for doing so.\n\n §b\ue02d Pull §f0\n §d\ue05b Hunting Fortune §f26\n §b\u2763 Charm Chance §f1.54%\n\n§eClick for details!",
        34 to "§7Stats that influence how much §3Skill\n§3XP §7you gain.\n\n §3\u262f Combat Wisdom §f65.5\n §3\u262f Farming Wisdom §f26\n §3\u262f Fishing Wisdom §f27\n §3\u262f Mining Wisdom §f85\n §3\u262f Foraging Wisdom §f26\n §3\u262f Enchanting Wisdom §f25\n §3\u262f Alchemy Wisdom §f25\n §3\u262f Carpentry Wisdom §f25\n §3\u262f Runecrafting Wisdom §f29\n §3\u262f Taming Wisdom §f25\n §3\u262f Social Wisdom §f25\n §3\u262f Hunting Wisdom §f25\n\n§eClick for details!",
        47 to "§8Combat Pet, Ivory Skin\n\n§7Intelligence: §b+100\n§7Speed: §f+125\n§7Magic Find: §b+15\n§7Pet Luck: §d+15\n\n§6Hunter\n§7Increases your §f\ue022 Speed §7and speed\n§7cap by §a+100§7.\n\n§6Omen\n§7Grants §d+15\ue013 Pet Luck§7.\n\n§6Supernatural\n§7Grants §b+15\ue01a Magic Find§7.\n\n§6Held Item: §5Unalloyed Speed\n§7Grants §f+50 Max Speed Cap§7.\n\n§b§lMAX LEVEL\n§8▸ 477,309,419 XP\n\n§8Can be upgraded at Kat in The Hub!\n§6§lLEGENDARY",
        50 to "§7View and manage all of your active\n§7potion effects.\n\n§7Drink Potions or splash them on the\n§7ground to buff yourself!\n\n§7Currently Active: §e3\n\n§8Also accessible via /effects.\n\n§eClick to view!",
        51 to "§7View the available §eHypixel\n§7achievements for SkyBlock.\n\n§7These achievements reward\n§eAchievement Points§7, which let you\n§7unlock rewards on the Hypixel\n§7Network.\n\n§7Unlocked: §b225§7/§b336 §8(66%§8)\n§7Points: §e2,090§7/§e3,120 §8(66%§8)\n\n§7Legacy Unlocked: §b1\n§7Legacy Points: §e5\n\n§eClick to view achievements!",
    )

    class StatsMenu(id: Int, inv: Inventory, private val sp: ServerPlayer) : ChestMenu(MenuType.GENERIC_9x6, id, inv, SimpleContainer(54), 6) {
        private val EQUIP_SLOTS = listOf(10 to (NECKLACE_TEX to "§6\ue068 Blooming Bone Necklace §6\u272a\u272a\u272a\u272a\u272a"), 19 to (CLOAK_TEX to "§d\ue068 Blooming Shadow Assassin Cloak §6\u272a\u272a\u272a\u272a\u272a"), 28 to (BELT_TEX to "§6Blooming Implosion Belt"), 37 to (GLOVES_TEX to "§6Blooming Soulweaver Gloves §6\u272a\u272a\u272a\u272a\u272a"))
        private val STAT_SLOTS = listOf<Triple<Int, McItem, String>>(Triple(14, Items.STONE_SWORD, "§cCombat Stats"), Triple(15, Items.STONE_PICKAXE, "§6Mining Stats"), Triple(16, Items.GOLDEN_HOE, "§aFarming Stats"), Triple(23, Items.JUNGLE_SAPLING, "§2Foraging Stats"), Triple(24, Items.FISHING_ROD, "§bFishing Stats"), Triple(25, Items.CLOCK, "§dMiscellaneous Stats"), Triple(32, Items.LEAD, "§eHunting Stats"), Triple(34, Items.BOOK, "§3Wisdom Stats"), Triple(49, Items.BARRIER, "§cClose"), Triple(50, Items.POTION, "§aActive Effects"), Triple(51, Items.DIAMOND, "§aSkyBlock Achievements"))
        private fun rec(slot: Int, s: ItemStack) = s.apply { STATS_LORE[slot]?.let { set(DataComponents.LORE, SimItems.loreOf(it.split("\n"))) }; if (slot in 14..16) set(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY) }
        init { draw() }
        private fun draw() {
            val c = container; for (i in 0 until 54) c.setItem(i, Terminals.FILLER); c.setItem(2, sp.mainHandItem.copy()); EQUIP_SLOTS.forEach { (slot, p) -> c.setItem(slot, rec(slot, SimItems.head(p.first, p.second))) }
            listOf(11 to (EquipmentSlot.HEAD to "Helmet"), 20 to (EquipmentSlot.CHEST to "Chestplate"), 29 to (EquipmentSlot.LEGS to "Leggings"), 38 to (EquipmentSlot.FEET to "Boots")).forEach { (slot, p) -> c.setItem(slot, sp.getItemBySlot(p.first).copy().takeUnless { it.isEmpty } ?: Terminals.named(Items.STAINED_GLASS_PANE.gray(), "§7Empty ${p.second} Slot")) }
            STAT_SLOTS.forEach { (slot, it, name) -> c.setItem(slot, rec(slot, Terminals.named(it, name))) }
            c.setItem(47, if (Sim.asPlayer(sp) { P3Sim.phoenix }) SimItems.head(PHOENIX_TEX, "§7[Lvl 76] §6Phoenix") else rec(47, SimItems.head(BLACK_CAT_TEX, "§7[Lvl 100] §6Black Cat§5 \u2726")))
        }
        override fun clicked(slot: Int, button: Int, input: ContainerInput, p: Player) {
            if (slot == 49) { sp.closeContainer(); return }; val index = when (slot) { in 54..80 -> slot - 45; in 81..89 -> slot - 81; else -> -1 }
            val clicked = if (index >= 0) sp.inventory.getItem(index) else ItemStack.EMPTY; val id = SimItems.idOf(clicked)
            if (id != null && Loadouts.isHelmet(clicked)) { val worn = sp.getItemBySlot(EquipmentSlot.HEAD).copy(); sp.setItemSlot(EquipmentSlot.HEAD, clicked.copy()); sp.inventory.setItem(index, worn); if (id.endsWith("_MASK")) Sim.asPlayer(sp) { P3Sim.setWornMask(if (id.endsWith("SPIRIT_MASK")) 0 else 1) }; Fight.applySpeed(sp); Sim.sound(SoundEvents.ARMOR_EQUIP_GENERIC.value(), 1f, 1f); if (!P3Sim.realMasks && id.endsWith("_MASK")) Sim.chat("§7Turn on §eReal Masks§7 (menu, Settings) for the one you wear to be the one that saves you.") }
            draw(); broadcastFullState(); sp.inventoryMenu.broadcastChanges()
        }
        override fun quickMoveStack(p: Player, i: Int) = ItemStack.EMPTY; override fun stillValid(p: Player) = true
    }

    fun swapPet(p: ServerPlayer) { P3Sim.setPhoenix(!P3Sim.phoenix); Fight.later(2 + Random.nextInt(2), "pet speed") { Fight.applySpeed(p) }; p.abilities.setWalkingSpeed(Fight.speedStat(p).coerceAtLeast(100) / 1000f); p.onUpdateAbilities(); Sim.chat(if (P3Sim.phoenix) "§cAutopet §eequipped your §7[Lvl 100] §5Phoenix§e! §a§lVIEW RULE" else "§cAutopet §eequipped your §7[Lvl 100] §6Black Cat§5 ✦§e! §a§lVIEW RULE") }
    private var safeUntil by perPlayer { 0 }; private val PHOENIX_SCREAM = SoundEvent.createVariableRangeEvent(Identifier.parse("minecraft:mob.ghast.affectionate_scream"))
    fun reset() { Sim.forEachPlayer { resetOne() }; PartyClient.send("masksReset") }; fun stopped() = Sim.forEachPlayer { p -> if (ghost) endGhost(p) }; fun leftOne(p: ServerPlayer) = Sim.asPlayer(p) { resetOne() }
    private fun resetOne() { items.forEach { it.readyAt = 0 }; safeUntil = 0; reviveGen++; if (ghost) Sim.player?.let { endGhost(it, restoreItems = false) } }
    fun status(): String { val worn = Sim.player?.let { SimItems.idOf(it.getItemBySlot(EquipmentSlot.HEAD))?.removePrefix("STARRED_") }; return items.filter { it.id != "PHOENIX" || P3Sim.phoenix || !P3Sim.realMasks }.joinToString(" ") { val left = it.readyAt - Fight.serverTick; (if (P3Sim.realMasks && it.id == worn) "§e⛑" else "") + if (left <= 0) "§a${it.name}" else "§c${it.name} ${(left + 19) / 20}s" } }
    fun covered() = ghost || Fight.serverTick < safeUntil
    fun tryProc(p: ServerPlayer): Boolean {
        val now = Fight.serverTick; val ready = items.filter { it.readyAt <= now && (it.id != "PHOENIX" || P3Sim.phoenix || !P3Sim.realMasks) }
        val item = (if (!P3Sim.realMasks) ready.firstOrNull() else ready.firstOrNull { it.id == SimItems.idOf(p.getItemBySlot(EquipmentSlot.HEAD))?.removePrefix("STARRED_") } ?: ready.firstOrNull { it.id == "PHOENIX" }) ?: return false
        item.readyAt = now + item.cooldown; if (item.id == "PHOENIX" && !P3Sim.phoenix) { P3Sim.setPhoenix(true); Fight.applySpeed(p) }; safeUntil = now + SAFE; Sim.level.sendParticles(ParticleTypes.EXPLOSION, p.x, p.y, p.z, 3, 1.0, 1.0, 1.0, 0.0)
        if (item.id == "PHOENIX") { Sim.level.sendParticles(ParticleTypes.LAVA, p.x, p.y, p.z, 18, 0.1, 0.1, 0.1, 0.08); Sim.chat(item.line); Sim.sound(SoundEvents.LAVA_EXTINGUISH, 1f, 1.492f, null, SoundSource.BLOCKS); repeat(2) { Sim.sound(SoundEvents.ZOMBIE_INFECT, 1f, 1.19f, null, SoundSource.HOSTILE) }; Sim.sound(PHOENIX_SCREAM, 1f, 1.41f + Random.nextFloat() * 0.15f) }
        else { Sim.sound(SoundEvents.GENERIC_EAT, 0.9f, 0.59f, null, SoundSource.PLAYERS); Sim.sound(SoundEvents.ZOMBIE_VILLAGER_CURE, 1f, 2f, null, SoundSource.HOSTILE); Sim.chat(item.line) }; return true
    }
    fun die(p: ServerPlayer, by: String?, reviveIn: Int? = null, crushed: Boolean = false) {
        val cause = when { crushed -> "were crushed"; by == null -> "died"; else -> "were killed by $by" }; val cause3 = when { crushed -> "was crushed"; by == null -> "died"; else -> "was killed by $by" }
        Sim.chat("§c ☠ §r§7You $cause and became a ghost."); Sim.asPlayer(p) { Sim.chatOthers("§c ☠ §r§7${p.gameProfile.name} $cause3 and became a ghost.") }; if (Random.nextInt(100) < 71) Sim.chat("§aYour Revive Stone revived you and broke!"); becomeGhost(p, reviveIn); Sim.sound(SoundEvents.GENERIC_HURT, 1f, 0.889f, null, SoundSource.NEUTRAL)
    }
    fun hit(p: ServerPlayer, by: String?, goldor: (() -> Unit)? = null) { if (covered()) { goldor?.invoke(); return }; if (by != null && SimItems.veilAbsorbs()) return; if (!tryProc(p)) die(p, by); goldor?.invoke() }

    var ghost by perPlayer { false }; private set; private var saved: List<ItemStack>? by perPlayer { null }; private var savedSlot by perPlayer { 0 }; private var savedArmor: Map<EquipmentSlot, ItemStack>? by perPlayer { null }; private var reviveGen by perPlayer { 0 }
    private val ARMOR_SLOTS = listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)
    private fun becomeGhost(p: ServerPlayer, reviveIn: Int? = null) {
        ghost = true; val inv = p.inventory; saved = (0 until 36).map { inv.getItem(it).copy() }; savedSlot = inv.selectedSlot; for (i in 0 until 36) if (SimItems.idOf(inv.getItem(i)) != "HYPERION") inv.setItem(i, ItemStack.EMPTY)
        inv.setItem(0, SimItems.ghostStack(Items.PLAYER_HEAD, "HAUNT_ABILITY", "§aHaunt"))
        val (a3, a5) = when (P3Sim.myClass) { DungeonClass.MAGE -> SimItems.ghostStack(Items.BRICKS, "MAGE_DUNGEON_ABILITY_1", "§aPop-up Wall") to SimItems.ghostStack(Items.BLAZE_POWDER, "MAGE_DUNGEON_ABILITY_3", "§aFireball"); DungeonClass.TANK -> SimItems.ghostStack(Items.PLAYER_HEAD, "TANK_DUNGEON_ABILITY_1", "§aStun Potion") to SimItems.ghostStack(Items.PLAYER_HEAD, "TANK_DUNGEON_ABILITY_2", "§aAbsorption Potion"); else -> SimItems.ghostStack(Items.PLAYER_HEAD, "WARRIOR_DUNGEON_ABILITY_1", "§aStrength Potion") to SimItems.ghostStack(Items.IRON_AXE, "GHOST_THROWING_AXE", "§aGhost Axe") }
        inv.setItem(3, a3); inv.setItem(5, a5); inv.setItem(8, SimItems.ghostStack(Items.FILLED_MAP, "MAP", "§aMagical Map")); inv.setItem(9, SimItems.ghostStack(Items.ARROW, null, "§fGhost Arrow", 10))
        p.addEffect(MobEffectInstance(MobEffects.INVISIBILITY, -1, 0, false, false, false)); p.abilities.mayfly = true; p.abilities.flying = true; p.onUpdateAbilities(); p.containerMenu.broadcastChanges(); p.inventoryMenu.broadcastChanges(); Sim.title("§eYou became a ghost!", "§7Hopefully your teammates will be able to revive you!", 0, 100, 5)
        val delay = reviveIn ?: if (Random.nextInt(10) < 6) Random.nextInt(120, 126) else Random.nextInt(119, 138); val gen = ++reviveGen; Corpse.spawn(p, delay); savedArmor = ARMOR_SLOTS.associateWith { p.getItemBySlot(it).copy() }; ARMOR_SLOTS.forEach { p.setItemSlot(it, ItemStack.EMPTY) }
        for (k in 0 until 5) Fight.later(delay - 100 + 20 * k, "revive title") { if (ghost && gen == reviveGen) Sim.title("§e§lBEING REVIVED", "§aYou will be revived in ${5 - k}s", 0, 30, 0) }
        if (reviveIn == null) Fight.later(delay, "revive") { if (ghost && gen == reviveGen) revive(p) }
    }
    private fun revive(p: ServerPlayer) { val bot = Party.mates(p).filter { it.here && (it.player == null || !Sim.asPlayer(it.player) { ghost }) }.minByOrNull { it.pos.distanceToSqr(p.position()) }; endGhost(p); Sim.everyone { Sim.chat("§a ❣ §r§b${p.gameProfile.name}§r§a was revived by §r§b${bot?.name ?: p.gameProfile.name}§r§a!") }; Sim.chat("§cAutopet rule triggered but couldn't find your pet!"); if (bot != null) Sim.tp(p, bot.pos.x, bot.pos.y, bot.pos.z, p.yRot, p.xRot) }
    private fun endGhost(p: ServerPlayer, restoreItems: Boolean = true) { ghost = false; p.removeEffect(MobEffects.INVISIBILITY); p.abilities.flying = false; p.abilities.mayfly = false; p.onUpdateAbilities(); if (restoreItems) saved?.forEachIndexed { i, st -> p.inventory.setItem(i, st) }; savedArmor?.forEach { (slot, st) -> p.setItemSlot(slot, st) }; savedArmor = null; saved = null; if (restoreItems) { p.inventory.selectedSlot = savedSlot; p.connection.send(ClientboundSetHeldSlotPacket(savedSlot)); p.containerMenu.broadcastChanges(); p.inventoryMenu.broadcastChanges() } }
}

object Loadouts {
    private class Entry(val slot: Int, val item: String, val name: String, val lore: List<String>, val tex: String?, val dye: Int?, val glint: Boolean, val style: String?, val id: String?)
    private val entries: Map<Int, Entry> by lazy {
        val out = HashMap<Int, Entry>()
        EngineerClient.safely("p3sim loadouts.json") {
            val text = Loadouts::class.java.getResourceAsStream("/assets/engineerclient/p3sim/loadouts.json")?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return@safely
            for (e in JsonParser.parseString(text).asJsonArray) {
                val o = e.asJsonObject
                fun str(k: String) = o.get(k)?.takeIf { !it.isJsonNull }?.asString
                out[o.get("slot").asInt] = Entry(o.get("slot").asInt, o.get("item").asString, str("name") ?: "", o.getAsJsonArray("lore").map { it.asString }, str("tex"), o.get("dye")?.asInt, o.get("glint")?.asBoolean ?: false, str("style"), str("id"))
            }
        }
        out
    }
    private fun Entry.stack(): ItemStack = (if (tex != null) SimItems.head(tex, name) else Terminals.named(BuiltInRegistries.ITEM.getValue(Identifier.withDefaultNamespace(item)), name)).apply { if (lore.isNotEmpty()) set(DataComponents.LORE, SimItems.loreOf(lore)); if (glint) set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true); if (dye != null) set(DataComponents.DYED_COLOR, DyedItemColor(dye)); if (id != null) set(DataComponents.CUSTOM_DATA, SimItems.customData(id)); if (style != null) SimItems.hy(this, null, style) }
    private fun terrorHelmet(): ItemStack = entries[54]?.let { e -> Entry(e.slot, e.item, e.name, e.lore.map { it.replace("(3/4)", "(4/4)").replace("after 7s", "after 10s") }, e.tex, e.dye, e.glint, e.style, e.id).stack() } ?: ItemStack.EMPTY
    private enum class Helm { RACING, MASK, TERROR, WISE }; private class Def(val slot: Int, val name: String, val set: SimItems.ArmorSet, val helm: Helm, val phoenix: Boolean, val mask: String? = null)
    private val defs = listOf(Def(24, "Cat terms", SimItems.ArmorSet.WISE, Helm.RACING, false), Def(23, "Phoenix terms", SimItems.ArmorSet.WISE, Helm.RACING, true), Def(34, "Terror", SimItems.ArmorSet.TERROR, Helm.MASK, false, "BONZO_MASK"), Def(41, "Mask terms", SimItems.ArmorSet.MAXOR, Helm.MASK, false, "SPIRIT_MASK"))
    private fun maskId(s: ItemStack) = SimItems.idOf(s)?.removePrefix("STARRED_"); private fun wantedMask() = if (P3Sim.wornMask == 0) "SPIRIT_MASK" else "BONZO_MASK"
    data class Worn(val head: String? = null, val chest: String? = null, val legs: String? = null, val feet: String? = null, val phoenix: Boolean = false)
    fun capture(p: ServerPlayer) = Worn(SimItems.idOf(p.getItemBySlot(EquipmentSlot.HEAD)), SimItems.idOf(p.getItemBySlot(EquipmentSlot.CHEST)), SimItems.idOf(p.getItemBySlot(EquipmentSlot.LEGS)), SimItems.idOf(p.getItemBySlot(EquipmentSlot.FEET)), P3Sim.phoenix)
    private fun helmFor(id: String?) = when { id == "RACING_HELMET" -> Helm.RACING; id == "TERROR_HELMET" -> Helm.TERROR; id == "WISE_WITHER_HELMET" -> Helm.WISE; id?.endsWith("_MASK") == true -> Helm.MASK; else -> null }
    fun applyWorn(p: ServerPlayer, w: Worn) {
        listOf(EquipmentSlot.CHEST to w.chest, EquipmentSlot.LEGS to w.legs, EquipmentSlot.FEET to w.feet).forEach { (slot, id) -> id?.let { SimItems.armorPiece(it) }?.let { SimItems.wear(p, slot, it) } }
        val h = helmFor(w.head); if (h == Helm.MASK) { P3Sim.setWornMask(if (w.head!!.endsWith("SPIRIT_MASK")) 0 else 1); if (SimItems.idOf(p.getItemBySlot(EquipmentSlot.HEAD))?.endsWith("_MASK") == true) { if (P3Sim.realMasks) Masks.equip(p) else SimItems.wear(p, EquipmentSlot.HEAD, if (P3Sim.wornMask == 0) Masks.SPIRIT_MASK else Masks.BONZO_MASK) } else wearHelmet(p, h) } else if (h != null) wearHelmet(p, h); P3Sim.setPhoenix(w.phoenix); Fight.applySpeed(p)
    }
    fun applySaved(p: ServerPlayer, p3: Boolean) { val w = HotbarLayout.worn(p3); if (w?.head?.endsWith("_MASK") == true) P3Sim.setWornMask(if (w.head.endsWith("SPIRIT_MASK")) 0 else 1); Masks.equip(p); SimItems.equipArmor(p, SimItems.ArmorSet.MAXOR); if (w != null) applyWorn(p, w) }
    private class Custom(val name: String = "", val worn: Worn = Worn()); private val gson = GsonBuilder().setPrettyPrinting().create(); private val customLists = ConcurrentHashMap<String, MutableList<Custom>>(); private fun owner() = PlayerFiles.owner()?.toString() ?: ""
    fun forgetLocal() { customLists.remove("") }; fun forget(id: UUID) { customLists.remove(id.toString()) }
    private fun customs(): MutableList<Custom> = customLists[owner()] ?: run { runCatching { PlayerFiles.read(PlayerFiles.LOADOUTS)?.let { gson.fromJson(it, Array<Custom>::class.java)?.toMutableList() } }.onFailure { EngineerClient.logger.error("[ec] p3sim loadouts load failed", it); PlayerFiles.setAsideLocal(PlayerFiles.LOADOUTS) }.getOrNull()?.also { customLists[owner()] = it } ?: mutableListOf<Custom>().also { customLists[owner()] = it } }
    private fun saveCustoms() = EngineerClient.safely("p3sim loadouts save") { PlayerFiles.write(PlayerFiles.LOADOUTS, gson.toJson(customs().toTypedArray())) }
    private val CUSTOM_SLOTS = listOf(12, 13, 14, 15, 16, 17, 30, 31, 32, 33, 39, 40, 42, 43); private const val SAVE_SLOT = 47
    private fun pretty(id: String?) = id?.removePrefix("STARRED_")?.lowercase()?.split('_')?.joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } } ?: "none"
    private fun Custom.stack() = (worn.chest?.let { SimItems.armorPiece(it) }?.copy() ?: Terminals.named(Items.BOOK, name)).apply { set(DataComponents.CUSTOM_NAME, SimItems.plain("§a$name")); set(DataComponents.LORE, SimItems.loreOf(listOf("§7Helmet: §f${pretty(worn.head)}", "§7Chestplate: §f${pretty(worn.chest)}", "§7Leggings: §f${pretty(worn.legs)}", "§7Boots: §f${pretty(worn.feet)}", "§7Pet: §f${if (worn.phoenix) "Phoenix" else "Black Cat"}", "", "§eLeft-click to equip!", "§cShift-click to delete!"))) }
    private fun saveCurrent(p: ServerPlayer) { val w = capture(p); customs().firstOrNull { it.worn == w }?.let { Sim.chatStyled("§cThat is already saved as ${it.name}."); return }; if (customs().size >= CUSTOM_SLOTS.size) { Sim.chatStyled("§cNo free loadout slot: shift-click one to delete it."); return }; var n = 1; while (customs().any { it.name == "Custom $n" }) n++; customs() += Custom("Custom $n", w); saveCustoms(); Sim.chatStyled("§aSaved your gear and pet as Custom $n.") }
    fun open(p: ServerPlayer) { p.openMenu(SimpleMenuProvider({ id, inv, _ -> LoadoutsMenu(id, inv, p) }, Component.literal("(1/3) Loadouts"))) }
    fun isHelmet(s: ItemStack) = SimItems.idOf(s)?.let { it.endsWith("_MASK") || it.endsWith("_HELMET") } == true
    private fun wearsHelm(h: Helm, s: ItemStack) = when (SimItems.idOf(s)) { null -> false; "RACING_HELMET" -> h == Helm.RACING; "TERROR_HELMET" -> h == Helm.TERROR; "WISE_WITHER_HELMET" -> h == Helm.WISE; else -> h == Helm.MASK && SimItems.idOf(s)?.endsWith("_MASK") == true }
    private fun chestId(set: SimItems.ArmorSet) = when (set) { SimItems.ArmorSet.MAXOR -> "MITHRIL_COAT"; SimItems.ArmorSet.TERROR -> "TERROR_CHESTPLATE"; SimItems.ArmorSet.WISE -> "WISE_WITHER_CHESTPLATE" }
    private fun matches(p: ServerPlayer, d: Def) = p.getItemBySlot(EquipmentSlot.HEAD).let { head -> SimItems.idOf(p.getItemBySlot(EquipmentSlot.CHEST)) == chestId(d.set) && wearsHelm(d.helm, head) && P3Sim.phoenix == d.phoenix && (d.mask == null || maskId(head) == d.mask) }
    private fun wearHelmet(p: ServerPlayer, h: Helm) {
        val inv = p.inventory; val old = p.getItemBySlot(EquipmentSlot.HEAD).copy(); val wantMask = wantedMask(); if (wearsHelm(h, old) && (h != Helm.MASK || maskId(old) == wantMask)) return
        val from = (0 until 36).firstOrNull { wearsHelm(h, inv.getItem(it)) && (h != Helm.MASK || maskId(inv.getItem(it)) == wantMask) }
        if (from != null) { SimItems.wear(p, EquipmentSlot.HEAD, inv.getItem(from).copy()); inv.setItem(from, old) } else {
            when (h) { Helm.RACING -> SimItems.equipHelmet(p, false); Helm.WISE -> SimItems.equipHelmet(p, true); Helm.TERROR -> SimItems.wear(p, EquipmentSlot.HEAD, terrorHelmet()); Helm.MASK -> SimItems.wear(p, EquipmentSlot.HEAD, if (wantMask == "SPIRIT_MASK") Masks.SPIRIT_MASK else Masks.BONZO_MASK) }
            if (!old.isEmpty) { val slot = if (inv.getItem(Masks.SPARE_SLOT).isEmpty) Masks.SPARE_SLOT else (9 until 36).firstOrNull { inv.getItem(it).isEmpty }; if (slot != null) inv.setItem(slot, old) }
        }
        if (h == Helm.MASK) SimItems.idOf(p.getItemBySlot(EquipmentSlot.HEAD))?.let { P3Sim.setWornMask(if (it.endsWith("SPIRIT_MASK")) 0 else 1) }
    }
    private fun sound(id: String, vol: Float, src: SoundSource) = BuiltInRegistries.SOUND_EVENT.getValue(Identifier.parse(id))?.let { Sim.sound(it, vol, 1f, null, src) }
    private fun wear(p: ServerPlayer, d: Def) { SimItems.equipArmor(p, d.set, d.helm == Helm.TERROR); d.mask?.let { P3Sim.setWornMask(if (it == "SPIRIT_MASK") 0 else 1) }; wearHelmet(p, d.helm); P3Sim.setPhoenix(d.phoenix); Fight.applySpeed(p) }
    fun wearTerror(p: ServerPlayer) { defs.firstOrNull { it.name == "Terror" }?.let { wear(p, it) } }
    private fun equipNow(p: ServerPlayer, name: String, apply: () -> Unit) = Fight.later(1, "loadout $name") { apply(); sound("minecraft:block.lever.click", 0.5f, SoundSource.BLOCKS); Sim.chatStyled("§aYou equipped $name!"); sound("minecraft:entity.horse.saddle", 1f, SoundSource.NEUTRAL); p.inventoryMenu.broadcastChanges(); (p.containerMenu as? LoadoutsMenu)?.refresh() }

    class LoadoutsMenu(id: Int, inv: Inventory, private val sp: ServerPlayer) : ChestMenu(MenuType.GENERIC_9x6, id, inv, SimpleContainer(54), 6) {
        init { draw() }; override fun setSynchronizer(synchronizer: ContainerSynchronizer) = super.setSynchronizer(SimItems.PerSlotSync(synchronizer, sp)); fun refresh() { draw(); broadcastFullState() }
        private fun draw() {
            val c = container; for (i in 0 until 54) c.setItem(i, Terminals.FILLER)
            for ((slot, e) in entries) if (slot < 54) c.setItem(slot, (if (slot == 34) Entry(e.slot, e.item, e.name, e.lore.map { if (it.startsWith("§r§7Helmet: ")) "§r§7Helmet: §r§9Bonzo's Mask" else it }, e.tex, e.dye, e.glint, e.style, e.id) else e).stack())
            val head = sp.getItemBySlot(EquipmentSlot.HEAD).copy(); c.setItem(11, if (head.isEmpty) Terminals.named(Items.STAINED_GLASS_PANE.gray(), "§7Empty Helmet Slot") else head)
            for ((slot, eq) in listOf(20 to EquipmentSlot.CHEST, 29 to EquipmentSlot.LEGS, 38 to EquipmentSlot.FEET)) { val s = sp.getItemBySlot(eq).copy(); if (!s.isEmpty) c.setItem(slot, s) }
            for ((i, cu) in customs().withIndex()) if (i < CUSTOM_SLOTS.size) c.setItem(CUSTOM_SLOTS[i], cu.stack())
            c.setItem(SAVE_SLOT, Terminals.named(Items.DYE.lime(), "§aSave current as loadout").apply { set(DataComponents.LORE, SimItems.loreOf(listOf("§7Saves what you wear and your pet", "§7as a new loadout.", "", "§eClick to save!"))) })
            if (P3Sim.phoenix) c.setItem(21, SimItems.head(Masks.PHOENIX_TEX, "§7[Lvl 100] §5Phoenix"))
        }
        override fun clicked(slot: Int, button: Int, input: ContainerInput, p: Player) {
            if (slot == 49) { sp.closeContainer(); return }; val ci = CUSTOM_SLOTS.indexOf(slot)
            if (slot == SAVE_SLOT) saveCurrent(sp)
            else if (ci in customs().indices) { val cu = customs()[ci]; if (button == 1 || input == ContainerInput.QUICK_MOVE) { customs().removeAt(ci); saveCustoms(); Sim.chatStyled("§cDeleted loadout ${cu.name}.") } else if (button == 0 || input == ContainerInput.CLONE) { if (capture(sp) == cu.worn) Sim.chatStyled("§c${cu.name} is already equipped!") else equipNow(sp, cu.name) { applyWorn(sp, cu.worn) } } }
            else if (button == 0 || input == ContainerInput.CLONE) defs.firstOrNull { it.slot == slot }?.let { d -> if (matches(sp, d)) Sim.chatStyled("§c${d.name} is already equipped!") else equipNow(sp, d.name) { wear(sp, d) } }
            draw(); broadcastFullState()
        }
        override fun quickMoveStack(p: Player, i: Int) = ItemStack.EMPTY; override fun stillValid(p: Player) = true
    }
}

object HotbarLayout {
    private class Layout(val slots: Map<String, Int> = emptyMap(), val selected: Int = 3, val worn: Loadouts.Worn? = null)
    private data class Saved(val p12: Layout? = null, val p3: Layout? = null, val worn: Loadouts.Worn? = null, val roles: Map<String, Layout>? = null, val live: Map<String, Layout>? = null)
    private val gson = GsonBuilder().setPrettyPrinting().create(); private val cache = ConcurrentHashMap<String, Saved>()
    private val live = ConcurrentHashMap<String, ConcurrentHashMap<String, Layout>>(); private val given = ConcurrentHashMap<String, Pair<String, Int>>(); private fun owner() = PlayerFiles.owner()?.toString() ?: ""
    private fun lives() = live.getOrPut(owner()) { ConcurrentHashMap(saved().live.orEmpty().filterValues { it.slots != null }) }; private fun keepLives() = write(saved().copy(live = lives().toMap()))
    fun forgetLocal() { cache.remove("") }; fun forget(id: UUID) { cache.remove(id.toString()); live.remove(id.toString()); given.remove(id.toString()) }
    private fun saved(): Saved = cache[owner()] ?: runCatching { PlayerFiles.read(PlayerFiles.HOTBAR)?.let { gson.fromJson(it, Saved::class.java) } }.onFailure { EngineerClient.logger.error("[ec] p3sim hotbar load failed", it); PlayerFiles.setAsideLocal(PlayerFiles.HOTBAR) }.getOrNull()?.also { cache[owner()] = it } ?: Saved().also { cache[owner()] = it }
    private fun key(p3: Boolean) = "${if (p3) "P3" else "P12"}/${P3Sim.myClass.name}"; private fun isSkillKey(k: String, p3: Boolean) = k.endsWith("/" + key(p3)) && k.count { it == '/' } == 2
    private fun savedLayout(p3: Boolean): Layout? = saved().roles?.let { it[key(p3)] ?: it["${P3Plan.skillName()}/${key(p3)}"] } ?: if (p3) saved().p3 else saved().p12
    fun worn(p3: Boolean) = savedLayout(p3)?.let { it.worn ?: saved().worn } ?: lives()[key(p3)]?.worn; fun has(p3: Boolean) = savedLayout(p3) != null
    private fun capture(p: ServerPlayer, worn: Loadouts.Worn?, selected: Int = p.inventory.selectedSlot): Layout? {
        val slots = LinkedHashMap<String, Int>(); for (i in 0..35) { val s = p.inventory.getItem(i); val id = (if (SimItems.isSlot9(s)) "SKYBLOCK_MENU" else SimItems.idOf(s)?.let { if (it == "MAXOR_ENERGY_CRYSTAL") "SKYBLOCK_MENU" else it }) ?: continue; if (!id.endsWith("_MASK")) slots.putIfAbsent(id, i) }
        return if (slots.isEmpty()) null else Layout(slots, selected, worn)
    }
    fun keep(p: ServerPlayer, save: Boolean = false) {
        if (Masks.ghost) return; val (k, held) = given[owner()] ?: return; val worn = if (k.contains("/P3/") && P3Sim.terrorAtTerms) lives()[k]?.worn else Loadouts.capture(p)
        val l = capture(p, worn, held) ?: return; lives()[k] = l; if (!save) return keepLives(); val s = saved(); val part = k.substringBefore('/') == "P3"; write(s.copy(roles = s.roles.orEmpty().filterKeys { !isSkillKey(it, part) } + (k to l), live = lives().toMap()))
    }
    fun gave(p3: Boolean, held: Int) { given[owner()] = key(p3) to held }; fun forgetGiven() { given.remove(owner()) }; fun dropLive(p3: Boolean) { lives().remove(key(p3)); given.remove(owner()); keepLives() }
    fun arrange(defaults: List<Pair<Int, ItemStack>>, p3: Boolean): Pair<List<Pair<Int, ItemStack>>, Int> {
        val l = savedLayout(p3) ?: lives()[key(p3)] ?: return defaults to 3; val taken = HashSet<Int>().apply { add(Masks.SPARE_SLOT) }; val placed = ArrayList<Pair<Int, ItemStack>>(); val left = ArrayList<Pair<Int, ItemStack>>()
        for ((slot, stack) in defaults) { val want = SimItems.idOf(stack)?.let { l.slots[it] }; if (want != null && want in 0..35 && taken.add(want)) placed += want to stack else left += slot to stack }
        for ((slot, stack) in left) { val at = if (slot !in taken) slot else (0..35).first { it !in taken }; taken += at; placed += at to stack }; return placed to l.selected.coerceIn(0, 8)
    }
    fun save(p: ServerPlayer, p3: Boolean): String { val l = capture(p, Loadouts.capture(p)) ?: return "§cnothing to save: no sim items in your inventory"; lives()[key(p3)] = l; val s = saved(); write(s.copy(roles = s.roles.orEmpty().filterKeys { !isSkillKey(it, p3) } + (key(p3) to l), live = lives().toMap())); return "§7saved your §f${part(p3)}§7 hotbar (${l.slots.size} items, holding slot ${l.selected + 1}) with your armour, helmet and pet; Reset Items brings it back" }
    fun reset(p3: Boolean): String {
        lives().remove(key(p3)); given.remove(owner()); keepLives(); if (!has(p3)) return "§7the ${part(p3)} hotbar is already the default"; val s = saved().copy(live = lives().toMap()); val roles = s.roles.orEmpty()
        if (roles.keys.any { it == key(p3) || isSkillKey(it, p3) }) write(s.copy(roles = roles.filterKeys { it != key(p3) && !isSkillKey(it, p3) })) else { val keepWorn = if (if (p3) s.p12 != null else s.p3 != null) s.worn else null; write(if (p3) s.copy(p3 = null, worn = keepWorn) else s.copy(p12 = null, worn = keepWorn)) }
        return "§7${part(p3)} hotbar back to the ${if (has(p3)) "one saved for every class" else "default"}"
    }
    private fun part(p3: Boolean) = (if (p3) "P3" else "P1/P2") + " " + Roles.label(P3Sim.myClass); private fun write(s: Saved) { cache[owner()] = s; EngineerClient.safely("p3sim hotbar save") { PlayerFiles.write(PlayerFiles.HOTBAR, gson.toJson(s)) } }
}