package com.devgineerclient.splits

import com.engineerclient.dungeon.F7Boss.STORM_CRUSHED
import com.engineerclient.dungeon.F7Boss.STORM_DEAD
import com.engineerclient.dungeon.F7Boss.STORM_LIGHTNING
import java.util.Locale

// whole run as table: row = split total then sub splits (each = time since previous; first since split start). Clock: real
// where lag matters (clear, terms), server ticks for boss fights. s to 1dp, no "s". Row = tab-separated cells for HUD; unknown
// cell empty to keep columns aligned. Draws blood rush + portal rows; boss rows = module's graded steps (moments here only cue it).
class Scorecard {

    // Watcher moves >=45 server ticks after "Let's see how you can handle this." (~55-150, camp-dependent)
    var watcherHandle: Stamp? = null
        private set
    private var watcherMoved: Stamp? = null

    // blood-room nether portal: 3-6 s after Watcher releases
    private var portalOpen: Stamp? = null

    // crystals: "Energy Crystals are now active!" x2/round. Since Oct 2026 boss update Maxor's wither removed 54t after kill,
    // 1-18t before Storm speaks (62 after kill) -> usually seen after Storm's line
    private val crystals = mutableListOf<Stamp>()
    private val maxorStuns = mutableListOf<Stamp>()
    private var maxorGone: Stamp? = null

    private var stormMoving: Stamp? = null
    private val crushes = mutableListOf<Stamp>()
    private val freed = mutableListOf<Stamp>()
    private var stormDead: Stamp? = null

    // Goldor dead = "...."; "Necron, forgive me." 50-54t later (post-update) = end of death anim
    private var allIn: Stamp? = null
    private var goldorHit: Stamp? = null
    private var goldorDead: Stamp? = null

    // Necron off mid after opening anim (81-84t in, post-update); necronMid = first back after first DPS knocks him off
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

    // >=45 server ticks after dialog ends
    fun onWatcherMoved(at: Stamp, how: String) { if (watcherHandle != null && watcherMoved == null) { watcherMoved = at; note("watcher moved ($how)") } }

    val waitingForWatcher: Boolean get() = watcherHandle != null && watcherMoved == null

    fun onPortal(at: Stamp) { if (portalOpen == null) { portalOpen = at; note("portal open") } }

    fun onStormMoved(at: Stamp) { if (crushes.size > freed.size) stormFree(at, "Storm moved") }

    val stormPinned: Boolean get() = crushes.size > freed.size && stormDead == null

    fun onEveryoneInCore(at: Stamp, how: String) { if (allIn == null) { allIn = at; note("everyone in core ($how)") } }

    // any wither removed during Maxor; last before Storm = Maxor dying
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

    // bloodRooms: each finished blood-rush room total (ticks); rushOver: blood door open. graded: boss split cells or null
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
                    // portal open -> boss: everyone warped same tick
                    if (s.stop != null) cells += "§6" + real(open, s.stop)
                }
                else -> continue
            }
            out += trimEmpty(cells)
        }
        return out
    }

    // empty cell = colour code only; trailing empties dropped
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
        // Storm freed w/o dying; only sometimes said, his moving covers rest. "Slowing me down..." = random taunt, not this
        val STORM_FREE = setOf("⚠ Storm is enraged! ⚠")
        const val GOLDOR_DEAD = "[BOSS] Goldor: ...."
    }
}
