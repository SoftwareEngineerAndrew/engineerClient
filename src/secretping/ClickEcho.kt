package com.engineerclient.secretping

/**
 * Clicks whose first feedback is shown a tick later instead of a ping later. Each is shown once: by the server if it
 * is quicker, else here, and then the server's own is dropped. Clicks come from the game thread, sounds from the network's.
 */
class ClickEcho {
    enum class Kind { CHEST, LEVER, ESSENCE }

    class Click(val kind: Kind, val x: Int, val y: Int, val z: Int, val tick: Int) {
        internal var shown = false
        internal var answered = false
    }

    private val clicks = ArrayList<Click>()
    @Volatile private var any = false

    @Synchronized
    fun click(kind: Kind, x: Int, y: Int, z: Int, tick: Int) {
        if (clicks.any { it.x == x && it.y == y && it.z == z }) return
        clicks += Click(kind, x, y, z, tick)
        any = true
    }

    /** The next click to show now, or null. */
    @Synchronized
    fun due(tick: Int): Click? {
        if (!any) return null
        return clicks.firstOrNull { !it.shown && !it.answered && it.tick < tick }?.also { it.shown = true }
    }

    /** The next click that is over, or null; [unanswered] if it was shown and the server never agreed. */
    @Synchronized
    fun over(tick: Int): Click? {
        if (!any) return null
        return clicks.firstOrNull { tick - it.tick >= KEPT_TICKS }?.also(::drop)
    }

    fun unanswered(c: Click) = c.shown && !c.answered

    /** The server's sound of a [kind] click at a block: true if it was already played here. */
    @Synchronized
    fun heard(kind: Kind, x: Int, y: Int, z: Int): Boolean =
        any && answer(clicks.firstOrNull { it.kind == kind && it.x == x && it.y == y && it.z == z })

    /** The same for a sound that plays at you, not at the block. */
    @Synchronized
    fun heard(kind: Kind): Boolean = any && answer(clicks.firstOrNull { it.kind == kind })

    /** The server refused the last [kind] click; returned if it was shown, to take back. */
    @Synchronized
    fun refused(kind: Kind): Click? {
        val c = clicks.lastOrNull { it.kind == kind && !it.answered } ?: return null
        drop(c)
        return c.takeIf { it.shown }
    }

    @Synchronized
    fun clear() { clicks.clear(); any = false }

    private fun answer(c: Click?): Boolean {
        if (c == null) return false
        c.answered = true
        return c.shown
    }

    private fun drop(c: Click) { clicks.remove(c); any = clicks.isNotEmpty() }

    companion object {
        /** Past an essence skull's 19 ticks, so a second click on one isn't shown again. */
        const val KEPT_TICKS = 40
    }
}
