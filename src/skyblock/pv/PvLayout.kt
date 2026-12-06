package com.engineerclient.skyblock.pv

import com.adm.commands.floorLine
import com.adm.utils.capitalizeWords
import com.adm.utils.formatNumber
import com.adm.utils.render.Corners
import com.adm.utils.toFixed
import net.minecraft.network.chat.Component
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import kotlin.math.ceil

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

// Culls to [0, h) after shifting by scroll.
internal class Out(private val scroll: Int, private val h: Int, private val accent: Int, private val font: (String) -> Int = { it.length * 6 }) {
    val ops = ArrayList<Op>()
    var y = 0

    fun width(s: String) = font(s)

    private fun shown(y: Int, size: Int) = y - scroll + size > 0 && y - scroll < h

    fun text(x: Int, y: Int, s: String, color: Int = PvLayout.WHITE, scale: Float = 1f) {
        if (shown(y, ceil(9 * scale).toInt())) ops += Op.Text(x, y - scroll, Component.literal(s), color, scale)
    }

    fun round(x: Int, y: Int, w: Int, h: Int, color: Int, corners: Corners = PvTheme.CORNERS) {
        if (shown(y, h)) ops += Op.Round(x, y - scroll, w, h, color, corners)
    }

    fun card(x: Int, y: Int, w: Int, h: Int) = round(x, y, w, h, PvTheme.surface)

    fun bar(x: Int, y: Int, w: Int, progress: Double, color: Int = accent) {
        round(x, y, w, 3, PvTheme.TRACK, PvTheme.BAR_CORNERS)
        round(x, y, (w * progress.coerceIn(0.0, 1.0)).toInt(), 3, color, PvTheme.BAR_CORNERS)
    }

    fun pill(x: Int, y: Int, label: String, on: Boolean): Int {
        val w = font(label) + 10
        round(x, y, w, 13, if (on) (accent and 0x00FFFFFF) or (0x55 shl 24) else PvTheme.surface)
        text(x + 5, y + 3, label)
        return w
    }

    fun fitText(x: Int, y: Int, s: String, maxW: Int, color: Int = PvLayout.WHITE, scale: Float = 1f) {
        var t = s
        while (t.isNotEmpty() && font(t) * scale > maxW) t = t.dropLast(1)
        text(x, y, t, color, scale)
    }

    fun item(x: Int, y: Int, stack: ItemStack) { if (shown(y, 16)) ops += Op.Item(x, y - scroll, stack) }

    fun rect(x: Int, y: Int, w: Int, h: Int, color: Int) { if (shown(y, h)) ops += Op.Rect(x, y - scroll, w, h, color) }

    fun line(s: String, x: Int = 0, color: Int = PvLayout.WHITE) { text(x, y, s, color); y += PvLayout.LINE }

    fun slot(x: Int, y: Int, stack: ItemStack?, bg: Int = PvLayout.SLOT) {
        round(x, y, 18, 18, if (bg == PvLayout.SLOT) 0xFF202020.toInt() else bg, PvTheme.SLOT_CORNERS)
        if (stack != null) item(x + 1, y + 1, stack)
    }

    fun grid(x: Int, y: Int, items: List<ItemStack>, cols: Int) =
        items.forEachIndexed { i, s -> slot(x + i % cols * 18, y + i / cols * 18, s) }

    fun state(s: ItemsState, off: String) = when (s) {
        ItemsState.Loading -> line("Loading...", color = PvLayout.GREY)
        ItemsState.Off -> line(off, color = PvLayout.GREY)
        is ItemsState.Failed -> line(s.msg, color = PvLayout.RED)
        is ItemsState.Ready -> Unit
    }
}

object PvLayout {
    const val WHITE = -1
    const val GREY = 0xFFAAAAAA.toInt()
    const val RED = 0xFFFF5555.toInt()
    const val SLOT = 0x30FFFFFF
    const val ACTIVE = 0x90FFAA00.toInt()
    const val LINE = 11

    val bossNames = linkedMapOf(
        "zombie" to "Revenant Horror", "spider" to "Tarantula Broodfather", "wolf" to "Sven Packmaster",
        "enderman" to "Voidgloom Seraph", "blaze" to "Inferno Demonlord", "vampire" to "Riftstalker Bloodfiend",
    )
    private val bossColors = mapOf(
        "zombie" to 0xFF55AA55.toInt(), "spider" to 0xFFAA5555.toInt(), "wolf" to 0xFFDDDDDD.toInt(),
        "enderman" to 0xFFAA55FF.toInt(), "blaze" to 0xFFFFAA00.toInt(), "vampire" to 0xFFFF5555.toInt(),
    )
    val averaged = listOf("farming", "mining", "combat", "foraging", "fishing", "enchanting", "alchemy", "taming", "carpentry")
    private val skillOrder = averaged + listOf("runecrafting", "social", "hunting")

    fun build(
        tab: Tab, sub: Sub, page: Int, profile: PvProfile, items: PvItems,
        skills: Map<String, IntArray>?, scroll: Int, w: Int, h: Int,
        accent: Int, font: (String) -> Int = { it.length * 6 },
    ): List<Op> {
        val m = profile.member
        val o = Out(if (tab == Tab.INVENTORIES) 0 else scroll, h, accent, font)
        when (tab) {
            Tab.OVERVIEW -> overview(o, profile, items, skills, w)
            Tab.INVENTORIES -> if (!m.inventoryApi) return listOf(Op.Text(0, 0, Component.literal("Inventory API off"), GREY))
                else PvInv.inventories(o, sub, page, m, items)
            Tab.ACCESSORIES -> PvInv.accessories(o, m, items, w)
            Tab.PETS -> PvInv.pets(o, m, w)
            Tab.DUNGEONS -> dungeons(o, m, w)
            Tab.SKILLS -> skills(o, m, skills, w)
            Tab.SLAYERS -> slayers(o, m, w)
        }
        return o.ops
    }

    fun subAt(x: Int, y: Int, font: (String) -> Int) = PvInv.subAt(x, y, font)
    fun arrowAt(x: Int, y: Int) = PvInv.arrowAt(x, y)
    fun pages(sub: Sub, m: PvMember, items: PvItems) = PvInv.pages(sub, m, items)

    private class Card(val label: String, val value: String, val bar: Double? = null)

    private fun overview(o: Out, p: PvProfile, items: PvItems, skills: Map<String, IntArray>?, w: Int) {
        val m = p.member
        val cata = m.dungeons.dungeonTypes.catacombs.level.toDouble()
        val avg = skills?.takeIf { it.isNotEmpty() }?.let { t -> averaged.map { level(m, it, t)?.level ?: 0 }.average() }
        val cards = listOf(
            Card("Catacombs", "§c${cata.toFixed()}", if (cata >= 50) 1.0 else cata - cata.toInt()),
            Card("Class Average", "§a${m.dungeons.classAverage.toFixed(1)}"),
            Card("Magical Power", PvInv.mp(m, items)),
            Card("Secrets", "§e${formatNumber(m.dungeons.secrets.toString())}"),
            Card("Skill Average", when {
                skills == null -> "§8Loading..."
                skills.isEmpty() -> "§8Unknown"
                else -> "§a" + avg!!.toFixed()
            }, avg?.let { it / 60 }),
            Card("SkyBlock Level", "§b${m.sbXp / 100}"),
            Card("Purse", "§6${formatNumber(m.purse.toString())}"),
            Card("Bank", p.bank?.let { "§6" + formatNumber(it.toString()) } ?: "§8API off"),
            Card("Fairy Souls", "§d${m.fairySouls}"),
        )
        val cols = if (w < 180) 2 else 3
        val gap = 4
        val cw = (w - gap * (cols - 1)) / cols
        var y = 0
        for (row in cards.chunked(cols)) {
            val h = if (row.any { it.bar != null }) 34 else 30
            for ((i, c) in row.withIndex()) {
                val x = i * (cw + gap)
                o.card(x, y, cw, h)
                o.text(x + 6, y + 5, c.label, PvTheme.LABEL, 0.75f)
                o.fitText(x + 6, y + 14, c.value, cw - 12, scale = 1.25f)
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
        o.card(0, 0, w, rows.size * 16 + 8)
        var y = 6
        for ((s, l) in rows) {
            val xp = "§7${formatNumber((m.skillXp["SKILL_" + s.uppercase()] ?: 0.0).toString())} XP"
            val tail = if (l.maxed) "§6MAX" else "§7${(l.progress * 100).toFixed(1)}%"
            val xpW = o.width(xp)
            val room = w - 12 - xpW - 4
            val showXp = room >= 60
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
            val s = m.slayers[boss] ?: continue
            val l = Levels.slayer(s.xp, boss)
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
        val d = m.dungeons
        val cata = d.dungeonTypes.catacombs
        val top = listOf(
            "§7Catacombs: §e${cata.level.toFixed()} §8(§b${formatNumber(cata.experience.toString())} XP§8)" to PvLayout.WHITE,
            "§7Secrets: §e${formatNumber(d.secrets.toString())} §8(§b${d.avrSecrets.toFixed(1)}§8 per run)" to PvLayout.WHITE,
            "§7Watcher kills: §c${formatNumber(cata.watcherKillCount.toString())}" to PvLayout.WHITE,
            "§7Class Average: §a${d.classAverage.toFixed(1)}" to PvLayout.WHITE,
        ) + d.classLevels.map { "${it.dungeonClass.name.lowercase().capitalizeWords()} ${it.level.toFixed()}" to it.dungeonClass.color.rgba }
        o.card(0, 0, w, 12 + top.size * LINE)
        top.forEachIndexed { i, (t, c) -> o.fitText(6, 6 + i * LINE, t, w - 12, c) }
        val y = 12 + top.size * LINE + 4
        val cat = d.dungeonTypes.catacombs
        val master = d.dungeonTypes.mastermode
        if (w < 220) {
            val fw = w - 12
            o.card(0, y, w, 12 + 16 * LINE + 4)
            o.text(6, y + 6, "§6Normal")
            for (f in 1..7) o.fitText(6, y + 6 + f * LINE, floorLine(cat, f, "§eF"), fw)
            val my = y + 6 + 8 * LINE + 4
            o.text(6, my, "§cMaster")
            for (f in 1..7) o.fitText(6, my + f * LINE, floorLine(master, f, "§cM"), fw)
            o.y = y + 12 + 16 * LINE + 4
            return
        }
        val col = 6 + (w - 12) / 2
        val fw = (w - 12) / 2 - 4
        o.card(0, y, w, 12 + 8 * LINE)
        o.text(6, y + 6, "§6Normal")
        o.text(col, y + 6, "§cMaster")
        for (f in 1..7) {
            o.fitText(6, y + 6 + f * LINE, floorLine(cat, f, "§eF"), fw)
            o.fitText(col, y + 6 + f * LINE, floorLine(master, f, "§cM"), fw)
        }
        o.y = y + 12 + 8 * LINE
    }
}
