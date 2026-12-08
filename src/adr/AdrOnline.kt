package com.engineerclient.adr

import com.adm.utils.sendCommand
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient
import java.net.URI
import java.net.http.*
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse.BodyHandlers
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import java.util.concurrent.*

object OnlineLink {
    @Volatile private var socket: WebSocket? = null; @Volatile private var connecting = false; @Volatile private var generation = 0
    @Volatile private var stopped = false; @Volatile private var retryAt = 0L
    private var backoff = 5_000L; private var sentParty = -1; private var partyChangedAt = 0L; private var sentWhere = ""; private var lastPing = 0L
    private var sending: CompletableFuture<WebSocket> = CompletableFuture.completedFuture(null); @Volatile var onRelay: ((String) -> Unit)? = null

    fun tick() {
        if (stopped) return; val now = System.currentTimeMillis()
        if (socket == null) { if (!connecting && now >= retryAt && EngineerClient.mc.player != null) connect(); return }
        val v = PartyTracker.state.version
        if (v != sentParty) { if (partyChangedAt == 0L) partyChangedAt = now; if (now - partyChangedAt > 400) { sentParty = v; partyChangedAt = 0L; sendText(party().toString()) } }
        val floor = DungeonUtils.floor?.name; val where = if (floor != null) "dungeon|$floor" else "game"
        if (where != sentWhere) { sentWhere = where; sendText(AdrCodec.jObj("t" to "where", "where" to where.substringBefore('|'), "floor" to floor, "since" to now).toString()) }
        if (now - lastPing > 30_000) { lastPing = now; sendText("ping") }
    }
    private fun party() = synchronized(PartyTracker.state) {
        val s = PartyTracker.state
        AdrCodec.jObj("t" to "party", "known" to s.known, "doubt" to s.doubt, "members" to AdrCodec.jArr(s.members.values.map { m ->
            AdrCodec.jObj("n" to m.name, "r" to when (m.role) { PartyState.Role.LEADER -> "L"; PartyState.Role.MOD -> "M"; else -> "" }, "off" to if (!m.online) true else null)
        }))
    }
    private fun connect() {
        connecting = true; val g = ++generation
        AdrCodec.HTTP.newWebSocketBuilder().header("Authorization", "Bearer ${ADR.token()}").connectTimeout(Duration.ofSeconds(15))
            .buildAsync(URI.create("wss://${ADR.SITE}/adr/api/online/game"), Listener()).whenComplete { ws, err ->
                if (g != generation) { runCatching { ws?.sendClose(WebSocket.NORMAL_CLOSURE, "bye") }; return@whenComplete }
                connecting = false; if (err != null) { retryLater(); return@whenComplete }
                backoff = 5_000L; sentParty = -1; sentWhere = ""; lastPing = 0L; val u = EngineerClient.mc.user
                sending = ws.sendText(AdrCodec.jObj("t" to "hello", "name" to u.name, "uuid" to u.profileId.toString().replace("-", "")).toString(), true); socket = ws
            }
    }
    private fun retryLater() { socket = null; retryAt = System.currentTimeMillis() + backoff; backoff = (backoff * 2).coerceAtMost(5 * 60_000L) }
    private fun sendText(text: String) { val ws = socket ?: return; sending = sending.handle { _, _ -> Unit }.thenCompose { ws.sendText(text, true) } }
    fun sendRelay(frames: List<String>) = (socket != null).also { if (it) frames.forEach(::sendText) }
    fun close() { generation++; connecting = false; val ws = socket; socket = null; runCatching { ws?.sendClose(WebSocket.NORMAL_CLOSURE, "bye") } }

    private class Listener : WebSocket.Listener {
        private val text = StringBuilder()
        override fun onText(ws: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            text.append(data); if (last) { val whole = text.toString(); text.setLength(0); if (whole.startsWith("{\"t\":\"cb\"")) EngineerClient.safely("adr online relay") { onRelay?.invoke(whole) } }
            ws.request(1); return null
        }
        override fun onClose(ws: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? { if (socket === ws) { if (statusCode == 4002) { stopped = true; socket = null } else retryLater() }; return null }
        override fun onError(ws: WebSocket, error: Throwable) { if (socket === ws) retryLater() }
    }

    fun openPage() {
        Thread.ofPlatform().name("engineerclient-adr-online").daemon(true).start {
            try {
                val u = EngineerClient.mc.user; val key = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
                val body = AdrCodec.jObj("key" to key, "name" to u.name, "uuid" to u.profileId.toString().replace("-", "")).toString()
                val res = AdrCodec.HTTP.send(AdrCodec.req("https://${ADR.SITE}/adr/api/online/key", 20).header("Content-Type", "application/json").header("Authorization", "Bearer ${ADR.token()}").POST(BodyPublishers.ofString(body)).build(), BodyHandlers.ofString())
                if (res.statusCode() != 200) { EngineerClient.msg("§cADR: the site didn't sign you in (${res.body().take(80)}). Try again in a minute."); return@start }
                browse("https://${ADR.SITE}/adr/online#k=$key"); EngineerClient.msg("§aADR Online opened in your browser§7 - signed in there (any older sign-in is signed out).")
            } catch (t: Throwable) { EngineerClient.logger.warn("[ec] adr: online sign-in failed", t); EngineerClient.msg("§cADR: couldn't reach the site.") }
        }
    }
    internal fun browse(url: String) {
        val os = System.getProperty("os.name").lowercase()
        Runtime.getRuntime().exec(when { os.contains("win") -> arrayOf("rundll32", "url.dll,FileProtocolHandler", url); os.contains("mac") -> arrayOf("open", url); else -> arrayOf("xdg-open", url) })
    }
}

object PartyTracker {
    val state = PartyState { EngineerClient.mc.user.name }
    private const val JOIN_WAIT_MS = 4_000L; private const val DOUBT_WAIT_MS = 2_500L; private const val ASK_GAP_MS = 60_000L; private const val HIDE_MS = 4_000L; private const val FAIL_PAUSE_MS = 30 * 60_000L
    private val NOT_IN_PARTY = Regex("""^You are not (?:currently )?in a party\.$"""); private val SEPARATOR = Regex("""^-{10,}$"""); private val NAME = Regex("""^\w{1,16}$""")
    private var failures = 0; private var answerBy = 0L; private var pausedUntil = 0L; private var joinedAt = 0L
    private var onHypixel = false; private var connected = false; private var doubtSince = 0L; private var lastAsk = 0L
    @Volatile private var hideUntil = 0L; private var lastTeam = emptyList<String>()

    fun onJoin(): Unit = synchronized(state) { onHypixel = ADR.onHypixel(); if (connected) return; connected = true; joinedAt = System.currentTimeMillis(); lastAsk = 0L; lastTeam = emptyList(); state.reset(if (onHypixel) "just joined" else "not on Hypixel") }
    fun onDisconnect() = synchronized(state) { onHypixel = false; connected = false; answerBy = 0L; state.reset("not connected") }
    fun onChat(plain: String, colored: String): Boolean = synchronized(state) {
        val now = System.currentTimeMillis(); val lines = plain.split('\n'); val colors = colored.split('\n').takeIf { it.size == lines.size }; var hide = now < hideUntil
        for ((i, l) in lines.withIndex()) {
            val listLine = state.line(l, colors?.getOrNull(i), now); val tr = l.trim()
            if (answerBy != 0L && (listLine || NOT_IN_PARTY.matches(tr))) { answerBy = 0L; failures = 0 }
            if (hide && !listLine && !SEPARATOR.matches(tr) && l.isNotBlank() && !NOT_IN_PARTY.matches(tr)) hide = false
        }
        if (hide && state.doubt == null) hideUntil = now + 300; hide
    }
    fun tick(): Unit = synchronized(state) {
        val now = System.currentTimeMillis()
        if (answerBy != 0L && now > answerBy) { answerBy = 0L; failures++; pausedUntil = now + FAIL_PAUSE_MS; EngineerClient.logger.info("[ec] adr: /p list got no answer, " + if (failures >= 2) "not asking again until the game restarts" else "not asking for ${FAIL_PAUSE_MS / 60_000} min") }
        if (DungeonUtils.inDungeons) { val team = DungeonUtils.dungeonTeammates.map { it.name }.filter { it.matches(NAME) }; if (team.isNotEmpty() && team != lastTeam) { lastTeam = team; state.teammates(team) } } else lastTeam = emptyList()
        val doubt = state.doubt ?: run { doubtSince = 0L; return }; if (doubtSince == 0L) doubtSince = now
        if (onHypixel && EngineerClient.mc.player != null && now - joinedAt >= JOIN_WAIT_MS && now - doubtSince >= DOUBT_WAIT_MS && now - lastAsk >= ASK_GAP_MS) ask(now, doubt)
    }
    fun askIfUnknown(): Unit = synchronized(state) { val now = System.currentTimeMillis(); if (!state.known && onHypixel && EngineerClient.mc.player != null && now - lastAsk >= 10_000L) ask(now, "asked for") }
    private fun ask(now: Long, why: String) { if (answerBy != 0L || failures >= 2 || now < pausedUntil) return; lastAsk = now; hideUntil = now + HIDE_MS; answerBy = now + HIDE_MS; EngineerClient.logger.info("[ec] adr: /p list ($why)"); sendCommand("p list") }
}

class PartyState(private val self: () -> String) {
    enum class Role { LEADER, MOD, MEMBER }
    class Member(val name: String, var role: Role, var online: Boolean = true)
    var known = false; private set; val members = LinkedHashMap<String, Member>(); var doubt: String? = "not known yet"; private set; var version = 0; private set
    val inParty get() = members.isNotEmpty(); val leader get() = members.values.firstOrNull { it.role == Role.LEADER }?.name
    private class ListRead(val size: Int, val at: Long) { val members = LinkedHashMap<String, Member>() }; private var list: ListRead? = null

    private fun me() = self().lowercase(); private fun changed() { version++ }; private fun sure() { known = true; doubt = null }
    private fun unsure(why: String) { if (doubt == null) doubt = why; changed() }; private fun clear() { members.clear(); sure(); changed() }
    private fun ensureIn() { if (!members.containsKey(me())) members[me()] = Member(self(), Role.MEMBER) }
    private fun ensureKnownIn(what: String) { if (!inParty) { ensureIn(); unsure("$what in a party that wasn't known") } }
    private fun add(name: String, role: Role = Role.MEMBER) { val m = members[name.lowercase()]; if (m == null) members[name.lowercase()] = Member(name, role) else { m.online = true; if (role != Role.MEMBER) m.role = role }; changed() }
    private fun remove(name: String) { if (members.remove(name.lowercase()) == null) unsure("$name left, but wasn't known to be in the party"); if (doubt == null && members.size == 1 && members.containsKey(me())) members.clear(); changed() }
    private fun setLeader(name: String) { for (m in members.values) if (m.role == Role.LEADER) m.role = Role.MOD; add(name, Role.LEADER); val l = members.remove(name.lowercase())!!; val rest = members.values.toList(); members.clear(); members[l.name.lowercase()] = l; for (m in rest) members[m.name.lowercase()] = m }
    fun reset(why: String) { members.clear(); known = false; doubt = why; list = null; changed() }

    fun line(text: String, colored: String? = null, now: Long = System.currentTimeMillis()): Boolean {
        val t = text.trim(); list?.let { if (now - it.at > 3000) finishList() }; if (readList(t, colored, now)) return true
        JOINED_SELF.matchEntire(t)?.let { members.clear(); add(it.groupValues[1], Role.LEADER); ensureIn(); sure(); changed(); return false }
        PARTYING_WITH.matchEntire(t)?.let { for (n in names(it.groupValues[1])) add(n); ensureIn(); changed(); return false }
        JOINED_OTHER.matchEntire(t)?.let { val n = it.groupValues[1]; if (!inParty) { if (known) add(self(), Role.LEADER) else { ensureIn(); unsure("$n joined a party that wasn't known") } }; add(n); return false }
        (LEFT.matchEntire(t) ?: REMOVED.matchEntire(t) ?: REMOVED_DC.matchEntire(t))?.let { remove(it.groupValues[1]); return false }
        KICKED_OFFLINE.matchEntire(t)?.let { for (n in names(it.groupValues[1])) remove(n); return false }
        if (CLEAR_PATTERNS.any { it.matches(t) }) { clear(); return false }
        TRANSFER_BY.matchEntire(t)?.let { if (!inParty) unsure("a transfer in a party that wasn't known"); ensureIn(); setLeader(it.groupValues[1]); add(it.groupValues[2], Role.MOD); return false }
        TRANSFER_LEFT.matchEntire(t)?.let { if (!inParty) unsure("a transfer in a party that wasn't known"); ensureIn(); members.remove(it.groupValues[2].lowercase()); setLeader(it.groupValues[1]); return false }
        PROMOTED.matchEntire(t)?.let { ensureKnownIn("a promotion"); if (it.groupValues[3] == "Leader") { setLeader(it.groupValues[2]); add(it.groupValues[1], Role.MOD) } else { add(it.groupValues[1]); add(it.groupValues[2], Role.MOD) }; return false }
        DEMOTED.matchEntire(t)?.let { ensureKnownIn("a demotion"); add(it.groupValues[1]); members[it.groupValues[2].lowercase()]?.let { m -> m.role = Role.MEMBER; changed() } ?: add(it.groupValues[2]); return false }
        INVITED.matchEntire(t)?.let { val by = it.groupValues[1]; if (by.equals(self(), true)) { if (!inParty && known) add(self(), Role.LEADER) else if (!inParty) { ensureIn(); unsure("an invite from a party that wasn't known") } } else if (!members.containsKey(by.lowercase())) { ensureKnownIn("an invite from someone not known to be in the party"); add(by) }; return false }
        LEADER_DC.matchEntire(t)?.let { ensureKnownIn("the leader disconnecting"); setLeader(it.groupValues[1]); members[it.groupValues[1].lowercase()]?.online = false; changed(); return false }
        LEADER_BACK.matchEntire(t)?.let { ensureKnownIn("the leader rejoining"); setLeader(it.groupValues[1]); return false }
        MEMBER_DC.matchEntire(t)?.let { val n = it.groupValues[1]; ensureKnownIn("someone disconnecting"); if (!members.containsKey(n.lowercase())) { add(n); unsure("$n disconnected, but wasn't known to be in the party") }; members[n.lowercase()]?.online = false; changed(); return false }
        (SUMMONED.matchEntire(t) ?: ALL_INVITE.matchEntire(t))?.let { leaderEvidence(it.groupValues[1]); return false }
        PF_JOINED.matchEntire(t)?.let { val n = it.groupValues[1]; if (n.equals(self(), true)) { members.clear(); ensureIn(); known = true; doubt = "joined a Party Finder group"; changed() } else { if (!inParty) { if (known) add(self(), Role.LEADER) else { ensureIn(); unsure("$n joined a party that wasn't known") } }; add(n) }; return false }
        PARTY_CHAT.matchEntire(t)?.let { val n = it.groupValues[1]; if (!members.containsKey(n.lowercase())) { ensureIn(); if (!n.equals(self(), true)) add(n); unsure("party chat from $n, who wasn't known to be in the party") } else members[n.lowercase()]?.let { m -> if (!m.online) { m.online = true; changed() } }; return false }
        return false
    }
    private fun leaderEvidence(name: String) { ensureKnownIn("a leader's action"); if (members[name.lowercase()]?.role != Role.LEADER) { if (leader != null && !leader.equals(name, true)) unsure("$name acted as leader, but $leader was"); setLeader(name) } }
    private fun readList(t: String, colored: String?, now: Long): Boolean {
        LIST_HEAD.matchEntire(t)?.let { list = ListRead(it.groupValues[1].toInt(), now); return true }; val l = list ?: return false
        if (t.isEmpty() || SEPARATOR.matches(t)) { if (l.members.size >= l.size) finishList(); return true }
        val m = LIST_ROW.matchEntire(t) ?: run { finishList(); return false }
        val role = when (m.groupValues[1]) { "Leader" -> Role.LEADER; "Moderators" -> Role.MOD; else -> Role.MEMBER }; val dots = colored?.let(::dots)
        ENTRY.findAll(m.groupValues[2]).forEachIndexed { i, e -> val n = e.groupValues[1]; l.members[n.lowercase()] = Member(n, role, dots?.getOrNull(i) ?: true) }
        if (l.members.size >= l.size) finishList(); return true
    }
    private fun finishList() { val l = list ?: return; list = null; members.clear(); l.members.values.sortedBy { it.role.ordinal }.forEach { members[it.name.lowercase()] = it }; if (members.size == 1) members.clear(); sure(); changed() }
    fun teammates(names: List<String>) {
        if (names.isEmpty()) return; val want = names.associateBy { it.lowercase() }; if (want.keys == members.keys) return
        val lead = leader; members.clear(); for ((k, n) in want) members[k] = Member(n, if (lead.equals(n, true)) Role.LEADER else Role.MEMBER)
        if (members.size == 1) members.clear(); known = true; if (lead == null || !want.containsKey(lead.lowercase())) unsure("in a dungeon, but who leads isn't known") else changed()
    }
    override fun toString() = (if (known) "" else "? ") + (if (!inParty) (if (known) "solo" else "") else members.values.joinToString(" ") { (if (it.role == Role.LEADER) "*" else if (it.role == Role.MOD) "+" else "") + it.name + (if (it.online) "" else "(off)") }) + (doubt?.let { " [doubt: $it]" } ?: "")

    companion object {
        private const val N = """(?:\[[^\]]{1,20}] )?(\w{1,16})"""
        private val JOINED_SELF = Regex("""^You have joined $N's? party!$"""); private val PARTYING_WITH = Regex("""^You'll be partying with: (.+)$""")
        private val JOINED_OTHER = Regex("""^$N joined the party\.$"""); private val LEFT = Regex("""^$N has left the party\.$""")
        private val REMOVED = Regex("""^$N has been removed from the party\.$"""); private val REMOVED_DC = Regex("""^$N was removed from your party because they disconnected\.$""")
        private val KICKED_OFFLINE = Regex("""^Kicked (.+?) because they were offline\.$""")
        private val CLEAR_PATTERNS = listOf(Regex("""^You are not (?:currently )?in a party\.$"""), Regex("""^You left the party\.$"""), Regex("""^You have been kicked from the party by .+$"""), Regex("""^The party was disbanded because .+$"""), Regex("""^$N has disbanded the party!$"""))
        private val TRANSFER_BY = Regex("""^The party was transferred to $N by $N$"""); private val TRANSFER_LEFT = Regex("""^The party was transferred to $N because $N left$""")
        private val PROMOTED = Regex("""^$N has promoted $N to Party (Leader|Moderator)$"""); private val DEMOTED = Regex("""^$N has demoted $N to Party Member$""")
        private val INVITED = Regex("""^$N invited $N to the party! They have 60 seconds to accept\.$""")
        private val LEADER_DC = Regex("""^The party leader, $N has disconnected, .+$"""); private val LEADER_BACK = Regex("""^The party leader $N has rejoined\.$""")
        private val MEMBER_DC = Regex("""^$N has disconnected, they have \d+ minutes? to rejoin before they are removed from the party\.$""")
        private val SUMMONED = Regex("""^Party Leader, $N, summoned you to their server\.$"""); private val ALL_INVITE = Regex("""^$N (?:enabled|disabled) All Invite$""")
        private val PF_JOINED = Regex("""^Party Finder > (\w{1,16}) joined the (?:dungeon )?group! \(.+\)$"""); private val PARTY_CHAT = Regex("""^Party > $N: .*$""")
        private val LIST_HEAD = Regex("""^Party Members \((\d+)\)$"""); private val LIST_ROW = Regex("""^Party (Leader|Moderators|Members): (.+)$""")
        private val ENTRY = Regex("""(?:\[[^\]]{1,20}] )?(\w{1,16}) ●"""); private val SEPARATOR = Regex("""^-{10,}$"""); private val COMMA_AND = Regex(""",\s*|\s+and\s+"""); private val SINGLE_N = Regex("""^$N$""")
        fun dots(colored: String): List<Boolean> {
            val out = ArrayList<Boolean>(); var color = 'f'; var i = 0
            while (i < colored.length) {
                val c = colored[i]; if (c == '§' && i + 1 < colored.length) { val k = colored[i + 1].lowercaseChar(); if (k in "0123456789abcdef") color = k; i += 2; continue }
                if (c == '●') out += color != 'c' && color != '4'; i++
            }
            return out
        }
        fun names(s: String) = s.split(COMMA_AND).mapNotNull { SINGLE_N.matchEntire(it.trim())?.groupValues?.get(1) }
    }
}
