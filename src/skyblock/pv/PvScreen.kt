package com.engineerclient.skyblock.pv

import com.adm.AdmMod
import com.adm.AdmMod.mc
import com.adm.commands.floorLine
import com.adm.features.impl.render.ClickGUIModule
import com.adm.utils.*
import com.google.common.collect.ImmutableMultimap
import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.*
import com.mojang.blaze3d.platform.InputConstants
import kotlinx.coroutines.launch
import com.adm.clickgui.GuiTheme
import com.adm.clickgui.hoverTint
import com.adm.utils.render.Corners
import com.adm.utils.render.roundedRect
import com.adm.utils.render.roundedShadow
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.item.*
import net.minecraft.world.item.component.*
import java.util.*
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

sealed interface Op {
    class Text(val x: Int, val y: Int, val s: Component, val color: Int, val scale: Float = 1f) : Op
    class Item(val x: Int, val y: Int, val stack: ItemStack) : Op
    class Rect(val x: Int, val y: Int, val w: Int, val h: Int, val color: Int) : Op
    class Round(val x: Int, val y: Int, val w: Int, val h: Int, val color: Int, val corners: Corners = PvTheme.CORNERS) : Op
}

enum class Tab(val label: String, val icon: Item) {
    DUNGEONS("Dungeons", Items.WITHER_SKELETON_SKULL), INVENTORIES("Inventory", Items.CHEST),
    ACCESSORIES("Accessories", Items.ENDER_EYE), PETS("Pets", Items.BONE), OVERVIEW("Overview", Items.NETHER_STAR),
    SKILLS("Skills", Items.DIAMOND_SWORD), SLAYERS("Slayers", Items.ROTTEN_FLESH),
}

enum class Sub(val label: String) { INV("Inv"), ENDER("Ender"), BACKPACK("Backpack"), WARDROBE("Wardrobe"), VAULT("Vault") }

internal class Out(private val scroll: Int, private val h: Int, private val accent: Int, private val font: (String) -> Int = { it.length * 6 }) {
    val ops = ArrayList<Op>(); var y = 0
    fun width(s: String) = font(s)
    private fun shown(y: Int, size: Int) = y - scroll + size > 0 && y - scroll < h
    fun text(x: Int, y: Int, s: String, color: Int = PvLayout.WHITE, scale: Float = 1f) { if (shown(y, ceil(9 * scale).toInt())) ops += Op.Text(x, y - scroll, Component.literal(s), color, scale) }
    fun round(x: Int, y: Int, w: Int, h: Int, color: Int, corners: Corners = PvTheme.CORNERS) { if (shown(y, h)) ops += Op.Round(x, y - scroll, w, h, color, corners) }
    fun card(x: Int, y: Int, w: Int, h: Int) = round(x, y, w, h, PvTheme.surface)
    fun bar(x: Int, y: Int, w: Int, progress: Double, color: Int = accent) {
        round(x, y, w, 3, PvTheme.TRACK, PvTheme.BAR_CORNERS)
        round(x, y, (w * progress.coerceIn(0.0, 1.0)).toInt(), 3, color, PvTheme.BAR_CORNERS)
    }
    fun pill(x: Int, y: Int, label: String, on: Boolean): Int {
        val w = font(label) + 10
        round(x, y, w, 13, if (on) (accent and 0x00FFFFFF) or (0x55 shl 24) else PvTheme.surface)
        text(x + 5, y + 3, label); return w
    }
    fun fitText(x: Int, y: Int, s: String, maxW: Int, color: Int = PvLayout.WHITE, scale: Float = 1f) {
        var t = s; while (t.isNotEmpty() && font(t) * scale > maxW) t = t.dropLast(1)
        text(x, y, t, color, scale)
    }
    fun item(x: Int, y: Int, stack: ItemStack) { if (shown(y, 16)) ops += Op.Item(x, y - scroll, stack) }
    fun rect(x: Int, y: Int, w: Int, h: Int, color: Int) { if (shown(y, h)) ops += Op.Rect(x, y - scroll, w, h, color) }
    fun line(s: String, x: Int = 0, color: Int = PvLayout.WHITE) { text(x, y, s, color); y += PvLayout.LINE }
    fun slot(x: Int, y: Int, stack: ItemStack?, bg: Int = PvLayout.SLOT) {
        round(x, y, 18, 18, if (bg == PvLayout.SLOT) 0xFF202020.toInt() else bg, PvTheme.SLOT_CORNERS)
        if (stack != null) item(x + 1, y + 1, stack)
    }
    fun grid(x: Int, y: Int, items: List<ItemStack>, cols: Int) = items.forEachIndexed { i, s -> slot(x + i % cols * 18, y + i / cols * 18, s) }
    fun state(s: ItemsState, off: String) = when (s) {
        ItemsState.Loading -> line("Loading...", color = PvLayout.GREY)
        ItemsState.Off -> line(off, color = PvLayout.GREY)
        is ItemsState.Failed -> line(s.msg, color = PvLayout.RED)
        is ItemsState.Ready -> Unit
    }
}

internal object PvInv {
    private const val PAGE_Y = 16; private const val PREV_X = 0; private const val NEXT_X = 100
    private val paged = setOf(Sub.ENDER, Sub.BACKPACK, Sub.WARDROBE)
    private val rarity = mapOf("COMMON" to "§f", "UNCOMMON" to "§a", "RARE" to "§9", "EPIC" to "§5", "LEGENDARY" to "§6", "MYTHIC" to "§d")
    private val tiers = rarity.keys.toList(); private val icons = WeakHashMap<Pet, ItemStack>()

    fun subAt(x: Int, y: Int, font: (String) -> Int): Sub? {
        if (y !in 0 until 13) return null; var bx = 0
        for (s in Sub.entries) { val w = font(s.label) + 10; if (x in bx until bx + w) return s; bx += w + 2 }
        return null
    }
    fun arrowAt(x: Int, y: Int): Int = when { y !in PAGE_Y until PAGE_Y + 12 -> 0; x in PREV_X until PREV_X + 12 -> -1; x in NEXT_X until NEXT_X + 12 -> 1; else -> 0 }
    fun pages(sub: Sub, m: PvMember, items: PvItems) = when (sub) {
        Sub.ENDER -> (items.get(Blob.ENDER) as? ItemsState.Ready)?.let { (it.items.size + 44) / 45 } ?: 1
        Sub.BACKPACK -> m.backpacks.size; Sub.WARDROBE -> (maxOf(m.wardrobe.keys.maxOrNull() ?: 0, m.worn) + 8) / 9; else -> 1
    }.coerceAtLeast(1)

    fun inventories(o: Out, sub: Sub, page: Int, m: PvMember, items: PvItems) {
        var bx = 0; for (s in Sub.entries) bx += o.pill(bx, 0, s.label, s == sub) + 2
        val p = page.coerceIn(0, pages(sub, m, items) - 1); o.y = if (sub in paged) 32 else 18
        if (sub in paged) {
            val keys = m.backpacks.keys.sorted()
            val label = if (sub == Sub.BACKPACK) keys.getOrNull(p)?.let { "Backpack ${it + 1}" } ?: "No backpacks" else "Page ${p + 1}/${pages(sub, m, items)}"
            o.round(PREV_X, PAGE_Y, 12, 12, PvTheme.surface); o.text(PREV_X + 3, PAGE_Y + 2, "<"); o.text(18, PAGE_Y + 2, label, PvLayout.GREY)
            o.round(NEXT_X, PAGE_Y, 12, 12, PvTheme.surface); o.text(NEXT_X + 4, PAGE_Y + 2, ">")
        }
        val top = o.y
        when (sub) {
            Sub.INV -> {
                val s = items.get(Blob.INV); o.state(s, "Inventory API off")
                if (s is ItemsState.Ready) { o.grid(0, top, s.items.drop(9), 9); o.grid(0, top + 54, s.items.take(9), 9) }
                gear(o, 9 * 18 + 6, top, items.get(Blob.ARMOR), true); gear(o, 9 * 18 + 24, top, items.get(Blob.EQUIPMENT), false)
            }
            Sub.ENDER -> show(o, items.get(Blob.ENDER), "Empty") { it.drop(p * 45).take(45) }
            Sub.BACKPACK -> m.backpacks.keys.sorted().getOrNull(p)?.let { show(o, items.backpack(it), "Empty") { l -> l } }
            Sub.WARDROBE -> show(o, items.wardrobePage(p), "Empty") { it }
            Sub.VAULT -> show(o, items.get(Blob.VAULT), "Vault API off") { it }
        }
    }
    private inline fun show(o: Out, s: ItemsState, off: String, pick: (List<ItemStack>) -> List<ItemStack>) { o.state(s, off); if (s is ItemsState.Ready) o.grid(0, o.y, pick(s.items), 9) }
    private fun gear(o: Out, x: Int, y: Int, s: ItemsState, armor: Boolean) { val list = (s as? ItemsState.Ready)?.items?.let { if (armor) it.reversed() else it }; for (i in 0 until 4) o.slot(x, y + i * 18, list?.getOrNull(i)) }

    fun accessories(o: Out, m: PvMember, items: PvItems, w: Int) {
        o.line("§7Magical Power: " + mp(m, items)); o.line("§7Power: §a" + (m.power?.replace('_', ' ')?.capitalizeWords() ?: "None"))
        val tunings = m.tunings.filterValues { it > 0 }; if (tunings.isNotEmpty()) o.line("§7Tunings:")
        for ((stat, v) in tunings) o.line("§e${stat.replace('_', ' ').capitalizeWords()}§7: §f$v", 6)
        o.y += 4; val s = items.get(Blob.TALISMAN); o.state(s, "No accessory bag")
        if (s is ItemsState.Ready) o.grid(0, o.y, s.items.filter { !it.isEmpty }, maxOf(1, w / 18))
    }
    fun mp(m: PvMember, items: PvItems): String {
        if (!m.inventoryApi) return "§d~${m.tunings.values.sum() * 10} §8(API off)"
        val s = items.get(Blob.TALISMAN); if (s is ItemsState.Failed) return "§c" + s.msg
        return items.magicalPower()?.let { "§d$it" } ?: "§8Loading..."
    }
    fun pets(o: Out, m: PvMember, w: Int) {
        if (m.pets.isEmpty()) return o.line("No pets", color = PvLayout.GREY); val cols = maxOf(1, w / 20)
        m.pets.sortedWith(compareByDescending<Pet> { it.active }.thenByDescending { tiers.indexOf(it.tier) }.thenByDescending { it.exp }).forEachIndexed { i, pet ->
            val x = i % cols * 20; val y = i / cols * 28
            o.slot(x, y, icon(pet), if (pet.active) PvLayout.ACTIVE else PvLayout.SLOT); o.text(x + 1, y + 19, "${Levels.pet(pet.exp, pet.tier, pet.type).level}", PvLayout.GREY)
        }
    }
    private fun icon(p: Pet): ItemStack = icons.getOrPut(p) {
        val stack = PvData.petTexture(p.type, p.tier)?.let(::skull) ?: ItemStack(Items.BONE); val color = rarity[p.tier.uppercase()] ?: "§f"
        stack.set(DataComponents.CUSTOM_NAME, plain("§7[Lvl ${Levels.pet(p.exp, p.tier, p.type).level}] $color${pretty(p.type)}"))
        val lore = listOfNotNull("$color§l${p.tier.uppercase()}", p.held?.let { "§7Held: §a" + pretty(it.removePrefix("PET_ITEM_")) }, "§7XP: §b" + formatNumber(p.exp.toString()), if (p.active) "§6Active" else null)
        stack.set(DataComponents.LORE, ItemLore(lore.map(::plain))); stack
    }
    private fun plain(s: String): Component = Component.literal(s).withStyle { it.withItalic(false) }
    private fun pretty(id: String) = id.lowercase().replace('_', ' ').capitalizeWords()
    private fun skull(value: String): ItemStack = ItemStack(Items.PLAYER_HEAD).also {
        it.set(DataComponents.PROFILE, ResolvableProfile.createResolved(GameProfile(UUID.nameUUIDFromBytes(value.toByteArray()), "_", PropertyMap(ImmutableMultimap.of("textures", Property("textures", value))))))
    }
}

object PvLayout {
    const val WHITE = -1; const val GREY = 0xFFAAAAAA.toInt(); const val RED = 0xFFFF5555.toInt()
    const val SLOT = 0x30FFFFFF; const val ACTIVE = 0x90FFAA00.toInt(); const val LINE = 11
    val bossNames = linkedMapOf("zombie" to "Revenant Horror", "spider" to "Tarantula Broodfather", "wolf" to "Sven Packmaster", "enderman" to "Voidgloom Seraph", "blaze" to "Inferno Demonlord", "vampire" to "Riftstalker Bloodfiend")
    private val bossColors = mapOf("zombie" to 0xFF55AA55.toInt(), "spider" to 0xFFAA5555.toInt(), "wolf" to 0xFFDDDDDD.toInt(), "enderman" to 0xFFAA55FF.toInt(), "blaze" to 0xFFFFAA00.toInt(), "vampire" to 0xFFFF5555.toInt())
    val averaged = listOf("farming", "mining", "combat", "foraging", "fishing", "enchanting", "alchemy", "taming", "carpentry")
    private val skillOrder = averaged + listOf("runecrafting", "social", "hunting")

    fun build(tab: Tab, sub: Sub, page: Int, profile: PvProfile, items: PvItems, skills: Map<String, IntArray>?, scroll: Int, w: Int, h: Int, accent: Int, font: (String) -> Int = { it.length * 6 }): List<Op> {
        val m = profile.member; val o = Out(if (tab == Tab.INVENTORIES) 0 else scroll, h, accent, font)
        when (tab) {
            Tab.OVERVIEW -> overview(o, profile, items, skills, w)
            Tab.INVENTORIES -> if (!m.inventoryApi) return listOf(Op.Text(0, 0, Component.literal("Inventory API off"), GREY)) else PvInv.inventories(o, sub, page, m, items)
            Tab.ACCESSORIES -> PvInv.accessories(o, m, items, w); Tab.PETS -> PvInv.pets(o, m, w)
            Tab.DUNGEONS -> dungeons(o, m, w); Tab.SKILLS -> skills(o, m, skills, w); Tab.SLAYERS -> slayers(o, m, w)
        }
        return o.ops
    }
    fun subAt(x: Int, y: Int, font: (String) -> Int) = PvInv.subAt(x, y, font)
    fun arrowAt(x: Int, y: Int) = PvInv.arrowAt(x, y)
    fun pages(sub: Sub, m: PvMember, items: PvItems) = PvInv.pages(sub, m, items)

    private class Card(val label: String, val value: String, val bar: Double? = null)

    private fun overview(o: Out, p: PvProfile, items: PvItems, skills: Map<String, IntArray>?, w: Int) {
        val m = p.member; val cata = m.dungeons.dungeonTypes.catacombs.level.toDouble()
        val avg = skills?.takeIf { it.isNotEmpty() }?.let { t -> averaged.map { level(m, it, t)?.level ?: 0 }.average() }
        val cards = listOf(
            Card("Catacombs", "§c${cata.toFixed()}", if (cata >= 50) 1.0 else cata - cata.toInt()),
            Card("Class Average", "§a${m.dungeons.classAverage.toFixed(1)}"),
            Card("Magical Power", PvInv.mp(m, items)),
            Card("Secrets", "§e${formatNumber(m.dungeons.secrets.toString())}"),
            Card("Skill Average", when { skills == null -> "§8Loading..."; skills.isEmpty() -> "§8Unknown"; else -> "§a" + avg!!.toFixed() }, avg?.let { it / 60 }),
            Card("SkyBlock Level", "§b${m.sbXp / 100}"),
            Card("Purse", "§6${formatNumber(m.purse.toString())}"),
            Card("Bank", p.bank?.let { "§6" + formatNumber(it.toString()) } ?: "§8API off"),
            Card("Fairy Souls", "§d${m.fairySouls}"),
        )
        val cols = if (w < 180) 2 else 3; val gap = 4; val cw = (w - gap * (cols - 1)) / cols; var y = 0
        for (row in cards.chunked(cols)) {
            val h = if (row.any { it.bar != null }) 34 else 30
            for ((i, c) in row.withIndex()) {
                val x = i * (cw + gap); o.card(x, y, cw, h)
                o.text(x + 6, y + 5, c.label, PvTheme.LABEL, 0.75f); o.fitText(x + 6, y + 14, c.value, cw - 12, scale = 1.25f)
                if (c.bar != null) o.bar(x + 6, y + h - 7, cw - 12, c.bar)
            }
            y += h + gap
        }
        o.y = y
    }

    private fun level(m: PvMember, skill: String, tables: Map<String, IntArray>): Level? {
        val table = tables[skill] ?: return null
        val cap = when (skill) { "farming" -> m.farmingCap; "taming" -> m.tamingCap; else -> table.size }
        return Levels.fromCumulative(m.skillXp["SKILL_" + skill.uppercase()] ?: 0.0, table, cap)
    }

    private fun skills(o: Out, m: PvMember, tables: Map<String, IntArray>?, w: Int) {
        if (tables == null) return o.line("Loading...", color = GREY)
        if (tables.isEmpty()) return o.line("Couldn't load skill data", color = RED)
        val rows = skillOrder.mapNotNull { s -> level(m, s, tables)?.let { s to it } }
        o.card(0, 0, w, rows.size * 16 + 8); var y = 6
        for ((s, l) in rows) {
            val xp = "§7${formatNumber((m.skillXp["SKILL_" + s.uppercase()] ?: 0.0).toString())} XP"
            val tail = if (l.maxed) "§6MAX" else "§7${(l.progress * 100).toFixed(1)}%"
            val xpW = o.width(xp); val room = w - 12 - xpW - 4; val showXp = room >= 60
            o.fitText(6, y, "§a${s.capitalizeWords()} §f${l.level} $tail", if (showXp) room else w - 12)
            if (showXp) o.text(w - 6 - xpW, y, xp)
            o.bar(6, y + 10, w - 12, if (l.maxed) 1.0 else l.progress.toDouble(), if (l.maxed) 0xFFFFAA00.toInt() else 0xFF55FF55.toInt())
            y += 16
        }
        o.y = y
    }

    private fun slayers(o: Out, m: PvMember, w: Int) {
        var y = 0
        for ((boss, name) in bossNames) {
            val s = m.slayers[boss] ?: continue; val l = Levels.slayer(s.xp, boss)
            val kills = s.kills.withIndex().filter { it.value > 0 }.joinToString(" §8| ") { "§7T${it.index + 1} §f${it.value}" }
            o.card(0, y, w, 6 + 3 * LINE + 4)
            o.text(6, y + 6, "$name §fLvl ${l.level}", bossColors.getValue(boss))
            o.text(6, y + 6 + LINE, "§7XP: §f${formatNumber(s.xp.toString())}")
            o.fitText(6, y + 6 + 2 * LINE, kills.ifEmpty { "§8No kills" }, w - 12)
            y += 6 + 3 * LINE + 4 + 4
        }
        o.y = y
    }

    private fun dungeons(o: Out, m: PvMember, w: Int) {
        val d = m.dungeons; val cata = d.dungeonTypes.catacombs
        val top = listOf(
            "§7Catacombs: §e${cata.level.toFixed()} §8(§b${formatNumber(cata.experience.toString())} XP§8)" to WHITE,
            "§7Secrets: §e${formatNumber(d.secrets.toString())} §8(§b${d.avrSecrets.toFixed(1)}§8 per run)" to WHITE,
            "§7Watcher kills: §c${formatNumber(cata.watcherKillCount.toString())}" to WHITE,
            "§7Class Average: §a${d.classAverage.toFixed(1)}" to WHITE,
        ) + d.classLevels.map { "${it.dungeonClass.name.lowercase().capitalizeWords()} ${it.level.toFixed()}" to it.dungeonClass.color.rgba }
        o.card(0, 0, w, 12 + top.size * LINE)
        top.forEachIndexed { i, (t, c) -> o.fitText(6, 6 + i * LINE, t, w - 12, c) }
        val y = 12 + top.size * LINE + 4; val cat = d.dungeonTypes.catacombs; val master = d.dungeonTypes.mastermode
        if (w < 220) {
            val fw = w - 12; o.card(0, y, w, 12 + 16 * LINE + 4); o.text(6, y + 6, "§6Normal")
            for (f in 1..7) o.fitText(6, y + 6 + f * LINE, floorLine(cat, f, "§eF"), fw)
            val my = y + 6 + 8 * LINE + 4; o.text(6, my, "§cMaster")
            for (f in 1..7) o.fitText(6, my + f * LINE, floorLine(master, f, "§cM"), fw)
            o.y = y + 12 + 16 * LINE + 4; return
        }
        val col = 6 + (w - 12) / 2; val fw = (w - 12) / 2 - 4; o.card(0, y, w, 12 + 8 * LINE)
        o.text(6, y + 6, "§6Normal"); o.text(col, y + 6, "§cMaster")
        for (f in 1..7) { o.fitText(6, y + 6 + f * LINE, floorLine(cat, f, "§eF"), fw); o.fitText(col, y + 6 + f * LINE, floorLine(master, f, "§cM"), fw) }
        o.y = y + 12 + 8 * LINE
    }
}

class PvScreen(private val name: String) : Screen(Component.literal("Profile Viewer")) {
    private data class Key(val tab: Tab, val sub: Sub, val page: Int, val profile: Int, val scroll: Int, val gen: Int, val skills: Boolean, val w: Int, val h: Int, val accent: Int)
    private var player: PvPlayer? = null; private var error: String? = null; private var started = false
    private var t0 = 0L; private var fetchMs = 0L; private var logged = false
    private var skills: Map<String, IntArray>? = null; private val items = HashMap<Int, PvItems>()
    private var profile = 0; private var tab = Tab.entries[0]; private var sub = Sub.INV; private var page = 0
    private var scroll = 0; private var maxScroll = 0; private var gen = 0
    private var key: Key? = null; private var full: Key? = null; private var ops: List<Op> = emptyList()
    private var head: ItemStack = ItemStack.EMPTY; private var headTried = false; private var level = ""
    private var pillList: List<IntArray> = emptyList(); private var pillLabels: List<String> = emptyList(); private var pillKey = -1L
    private val tabIcons by lazy { Tab.entries.map { it.icon.defaultInstance } }

    private val winW get() = min(480, width - 20); private val winH get() = min(290, height - 20)
    private val winX get() = (width - winW) / 2; private val winY get() = (height - winH) / 2
    private val cx get() = winX + PvChrome.SIDE_W + 8; private val cy get() = winY + 26
    private val cw get() = max(0, winW - PvChrome.SIDE_W - PvChrome.RIGHT_W - 16); private val ch get() = max(0, winH - 32)

    private fun sync(pl: PvPlayer) {
        if (head.isEmpty && !headTried) {
            headTried = true
            val id = pl.uuid.replaceFirst(UUID_FORMAT, "$1-$2-$3-$4-$5")
            runCatching { UUID.fromString(id) }.getOrNull()?.let { head = ItemStack(Items.PLAYER_HEAD).also { s -> s.set(DataComponents.PROFILE, ResolvableProfile.createUnresolved(it)) } }
        }
        val k = profile.toLong() or (cw.toLong() shl 8) or (pl.profiles.size.toLong() shl 40)
        if (k != pillKey) {
            pillKey = k; level = "§7SB Level §b${pl.profiles[profile].member.sbXp / 100}"
            pillList = PvChrome.pills(pl.profiles, profile, cw, font::width)
            pillLabels = pillList.map { PvChrome.pillLabel(pl.profiles[it[0]]) }
        }
    }

    override fun init() {
        if (started) return; started = true; t0 = System.nanoTime()
        PvSource.load(name) { r -> fetchMs = (System.nanoTime() - t0) / 1_000_000; r.onSuccess { player = it }.onFailure { error = it.message ?: "Couldn't load profile" } }
        AdmMod.scope.launch { val t = Skills.tables(); mc.execute { skills = t } }
    }

    private fun itemsFor(i: Int, p: PvProfile): PvItems = items.getOrPut(i) {
        PvSource.items(p).also {
            it.onReady = { mc.execute { gen++ } }
            it.onDecoded = if (ClickGUIModule.pvTiming) { k, ms -> AdmMod.logger.info("pv $name: decode $k ${ms}ms") } else { _, _ -> }
        }
    }

    private fun refresh(pl: PvPlayer) {
        val p = pl.profiles[profile]; val it = itemsFor(profile, p); val base = Key(tab, sub, page, profile, 0, gen, skills != null, cw, ch, ClickGUIModule.clickGUIColor.rgba)
        if (base != full) {
            full = base
            maxScroll = if (tab == Tab.INVENTORIES) 0 else max(0, bottom(PvLayout.build(tab, sub, page, p, it, skills, 0, cw, Int.MAX_VALUE / 2, base.accent, font::width)) - ch)
            scroll = min(scroll, maxScroll)
        }
        val k = base.copy(scroll = scroll)
        if (k != key) { key = k; ops = PvLayout.build(tab, sub, page, p, it, skills, scroll, cw, ch, base.accent, font::width) }
    }

    private fun bottom(list: List<Op>) = list.maxOfOrNull { when (it) { is Op.Text -> it.y + ceil(9 * it.scale).toInt(); is Op.Item -> it.y + 16; is Op.Rect -> it.y + it.h; is Op.Round -> it.y + it.h } } ?: 0

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, a: Float) {
        val x = winX; val y = winY; val w = winW; val h = winH; val accent = ClickGUIModule.clickGUIColor.rgba
        graphics.roundedShadow(x, y, x + w, y + h, GuiTheme.shadow.rgba, GuiTheme.PANEL_BLUR, ALL)
        graphics.roundedRect(x, y, x + w, y + h, PvTheme.bg, ALL)
        graphics.roundedRect(x, y, x + PvChrome.SIDE_W, y + h, PvTheme.SIDE, LEFT)
        graphics.roundedRect(x + w - PvChrome.RIGHT_W, y, x + w, y + h, PvTheme.SIDE, RIGHT)
        graphics.text(font, font.plainSubstrByWidth(player?.name ?: name, PvChrome.SIDE_W - 30), x + 26, y + 8, -1)
        val pl = player ?: run {
            val msg = error
            if (msg == null) graphics.centeredText(font, "Loading...", x + w / 2, y + h / 2, GREY)
            else graphics.centeredText(font, font.plainSubstrByWidth(msg, w - 16), x + w / 2, y + h / 2, RED)
            super.extractRenderState(graphics, mouseX, mouseY, a); return
        }
        sync(pl)
        if (!head.isEmpty) graphics.item(head, x + 6, y + 6)
        graphics.text(font, level, x + 26, y + 20, -1)
        val hover = PvChrome.tabAt(mouseX - x, mouseY - y, h)
        for ((i, t) in Tab.entries.withIndex()) {
            val ty = y + PvChrome.TABS_Y + i * (PvChrome.TAB_H + 2); if (ty + PvChrome.TAB_H > y + h) break
            val fill = if (t == tab) accent else if (t == hover) GuiTheme.surface.hoverTint(1f) else 0
            if (fill != 0) graphics.roundedRect(x + 4, ty, x + PvChrome.SIDE_W - 4, ty + PvChrome.TAB_H, fill, ALL)
            graphics.item(tabIcons[i], x + 8, ty + 1); graphics.text(font, t.label, x + 28, ty + 5, -1)
        }
        for ((n, p) in pillList.withIndex()) {
            val px = cx + p[1]; val on = p[0] == profile
            graphics.roundedRect(px, y + 5, px + p[2], y + 19, if (on) (accent and 0x00FFFFFF) or (0x55 shl 24) else PvTheme.surface, ALL)
            graphics.text(font, pillLabels[n], px + 5, y + 8, -1)
        }
        refresh(pl); graphics.enableScissor(cx, cy, cx + cw, cy + ch)
        for (op in ops) when (op) {
            is Op.Rect -> graphics.fill(cx + op.x, cy + op.y, cx + op.x + op.w, cy + op.y + op.h, op.color)
            is Op.Round -> graphics.roundedRect(cx + op.x, cy + op.y, cx + op.x + op.w, cy + op.y + op.h, op.color, op.corners)
            is Op.Text -> if (op.scale == 1f) graphics.text(font, op.s, cx + op.x, cy + op.y, op.color) else {
                graphics.pose().pushMatrix(); graphics.pose().translate((cx + op.x).toFloat(), (cy + op.y).toFloat())
                graphics.pose().scale(op.scale, op.scale); graphics.text(font, op.s, 0, 0, op.color); graphics.pose().popMatrix()
            }
            is Op.Item -> if (!op.stack.isEmpty) { graphics.item(op.stack, cx + op.x, cy + op.y); graphics.itemDecorations(font, op.stack, cx + op.x, cy + op.y) }
        }
        graphics.disableScissor()
        if (!logged) { logged = true; if (ClickGUIModule.pvTiming) AdmMod.logger.info("pv $name: fetch+parse ${fetchMs}ms, first frame ${(System.nanoTime() - t0) / 1_000_000}ms") }
        super.extractRenderState(graphics, mouseX, mouseY, a)
        if (mouseX in cx until cx + cw && mouseY in cy until cy + ch) {
            val mx = mouseX - cx; val my = mouseY - cy
            for (op in ops) if (op is Op.Item && !op.stack.isEmpty && mx in op.x until op.x + 16 && my in op.y until op.y + 16) { graphics.setTooltipForNextFrame(font, op.stack, mouseX, mouseY); break }
        }
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        val pl = player; if (pl == null || event.button() != InputConstants.MOUSE_BUTTON_LEFT) return super.mouseClicked(event, doubleClick)
        val mx = event.x().toInt(); val my = event.y().toInt()
        PvChrome.tabAt(mx - winX, my - winY, winH)?.let { tab = it; scroll = 0; return true }
        if (my in winY + 5 until winY + 19) {
            for (p in pillList) if (mx in cx + p[1] until cx + p[1] + p[2]) { profile = p[0]; page = 0; scroll = 0; return true }
        }
        if (tab == Tab.INVENTORIES && mx in cx until cx + cw && my in cy until cy + ch) {
            PvLayout.subAt(mx - cx, my - cy, font::width)?.let { sub = it; page = 0; return true }
            val d = PvLayout.arrowAt(mx - cx, my - cy)
            if (d != 0) { val p = pl.profiles[profile]; page = (page + d).coerceIn(0, PvLayout.pages(sub, p.member, itemsFor(profile, p)) - 1); return true }
        }
        return super.mouseClicked(event, doubleClick)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontal: Double, vertical: Double): Boolean {
        scroll = (scroll - (vertical * 18).toInt()).coerceIn(0, maxScroll); return true
    }
    override fun removed() { for (it in items.values) { it.onReady = {}; it.onDecoded = { _, _ -> } } }
    override fun isPauseScreen() = false

    private companion object {
        val ALL = Corners(PvTheme.RADIUS)
        val LEFT = Corners(PvTheme.RADIUS, 0f, 0f, PvTheme.RADIUS)
        val RIGHT = Corners(0f, PvTheme.RADIUS, PvTheme.RADIUS, 0f)
        val UUID_FORMAT = Regex("(.{8})(.{4})(.{4})(.{4})(.{12})")
        const val GREY = 0xFFA0A0A0.toInt(); const val RED = 0xFFFF5555.toInt()
    }
}
