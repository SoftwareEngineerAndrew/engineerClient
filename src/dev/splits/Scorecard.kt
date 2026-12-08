package com.devgineerclient.splits

import com.engineerclient.dungeon.F7Boss.CORE_OPEN
import com.engineerclient.dungeon.F7Boss.GATE
import com.engineerclient.dungeon.F7Boss.GOLDOR_DEAD
import com.engineerclient.dungeon.F7Boss.GOLDOR_START
import com.engineerclient.dungeon.F7Boss.MAXOR_START
import com.engineerclient.dungeon.F7Boss.NECRON_START
import com.engineerclient.dungeon.F7Boss.RUN_END
import com.engineerclient.dungeon.F7Boss.STORM_CRUSHED
import com.engineerclient.dungeon.F7Boss.STORM_DEAD
import com.engineerclient.dungeon.F7Boss.STORM_ENRAGED
import com.engineerclient.dungeon.F7Boss.STORM_LIGHTNING
import com.engineerclient.dungeon.F7Boss.STORM_START
import com.engineerclient.splits.Split
import com.engineerclient.splits.SplitTracker
import com.engineerclient.splits.Stamp
import java.util.Locale

class Scorecard {
    var watcherHandle: Stamp? = null; private set; private var watcherMoved: Stamp? = null; private var portalOpen: Stamp? = null
    private val crystals = mutableListOf<Stamp>(); private val maxorStuns = mutableListOf<Stamp>(); private var maxorGone: Stamp? = null
    private var stormMoving: Stamp? = null; private val crushes = mutableListOf<Stamp>(); private val freed = mutableListOf<Stamp>()
    private var stormDead: Stamp? = null; private var allIn: Stamp? = null; private var goldorHit: Stamp? = null
    private var goldorDead: Stamp? = null; private var necronFree: Stamp? = null; private var necronMid: Stamp? = null
    var onEvent: (String) -> Unit = {}

    fun reset() {
        watcherHandle = null; watcherMoved = null; portalOpen = null; crystals.clear(); maxorStuns.clear(); maxorGone = null
        stormMoving = null; crushes.clear(); freed.clear(); stormDead = null; allIn = null; goldorHit = null; goldorDead = null; necronFree = null; necronMid = null
    }

    fun onChat(msg: String, at: Stamp) {
        when {
            msg == "[BOSS] The Watcher: Let's see how you can handle this." && watcherHandle == null -> { watcherHandle = at; onEvent("watcher dialog over") }
            CRYSTAL_ACTIVE.matches(msg) -> { crystals += at; onEvent("crystal active ${crystals.size}") }
            msg in MAXOR_STUNNED && crystals.size >= 2 -> { maxorStuns += at; onEvent("Maxor stunned ${maxorStuns.size}") }
            msg in STORM_LIGHTNING && stormMoving == null -> { stormMoving = at; onEvent("Storm moving (lightning)") }
            msg in STORM_CRUSHED -> { crushes += at; onEvent("Storm crushed ${crushes.size}") }
            msg == "⚠ Storm is enraged! ⚠" && crushes.size > freed.size -> { freed += at; onEvent("Storm free of crush ${freed.size} (chat)") }
            msg == STORM_DEAD -> { stormDead = at; onEvent("Storm dead") }
            msg == "[BOSS] Goldor: ...." -> { goldorDead = at; onEvent("Goldor dead") }
        }
    }

    fun onWatcherMoved(at: Stamp, how: String) { if (watcherHandle != null && watcherMoved == null) { watcherMoved = at; onEvent("watcher moved ($how)") } }
    val waitingForWatcher get() = watcherHandle != null && watcherMoved == null
    fun onPortal(at: Stamp) { if (portalOpen == null) { portalOpen = at; onEvent("portal open") } }
    fun onStormMoved(at: Stamp) { if (crushes.size > freed.size) { freed += at; onEvent("Storm free of crush ${freed.size} (Storm moved)") } }
    val stormPinned get() = crushes.size > freed.size && stormDead == null
    fun onEveryoneInCore(at: Stamp, how: String) { if (allIn == null) { allIn = at; onEvent("everyone in core ($how)") } }
    fun onMaxorGone(at: Stamp) { maxorGone = at; onEvent("a wither went (Maxor dead?)") }
    fun onNecronOffMid(at: Stamp) { if (necronFree == null) { necronFree = at; onEvent("Necron left mid") } }
    fun onNecronBackAtMid(at: Stamp) { if (necronFree != null && necronMid == null) { necronMid = at; onEvent("Necron back at mid") } }
    val necronWatch get() = necronMid == null; val necronOff get() = necronFree != null; val waitingForCore get() = allIn == null
    fun onGoldorHit(at: Stamp, how: String) { if (goldorHit == null && goldorDead == null) { goldorHit = at; onEvent("first hit on Goldor ($how)") } }

    fun rows(splits: List<Split>, now: Stamp, bloodRooms: List<Long>, rushOver: Boolean, graded: (Split) -> List<String>? = { null }): List<String> {
        val out = ArrayList<String>(splits.size)
        for (s in splits) {
            graded(s)?.let { out += trimEmpty(it); continue }
            val end = s.stop ?: now; val cells = ArrayList<String>()
            when (s.label) {
                SplitTracker.OPEN -> {
                    cells += s.label.take(2).replace('&', '§') + real(s.start, end)
                    for (t in bloodRooms) cells += "§c${fmt(t * 50)}"
                    if (rushOver && bloodRooms.isNotEmpty()) cells += "§6${fmt(bloodRooms.sum() * 50 / bloodRooms.size)}"
                }
                SplitTracker.PORTAL -> {
                    cells += s.label.take(2).replace('&', '§') + real(s.start, end)
                    val open = portalOpen?.takeIf { it.realMs >= s.start.realMs }
                    cells += "§5${real(s.start, open)}"
                    if (s.stop != null) cells += "§6${real(open, s.stop)}"
                }
                else -> continue
            }
            out += trimEmpty(cells)
        }
        return out
    }

    private fun trimEmpty(cells: List<String>): String {
        var last = cells.lastIndex; while (last > 0 && cells[last].length <= 2) last--
        return buildString { for (i in 0..last) { if (i > 0) append('\t'); if (cells[i].length > 2) append(cells[i]) } }
    }
    private fun real(from: Stamp?, to: Stamp?) = if (from == null || to == null) "" else fmt(to.realMs - from.realMs)
    private fun fmt(ms: Long) = String.format(Locale.ROOT, "%.1f", ms.coerceAtLeast(0) / 1000.0)

    private companion object {
        val CRYSTAL_ACTIVE = Regex("""^\d+/\d+ Energy Crystals are now active!$""")
        val MAXOR_STUNNED = setOf("[BOSS] Maxor: THAT BEAM! IT HURTS! IT HURTS!!", "[BOSS] Maxor: YOU TRICKED ME!")
    }
}
