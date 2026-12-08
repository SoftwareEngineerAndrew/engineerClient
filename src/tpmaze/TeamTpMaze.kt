package com.engineerclient.tpmaze

import com.adm.AdmMod.mc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.Setting
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.dungeon.puzzlesolvers.PuzzleSolvers
import com.adm.features.impl.render.ClickGUIModule
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.Colors
import com.adm.utils.network.webSocket
import com.adm.utils.render.*
import com.adm.utils.skyblock.LocationUtils
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.EngineerClient
import com.engineerclient.pov.PoseShare
import com.google.gson.*
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.world.entity.Relative
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.collections.ArrayDeque
import kotlin.math.*

private object MazePads {
    const val END = 28; const val START = 29; const val START_AREA = 7
    val F = intArrayOf(4,12,4,6,10,12,10,6,4,20,4,14,10,20,10,14,4,28,4,22,10,28,10,22,12,28,12,22,18,28,18,22,20,28,20,22,26,28,26,22,26,20,26,14,20,20,20,14,26,12,26,6,20,12,20,6,15,14,15,12)
    private val CX = intArrayOf(4, 4, 4, 12, 20, 20, 20); private val CZ = intArrayOf(6, 14, 22, 22, 22, 14, 6)
    fun fx(p: Int) = F[p * 2]; fun fz(p: Int) = F[p * 2 + 1]
    fun lx(p: Int) = fx(p) + if (p == END || fx(p) % 8 == 4) 1 else -1
    fun lz(p: Int) = fz(p) + if (fz(p) % 8 == 6) 1 else -1
    fun cell(p: Int) = if (p < 28) p / 4 else if (p == START) 7 else 8
    fun padsOf(c: Int) = c * 4 until c * 4 + 4
    fun label(p: Int) = when (p) { END -> "END"; START -> "START"; else -> "${cell(p) + 1}${if (fz(p) == CZ[cell(p)]) 'N' else 'S'}${if (fx(p) == CX[cell(p)]) 'W' else 'E'}" }
    fun regionAt(x: Double, z: Double): Int {
        for (c in 0..6) if (x >= CX[c] && x < CX[c] + 7 && z >= CZ[c] && z < CZ[c] + 7) return c
        return if (x in 11.0..19.99 && z in 4.0..13.49) 7 else if (x in 11.0..19.99 && z in 13.5..21.99) 8 else -1
    }
    fun landingAt(x: Double, z: Double) = (0..29).firstOrNull { abs(x - lx(it) - 0.5) < 0.05 && abs(z - lz(it) - 0.5) < 0.05 } ?: -1
    fun padUnder(x: Double, z: Double, reach: Double): Int {
        val r = when (val reg = regionAt(x, z)) { in 0..6 -> padsOf(reg); 7 -> START..START; 8 -> END..END; else -> return -1 }
        return r.minByOrNull { hypot(x - fx(it) - 0.5, z - fz(it) - 0.5) }?.takeIf { hypot(x - fx(it) - 0.5, z - fz(it) - 0.5) <= reach } ?: -1
    }
    fun aimMask(land: Int, yaw: Double): Int {
        val lxp = lx(land) + 0.5; val lzp = lz(land) + 0.5; val dx = -sin(Math.toRadians(yaw)); val dz = cos(Math.toRadians(yaw)); var m = 0
        for (p in 0..27) if (p != land) {
            val tx = lx(p) + 0.5 - lxp; val tz = lz(p) + 0.5 - lzp
            if (tx * dx + tz * dz > 0 && abs(((Math.toDegrees(atan2(-tx, tz)) - yaw) % 360 + 540) % 360 - 180) <= 0.5) m = m or (1 shl p)
        }
        return m
    }
}

private class MazeMap {
    private val partner = IntArray(30) { -1 }; private var sureMask = 0; private var exitPad = -1; private var candMask = (1 shl 28) - 1
    private val looks = LinkedHashMap<Int, Double>()
    fun partnerOf(p: Int) = partner[p].takeIf { it >= 0 }; fun known(p: Int) = partner[p] >= 0 || p == exitPad
    fun links(sureOnly: Boolean) = (0..29).filter { partner[it] > it && (!sureOnly || (sureMask and (1 shl it)) != 0) }.map { intArrayOf(it, partner[it]) }
    fun looks(): Map<Int, Double> = looks; val exit get() = exitPad.takeIf { it >= 0 }

    fun link(from: Int, to: Int, exact: Boolean = true): Boolean {
        if (from == to || from !in 0..29 || to !in 0..29 || from == MazePads.END) return false
        if (to == MazePads.END) return if (from >= 28 || exitPad == from || partner[from] >= 0) false else { exitPad = from; true }
        if (from == exitPad || to == exitPad) return false
        val fb = 1 shl from; val tb = 1 shl to
        if (partner[from] == to) return if (exact && (sureMask and fb) == 0) { sureMask = sureMask or fb or tb; true } else false
        if ((partner[from] >= 0 && (!exact || (sureMask and fb) != 0)) || (partner[to] >= 0 && (!exact || (sureMask and tb) != 0))) return false
        for (p in intArrayOf(from, to)) partner[p].takeIf { it >= 0 }?.let { q -> partner[q] = -1; sureMask = sureMask and (1 shl q).inv(); partner[p] = -1 }
        partner[from] = to; partner[to] = from; sureMask = if (exact) sureMask or fb or tb else sureMask and (fb or tb).inv()
        if (from < 28) candMask = candMask and fb.inv(); if (to < 28) candMask = candMask and tb.inv(); return true
    }

    fun teleport(ox: Double, oz: Double, land: Int, yaw: Double, exact: Boolean): Boolean {
        val origin = MazePads.regionAt(ox, oz)
        if (origin < 0 || hypot(ox - MazePads.lx(land) - 0.5, oz - MazePads.lz(land) - 0.5) < 1.5 || origin == MazePads.cell(land)) return false
        val from = if (origin == 7) MazePads.START else MazePads.padUnder(ox, oz, 1.2)
        if (land == MazePads.END) return from in 0..27 && link(from, MazePads.END, exact)
        val aimed = MazePads.aimMask(land, yaw) != 0; if (!aimed && origin != 7) return false
        var ch = aimed && look(land, yaw); if (from >= 0) ch = link(from, land, exact) or ch; return ch
    }

    fun look(land: Int, yaw: Double): Boolean {
        if (land !in 0..27 && land != MazePads.START) return false
        val on = MazePads.aimMask(land, yaw); if ((on and candMask) == 0 || looks.containsKey(land)) return false
        looks[land] = yaw; candMask = candMask and on; if (land < 28) candMask = candMask and (1 shl land).inv(); return true
    }

    fun candidatesMask(): Int {
        if (exitPad >= 0) return 1 shl exitPad; if (looks.isEmpty()) return 0
        var m = candMask; for (p in 0..27) if (partner[p] >= 0) m = m and (1 shl p).inv(); return m
    }
    val final get() = exitPad.takeIf { it >= 0 } ?: candidatesMask().let { if (it != 0 && (it and (it - 1)) == 0) Integer.numberOfTrailingZeros(it) else null }
    fun merge(links: List<IntArray>, exit: Int?, looks: Map<Int, Double>): Boolean {
        var ch = false; for (l in links) if (l.size == 2) ch = link(l[0], l[1]) or ch
        if (exit != null) ch = link(exit, MazePads.END) or ch; for ((l, y) in looks) ch = look(l, y) or ch; return ch
    }
}

object TeamTpMaze {
    private val dropdown = DropdownSetting("Team TP Maze", desc = "Settings for the shared TP Maze map. Added by engineerClient.")
    private val on = BooleanSetting("Team Maze Solver", true, desc = "One TP Maze map for the whole party: every pad pair anyone learns is shared with the party, teammates in the same cell are given different unused pads, and you're shown yours. Replaces ADM's TP Maze solver. Added by engineerClient.").withDependency { dropdown.value }
    private val tracer = BooleanSetting("Team Maze Tracer", true, desc = "A line to the pad you should take next.").withDependency { dropdown.value && on.value }
    private val labels = BooleanSetting("Team Maze Labels", true, desc = "Over each used pad, where it leads; over a teammate's next pad in your cell, their name.").withDependency { dropdown.value && on.value }
    private val nextColor = ColorSetting("Recommended Pad Color", Colors.MINECRAFT_YELLOW.withAlpha(.6f), true, desc = "The pad you should take next and the line to it, and the outlines while the answer could still be one of a few.").withDependency { dropdown.value && on.value }
    private val finalColor = ColorSetting("Known Answer Color", Colors.MINECRAFT_GREEN.withAlpha(.6f), true, desc = "The pad into the end once it's known, and the line to it.").withDependency { dropdown.value && on.value }
    private val usedColor = ColorSetting("Used Pad Color", Colors.MINECRAFT_RED.withAlpha(.35f), true, desc = "Pads the party already knows the way of.").withDependency { dropdown.value && on.value }
    private val mateColor = ColorSetting("Teammate Pad Color", Colors.MINECRAFT_AQUA.withAlpha(.45f), true, desc = "A teammate's next pad in your cell.").withDependency { dropdown.value && on.value }

    private const val ROOM = "Teleport Maze"
    private var map = MazeMap(); private var mazeRoom: DungeonRoom? = null; private var hasFrame = false
    private var ox = 0; private var oz = 0; private var axX = 0; private var axZ = 0; private var azX = 0; private var azZ = 0
    private var plan: Map<String, Int> = emptyMap(); private var where: Map<String, Int> = emptyMap()
    private var dirty = false; private var cooldown = 0; private var helloSent = false; private var connected = false; private var waiting = 0
    private val heard = HashSet<String>(); private val mates = HashSet<String>(); private val last = HashMap<Int, Vec3>()
    private var stale = true; private val seenNow = HashMap<String, Int>()
    private var padsRoom: DungeonRoom? = null; private var padsOx = 0; private var padsOz = 0
    private val padBoxes = arrayOfNulls<AABB>(30); private val padTops = arrayOfNulls<Vec3>(30); private val padAims = arrayOfNulls<Vec3>(30)
    private val padKind = IntArray(30); private val padOutlined = BooleanArray(30); private val padLabel = arrayOfNulls<String>(30); private val padLabelIsName = BooleanArray(30)
    private var minePad = -1; private var offIn = java.lang.ref.WeakReference<Any?>(null)
    private val self get() = mc.player?.name?.string ?: ""

    internal val socket = webSocket { onMessage { text -> mc.execute { EngineerClient.safely("team tp maze message") { receive(text) } } } }

    fun install() {
        val old = listOf("mazeDropDown", "tpMaze", "mazeColorOne", "mazeColorMultiple", "mazeColorVisited", "mazeShowTracer", "mazeTracerColor", "mazeReset")
            .mapNotNull { n -> runCatching { PuzzleSolvers::class.java.getDeclaredField("$n\$delegate").apply { isAccessible = true }.get(PuzzleSolvers) }.getOrNull() }.toSet()
        val ours = listOf(dropdown, on, tracer, labels, nextColor, finalColor, usedColor, mateColor); val s = PuzzleSolvers.settings
        if (old.isEmpty() || s.values.none { it in old }) ours.forEach(PuzzleSolvers::registerSetting) else {
            val rebuilt = LinkedHashMap<String, Setting<*>>(); var placed = false
            for ((k, v) in s) if (v in old) { if (!placed) { ours.forEach { rebuilt[it.name] = it }; placed = true } } else rebuilt[k] = v
            s.clear(); s.putAll(rebuilt)
        }
        on<LevelEvent.Load> { EngineerClient.safely("team tp maze reset") { reset() } }
        on<RoomEnterEvent> { EngineerClient.safely("team tp maze room") { room?.takeIf { it.data?.name == ROOM }?.let { enter(it) }; watchMates() } }
        on<TickEvent.End> { EngineerClient.safely("team tp maze tick") { tick() } }
        on<RenderExtractEvent> { EngineerClient.safely("team tp maze render") { render(this) } }
        SubscribeWhile.add(this, {
            if (offIn.get() !== mc.level) reset()
            DungeonUtils.currentRoom?.takeIf { it.data?.name == ROOM }?.let { enter(it) }; watchMates()
        }, { offIn = java.lang.ref.WeakReference(mc.level); EventBus.unsubscribe(MateMoves); disconnect() }) { on.value && PuzzleSolvers.enabled }
    }

    private object MateMoves {
        init {
            on<EntityEvent.Move> {
                if (!inMaze()) return@on
                val e = entity as? Player ?: return@on; if (e === mc.player || e.name.string !in mates) return@on
                val from = last.put(e.id, newPos) ?: return@on
                EngineerClient.safely("team tp maze teammate") { teleport(from.x, from.z, newPos.x, newPos.y, newPos.z, yRot.toDouble(), false) }
            }
        }
    }

    private fun watchMates() = if (mazeRoom != null && DungeonUtils.currentRoomName == ROOM) EventBus.subscribe(MateMoves) else EventBus.unsubscribe(MateMoves)

    @JvmStatic fun ownTeleport(packet: ClientboundPlayerPositionPacket) {
        val p = mc.player ?: return; val c = packet.change; val rel = packet.relatives
        val x = if (Relative.X in rel) p.x + c.position.x else c.position.x; val y = if (Relative.Y in rel) p.y + c.position.y else c.position.y; val z = if (Relative.Z in rel) p.z + c.position.z else c.position.z
        if (!inMaze()) return
        val yaw = if (Relative.Y_ROT in rel) p.yRot + c.yRot else c.yRot
        EngineerClient.safely("team tp maze teleport") { teleport(p.x, p.z, x, y, z, yaw.toDouble(), true) }
    }

    private fun active() = on.value && PuzzleSolvers.enabled && DungeonUtils.inDungeons && Puzzle.TP_MAZE.status != PuzzleStatus.Completed
    private fun inMaze() = DungeonUtils.currentRoomName == ROOM && mazeRoom != null && active()
    private fun reset() {
        map = MazeMap(); hasFrame = false; mazeRoom = null; plan = emptyMap(); where = emptyMap()
        dirty = false; cooldown = 0; heard.clear(); mates.clear(); last.clear(); stale = true
        padsRoom = null; minePad = -1; padKind.fill(0); padOutlined.fill(false); padLabel.fill(null)
        EventBus.unsubscribe(MateMoves); disconnect()
    }
    private fun enter(room: DungeonRoom) { mazeRoom = room; readFrame(room); if (active() && !connected) connect() }
    private fun connect() { val l = LocationUtils.lobbyId ?: return; socket.connect("${ClickGUIModule.webSocketUrl}$l"); connected = true; helloSent = false; waiting = 0 }
    private fun disconnect() { if (connected) socket.shutdown(); connected = false; helloSent = false; waiting = 0 }
    private fun readFrame(room: DungeonRoom): Boolean {
        val o = room.getRealCoords(BlockPos(0, 69, 0)); val x = room.getRealCoords(BlockPos(1, 69, 0)); val z = room.getRealCoords(BlockPos(0, 69, 1))
        if (o == BlockPos.ZERO || x == BlockPos.ZERO) return false
        ox = o.x; oz = o.z; axX = x.x - o.x; axZ = x.z - o.z; azX = z.x - o.x; azZ = z.z - o.z; hasFrame = true; return true
    }
    private fun rx(x: Double, z: Double) = (x - ox - 0.5) * axX + (z - oz - 0.5) * axZ + 0.5
    private fun rz(x: Double, z: Double) = (x - ox - 0.5) * azX + (z - oz - 0.5) * azZ + 0.5

    private fun teleport(fx: Double, fz: Double, x: Double, y: Double, z: Double, yaw: Double, exact: Boolean) {
        if (!hasFrame || abs(y - 69.5) > 0.01) return
        val land = MazePads.landingAt(rx(x, z), rz(x, z)); if (land < 0) return
        val dx = -sin(Math.toRadians(yaw)); val dz = cos(Math.toRadians(yaw))
        val ryaw = Math.toDegrees(atan2(-(dx * axX + dz * axZ), dx * azX + dz * azZ))
        if (map.teleport(rx(fx, fz), rz(fx, fz), land, ryaw, exact)) { dirty = true; stale = true }
    }

    private fun tick() {
        if (!active()) { if (connected && DungeonUtils.inDungeons && Puzzle.TP_MAZE.status == PuzzleStatus.Completed) disconnect(); return }
        val room = mazeRoom ?: return; if (!hasFrame && !readFrame(room)) return
        if (DungeonUtils.currentRoomName != ROOM) {
            if (where.isNotEmpty() || plan.isNotEmpty()) { plan = emptyMap(); where = emptyMap() }
            last.clear(); stale = true; send(); return
        }
        mates.clear(); for (t in DungeonUtils.dungeonTeammatesNoSelf) mates.add(t.name)
        val w = seenNow; w.clear()
        mc.player?.let { p -> MazePads.regionAt(rx(p.x, p.z), rz(p.x, p.z)).takeIf { it >= 0 }?.let { w[self] = it } }
        for (t in DungeonUtils.dungeonTeammatesNoSelf) {
            val e = t.entity ?: continue; if (t.isDead || t.name !in heard) continue
            MazePads.regionAt(rx(e.x, e.z), rz(e.x, e.z)).takeIf { it >= 0 }?.let { w[t.name] = it }
        }
        if (stale || w != where) { stale = false; where = HashMap(w); plan = computePlan(); buildView() }
        send()
    }

    private fun route(from: Int, goal: (Int) -> Boolean): Pair<Int, Int>? {
        val dist = IntArray(9) { -1 }; val first = IntArray(9); val q = ArrayDeque<Int>(); dist[from] = 0; q += from
        while (q.isNotEmpty()) {
            val c = q.removeFirst(); if (c != from && c in 0..6 && goal(c)) return first[c] to c
            for (p in if (c == 7) MazePads.START..MazePads.START else MazePads.padsOf(c)) {
                val next = MazePads.cell(map.partnerOf(p) ?: continue); if (dist[next] >= 0) continue
                dist[next] = dist[c] + 1; first[next] = if (c == from) p else first[c]; q += next
            }
        }
        return null
    }

    private fun computePlan(): Map<String, Int> {
        val out = HashMap<String, Int>(); val fin = map.final; val candMask = map.candidatesMask(); var finCells = 0
        for (p in 0..27) if ((candMask and (1 shl p)) != 0) finCells = finCells or (1 shl MazePads.cell(p))
        var claimed = 0; val open = ArrayList<Pair<String, Int>>()
        for ((name, r) in where) when { r == 7 -> out[name] = MazePads.START; r in 0..6 && fin != null && MazePads.cell(fin) == r -> out[name] = fin; r in 0..6 -> open += name to r }
        val needDetour = ArrayList<Pair<String, Int>>()
        for ((cell, names) in open.groupBy({ it.second }, { it.first }).toSortedMap()) {
            val here = MazePads.padsOf(cell).filter { (candMask and (1 shl it)) != 0 }.toMutableList()
            val routePad = if ((finCells and (1 shl cell).inv()) != 0) route(cell) { (finCells and (1 shl it)) != 0 }?.first else null
            val fresh = MazePads.padsOf(cell).filter { !map.known(it) && (candMask and (1 shl it)) == 0 }.toMutableList()
            for (name in names.sorted()) when {
                here.isNotEmpty() -> here.removeAt(0).let { out[name] = it; claimed = claimed or (1 shl it) }
                routePad != null -> out[name] = routePad
                fresh.isNotEmpty() -> fresh.removeAt(0).let { out[name] = it; claimed = claimed or (1 shl it) }
                else -> needDetour += name to cell
            }
        }
        val sent = IntArray(7)
        for ((name, cell) in needDetour.sortedBy { it.first }) {
            val way = route(cell) { c -> c != cell && MazePads.padsOf(c).count { !map.known(it) && (claimed and (1 shl it)) == 0 } > sent[c] }
            out[name] = if (way != null) { sent[way.second]++; way.first }
            else MazePads.padsOf(cell).firstOrNull { !map.known(it) } ?: MazePads.padsOf(cell).firstOrNull { map.partnerOf(it) != MazePads.START } ?: MazePads.padsOf(cell).first()
        }
        return out
    }

    private fun buildView() {
        minePad = plan[self] ?: -1; val myCell = where[self]; val fin = map.final; val candMask = map.candidatesMask()
        val outline = fin == null && Integer.bitCount(candMask) in 1..4
        padKind.fill(0); padOutlined.fill(false); padLabel.fill(null)
        for ((name, pad) in plan.entries.sortedBy { it.key }) if (name != self && where[name] == myCell && pad != minePad) padLabel[pad] = padLabel[pad]?.let { "$it, $name" } ?: name
        for (p in 0..29) {
            val isName = padLabel[p] != null; padLabelIsName[p] = isName
            padKind[p] = when { p == fin -> 1; p == minePad -> 2; isName -> 3; map.known(p) && p < 28 -> 4; else -> 0 }
            if (outline && p < 28 && (candMask and (1 shl p)) != 0) padOutlined[p] = true
            if (!isName && p < 28 && p != minePad) padLabel[p] = map.partnerOf(p)?.let { q -> "→ ${if (q == MazePads.START) "start" else MazePads.label(q)}" }
        }
    }

    private fun send() {
        if (connected && !socket.connected && ++waiting > 200) connect()
        if (connected && (socket.connected || PoseShare.linkedCount > 0)) {
            if (socket.connected) waiting = 0
            if (cooldown > 0) cooldown--
            else if (!helloSent) { helloSent = socket.send(message(true)); if (helloSent) dirty = false else cooldown = 10 }
            else if (dirty) {
                if (map.links(true).isEmpty() && map.exit == null && map.looks().isEmpty()) dirty = false
                else if (socket.send(message(false))) { dirty = false; cooldown = 4 } else cooldown = 10
            }
        }
    }

    private fun message(hello: Boolean) = JsonObject().apply {
        addProperty("ecTpMaze", 1); addProperty("from", self)
        if (hasFrame) add("at", JsonArray().apply { add(ox); add(oz) })
        if (hello) addProperty("hello", true)
        add("links", JsonArray().apply { map.links(true).forEach { l -> add(JsonArray().apply { add(l[0]); add(l[1]) }) } })
        map.exit?.let { addProperty("exit", it) }
        add("looks", JsonArray().apply { map.looks().forEach { (l, y) -> add(JsonArray().apply { add(l); add(round(y * 100) / 100.0) }) } })
    }.toString()

    private fun receive(text: String) {
        val o = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return
        if (o.get("ecTpMaze")?.asInt != 1) return
        val from = o.get("from")?.asString ?: return; if (from == self || DungeonUtils.dungeonTeammates.none { it.name == from }) return
        heard += from; val at = o.getAsJsonArray("at")
        if (at != null && hasFrame && (at.size() != 2 || at[0].asInt != ox || at[1].asInt != oz)) return
        val links = o.getAsJsonArray("links")?.mapNotNull { e -> e.asJsonArray.takeIf { it.size() == 2 }?.let { intArrayOf(it[0].asInt, it[1].asInt) } }.orEmpty()
        val looks = o.getAsJsonArray("looks")?.mapNotNull { e -> e.asJsonArray.takeIf { it.size() == 2 }?.let { it[0].asInt to it[1].asDouble } }?.toMap().orEmpty()
        if (map.merge(links, o.get("exit")?.asInt, looks)) { dirty = true; stale = true }
        if (o.get("hello")?.asBoolean == true) dirty = true
    }

    private fun render(event: RenderExtractEvent) {
        if (!active() || DungeonUtils.currentRoomName != ROOM) return
        val room = mazeRoom ?: return
        if (padsRoom !== room || padsOx != ox || padsOz != oz) {
            for (p in 0..29) {
                val b = room.getRealCoords(BlockPos(MazePads.fx(p), 69, MazePads.fz(p)))
                padBoxes[p] = AABB(b.x.toDouble(), b.y.toDouble(), b.z.toDouble(), b.x + 1.0, b.y + 0.8125, b.z + 1.0)
                padTops[p] = Vec3(b.x + 0.5, b.y + 1.4125, b.z + 0.5); padAims[p] = Vec3(b.x + 0.5, b.y + 0.8125, b.z + 0.5)
            }
            padsRoom = room; padsOx = ox; padsOz = oz
        }
        val showLabels = labels.value
        for (p in 0..29) {
            val box = padBoxes[p] ?: continue
            when (padKind[p]) { 1 -> event.drawFilledBox(box, finalColor.value, false); 2 -> event.drawFilledBox(box, nextColor.value, false); 3 -> event.drawFilledBox(box, mateColor.value, false); 4 -> event.drawFilledBox(box, usedColor.value, true) }
            if (padOutlined[p]) event.drawWireFrameBox(box, nextColor.value, 2f, false)
            if (showLabels) padLabel[p]?.let { event.drawText(it, padTops[p]!!, if (padLabelIsName[p]) 1f else 0.8f, !padLabelIsName[p]) }
        }
        if (tracer.value && minePad >= 0) padAims[minePad]?.let { event.drawTracer(it, if (padKind[minePad] == 1) finalColor.value else nextColor.value, false) }
    }
}
