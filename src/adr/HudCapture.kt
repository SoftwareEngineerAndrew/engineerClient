package com.engineerclient.adr

import com.engineerclient.EngineerClient
import net.minecraft.client.multiplayer.PlayerInfo
import net.minecraft.network.chat.Component
import net.minecraft.world.level.GameType
import net.minecraft.world.scores.DisplaySlot
import net.minecraft.world.scores.PlayerScoreEntry
import net.minecraft.world.scores.PlayerTeam

// Lines (changes only; text keeps § codes):
// {k:"tab",t,n?:rowCount on change,d:[[row,text]]} rows in game order (top->bottom, then next col); Hypixel rewrites ~1/s
// {k:"sb",t,title?,n?,d:[[line,text]]} line 0=top; title/n only on change
// {k:"bar",t,i:bar# (arrival order),m?:name,p?:progress 3dp} | {k:"bar",t,i,x:1}=removed
// {k:"title"|"sub",t,m} title ""=cleared;  {k:"ab",t,m} action bar on text change (Hypixel resends every few t)
class HudCapture(private val emit: (String) -> Unit) {

    private val tabRows = ArrayList<String>()
    private val tabComps = ArrayList<Component?>()
    private val tabScratch = ArrayList<PlayerInfo>(80)
    private val lastTabInfos = ArrayList<PlayerInfo>(80)
    private val lastTabRawComps = ArrayList<Component?>(80)
    private val lastTabTeams = ArrayList<PlayerTeam?>(80)
    private val lastTabPrefixes = ArrayList<Component?>(80)
    private val lastTabSuffixes = ArrayList<Component?>(80)
    private val lastTabOrders = it.unimi.dsi.fastutil.ints.IntArrayList(80)
    private val tabSb = StringBuilder()
    private val sideRows = ArrayList<String>()
    private val sideRawOwnerName = ArrayList<Component?>()
    private val sideRawPrefix = ArrayList<Component?>()
    private val sideRawSuffix = ArrayList<Component?>()
    private val sideScratch = ArrayList<PlayerScoreEntry>(16)
    private val sideSb = StringBuilder()
    private var sideTitleComp: Component? = null
    private var sideTitle = ""
    private val bars = HashMap<java.util.UUID, Int>()
    private val barProgress = HashMap<Int, Int>()
    private var actionBar = ""

    private var tabSeen = Int.MIN_VALUE
    private var sidebarSeen = Int.MIN_VALUE

    // Re-read only when a scoreboard / player info handler ran since (HudVersions); shadow re-reads anyway and counts
    // any line the gate would have missed.
    fun tick(t: Int) {
        val gate = HudVersions.gate
        val tv = io.github.aeterna.gui.HudVersions.tab
        if (!gate || tv != tabSeen) { tabSeen = tv; HudVersions.tabReads++; tab(t) }
        else {
            HudVersions.tabSkips++
            if (HudVersions.shadow && tab(t)) shadowMiss("tab", t)
        }
        val sv = io.github.aeterna.gui.HudVersions.scoreboard
        if (!gate || sv != sidebarSeen) { sidebarSeen = sv; HudVersions.sidebarReads++; sidebar(t) }
        else {
            HudVersions.sidebarSkips++
            if (HudVersions.shadow && sidebar(t)) shadowMiss("sidebar", t)
        }
    }

    private fun shadowMiss(what: String, t: Int) {
        HudVersions.shadowMismatches++
        if (HudVersions.shadowMismatches <= 20) EngineerClient.logger.warn("[TickWave][AdrHudShadow] {} changed with no handler bump at t={}", what, t)
    }

    // -> whether it wrote a line
    private fun tab(t: Int): Boolean {
        val infos = EngineerClient.mc.connection?.listedOnlinePlayers ?: return false
        if (infos.size == lastTabInfos.size) {
            var unchanged = true
            var idx = 0
            for (info in infos) {
                val comp = info.tabListDisplayName
                val team = info.team
                if (info !== lastTabInfos[idx]
                    || comp !== lastTabRawComps[idx]
                    || team !== lastTabTeams[idx]
                    || info.tabListOrder != lastTabOrders.getInt(idx)
                    || (comp == null && (team?.playerPrefix !== lastTabPrefixes[idx] || team?.playerSuffix !== lastTabSuffixes[idx]))
                ) {
                    unchanged = false
                    break
                }
                idx++
            }
            if (unchanged) return false
        }
        lastTabInfos.clear()
        lastTabRawComps.clear()
        lastTabTeams.clear()
        lastTabPrefixes.clear()
        lastTabSuffixes.clear()
        lastTabOrders.clear()
        tabScratch.clear()
        for (info in infos) {
            val team = info.team
            lastTabInfos.add(info)
            lastTabRawComps.add(info.tabListDisplayName)
            lastTabTeams.add(team)
            lastTabPrefixes.add(team?.playerPrefix)
            lastTabSuffixes.add(team?.playerSuffix)
            lastTabOrders.add(info.tabListOrder)
            tabScratch.add(info)
        }
        tabScratch.sortWith(ORDER)
        val limit = minOf(tabScratch.size, 80)
        val sb = tabSb
        sb.setLength(0)
        val was = tabRows.size
        for (i in 0 until limit) {
            val info = tabScratch[i]
            val comp = info.tabListDisplayName
            // Same Component ref until server sends new one -> unchanged.
            if (i < tabComps.size && comp != null && comp === tabComps[i]) continue
            val text = if (comp != null) ADR.legacyText(comp) else ADR.legacyText(PlayerTeam.formatNameForTeam(info.team, Component.literal(info.profile.name())))
            if (i < tabComps.size) tabComps[i] = comp else tabComps.add(comp)
            if (i < tabRows.size && tabRows[i] == text) continue
            if (i < tabRows.size) tabRows[i] = text else tabRows.add(text)
            if (sb.isNotEmpty()) sb.append(',')
            sb.append('[').append(i).append(',').append(GeometryCapture.jsonString(text)).append(']')
        }
        val resized = limit != was
        while (tabRows.size > limit) { tabRows.removeAt(tabRows.size - 1); tabComps.removeAt(tabComps.size - 1) }
        if (sb.isEmpty() && !resized) return false
        emit("""{"k":"tab","t":$t${if (resized) ",\"n\":$limit" else ""},"d":[$sb]}""")
        return true
    }

    private fun sidebar(t: Int): Boolean {
        val board = EngineerClient.mc.level?.scoreboard ?: return false
        val obj = board.getDisplayObjective(DisplaySlot.SIDEBAR)
        val titleComp = obj?.displayName
        val title = if (titleComp === sideTitleComp) sideTitle else (titleComp?.let { ADR.legacyText(it) } ?: "").also { sideTitleComp = titleComp }
        sideScratch.clear()
        if (obj != null) {
            for (score in board.listPlayerScores(obj)) {
                if (!score.isHidden) sideScratch.add(score)
            }
            sideScratch.sortWith(SIDEBAR_ORDER)
        }
        val limit = minOf(sideScratch.size, 15)
        val sb = sideSb
        sb.setLength(0)
        val was = sideRows.size
        for (i in 0 until limit) {
            val entry = sideScratch[i]
            val ownerName = entry.ownerName()
            val team = board.getPlayersTeam(entry.owner())
            val prefix = team?.playerPrefix
            val suffix = team?.playerSuffix
            if (i < sideRows.size && ownerName === sideRawOwnerName[i] && prefix === sideRawPrefix[i] && suffix === sideRawSuffix[i]) {
                continue
            }
            val text = ADR.legacyText(PlayerTeam.formatNameForTeam(team, ownerName))
            if (i < sideRawOwnerName.size) {
                sideRawOwnerName[i] = ownerName
                sideRawPrefix[i] = prefix
                sideRawSuffix[i] = suffix
            } else {
                sideRawOwnerName.add(ownerName)
                sideRawPrefix.add(prefix)
                sideRawSuffix.add(suffix)
            }
            if (i < sideRows.size && sideRows[i] == text) continue
            if (i < sideRows.size) sideRows[i] = text else sideRows.add(text)
            if (sb.isNotEmpty()) sb.append(',')
            sb.append('[').append(i).append(',').append(GeometryCapture.jsonString(text)).append(']')
        }
        val resized = limit != was
        while (sideRows.size > limit) {
            sideRows.removeAt(sideRows.size - 1)
            sideRawOwnerName.removeAt(sideRawOwnerName.size - 1)
            sideRawPrefix.removeAt(sideRawPrefix.size - 1)
            sideRawSuffix.removeAt(sideRawSuffix.size - 1)
        }
        val retitled = title != sideTitle
        sideTitle = title
        if (sb.isEmpty() && !resized && !retitled) return false
        emit("""{"k":"sb","t":$t${if (retitled) ",\"title\":${GeometryCapture.jsonString(title)}" else ""}${if (resized) ",\"n\":$limit" else ""},"d":[$sb]}""")
        return true
    }

    fun bossBar(t: Int, id: java.util.UUID, name: Component?, progress: Float?, removed: Boolean) {
        val i = bars.getOrPut(id) { bars.size }
        if (removed) { barProgress.remove(i); emit("""{"k":"bar","t":$t,"i":$i,"x":1}"""); return }
        val p = progress?.let { Math.round(it * 1000) }
        val pChanged = p != null && barProgress.put(i, p) != p
        if (name == null && !pChanged) return
        val sb = StringBuilder("""{"k":"bar","t":$t,"i":$i""")
        if (name != null) sb.append(",\"m\":").append(GeometryCapture.jsonString(ADR.legacyText(name)))
        if (pChanged) sb.append(",\"p\":").append(p!! / 1000.0)
        emit(sb.append('}').toString())
    }

    fun title(t: Int, sub: Boolean, text: Component?) =
        emit("""{"k":"${if (sub) "sub" else "title"}","t":$t,"m":${GeometryCapture.jsonString(text?.let { ADR.legacyText(it) } ?: "")}}""")

    fun actionBar(t: Int, text: Component) {
        val s = ADR.legacyText(text)
        if (s == actionBar) return
        actionBar = s
        emit("""{"k":"ab","t":$t,"m":${GeometryCapture.jsonString(s)}}""")
    }

    private companion object {
        // PlayerTabOverlay's comparator.
        val ORDER: Comparator<PlayerInfo> = compareBy<PlayerInfo> { -it.tabListOrder }
            .thenBy { if (it.gameMode == GameType.SPECTATOR) 1 else 0 }
            .thenBy { it.team?.name ?: "" }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.profile.name() }
        // Gui's sidebar order: score desc, then name.
        val SIDEBAR_ORDER: Comparator<PlayerScoreEntry> = compareByDescending<PlayerScoreEntry> { it.value() }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.owner() }
    }
}
