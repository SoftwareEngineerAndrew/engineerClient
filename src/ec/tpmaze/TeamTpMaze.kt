package com.engineerclient.tpmaze

import com.engineerclient.EngineerClient
import com.engineerclient.pov.PoseShare
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import adm.ec.AdmMod.mc
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.Setting
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.events.EntityEvent
import adm.ec.events.LevelEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.RoomEnterEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.EventBus
import adm.ec.events.core.SubscribeWhile
import adm.ec.events.core.on
import adm.ec.skyblock.DungeonRoom
import adm.ec.features.impl.dungeon.puzzlesolvers.PuzzleSolvers
import adm.ec.features.impl.render.ClickGUIModule
import adm.ec.utils.Color.Companion.withAlpha
import adm.ec.utils.Colors
import adm.ec.utils.network.WebSocketConnection
import adm.ec.utils.network.webSocket
import adm.ec.utils.render.drawText
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.engineerclient.render.overlay.OverlayTracer
import adm.ec.skyblock.LocationUtils
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.Puzzle
import adm.ec.skyblock.PuzzleStatus
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.world.entity.Relative
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

// Team TP Maze on ADM Puzzle Solvers: one shared maze map so a stacked party splits pads. Pad pairs into shared MazeMap in pad numbers
// (rotation-independent, MazePads): own tps (from pad, landing pad, landing yaw always faces final pad), teammates' tps seen (guess until
// their client says), other clients' maps via party link (OdinLink) then ADM websocket. Socket = ADM lobby channel beside map sync;
// msgs lack fields ADM map/Melody read -> their handlers drop them. msg = sender's whole map (<=15 pairs) on change; joiner asks all.
// MazePlan: final pad once in its cell; known path to it; else unused pad of your cell split by name among participating teammates;
// else known pads to nearest cell w/ unused. ADM TP Maze solver disabled (TpMazeRenderMixin), settings replaced in place
object TeamTpMaze {
    private val dropdown = DropdownSetting("Team TP Maze", desc = "Settings for the shared TP Maze map. Added by engineerClient.")
    private val on = BooleanSetting("Team Maze Solver", true,
        desc = "One TP Maze map for the whole party: every pad pair anyone learns is shared with the party, teammates in the same cell are given different unused pads, and you're shown yours. Replaces ADM's TP Maze solver. Added by engineerClient.").withDependency { dropdown.value }
    private val tracer = BooleanSetting("Team Maze Tracer", true, desc = "A line to the pad you should take next.").withDependency { dropdown.value && on.value }
    private val labels = BooleanSetting("Team Maze Labels", true,
        desc = "Over each used pad, where it leads; over a teammate's next pad in your cell, their name.").withDependency { dropdown.value && on.value }
    // ADM saves colours by setting name: renamed so new defaults override old saved ones
    private val nextColor = ColorSetting("Recommended Pad Color", Colors.MINECRAFT_YELLOW.withAlpha(.6f), true,
        desc = "The pad you should take next and the line to it, and the outlines while the answer could still be one of a few.").withDependency { dropdown.value && on.value }
    private val finalColor = ColorSetting("Known Answer Color", Colors.MINECRAFT_GREEN.withAlpha(.6f), true,
        desc = "The pad into the end once it's known, and the line to it.").withDependency { dropdown.value && on.value }
    private val usedColor = ColorSetting("Used Pad Color", Colors.MINECRAFT_RED.withAlpha(.35f), true,
        desc = "Pads the party already knows the way of.").withDependency { dropdown.value && on.value }
    private val mateColor = ColorSetting("Teammate Pad Color", Colors.MINECRAFT_AQUA.withAlpha(.45f), true,
        desc = "A teammate's next pad in your cell.").withDependency { dropdown.value && on.value }

    private const val ROOM = "Teleport Maze"
    private const val FRAME_TOP = 0.8125 // end-portal frame top
    private const val LANDING_Y = 69.5
    // standing-on radius from frame middle; recordings: within 1.0 when on top
    private const val REACH = 1.2

    private var map = MazeMap()
    private var frame: RoomFrame? = null
    private var mazeRoom: DungeonRoom? = null
    private var plan: Map<String, MazePlan.Advice> = emptyMap()
    private var where: Map<String, Int> = emptyMap()
    private var dirty = false
    private var cooldown = 0
    private var helloSent = false
    private var connected = false
    private var waiting = 0
    private const val RETRY = 200 // ticks unopened socket before re-asking
    private const val SEND_AGAIN = 10 // ticks before retrying msg neither link nor socket took
    // teammates heard on channel: only they get pads (others wouldn't see theirs)
    private val heard = HashSet<String>()
    private val mates = HashSet<String>()
    private val last = HashMap<Int, Vec3>()
    private var stale = true
    private val seenNow = HashMap<String, Int>()

    private var padsFrame: RoomFrame? = null
    private var padsRoom: DungeonRoom? = null
    private val padBoxes = arrayOfNulls<AABB>(30)
    private val padTops = arrayOfNulls<Vec3>(30)
    private val padAims = arrayOfNulls<Vec3>(30)
    private const val NONE = 0
    private const val FINAL = 1
    private const val NEXT = 2
    private const val MATE = 3
    private const val USED = 4
    private val padKind = IntArray(30)
    private val padOutlined = BooleanArray(30)
    private val padLabel = arrayOfNulls<String>(30)
    private val padLabelIsName = BooleanArray(30)
    private var minePad = -1
    // bumped whenever pad boxes / kinds / outlines change (placePads, buildView, reset): retained pads layer's content version
    private var padsVer = 0L
    private val padsLayer = OverlayLayer(OverlayOwner.TEAM_TP_MAZE, "pads")
    private val tracerLayer = OverlayTracer(OverlayOwner.TEAM_TP_MAZE, "tracer")

    internal var socket: WebSocketConnection? = null

    private val self: String get() = mc.player?.name?.string ?: ""
    // world switched off in; missed world load since -> start over
    private var offIn = java.lang.ref.WeakReference<Any?>(null)

    fun install() {
        replaceCoreSettings(listOf(dropdown, on, tracer, labels, nextColor, finalColor, usedColor, mateColor))
        on<LevelEvent.Load> { EngineerClient.safely("team tp maze reset") { reset() } }
        on<RoomEnterEvent> { EngineerClient.safely("team tp maze room") { room?.takeIf { it.data?.name == ROOM }?.let { enter(it) }; watchMates() } }
        // gates: tick() and render() do nothing outside a dungeon (active() includes inDungeons; tick's off-branch needs it too)
        on<TickEvent.End> { if (DungeonUtils.inDungeons) EngineerClient.safely("team tp maze tick") { tick() } }
        on<RenderExtractEvent> { if (DungeonUtils.inDungeons) EngineerClient.safely("team tp maze render") { render(this) } }
        SubscribeWhile.add(this, onChange = {
            if (on.value && PuzzleSolvers.enabled) {
                if (offIn.get() !== mc.level) reset()
                DungeonUtils.currentRoom?.takeIf { it.data.name == ROOM }?.let { enter(it) }
                watchMates()
            } else {
                offIn = java.lang.ref.WeakReference(mc.level)
                EventBus.unsubscribeOwner(MateMoves)
                disconnect()
            }
        }) { on.value && PuzzleSolvers.enabled }
    }

    private object MateMoves {
        init {
            on<EntityEvent.Move> {
                if (!DungeonUtils.inDungeons || !inMaze()) return@on
                val e = entity as? Player ?: return@on
                if (e === mc.player || e.name.string !in mates) return@on
                val from = last.put(e.id, newPos) ?: return@on
                EngineerClient.safely("team tp maze teammate") { teleport(from.x, from.z, newPos.x, newPos.y, newPos.z, e.yRot.toDouble(), exact = false) }
            }
        }
    }

    // room changes only via RoomEnterEvent/world load -> listener on whenever inMaze() can hold
    private fun watchMates() {
        if (mazeRoom != null && DungeonUtils.currentRoom?.name == ROOM) EventBus.subscribeOwner(MateMoves) else EventBus.unsubscribeOwner(MateMoves)
    }

    // TpMazeTeleportMixin, client thread, before game moves us (origin still known)
    @JvmStatic
    fun ownTeleport(packet: ClientboundPlayerPositionPacket) {
        val p = mc.player ?: return
        val c = packet.change; val rel = packet.relatives
        val x = if (Relative.X in rel) p.x + c.position.x else c.position.x
        val y = if (Relative.Y in rel) p.y + c.position.y else c.position.y
        val z = if (Relative.Z in rel) p.z + c.position.z else c.position.z
        if (!inMaze()) {
            if (kotlin.math.abs(y - LANDING_Y) < 0.01 && DungeonUtils.inDungeons) log("skipped: room ${DungeonUtils.currentRoom?.name}, maze ${mazeRoom != null}, active ${active()}")
            return
        }
        val yaw = if (Relative.Y_ROT in rel) p.yRot + c.yRot else c.yRot
        EngineerClient.safely("team tp maze teleport") { teleport(p.x, p.z, x, y, z, yaw.toDouble(), exact = true) }
    }

    // ADM TP Maze setting names (solver off via TpMazeRenderMixin); ours take their place
    private val CORE_MAZE_NAMES = setOf("Teleport Maze", "TP Maze", "Maze Color One", "Maze Color Multiple", "Maze Color Visited", "Maze Show Tracer", "Maze Tracer Color", "Reset Maze")

    private fun replaceCoreSettings(ours: List<Setting<*>>) {
        val realSettings = adm.ec.features.puzzles.PuzzleSolvers.settings
        val old = realSettings.filter { it.name in CORE_MAZE_NAMES }.toSet()
        if (old.isEmpty()) {
            for (s in ours) adm.ec.features.puzzles.PuzzleSolvers.registerSetting(s)
            return
        }
        val rebuilt = LinkedHashMap<String, Setting<*>>()
        var placed = false
        for (s in realSettings) {
            if (s in old) {
                if (!placed) {
                    for (o in ours) rebuilt[o.name] = o
                    placed = true
                }
                continue
            }
            rebuilt[s.name] = s
        }
        realSettings.clear()
        realSettings.addAll(rebuilt.values)
    }

    private fun isMazeCompleted(): Boolean =
        DungeonUtils.puzzles.firstOrNull { it.displayName.equals(ROOM, ignoreCase = true) }?.status == PuzzleStatus.Completed

    private fun active(): Boolean = on.value && PuzzleSolvers.enabled && DungeonUtils.inDungeons && !isMazeCompleted()

    private fun inMaze(): Boolean = DungeonUtils.currentRoom?.name == ROOM && mazeRoom != null && active()

    private fun reset() {
        map = MazeMap(); frame = null; mazeRoom = null; plan = emptyMap(); where = emptyMap()
        dirty = false; cooldown = 0; heard.clear(); mates.clear(); last.clear(); stale = true
        padsFrame = null; padsRoom = null; minePad = -1; padKind.fill(NONE); padOutlined.fill(false); padLabel.fill(null)
        padsVer++
        EventBus.unsubscribeOwner(MateMoves)
        disconnect()
    }

    private fun enter(room: DungeonRoom) {
        mazeRoom = room
        frameOf(room)?.let { f -> if (frame?.sameAs(f) != true) frame = f }
        if (active() && !connected) connect()
    }

    private fun connect() {
        val lobby = LocationUtils.lobbyId.takeIf { it.isNotEmpty() } ?: return
        val wsUrl = ClickGUIModule.hypixelApiUrl
        if (wsUrl.isEmpty()) return
        socket?.close()
        socket = webSocket(
            url = "$wsUrl$lobby",
            onMessage = { text -> mc.execute { EngineerClient.safely("team tp maze message") { this@TeamTpMaze.receive(text) } } },
        )
        connected = true; helloSent = false; waiting = 0
    }

    private fun disconnect() {
        if (connected) socket?.close()
        socket = null
        connected = false; helloSent = false; waiting = 0
    }

    // frame from 3 blocks; all zero until ADM finds room corner + turn
    private fun frameOf(room: DungeonRoom): RoomFrame? {
        val o = room.getRealCoords(BlockPos(0, 69, 0))
        val x = room.getRealCoords(BlockPos(1, 69, 0))
        val z = room.getRealCoords(BlockPos(0, 69, 1))
        if (o == BlockPos.ZERO || x == BlockPos.ZERO) return null
        return RoomFrame(o.x, o.z, x.x - o.x, x.z - o.z, z.x - o.x, z.z - o.z)
    }

    // pad tp iff lands on landing cell middle at slab height and faces a pad, or into end. exact = own; teammate's seen = guess
    private fun teleport(fromX: Double, fromZ: Double, x: Double, y: Double, z: Double, yaw: Double, exact: Boolean) {
        val f = frame ?: return log("no frame: to %.2f %.2f %.2f".format(x, y, z))
        if (kotlin.math.abs(y - LANDING_Y) > 0.01) return
        val (rx, rz) = f.toRoom(x, z).let { it[0] to it[1] }
        val land = MazePads.landingAt(rx, rz)
        val (ox, oz) = f.toRoom(fromX, fromZ).let { it[0] to it[1] }
        if (land < 0) return log("no landing: room %.2f %.2f from %.2f %.2f".format(rx, rz, ox, oz))
        val changed = map.teleport(ox, oz, land, f.yawToRoom(yaw), exact, REACH)
        log("${if (exact) "own" else "mate"} %s -> %s yaw %.1f from %.2f %.2f: %s".format(
            MazePads.padUnder(ox, oz, REACH).let { if (it >= 0) MazePads.label(it) else "?" }, MazePads.label(land), f.yawToRoom(yaw), ox, oz, if (changed) "recorded" else "nothing new"))
        if (changed) { dirty = true; stale = true }
    }

    private fun log(s: String) = com.engineerclient.debug.EcLog.log("TPMAZE", s)

    private fun tick() {
        if (!active()) { if (connected && DungeonUtils.inDungeons && isMazeCompleted()) disconnect(); return }
        val room = mazeRoom ?: return
        if (frame == null) frame = frameOf(room) ?: return
        val f = frame!!
        if (DungeonUtils.currentRoom?.name != ROOM) {
            if (where.isNotEmpty() || plan.isNotEmpty()) { plan = emptyMap(); where = emptyMap() }
            last.clear(); stale = true; send(); return
        }
        mates.clear()
        for (t in DungeonUtils.dungeonTeammatesNoSelf) mates.add(t.name)
        val w = seenNow
        w.clear()
        mc.player?.let { p -> f.toRoom(p.x, p.z).let { r -> MazePads.regionAt(r[0], r[1]).takeIf { it >= 0 }?.let { w[self] = it } } }
        for (t in DungeonUtils.dungeonTeammatesNoSelf) {
            val e = t.entity ?: continue
            if (t.isDead || t.name !in heard) continue
            f.toRoom(e.x, e.z).let { r -> MazePads.regionAt(r[0], r[1]).takeIf { it >= 0 }?.let { w[t.name] = it } }
        }
        if (stale || w != where) {
            stale = false
            where = HashMap(w)
            plan = MazePlan.plan(map, where)
            buildView()
        }
        send()
    }

    private fun buildView() {
        val mine = plan[self]
        val myCell = where[self]
        val fin = map.final
        val maybe = map.candidates()
        val outline = fin == null && maybe.size <= 4
        minePad = mine?.pad ?: -1
        padsVer++
        padKind.fill(NONE)
        padOutlined.fill(false)
        padLabel.fill(null)
        for ((name, a) in plan.entries.sortedBy { it.key }) {
            if (name == self || where[name] != myCell || a.pad == minePad) continue
            padLabel[a.pad] = padLabel[a.pad]?.let { "$it, $name" } ?: name
        }
        for (p in 0 until 30) {
            padLabelIsName[p] = padLabel[p] != null
            padKind[p] = when {
                p == fin -> FINAL
                p == minePad -> NEXT
                padLabelIsName[p] -> MATE
                map.known(p) && p < 28 -> USED
                else -> NONE
            }
            if (outline && p in maybe) padOutlined[p] = true
            if (!padLabelIsName[p] && p < 28 && p != minePad)
                padLabel[p] = map.partnerOf(p)?.let { q -> "→ ${if (q == MazePads.START) "start" else MazePads.label(q)}" }
        }
    }

    private fun placePads(room: DungeonRoom) {
        val f = frame
        if (padsRoom === room && padsFrame === f) return
        for (p in 0 until 30) {
            val b = room.getRealCoords(BlockPos(MazePads.FRAMES[p][0], 69, MazePads.FRAMES[p][1]))
            padBoxes[p] = AABB(b.x.toDouble(), b.y.toDouble(), b.z.toDouble(), b.x + 1.0, b.y + FRAME_TOP, b.z + 1.0)
            padTops[p] = Vec3(b.x + 0.5, b.y + FRAME_TOP + 0.6, b.z + 0.5)
            padAims[p] = Vec3(b.x + 0.5, b.y + FRAME_TOP, b.z + 0.5)
        }
        padsRoom = room
        padsFrame = f
        padsVer++
    }

    private fun send() {
        // websocket: hello once open (all answer w/ map), then map on change
        val ws = socket
        val wsOpen = ws?.isOpen == true
        if (connected && !wsOpen && ++waiting > RETRY) connect()
        // party link (OdinLink) first: works w/ socket down
        val linked = PoseShare.linkedCount > 0
        if (connected && (wsOpen || linked)) {
            if (wsOpen) waiting = 0
            if (cooldown > 0) cooldown--
            else if (!helloSent) {
                if (wsOpen && ws != null) { ws.send(message(hello = true)); helloSent = true; dirty = false }
                else cooldown = SEND_AGAIN
            } else if (dirty) {
                if (map.links(sureOnly = true).isEmpty() && map.exit == null && map.looks().isEmpty()) dirty = false
                else if (wsOpen && ws != null) { ws.send(message(hello = false)); dirty = false; cooldown = 4 }
                else cooldown = SEND_AGAIN
            }
        }
    }

    // no "playerName"/"username"/"roomName" keys -> ADM map + Melody handlers drop it
    private fun message(hello: Boolean): String {
        val o = JsonObject()
        o.addProperty("ecTpMaze", 1)
        o.addProperty("from", self)
        frame?.anchor?.let { a -> o.add("at", JsonArray().apply { add(a[0]); add(a[1]) }) }
        if (hello) o.addProperty("hello", true)
        o.add("links", JsonArray().apply { for (l in map.links(sureOnly = true)) add(JsonArray().apply { add(l[0]); add(l[1]) }) })
        map.exit?.let { o.addProperty("exit", it) }
        o.add("looks", JsonArray().apply { for ((land, yaw) in map.looks()) add(JsonArray().apply { add(land); add(Math.round(yaw * 100) / 100.0) }) })
        return o.toString()
    }

    private fun receive(text: String) {
        val o = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return
        if (o.get("ecTpMaze")?.asInt != 1) return
        val from = o.get("from")?.asString ?: return
        if (from == self || DungeonUtils.dungeonTeammates.none { it.name == from }) return
        heard += from
        val at = o.getAsJsonArray("at")
        val anchor = frame?.anchor
        if (at != null && anchor != null && (at.size() != 2 || at[0].asInt != anchor[0] || at[1].asInt != anchor[1])) return
        val links = o.getAsJsonArray("links")?.mapNotNull { e -> e.asJsonArray.takeIf { it.size() == 2 }?.let { intArrayOf(it[0].asInt, it[1].asInt) } }.orEmpty()
        val exit = o.get("exit")?.asInt
        val looks = o.getAsJsonArray("looks")?.mapNotNull { e -> e.asJsonArray.takeIf { it.size() == 2 }?.let { it[0].asInt to it[1].asDouble } }?.toMap().orEmpty()
        if (map.merge(links, exit, looks)) { dirty = true; stale = true }
        if (o.get("hello")?.asBoolean == true) dirty = true
    }

    private fun render(event: RenderExtractEvent) {
        if (!active() || DungeonUtils.currentRoom?.name != ROOM) return
        val room = mazeRoom ?: return
        placePads(room)
        val showLabels = labels.value
        val key = OverlayKeys.versioned(
            OverlayKeys.L_TEAM_TP_MAZE, padsVer, OverlayKeys.pack(finalColor.value.rgba, nextColor.value.rgba), OverlayKeys.pack(mateColor.value.rgba, usedColor.value.rgba),
        )
        padsLayer.draw(event, key) { batch ->
            for (p in 0 until 30) {
                val box = padBoxes[p] ?: continue
                when (padKind[p]) {
                    FINAL -> batch.filled(box, finalColor.value, false)
                    NEXT -> batch.filled(box, nextColor.value, false)
                    MATE -> batch.filled(box, mateColor.value, false)
                    USED -> batch.filled(box, usedColor.value, true)
                }
                if (padOutlined[p]) batch.outline(box, nextColor.value, 2f, false)
            }
        }
        if (showLabels) for (p in 0 until 30) {
            if (padBoxes[p] == null) continue
            padLabel[p]?.let { text ->
                if (padLabelIsName[p]) adm.ec.utils.render.drawText(text, padTops[p]!!, 1f, false) else adm.ec.utils.render.drawText(text, padTops[p]!!, 0.8f, true)
            }
        }
        if (tracer.value && minePad >= 0) padAims[minePad]?.let { tracerLayer.draw(event, it, if (padKind[minePad] == FINAL) finalColor.value else nextColor.value, false) }
    }
}
