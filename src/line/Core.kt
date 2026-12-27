package adm.line

import adm.kit.Bus
import java.nio.ByteBuffer

object Core {
    private val FLOOR_RE = Regex("""The\s+Catacombs\s*\(([EFM]\d*)\)""", RegexOption.IGNORE_CASE)

    var tick = 0
        private set
    var serverTick = 0
        private set
    var server = ""
        private set
    var serverType: String? = null
        private set
    var mode: String? = null
        private set
    val inDungeon get() = mode == "dungeon"

    // Offline replay clock (used when Encoder.live == false); live play uses System.currentTimeMillis().
    private var hasWallClock = false
    private var tickBaseUs = 0L
    private var subTickUs = 0L

    var youNameOverride: String? = null
    val youName: String
        get() = youNameOverride ?: if (Encoder.live) runCatching { Encoder.mc.user.name }.getOrNull().orEmpty() else ""

    val ms: Long
        get() = if (Encoder.live) System.currentTimeMillis()
        else if (hasWallClock) (tickBaseUs + subTickUs) / 1000L
        else tick * 50L

    // Lockstep mirror of TextLog tables for the current log segment (reset on every dungeon entry).
    private val chatHistory = ArrayList<String>()
    fun chatLine(id: Int): String? = chatHistory.getOrNull(id)
    private class TeamText(var pref: String = "", var suff: String = "", var addPref: String = "", var addSuff: String = "")
    private val teams = ArrayList<TeamText>()
    private val bosses = ArrayList<String>()
    private var gameTime = 0L
    private var hasGameTime = false

    fun reset() {
        tick = 0
        serverTick = 0
        server = ""
        serverType = null
        mode = null
        hasWallClock = false
        tickBaseUs = 0L
        subTickUs = 0L
        resetSegmentTables()
        Dungeon.reset()
        Pose.reset()
        Run.reset()
        DungeonState.reset()
    }

    private fun resetSegmentTables() {
        chatHistory.clear()
        teams.clear()
        bosses.clear()
        gameTime = 0L
        hasGameTime = false
    }

    fun read(tick: Int, l: Line) {
        this.tick = tick
        when (l) {
            is SessionLocation -> {
                val srv = l.server ?: ""
                serverType = l.type
                val wasHere = Run.here
                val entering = l.mode == "dungeon"
                if (entering && srv != Run.server) {
                    resetSegmentTables()
                    Dungeon.reset()
                    Pose.reset()
                    DungeonState.reset()
                    serverTick = 0
                    server = srv
                    mode = l.mode
                    Run.start(srv)
                } else {
                    server = srv
                    mode = l.mode
                    if (wasHere && !entering) {
                        if (!Run.over && Run.reached("open")) {
                            Run.timeline += Moment(serverTick, ms, "away")
                        }
                        Run.changed()
                    } else if (!wasHere && entering && srv == Run.server && !Run.over && Run.reached("open")) {
                        Run.timeline += Moment(serverTick, ms, "back")
                        RunClock.behind = true
                        Run.changed()
                    } else if (entering && Run.over) {
                        resetSegmentTables()
                        Dungeon.reset()
                        Pose.reset()
                        DungeonState.reset()
                        serverTick = 0
                        Run.start(srv)
                    }
                }
            }
            is SessClock -> {
                if (!Encoder.live) {
                    hasWallClock = true
                    tickBaseUs = l.wallMs * 1000L
                    subTickUs = 0L
                }
            }
            is SessDt -> {
                if (!Encoder.live && hasWallClock) {
                    tickBaseUs += l.us.toLong()
                    subTickUs = 0L
                }
            }
            is SessTs -> {
                if (!Encoder.live && hasWallClock) {
                    subTickUs += l.us.toLong()
                }
            }
            is SessPing1, is SessPing -> {
                if (inDungeon) serverTick++
            }
            is SessTime -> {
                if (l.data.size >= 8) {
                    gameTime = ByteBuffer.wrap(l.data, 0, 8).long
                    hasGameTime = true
                    val d = RunClock.time(gameTime, serverTick, ms)
                    if (d != 0) serverTick += d
                }
            }
            is SessTime20 -> {
                if (hasGameTime) {
                    gameTime += 20L
                    val d = RunClock.time(gameTime, serverTick, ms)
                    if (d != 0) serverTick += d
                }
            }
            is ChatPlain -> {
                val plain = TextPlain.strip(l.text ?: "")
                chatHistory += plain
                if (inDungeon) {
                    RunChat.read(plain, serverTick, ms)
                    DungeonState.readChat(plain, serverTick, ms)
                }
            }
            is ChatMsg -> {
                if (l.overlay == 0) {
                    val plain = TextPlain.strip(TextPlain.blob(l.data))
                    chatHistory += plain
                    if (inDungeon) {
                        RunChat.read(plain, serverTick, ms)
                        DungeonState.readChat(plain, serverTick, ms)
                    }
                }
            }
            is ChatRef -> {
                val plain = chatHistory.getOrNull(l.id)
                if (plain != null && inDungeon) {
                    RunChat.read(plain, serverTick, ms)
                    DungeonState.readChat(plain, serverTick, ms)
                }
            }
            is TeamDef -> {
                teams += TeamText()
            }
            is TeamSet -> {
                val st = teams.getOrNull(l.id)
                if (st != null && (l.method == 0 || l.method == 2)) {
                    val (pref, suff) = runCatching { TextPlain.teamParams(l.data) }.getOrNull() ?: ("" to "")
                    st.pref = TextPlain.strip(pref)
                    st.suff = TextPlain.strip(suff)
                    if (l.method == 0) {
                        st.addPref = st.pref
                        st.addSuff = st.suff
                    }
                    checkFloor(st.pref + st.suff)
                }
            }
            is TeamAdd0 -> {
                val st = teams.getOrNull(l.id)
                if (st != null) {
                    st.pref = st.addPref
                    st.suff = st.addSuff
                    checkFloor(st.pref + st.suff)
                }
            }
            is TeamSuffs -> {
                val st = teams.getOrNull(l.id)
                if (st != null) {
                    st.suff = TextPlain.strip(l.text ?: "")
                    checkFloor(st.pref + st.suff)
                }
            }
            is TeamSuff -> {
                val st = teams.getOrNull(l.id)
                if (st != null) {
                    st.suff = TextPlain.strip(TextPlain.blob(l.data))
                    checkFloor(st.pref + st.suff)
                }
            }
            is TeamPrefs -> {
                val st = teams.getOrNull(l.id)
                if (st != null) {
                    st.pref = TextPlain.strip(l.text ?: "")
                    checkFloor(st.pref + st.suff)
                }
            }
            is TeamPref -> {
                val st = teams.getOrNull(l.id)
                if (st != null) {
                    st.pref = TextPlain.strip(TextPlain.blob(l.data))
                    checkFloor(st.pref + st.suff)
                }
            }
            is BossDef -> {
                bosses += ""
            }
            is BossAdd -> {
                val name = TextPlain.strip(TextPlain.blob(l.name))
                if (l.id in bosses.indices) bosses[l.id] = name
                if (inDungeon) Phases.bar(name, serverTick, ms)
            }
            is BossNames -> {
                val name = TextPlain.strip(l.text ?: "")
                if (l.id in bosses.indices) bosses[l.id] = name
                if (inDungeon) Phases.bar(name, serverTick, ms)
            }
            is BossName -> {
                val name = TextPlain.strip(TextPlain.blob(l.data))
                if (l.id in bosses.indices) bosses[l.id] = name
                if (inDungeon) Phases.bar(name, serverTick, ms)
            }
            is YouSense, is YouAt, is YouAtg, is YouAta, is YouLook, is YouLookd, is YouAngle -> {
                Pose.take(l)
                if (inDungeon && Pose.known) Phases.position(Pose.x, Pose.z, serverTick, ms)
            }
            is RoomPlaced, is RoomPuzzle, is DoorSeen, is DoorFloor -> Dungeon.take(l)
            else -> {}
        }
        Bus.post(l)
    }

    private fun checkFloor(combined: String) {
        if (!inDungeon || combined.isEmpty()) return
        DungeonState.readTabLine(combined)
        if ('(' !in combined) return
        val m = FLOOR_RE.find(combined) ?: return
        val f = m.groupValues[1].uppercase()
        if (f.isNotEmpty()) Run.floorIs(f)
    }
}
