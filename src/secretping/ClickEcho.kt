package com.engineerclient.secretping

// Each click is shown once: by the server if it's quicker, else here, and then the server's own is dropped.
// Clicks come from the game thread, sounds from the network's.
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

    @Synchronized
    fun due(tick: Int): Click? {
        if (!any) return null
        return clicks.firstOrNull { !it.shown && !it.answered && it.tick < tick }?.also { it.shown = true }
    }

    @Synchronized
    fun over(tick: Int): Click? {
        if (!any) return null
        return clicks.firstOrNull { tick - it.tick >= KEPT_TICKS }?.also(::drop)
    }

    fun unanswered(c: Click) = c.shown && !c.answered

    @Synchronized
    fun heard(kind: Kind, x: Int, y: Int, z: Int): Boolean =
        any && answer(clicks.firstOrNull { it.kind == kind && it.x == x && it.y == y && it.z == z })

    @Synchronized
    fun heard(kind: Kind): Boolean = any && answer(clicks.firstOrNull { it.kind == kind })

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
