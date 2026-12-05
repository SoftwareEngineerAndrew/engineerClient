package com.engineerclient.terminals.roles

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
    fun melodyTerminal(linked: Int?, callerRole: SectionRole?, done: (Int) -> Boolean): Int? =
        linked ?: callerRole?.terminals?.firstOrNull { !done(it) }

    fun stackFor(mine: SectionRole?, melody: Int?): String? {
        if (mine == null || melody == null) return null
        return mine.rules.firstOrNull { it.ifMelody == melody }?.stack
    }

    // A lever can't be told done from here, so only a terminal ends it early.
    fun stillUp(stack: String, done: (Int) -> Boolean): Boolean {
        val n = stack.toIntOrNull() ?: return true
        return !done(n)
    }
}
