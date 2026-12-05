package com.devgineerclient.splits

import com.engineerclient.dungeon.F7Boss.STORM_CRUSHED
import com.engineerclient.dungeon.F7Boss.STORM_DEAD
import com.engineerclient.dungeon.F7Boss.STORM_LIGHTNING
import java.util.Locale

// Real time where lag matters (clear, terminals), server ticks where only the fight does (bosses).
// An unknown cell stays empty so the columns after it stay in line.
class Scorecard {

    // The Watcher moves at least 45 server ticks after his line (roughly 55-150, depending on the camp).
    var watcherHandle: Stamp? = null
        private set
    private var watcherMoved: Stamp? = null

    // Appears 3-6 s after the Watcher lets you go.
    private var portalOpen: Stamp? = null

    // Since the Oct 2026 boss update Maxor's wither goes 54 ticks after the kill, only 1-18 before
    // Storm speaks, so it is usually seen only after him.
    private val crystals = mutableListOf<Stamp>()
    private val maxorStuns = mutableListOf<Stamp>()
    private var maxorGone: Stamp? = null

    private var stormMoving: Stamp? = null
    private val crushes = mutableListOf<Stamp>()
    private val freed = mutableListOf<Stamp>()
    private var stormDead: Stamp? = null

    // The "Necron, forgive me." 50-54 ticks after "...." is the end of Goldor's death animation.
    private var allIn: Stamp? = null
    private var goldorHit: Stamp? = null
    private var goldorDead: Stamp? = null

    // Necron leaves mid 81-84 ticks in since the boss update.
    private var necronFree: Stamp? = null
    private var necronMid: Stamp? = null

    var onEvent: (String) -> Unit = {}

    fun reset() {
        watcherHandle = null; watcherMoved = null
        portalOpen = null; crystals.clear(); maxorStuns.clear(); maxorGone = null
        stormMoving = null; crushes.clear(); freed.clear(); stormDead = null
        allIn = null; goldorHit = null; goldorDead = null
        necronFree = null; necronMid = null
    }

    fun onChat(msg: String, at: Stamp) {
        when {
            msg == WATCHER_HANDLE && watcherHandle == null -> { watcherHandle = at; note("watcher dialog over") }
            CRYSTAL_ACTIVE.matches(msg) -> { crystals += at; note("crystal active ${crystals.size}") }
            msg in MAXOR_STUNNED && crystals.size >= 2 -> { maxorStuns += at; note("Maxor stunned ${maxorStuns.size}") }
            msg in STORM_LIGHTNING && stormMoving == null -> { stormMoving = at; note("Storm moving (lightning)") }
            msg in STORM_CRUSHED -> { crushes += at; note("Storm crushed ${crushes.size}") }
            msg in STORM_FREE && crushes.size > freed.size -> stormFree(at, "chat")
            msg == STORM_DEAD -> { stormDead = at; note("Storm dead") }
            msg == GOLDOR_DEAD -> { goldorDead = at; note("Goldor dead") }
        }
    }

    // At least 45 server ticks after the dialog ends.
    fun onWatcherMoved(at: Stamp, how: String) { if (watcherHandle != null && watcherMoved == null) { watcherMoved = at; note("watcher moved ($how)") } }

    val waitingForWatcher: Boolean get() = watcherHandle != null && watcherMoved == null

    fun onPortal(at: Stamp) { if (portalOpen == null) { portalOpen = at; note("portal open") } }

    fun onStormMoved(at: Stamp) { if (crushes.size > freed.size) stormFree(at, "Storm moved") }

    val stormPinned: Boolean get() = crushes.size > freed.size && stormDead == null

    fun onEveryoneInCore(at: Stamp, how: String) { if (allIn == null) { allIn = at; note("everyone in core ($how)") } }

    // The last one before Storm is Maxor dying.
    fun onMaxorGone(at: Stamp) { maxorGone = at; note("a wither went (Maxor dead?)") }

    fun onNecronOffMid(at: Stamp) { if (necronFree == null) { necronFree = at; note("Necron left mid") } }
    fun onNecronBackAtMid(at: Stamp) { if (necronFree != null && necronMid == null) { necronMid = at; note("Necron back at mid") } }

    val necronWatch: Boolean get() = necronMid == null
    val necronOff: Boolean get() = necronFree != null

    val waitingForCore: Boolean get() = allIn == null

    fun onGoldorHit(at: Stamp, how: String) {
        if (goldorHit != null || goldorDead != null) return
        goldorHit = at
        note("first hit on Goldor ($how)")
    }

    private fun stormFree(at: Stamp, how: String) {
        freed += at
        note("Storm free of crush ${freed.size} ($how)")
    }

    private fun note(what: String) {
        onEvent(what)
    }

    fun rows(splits: List<Split>, now: Stamp, bloodRooms: List<Long>, rushOver: Boolean,
             graded: (Split) -> List<String>? = { null }): List<String> {
        val out = mutableListOf<String>()
        for (s in splits) {
            graded(s)?.let { out += trimEmpty(it); continue }
            val end = s.stop ?: now
            val cells = mutableListOf<String>()
            when (s.label) {
                SplitTracker.OPEN -> {
                    cells += colour(s.label) + real(s.start, end)
                    for (t in bloodRooms) cells += "§c" + fmt(t * 50)
                    if (rushOver && bloodRooms.isNotEmpty()) cells += "§6" + fmt(bloodRooms.sum() * 50 / bloodRooms.size)
                }
                SplitTracker.PORTAL -> {
                    cells += colour(s.label) + real(s.start, end)
                    val open = portalOpen?.takeIf { it.realMs >= s.start.realMs }
                    cells += "§5" + real(s.start, open)
                    // Everyone is warped in on the same tick.
                    if (s.stop != null) cells += "§6" + real(open, s.stop)
                }
                else -> continue
            }
            out += trimEmpty(cells)
        }
        return out
    }

    // An empty cell is a colour code alone.
    private fun trimEmpty(cells: List<String>): String {
        val kept = cells.toMutableList()
        while (kept.size > 1 && kept.last().length <= 2) kept.removeAt(kept.lastIndex)
        return kept.joinToString("\t") { if (it.length <= 2) "" else it }
    }

    private fun colour(label: String) = label.take(2).replace('&', '§')

    private fun real(from: Stamp?, to: Stamp?) = if (from == null || to == null) "" else fmt(to.realMs - from.realMs)

    private fun fmt(ms: Long) = String.format(Locale.ROOT, "%.1f", ms.coerceAtLeast(0) / 1000.0)

    private companion object {
        const val WATCHER_HANDLE = "[BOSS] The Watcher: Let's see how you can handle this."
        val CRYSTAL_ACTIVE = Regex("""^\d+/\d+ Energy Crystals are now active!$""")
        val MAXOR_STUNNED = setOf("[BOSS] Maxor: THAT BEAM! IT HURTS! IT HURTS!!", "[BOSS] Maxor: YOU TRICKED ME!")
        // Said only sometimes; his moving covers the rest. "Slowing me down..." is a random taunt, not this.
        val STORM_FREE = setOf("⚠ Storm is enraged! ⚠")
        const val GOLDOR_DEAD = "[BOSS] Goldor: ...."
    }
}
