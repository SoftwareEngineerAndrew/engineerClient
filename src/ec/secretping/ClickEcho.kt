package com.engineerclient.secretping

// click feedback shown 1t later instead of 1 ping. each shown once: server if quicker, else here, then server's dropped.
// clicks from game thread, sounds from netty thread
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

    // server sound of click at block: true = already played here
    @Synchronized
    fun heard(kind: Kind, x: Int, y: Int, z: Int): Boolean =
        any && answer(clicks.firstOrNull { it.kind == kind && it.x == x && it.y == y && it.z == z })

    // same for sounds played at player, not block
    @Synchronized
    fun heard(kind: Kind): Boolean = any && answer(clicks.firstOrNull { it.kind == kind })

    // server refused last click; returned if shown (to revert)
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
        // > essence skull 19t -> 2nd click on one not reshown
        const val KEPT_TICKS = 40
    }
}
