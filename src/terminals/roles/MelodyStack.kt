package com.engineerclient.terminals.roles

import com.adm.utils.skyblock.dungeon.DungeonClass

object MelodyStack {
    // strong = from link, Odin socket or percent line (holds for section); bare "melody" in chat isn't
    data class Found(val terminal: Int, val strong: Boolean)

    fun pick(linked: Int?, strong: Int?, bare: Int?): Found? = when {
        linked != null -> Found(linked, true)
        strong != null -> Found(strong, true)
        bare != null -> Found(bare, false)
        else -> null
    }

    // link's terminal, else caller role's next undone one
    fun melodyTerminal(linked: Int?, callerRole: SectionRole?, done: StackTracker.Done): Int? = linked ?: callerRole?.next(done)

    fun stackFor(mine: SectionRole?, melody: Int?): String? {
        if (mine == null || melody == null) return null
        return mine.rules.firstOrNull { it.ifMelody == melody }?.stack
    }

    fun interface ClassOf { fun of(name: String): DungeonClass? }

    fun byRole(names: Iterable<String>, self: String, classOf: ClassOf, set: RoleSet, sec: Int, done: StackTracker.Done): Int? {
        for (name in names) {
            if (name.equals(self, true)) continue
            val clazz = classOf.of(name) ?: continue
            melodyTerminal(null, set.role(clazz, sec), done)?.let { return it }
        }
        return null
    }

    fun numberOf(label: String): Int? = if (label.length == 2 && label[0] == 'T') label[1].digitToIntOrNull() else null
}
