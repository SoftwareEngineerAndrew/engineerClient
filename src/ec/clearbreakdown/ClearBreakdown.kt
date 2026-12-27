package com.engineerclient.clearbreakdown

import com.engineerclient.EngineerClient
import adm.ec.AdmMod.mc
import com.engineerclient.dungeon.ClearInfo
import com.engineerclient.p3sim.P3Sim
import com.engineerclient.p3sim.Practice
import adm.ec.AdmMod
import adm.ec.events.LevelEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.SubscribeWhile
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.features.impl.boss.ExtraStats
import adm.ec.utils.hexText
import adm.ec.utils.noControlCodes
import adm.ec.utils.network.hypixelapi.RequestUtils
import adm.ec.utils.sendCommand
import adm.ec.skyblock.DungeonClass
import adm.ec.skyblock.DungeonUtils
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import java.util.concurrent.ConcurrentHashMap

// end-of-run post: per-player run secrets from Hypixel API (TOTALS) or + rooms/secret spots (FULL, RoomTracker); own count from stats box when shown
object ClearBreakdown {
    enum class Mode(private val label: String) { TOTALS("Secret Totals"), FULL("Full Breakdown"); override fun toString() = label }

    class Member(val name: String, val clazz: DungeonClass)

    // polled during boss (first at FIRST_POLL_MS, then POLL_MS) so post never waits on API
    private const val FIRST_POLL_MS = 15_000L
    private const val POLL_MS = 30_000L
    private const val END_WAIT_MS = 5_000L
    // bossless run: API lags end -> re-ask unmoved total after this
    private const val LAGGED_RETRY_MS = 3_000L

    private const val MORT = "[NPC] Mort: Here, I found this map when I first entered the dungeon."
    private val endLine = Regex("^\\s*(?:Master Mode )?(?:The )?Catacombs - (?:Entrance|Floor .{1,3})$")
    private val ownLine = Regex("""Secrets Found:\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val deathLine = Regex("""☠\s*(\w{1,16})\s+(.+)\s+and became a ghost\.$""")

    // fresh per run: late API answer lands in own run
    private class Run {
        val members = LinkedHashMap<String, Member>()
        val before = ConcurrentHashMap<String, Long>()
        val latest = ConcurrentHashMap<String, Long>()
        val deaths = HashMap<String, ArrayList<String>>()
        @Volatile var own: Int? = null
        var nextPollMs = 0L
        var inBoss = false
        var endMs = 0L
        var summaries = 0
        @Volatile var extraStatsRequested = false
        @Volatile var totalsIn = false
        var clears: ClearCredit? = null
        var secrets: SecretCredit? = null
    }

    private var run: Run? = null
    private var ending: Run? = null
    private var tickCount = 0

    @Volatile var active = false
        private set(value) {
            if (field == value) return
            field = value
            SubscribeWhile.changed()
        }

    val me: String get() = mc.user.name
    val mode: Mode get() = ClearInfo.breakdownMode
    val roster: Map<String, Member> get() = run?.members ?: emptyMap()

    init {
        // just-ended run still posts after world unload
        on<LevelEvent.Load> { EngineerClient.safely("clear breakdown reset") { val e = ending; reset(); ending = e } }

        // read from network like Splits: chat cleaners can't hide run lines
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) {
            if (overlay || !DungeonUtils.inDungeons) return@onReceive
            val text = content.string.noControlCodes
            val trimmed = text.trim()
            if (trimmed != MORT &&
                trimmed != "> EXTRA STATS <" &&
                !trimmed.endsWith(" and became a ghost.") &&
                !trimmed.contains("Catacombs - ") &&
                !trimmed.contains("Secrets Found:", ignoreCase = true)
            ) return@onReceive
            mc.execute { EngineerClient.safely("clear breakdown chat") { onChat(trimmed) } }
        }

        on<TickEvent.End> { EngineerClient.safely("clear breakdown tick") { tick() } }
    }

    fun install() {
        SubscribeWhile.add(this, ::reset) { ClearInfo.clearBreakdownOn }
        RoomTracker.install()
    }

    private fun reset() {
        run = null; ending = null
        active = false
        RoomTracker.reset()
    }

    private fun onChat(text: String) {
        if (text == MORT) {
            if (P3Sim.inSim && Practice.active) return
            reset()
            run = Run().apply { for (p in DungeonUtils.dungeonTeammates) join(this, p.name, p.clazz) }
            active = true
            return
        }
        val r = run ?: return
        if (text == "> EXTRA STATS <") {
            if (!r.extraStatsRequested && r.own == null) {
                r.extraStatsRequested = true
                sendCommand("showextrastats")
            }
            return
        }
        if (text.contains("Secrets Found:", ignoreCase = true)) ownLine.find(text)?.let { r.own = it.groupValues[1].toIntOrNull() }
        else if (active && text.endsWith(" and became a ghost.")) deathLine.find(text)?.let { m ->
            val name = if (m.groupValues[1] == "You") me else m.groupValues[1]
            val cause = m.groupValues[2]
            r.deaths.getOrPut(name) { ArrayList() } += if (cause.startsWith("were ")) "was " + cause.substring(5) else cause
        }
        else if (active && endLine.containsMatchIn(text)) end(r)
    }

    private fun join(r: Run, name: String, clazz: DungeonClass) {
        if (name in r.members) return
        r.members[name] = Member(name, clazz)
        AdmMod.scope.launch { RequestUtils.pullSecrets(name).onSuccess { r.before[name] = it.toLong() } }
    }

    private fun tick() {
        val r = run
        if (active && r != null && DungeonUtils.inDungeons) {
            // teammates tab list lacked at Mort
            if (++tickCount % 20 == 0) for (p in DungeonUtils.dungeonTeammates) join(r, p.name, p.clazz)
            if (DungeonUtils.inBoss) pollTotals(r)
        }
        val e = ending ?: return
        val now = System.currentTimeMillis()
        val statsDone = !ClearInfo.extraStatsOn || e.own != null
        if ((statsDone && e.totalsIn) || now - e.endMs > END_WAIT_MS) {
            ending = null
            post(e)
        }
    }

    private fun pollTotals(r: Run) {
        r.inBoss = true
        val now = System.currentTimeMillis()
        if (r.nextPollMs == 0L) r.nextPollMs = now + FIRST_POLL_MS
        if (now < r.nextPollMs) return
        r.nextPollMs = now + POLL_MS
        for (name in r.members.keys) AdmMod.scope.launch { RequestUtils.pullSecrets(name).onSuccess { r.latest[name] = it.toLong() } }
    }

    private fun end(r: Run) {
        active = false
        r.clears = RoomTracker.clears; r.secrets = RoomTracker.secrets
        r.endMs = System.currentTimeMillis()
        ending = r
        val missing = r.members.keys.filter { !r.latest.containsKey(it) }
        if (missing.isEmpty()) { r.totalsIn = true; return }
        AdmMod.scope.launch {
            withTimeoutOrNull(END_WAIT_MS - 500) {
                missing.map { n -> async { RequestUtils.pullSecrets(n).onSuccess { r.latest[n] = it.toLong() } } }.awaitAll()
                if (!r.inBoss) {
                    val stuck = missing.filter { r.latest[it] != null && r.latest[it] == r.before[it] }
                    if (stuck.isNotEmpty()) {
                        delay(LAGGED_RETRY_MS)
                        stuck.map { n -> async { RequestUtils.pullSecrets(n).onSuccess { r.latest[n] = it.toLong() } } }.awaitAll()
                    }
                }
            }
            r.totalsIn = true
        }
    }

    internal fun resolveGained(
        isSelf: Boolean,
        own: Int?,
        before: Long?,
        after: Long?,
        seenCount: Int?,
    ): Int? {
        if (isSelf && own != null) return own
        val apiDiff = if (after != null && before != null) (after - before).coerceAtLeast(0L).toInt() else null
        if (apiDiff != null) return apiDiff
        if (isSelf) return seenCount ?: 0
        return seenCount?.takeIf { it > 0 }
    }

    private fun gained(r: Run, name: String): Int? = resolveGained(
        isSelf = name.equals(me, ignoreCase = true),
        own = r.own,
        before = r.before[name],
        after = r.latest[name],
        seenCount = r.secrets?.seenBy(name),
    )

    private fun post(r: Run) {
        val totals = r.members.keys.associateWith { gained(r, it) }
        if (mode == Mode.TOTALS) {
            EngineerClient.msg("§6Secrets")
            for (m in r.members.values.sortedWith(compareBy<Member> { it.clazz.ordinal }.thenByDescending { totals[it.name] ?: -1 })) {
                val n = totals[m.name]
                EngineerClient.msg(Component.literal("${m.clazz.colorCode}${m.name}§7: ").append(Component.literal(if (n == null) "§c?" else "§f$n §7secrets")))
            }
            return
        }
        val rooms = r.clears?.clears().orEmpty()
        val found = r.secrets?.resolve(totals).orEmpty()
        EngineerClient.msg("§6Clear Breakdown")
        for (m in r.members.values) {
            val p = BreakdownText.line(m.name, m.clazz.colorCode, rooms[m.name].orEmpty(), found[m.name])
            val line = Component.literal(p.name).append(hover(p.rooms, p.roomsHover)).append(Component.literal(" ")).append(hover(p.secrets, p.secretsHover))
            BreakdownText.deaths(r.deaths[m.name].orEmpty())?.let { (text, causes) -> line.append(Component.literal(" ")).append(hover(text, causes)) }
            EngineerClient.msg(line)
        }
    }

    private fun hover(text: String, hover: String) =
        Component.literal(text).withStyle { it.withHoverEvent(HoverEvent.ShowText(Component.literal(hover))) }
}
