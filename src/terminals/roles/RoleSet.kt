package com.engineerclient.terminals.roles

import com.adm.utils.skyblock.dungeon.DungeonClass

data class Rule(val stack: String, val ifMelody: Int)

data class SectionRole(val terminals: List<Int>, val tasks: String, val rules: List<Rule>) {
    // role's terminals in its order; out of order = role played wrong
    fun next(done: StackTracker.Done): Int? {
        for (i in terminals.indices) if (!done.done(terminals[i])) return terminals[i]
        return null
    }
}

class RoleSet(val name: String, val roles: Map<DungeonClass, List<SectionRole>>) {
    fun role(c: DungeonClass, section: Int): SectionRole? = roles[c]?.getOrNull(section - 1)

    override fun toString() = name
}

// One entry per role set: every role set menu lists these.
enum class StackSet(private val label: String, text: String) {
    PF(
        "pf",
        """
        Arch: 43 / 4 rl / 4 bl / 2 (no stack responsibilities)
        Tank: 21 / ll ee3 / 1 (stack bl if 4 is melody) / 1
        Bers: i4 / 53 (stack rl if 4 is melody) / 3 dev / 3 bl
        Heal: ss / 1 (stack 3 if 5 is melody, stack rl if 4 is melody) / 2 dev / 4 bl
        Mage: bl ee2 / 2 / core / recore
        """,
    );

    val set = RoleSets.parse(label, text)
    override fun toString() = label
}

enum class StackClass(val clazz: DungeonClass?) {
    Auto(null), Arch(DungeonClass.ARCHER), Tank(DungeonClass.TANK), Bers(DungeonClass.BERSERK), Heal(DungeonClass.HEALER), Mage(DungeonClass.MAGE)
}

object RoleSets {
    private val CLASSES = mapOf(
        "arch" to DungeonClass.ARCHER, "archer" to DungeonClass.ARCHER,
        "tank" to DungeonClass.TANK,
        "bers" to DungeonClass.BERSERK, "berserk" to DungeonClass.BERSERK, "berserker" to DungeonClass.BERSERK,
        "heal" to DungeonClass.HEALER, "healer" to DungeonClass.HEALER,
        "mage" to DungeonClass.MAGE,
    )
    private val NOTE = Regex("""\(([^)]*)\)""")
    private val RULE = Regex("""(?i)stack\s+(\S+)\s+if\s+(\d)\s+is\s+melody""")

    val PF get() = StackSet.PF.set
    val all get() = StackSet.entries.map { it.set }

    private fun terminalsIn(section: Int) = if (section == 2) 5 else 4

    fun parse(name: String, text: String): RoleSet {
        val roles = LinkedHashMap<DungeonClass, List<SectionRole>>()
        for (line in text.lines()) {
            val colon = line.indexOf(':')
            if (colon < 0) continue
            val clazz = CLASSES[line.substring(0, colon).trim().lowercase()] ?: continue
            roles[clazz] = line.substring(colon + 1).split('/').mapIndexed { i, part -> section(i + 1, part) }
        }
        return RoleSet(name, roles)
    }

    private fun section(n: Int, part: String): SectionRole {
        val max = terminalsIn(n)
        val rules = NOTE.findAll(part).flatMap { RULE.findAll(it.groupValues[1]) }
            .map { Rule(it.groupValues[1], it.groupValues[2].toInt()) }
            .filter { it.ifMelody in 1..max }.toList()
        val tasks = NOTE.replace(part, "").trim().replace(Regex("""\s+"""), " ")
        val terminals = tasks.split(' ').filter { t -> t.isNotEmpty() && t.all(Char::isDigit) }
            .flatMap { t -> t.map { it.digitToInt() } }.filter { it in 1..max }
        return SectionRole(terminals, tasks, rules)
    }
}
