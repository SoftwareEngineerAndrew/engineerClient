package com.engineerclient.skyblock.pv

import com.adm.utils.formatNumber
import com.adm.utils.toFixed

object PvChat {
    val commands = setOf("bank", "classaverage", "dojo", "dungeon", "essence", "faction", "kuudra", "nucleus", "pet", "sblvl", "secrets", "skillaverage", "skills")

    private val kuudraTiers = listOf("none" to "Basic", "hot" to "Hot", "burning" to "Burning", "fiery" to "Fiery", "infernal" to "Infernal")
    private val nucleusCrystals = listOf("jade", "amber", "amethyst", "sapphire", "topaz")

    fun text(command: String, name: String, p: PvProfile, tables: Map<String, IntArray>): String {
        val m = p.member
        val head = "§b$name§7 (${p.cuteName})"
        return when (command) {
            "sblvl" -> "$head SkyBlock level: §b${m.sbXp / 100} §8(${m.sbXp % 100}/100 xp)"
            "skillaverage" -> if (tables.isEmpty()) "§cCouldn't load skill data" else "$head skill average: §a${Skills.average(m, tables).toFixed()}"
            "skills" -> if (tables.isEmpty()) "§cCouldn't load skill data" else "$head skills:\n" + Skills.order.mapNotNull { s ->
                Skills.level(m, s, tables)?.let { l -> "§a${title(s)} §f${l.level}" + if (l.maxed) " §6MAX" else " §7${(l.progress * 100).toFixed(1)}%" }
            }.joinToString("§8, ")
            "classaverage" -> "$head class average: §a${m.dungeons.classAverage.toFixed()}\n" + classes(m)
            "dungeon" -> {
                val d = m.dungeons
                "$head Catacombs: §c${d.dungeonTypes.catacombs.level.toFixed()} §8| §7Class average: §a${d.classAverage.toFixed()}\n" + classes(m) +
                    "\n§7Runs: §e${d.totalRuns} §8| §7Secrets: §e${formatNumber(d.secrets.toString())}"
            }
            "secrets" -> m.dungeons.let { "$head secrets: §e${formatNumber(it.secrets.toString())} §8(§b${it.avrSecrets.toFixed(1)}§7 a run over ${it.totalRuns}§8)" }
            "pet" -> m.pets.firstOrNull { it.active }?.let { pet ->
                "$head active pet: §6[Lvl ${Levels.pet(pet.exp, pet.tier, pet.type).level}] ${title(pet.tier)} ${title(pet.type)}" +
                    (pet.held?.let { " §8holding §7${title(it.removePrefix("PET_ITEM_"))}" } ?: "")
            } ?: "$head has no active pet"
            "bank" -> "$head bank: " + (p.bank?.let { "§6" + formatNumber(it.toString()) } ?: "§8API off") + " §8| §7Purse: §6${formatNumber(m.purse.toString())}"
            "essence" -> "$head essence:\n" + m.misc.essence.entries.sortedByDescending { it.value }
                .joinToString("§8, ") { (type, n) -> "§d${title(type)} §f${formatNumber(n.toString())}" }
            "kuudra" -> {
                val k = m.misc.kuudra
                "$head Kuudra runs: §c${k.values.sum()}\n" + kuudraTiers.joinToString("§8, ") { (id, label) -> "§6$label §f${k[id] ?: 0}" }
            }
            "faction" -> m.misc.faction?.let { f ->
                "$head faction: §5${title(f)}\n" + m.misc.reputation.entries.sortedByDescending { it.key == f }.joinToString("§8, ") { (side, rep) -> "§7${title(side)} reputation §f$rep" }
            } ?: "$head hasn't picked a faction"
            "dojo" -> {
                val d = m.misc.dojo
                "$head dojo points: §a${d.values.sum()}\n" + d.entries.sortedByDescending { it.value }.joinToString("§8, ") { (test, pts) -> "§7${title(test)} §f$pts" }
            }
            // a run places each of the five crystals once, so the least placed one counts finished runs
            "nucleus" -> "$head nucleus runs: §d${nucleusCrystals.minOf { m.misc.crystalsPlaced[it] ?: 0 }}"
            else -> throw IllegalArgumentException(command)
        }
    }

    private fun classes(m: PvMember) =
        m.dungeons.classLevels.joinToString("§8, ") { "§7${title(it.dungeonClass.name)} §f${it.level.toFixed(1)}" }

    private fun title(s: String) = s.lowercase().split('_').joinToString(" ") { it.replaceFirstChar(Char::titlecase) }
}
