package com.engineerclient.skyblock.pv

import com.adm.commands.floorLine
import com.adm.utils.capitalizeWords
import com.adm.utils.formatNumber
import com.adm.utils.toFixed
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack

sealed interface Op {
    class Text(val x: Int, val y: Int, val s: Component, val color: Int) : Op
    class Item(val x: Int, val y: Int, val stack: ItemStack) : Op
    class Rect(val x: Int, val y: Int, val w: Int, val h: Int, val color: Int) : Op
}

enum class Tab(val label: String) {
    OVERVIEW("Overview"), INVENTORIES("Inventory"), ACCESSORIES("Accessories"), PETS("Pets"),
    DUNGEONS("Dungeons"), SKILLS("Skills"), SLAYERS("Slayers"),
}

enum class Sub(val label: String, val w: Int) {
    INV("Inv", 24), ENDER("Ender", 34), BACKPACK("Backpack", 50), WARDROBE("Wardrobe", 52), VAULT("Vault", 32)
}

// Culls to [0, h) after shifting by scroll.
internal class Out(private val scroll: Int, private val h: Int) {
    val ops = ArrayList<Op>()
    var y = 0

    private fun shown(y: Int, size: Int) = y - scroll + size > 0 && y - scroll < h

    fun text(x: Int, y: Int, s: String, color: Int = PvLayout.WHITE) {
        if (shown(y, 9)) ops += Op.Text(x, y - scroll, Component.literal(s), color)
    }

    fun item(x: Int, y: Int, stack: ItemStack) { if (shown(y, 16)) ops += Op.Item(x, y - scroll, stack) }

    fun rect(x: Int, y: Int, w: Int, h: Int, color: Int) { if (shown(y, h)) ops += Op.Rect(x, y - scroll, w, h, color) }

    fun line(s: String, x: Int = 0, color: Int = PvLayout.WHITE) { text(x, y, s, color); y += PvLayout.LINE }

    fun slot(x: Int, y: Int, stack: ItemStack?, bg: Int = PvLayout.SLOT) {
        rect(x, y, 18, 18, bg)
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
    const val BUTTON = 0x20FFFFFF
    const val SELECTED = 0x6455AAFF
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
    ): List<Op> {
        val m = profile.member
        val o = Out(if (tab == Tab.INVENTORIES) 0 else scroll, h)
        when (tab) {
            Tab.OVERVIEW -> overview(o, profile, items, skills)
            Tab.INVENTORIES -> if (!m.inventoryApi) return listOf(Op.Text(0, 0, Component.literal("Inventory API off"), GREY))
                else PvInv.inventories(o, sub, page, m, items)
            Tab.ACCESSORIES -> PvInv.accessories(o, m, items, w)
            Tab.PETS -> PvInv.pets(o, m, w)
            Tab.DUNGEONS -> dungeons(o, m, w)
            Tab.SKILLS -> skills(o, m, skills)
            Tab.SLAYERS -> slayers(o, m)
        }
        return o.ops
    }

    fun subAt(x: Int, y: Int) = PvInv.subAt(x, y)
    fun arrowAt(x: Int, y: Int) = PvInv.arrowAt(x, y)
    fun pages(sub: Sub, m: PvMember, items: PvItems) = PvInv.pages(sub, m, items)

    private fun overview(o: Out, p: PvProfile, items: PvItems, skills: Map<String, IntArray>?) {
        val m = p.member
        val mode = when (p.gameMode) { "ironman" -> " §7(Ironman)"; "island" -> " §7(Stranded)"; "bingo" -> " §7(Bingo)"; else -> "" }
        o.line("§7Profile: §f${p.cuteName}$mode")
        o.line("§7SkyBlock Level: §b${m.sbXp / 100}")
        o.line("§7Purse: §6${formatNumber(m.purse.toString())}")
        o.line("§7Bank: " + (p.bank?.let { "§6" + formatNumber(it.toString()) } ?: "§8API off"))
        o.line("§7Fairy Souls: §d${m.fairySouls}")
        o.line("§7Skill Average: " + when {
            skills == null -> "§8Loading..."
            skills.isEmpty() -> "§8Unknown"
            else -> "§a" + averaged.map { level(m, it, skills)?.level ?: 0 }.average().toFixed()
        })
        o.line("§7Catacombs: §c${m.dungeons.dungeonTypes.catacombs.level.toFixed()}")
        o.line("§7Magical Power: " + PvInv.mp(m, items))
    }

    private fun level(m: PvMember, skill: String, tables: Map<String, IntArray>): Level? {
        val table = tables[skill] ?: return null
        val cap = when (skill) { "farming" -> m.farmingCap; "taming" -> m.tamingCap; else -> table.size }
        return Levels.fromCumulative(m.skillXp["SKILL_" + skill.uppercase()] ?: 0.0, table, cap)
    }

    private fun skills(o: Out, m: PvMember, tables: Map<String, IntArray>?) {
        if (tables == null) return o.line("Loading...", color = GREY)
        if (tables.isEmpty()) return o.line("Couldn't load skill data", color = RED)
        for (s in skillOrder) {
            val l = level(m, s, tables) ?: continue
            val xp = m.skillXp["SKILL_" + s.uppercase()] ?: 0.0
            val tail = if (l.maxed) "§6MAX" else "§7${(l.progress * 100).toFixed(1)}%"
            o.text(0, o.y, "§a${s.capitalizeWords()} §f${l.level} $tail")
            o.text(130, o.y, "§7${formatNumber(xp.toString())} XP")
            o.rect(0, o.y + 10, 120, 2, 0x30FFFFFF)
            o.rect(0, o.y + 10, if (l.maxed) 120 else (120 * l.progress).toInt(), 2, if (l.maxed) 0xFFFFAA00.toInt() else 0xFF55FF55.toInt())
            o.y += 16
        }
    }

    private fun slayers(o: Out, m: PvMember) {
        for ((boss, name) in bossNames) {
            val s = m.slayers[boss] ?: continue
            val l = Levels.slayer(s.xp, boss)
            o.line("$name §fLvl ${l.level}", color = bossColors.getValue(boss))
            o.line("§7XP: §f${formatNumber(s.xp.toString())}", 6)
            val kills = s.kills.withIndex().filter { it.value > 0 }.joinToString(" §8| ") { "§7T${it.index + 1} §f${it.value}" }
            o.line(kills.ifEmpty { "§8No kills" }, 6)
            o.y += 3
        }
    }

    private fun dungeons(o: Out, m: PvMember, w: Int) {
        val d = m.dungeons
        val cata = d.dungeonTypes.catacombs
        o.line("§7Catacombs: §e${cata.level.toFixed()} §8(§b${formatNumber(cata.experience.toString())} XP§8)")
        o.line("§7Secrets: §e${formatNumber(d.secrets.toString())} §8(§b${d.avrSecrets.toFixed(1)}§8 per run)")
        o.line("§7Watcher kills: §c${formatNumber(cata.watcherKillCount.toString())}")
        o.line("§7Class Average: §a${d.classAverage.toFixed(1)}")
        for (c in d.classLevels) {
            o.line("${c.dungeonClass.name.lowercase().capitalizeWords()} ${c.level.toFixed()}", 6, c.dungeonClass.color.rgba)
        }
        o.y += 4
        val col = maxOf(110, w / 2)
        o.text(0, o.y, "§6Normal")
        o.text(col, o.y, "§cMaster")
        o.y += LINE
        for (f in 1..7) {
            o.text(0, o.y, floorLine(d.dungeonTypes.catacombs, f, "§eF"))
            o.text(col, o.y, floorLine(d.dungeonTypes.mastermode, f, "§cM"))
            o.y += LINE
        }
    }
}
