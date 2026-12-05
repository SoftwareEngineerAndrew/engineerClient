package com.engineerclient.terminals.roles

import com.adm.utils.skyblock.dungeon.DungeonClass

object MelodyStack {
    /** [strong]: from the link, Odin's socket or a percent line, so it holds for the section; a bare "melody" in chat doesn't. */
    data class Found(val terminal: Int, val strong: Boolean)

    fun pick(linked: Int?, strong: Int?, bare: Int?): Found? = when {
        linked != null -> Found(linked, true)
        strong != null -> Found(strong, true)
        bare != null -> Found(bare, false)
        else -> null
    }

    /** The link's terminal, else the first one the caller's role does that isn't done: doing them out of order is playing the role wrong. */
    fun melodyTerminal(linked: Int?, callerRole: SectionRole?, done: StackTracker.Done): Int? {
        if (linked != null) return linked
        val terminals = callerRole?.terminals ?: return null
        for (i in terminals.indices) if (!done.done(terminals[i])) return terminals[i]
        return null
    }

    fun stackFor(mine: SectionRole?, melody: Int?): String? {
        if (mine == null || melody == null) return null
        return mine.rules.firstOrNull { it.ifMelody == melody }?.stack
    }

    fun interface ClassOf { fun of(name: String): DungeonClass? }

    /** The melody terminal from the first teammate in [names] (not [self]) whose class gives a role here. */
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
