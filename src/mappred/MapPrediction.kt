package com.engineerclient.mappred

import com.engineerclient.EngineerClient
import com.engineerclient.lcm.LcmStyle
import com.adm.AdmMod.mc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.events.CheckmarkUpdateEvent
import com.adm.events.LevelEvent
import com.adm.events.MapUpdateEvent
import com.adm.events.MessageEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.features.impl.dungeon.map.DungeonMap
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.DoorType
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.utils.Color
import com.adm.utils.Color.Companion.darker
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

// ADM Dungeon Map prediction F1-F7/M1-M7: RoomNet (4 sizes, trained on all recorded maps/floor) + FloorRules, whole map per pass; F4-F6 incl. puzzle column east of grid (puzzle or nothing).
// "?" tile colours by class chance (purple puzzle, orange trap, yellow miniboss, red blood, pink fairy, >= Min Chance; grey rest = normal); tile behind blood door = blood room as itself.
// Split Contents: per door side puzzles/trap/yellow/blood + ~rooms; Split Secrets: room avgs fitted to tab total (MapPredictor.splitSecrets), display only, never steers.
// Per-kind sliders: Dead End (always from ALWAYS_DEAD_END%) -> ADM guess tile; Blood&Fairy -> room colour; Big Room/1x1 -> grey at size; Door -> ADM door spots (black->blood, red blood, pink fairy).
// Endgame: when tab secret total leaves one layout, last rooms drawn in full w/ names. Recomputed on worker thread on map change. Uses map only, never world scan of unseen rooms.
// Settings registered into ADM DungeonMap module, saved with it. render() called by MapRenderer (replaces ADM drawUnknowns) and LcmStyle (lcm=true). certainDoors() read by DoorHighlight.
object MapPrediction {

    private enum class Mode { ADM, BASIC, OFF }

    private val mode = SelectorSetting("Room Prediction", Mode.ADM,
        desc = "ADM: unknown rooms coloured by their chances, from the rules every recorded map of the floor follows, updated as rooms open. Basic: a simple guess. Off: no guesses, every unknown tile in the unknown room colour (the blood room behind a blood door still shows). Added by engineerClient.")
    private val on: Boolean get() = mode.value == Mode.ADM
    private val off: Boolean get() = mode.value == Mode.OFF

    private val engine = SelectorSetting("Prediction Engine", RoomNet.Size.BEST,
        desc = "Best is the most exact; Balanced, Fast and Fastest take less time per room.").withDependency { on }

    // AMap reads this so both use one net size -> one loaded.
    @JvmStatic val netSize: RoomNet.Size get() = engine.value
    private val splitText = BooleanSetting("Split Contents", true,
        desc = "On each \"?\" behind a door: what that side of the map holds (puzzles P, trap T, yellow Y, blood B; a letter shows when it's more likely there than not) and about how many rooms.").withDependency { on }
    private val splitSecrets = BooleanSetting("Split Secrets", true,
        desc = "With Split Contents: about how many secrets that side of the map holds (blue), from the rooms it probably has and, once you've found a secret, the dungeon's secret total. Only a guess; it doesn't change the room prediction.").withDependency { on && splitText.value }
    private val chances = BooleanSetting("Show Chances", false,
        desc = "The most likely special room's chance on each \"?\" tile.").withDependency { on }
    private val minChance = NumberSetting("Min Chance", 0.3f, 0.1..0.9, 0.05f,
        desc = "A room type shows on a \"?\" tile only from this chance up.").withDependency { on }
    private val deadEndDropdown = DropdownSetting("Dead End Prediction",
        desc = "Tiles that are probably a puzzle, trap, yellow or rare room (a 1x1 dead end; blood and fairy have their own) drawn as ADM's guess tile: the types it can be, in their colours, with a \"?\".").withDependency { on }
    private val deadEndChance = NumberSetting("Dead End Chance", 60, 0..100, 1, unit = "%",
        desc = "How sure the prediction has to be that a tile is a puzzle, trap, yellow or rare 1x1 before it gets ADM's guess tile. From $ALWAYS_DEAD_END% it always does, whatever this is set to.").withDependency { on && deadEndDropdown.value }
    private val bloodFairyDropdown = DropdownSetting("Blood & Fairy Prediction",
        desc = "Tiles that are probably the blood room or the fairy room drawn as a guess tile in its colour (red, pink) with a \"?\".").withDependency { on }
    private val bloodFairyChance = NumberSetting("Blood & Fairy Chance", 60, 0..100, 1, unit = "%",
        desc = "How sure the prediction has to be that a tile is blood or the fairy room before it's marked.").withDependency { on && bloodFairyDropdown.value }
    private val bigDropdown = DropdownSetting("Big Room Prediction",
        desc = "A big room the prediction is sure of drawn greyed out at its whole size.").withDependency { on }
    private val bigChance = NumberSetting("Big Room Chance", 70, 0..100, 1, unit = "%",
        desc = "How sure the prediction has to be of a big room's size and place before it's drawn.").withDependency { on && bigDropdown.value }
    private val oneDropdown = DropdownSetting("1x1 Room Prediction",
        desc = "A tile the prediction is sure is a normal 1x1 room (not a dead end, so not a puzzle, trap or yellow) drawn greyed out, like the big rooms.").withDependency { on }
    private val oneChance = NumberSetting("1x1 Room Chance", 70, 0..100, 1, unit = "%",
        desc = "How sure the prediction has to be that a tile is a normal 1x1 room before it's drawn.").withDependency { on && oneDropdown.value }
    private val doorDropdown = DropdownSetting("Door Prediction",
        desc = "Doors between rooms nobody has opened yet, where the prediction is sure of them: black on the way to blood, red the blood door, pink where the fairy room opens.").withDependency { on }
    private val doorChance = NumberSetting("Door Chance", 70, 0..100, 1, unit = "%",
        desc = "How sure the prediction has to be of a door before it's drawn.").withDependency { on && doorDropdown.value }
    private val exactRooms = BooleanSetting("Exact Last Rooms", true,
        desc = "Once the secrets the tab list counts leave only one way for the last rooms to be (their size, place and name: every room name comes up once a map), they're drawn in full with their name and secrets.").withDependency { on }
    private val exactOpacity = NumberSetting("Exact Last Rooms Opacity", 75, 0..100, 1, unit = "%",
        desc = "How solid the rooms Exact Last Rooms draws are (their names and secrets stay fully visible).").withDependency { on && exactRooms.value }

    private val colorsDropdown = DropdownSetting("Prediction Colors",
        desc = "The colours predicted rooms are drawn in. Off, they follow the map's own room colours (ADM's, or LCM Colors in LCM Style), darkened.").withDependency { on }
    private val customColors = BooleanSetting("Custom Prediction Colors", false,
        desc = "Draws predicted rooms in the colours below instead of the map's room colours, in ADM's look and LCM Style alike.").withDependency { on && colorsDropdown.value }
    // defaults: dtMap room colours darkened as dtMap guesses; grey for sure big/1x1
    private val predPuzzle = predColor("Puzzle", LcmStyle.darker(0xFF750085.toInt()), "a predicted puzzle room")
    private val predTrap = predColor("Trap", LcmStyle.darker(0xFFD87F33.toInt()), "a predicted trap room")
    private val predYellow = predColor("Yellow", LcmStyle.darker(0xFFFEDF00.toInt()), "a predicted yellow (miniboss) room")
    private val predRare = predColor("Rare", LcmStyle.darker(0xFFFFCB59.toInt()), "a predicted rare room")
    private val predBlood = predColor("Blood", LcmStyle.darker(0xFFFF0000.toInt()), "a predicted blood room")
    private val predFairy = predColor("Fairy", LcmStyle.darker(0xFFF4138B.toInt()), "a predicted fairy room")
    private val predRoom = predColor("Room", 0xFF555555.toInt(), "a big or 1x1 room the prediction is sure of")

    private fun predColor(type: String, default: Int, what: String) =
        ColorSetting("Predicted $type", Color(default), true, desc = "Custom Prediction Colors' colour for $what.")
            .withDependency { on && colorsDropdown.value && customColors.value }

    private fun custom(c: Int): Int? {
        if (!customColors.value) return null
        return when (c) {
            Cls.PUZZLE -> predPuzzle
            Cls.TRAP -> predTrap
            Cls.YELLOW -> predYellow
            Cls.RARE -> predRare
            Cls.BLOOD -> predBlood
            Cls.FAIRY -> predFairy
            else -> return null
        }.value.rgba
    }

    private val question = Identifier.fromNamespaceAndPath("engineerclient", "map/question.png")

    // Worker's result, published whole with one volatile write: readers take one snapshot, so prediction/view/key/names
    // always belong to the same pass (were 5 separate volatiles: a reader between writes mixed two passes).
    private class Published(val p: Prediction, val view: MapView, val key: String, val names: List<NamedRoom>?, val steered: List<NamedRoom>?)
    @Volatile private var published: Published? = null
    private val shown: Prediction? get() = published?.p
    // published.key != lastKey -> displayed prediction is for previous map (stale). lastKey: client thread only.
    private var lastKey = ""
    @Volatile private var mapChanged = false
    private val generation = AtomicInteger()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "engineerclient-map-prediction").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    // wither/blood doors seen this run; map stops showing kind once opened
    private val pathDoors = HashMap<Int, Byte>()

    private const val W = 6
    private const val TILE = 20
    private val ROOM: Int get() = if (lcm) 16 else com.engineerclient.mapicons.MapSizes.room()
    private const val ALWAYS_DEAD_END = 95
    // displays as 100% (rounded): from here drawn as exact room / exact name
    private const val SURE = 0.995f
    private val BIG_GREY = Color(85, 85, 85, 1f)

    fun install() {
        for (s in listOf(mode, engine, splitText, splitSecrets, chances, minChance, deadEndDropdown, deadEndChance, bloodFairyDropdown, bloodFairyChance, bigDropdown, bigChance, oneDropdown, oneChance, doorDropdown, doorChance, exactRooms, exactOpacity,
            colorsDropdown, customColors, predPuzzle, predTrap, predYellow, predRare, predBlood, predFairy, predRoom)) DungeonMap.registerSetting(s)
        // map changes flag; next tick updates once. Tab-only changes (puzzles, secrets) and room identification were caught
        // by a 20t poll; now by an input signature (inputsSig) checked per tick, old poll kept as A/B + shadow.
        on<MapUpdateEvent> { mapChanged = true }
        on<CheckmarkUpdateEvent> { mapChanged = true }
        on<TickEvent.End> {
            if (mc.player == null) return@on
            if (!Tw.events) {
                if (!mapChanged && (mc.level?.gameTime ?: 0L) % 20L != 0L) return@on
                mapChanged = false
                EngineerClient.safely("map prediction") { update() }
                return@on
            }
            val sig = inputsSig()
            if (mapChanged || sig != lastSig) {
                mapChanged = false
                lastSig = sig
                Tw.updates++
                EngineerClient.safely("map prediction") { update() }
            } else if (Tw.shadow && (mc.level?.gameTime ?: 0L) % 20L == 0L) {
                EngineerClient.safely("map prediction shadow") {
                    if (update()) {
                        Tw.mismatches++
                        if (Tw.mismatches <= 20) EngineerClient.logger.warn("[TickWave][MapPredictionShadow] 20t poll found a new map key no input signature change caught")
                    }
                }
            } else Tw.skipped++
        }
        on<LevelEvent.Load> { reset() }
        on<MessageEvent.Chat>(chat = com.adm.events.core.ChatKeys.exact("Starting in 1 second.")) { if (message == "Starting in 1 second.") startAt = System.currentTimeMillis() + 1000L }
        SubscribeWhile.add(this, { mapChanged = true }, ::reset) { DungeonMap.enabled }
    }

    object Tw {
        // A/B: off = old 20t poll
        @JvmField @Volatile var events = true
        @JvmField @Volatile var shadow = false
        @JvmField var updates = 0L
        @JvmField var skipped = 0L
        @JvmField var mismatches = 0L
    }

    private var lastSig = Long.MIN_VALUE

    // Everything view()/key read besides the map itself (MapUpdateEvent): rooms (DungeonRoom.version: type, data, tiles,
    // discovery), doors added (DoorScan), tab list (puzzles, secrets: HudVersions.tab bumps after each player info packet;
    // DungeonListener's stats task for that packet runs before it), floor/area, settings, Mimic steering.
    private fun inputsSig(): Long {
        var h = com.adm.features.impl.dungeon.map.tile.DungeonRoom.version.toLong()
        h = h * 31 + DungeonScan.doors.size
        h = h * 31 + com.engineerclient.adr.HudVersions.tab
        h = h * 31 + (DungeonUtils.floor?.ordinal ?: -1)
        h = h * 31 + (if (DungeonUtils.inClear) 1 else 0)
        h = h * 31 + mode.value.ordinal
        h = h * 31 + engine.value.ordinal
        h = h * 31 + (if (DungeonMap.enabled) 1 else 0)
        val steer = com.engineerclient.mimic.MimicFinder.steerNames.value && com.engineerclient.mimic.MimicFinder.active
        h = h * 31 + (if (steer) 1 else 0)
        h = h * 31 + com.engineerclient.mimic.MimicFinder.ruledLocked
        h = h * 31 + com.engineerclient.mimic.MimicFinder.ruledPlain
        h = h * 31 + DungeonUtils.puzzleCount
        h = h * 31 + DungeonUtils.secretCount
        h = h * 31 + DungeonUtils.secretPercentage.toRawBits()
        return h
    }

    private fun reset() {
        generation.incrementAndGet()
        published = null; lastKey = ""; lastSig = Long.MIN_VALUE
        doorsFor = null; doorsCache = emptyList()
        pathDoors.clear()
        startAt = 0L
    }

    private var startAt = 0L
    private fun started(): Boolean =
        (startAt != 0L && System.currentTimeMillis() >= startAt) ||
            // joined mid-run: room past entrance already open
            DungeonScan.rooms.any { it.isViewable && it.type != RoomType.ENTRANCE }

    private fun rules(): FloorRules? = FloorRules.of(DungeonUtils.floor?.floorNumber ?: 0)

    private fun supported(): Boolean = DungeonUtils.inClear && rules() != null

    // discovered rooms only; null if map unreadable yet
    private fun view(): MapView? {
        val rules = rules() ?: return null
        val puzzles = DungeonUtils.puzzleCount
        if (puzzles <= 0) return null
        // ADM tiles count from dungeon NW corner on all floors; floor grid sits within 6x6
        val v = MapView(W, W, puzzles, rules)
        for (room in DungeonScan.rooms) {
            if (!room.isViewable || room.tiles.isEmpty()) continue
            val kind = when (room.type) {
                RoomType.ENTRANCE -> Kind.ENTRANCE
                RoomType.NORMAL -> Kind.NORMAL
                // brown map-only room = RARE in ADM (shared map colour) until core scanned (often 10s of s far off) -> NORMAL until then
                RoomType.RARE -> if (room.data == null) Kind.NORMAL else Kind.RARE
                RoomType.PUZZLE -> Kind.PUZZLE
                RoomType.TRAP -> Kind.TRAP
                RoomType.CHAMPION -> Kind.YELLOW
                RoomType.BLOOD -> Kind.BLOOD
                RoomType.FAIRY -> Kind.FAIRY
                else -> continue
            }
            val tiles = room.tiles.map { it.z * W + it.x }.distinct().toIntArray()
            // name once opened (dtMap behaviour); ADM knows it, shows only after walk-in
            v.addRoom(kind, tiles, LcmStyle.knownName(room)) ?: return null
        }
        if (v.kinds.none { it == Kind.ENTRANCE }) return null
        v.secretTotals = SecretNames.totals(DungeonUtils.secretCount, DungeonUtils.secretPercentage)
        v.puzzleSlots = puzzleSlots()
        val doors = HashMap<Int, Byte>()
        for (door in DungeonScan.doors.values) {
            val p = door.position; val o = door.rotation.offset
            val a = p.z * W + p.x; val b = (p.z + o.z) * W + p.x + o.x
            if (a !in 0 until W * W || b !in 0 until W * W) continue
            val k = when (door.type) { DoorType.Wither -> Edge.WITHER; DoorType.Blood -> Edge.BLOOD; DoorType.Fairy -> Edge.FAIRY; else -> Edge.DOOR }
            doors[pair(a, b)] = k
            if (k != Edge.DOOR) pathDoors[pair(a, b)] = k
        }
        v.closeEdges { a, b -> pathDoors[pair(a, b)] ?: doors[pair(a, b)] }
        return v.connectedPart()
    }

    private fun pair(a: Int, b: Int) = minOf(a, b) * 64 + maxOf(a, b)

    // tab puzzle lines in draw order; null = "???"
    private fun puzzleSlots(): List<String?> = com.engineerclient.misc.TabPuzzles.read().slots.map { it.name }

    // -> whether a new pass started (key changed). Client thread: DungeonScan is only written there (MapScan marshals map
    // packets with mc.execute; WorldScan/DoorScan run on tick/frame), so view() can't see it change mid-read. Was a CME
    // catch "retry next tick" from when map packets were read off-thread; the race is gone at its source.
    private fun update(): Boolean {
        if (!on || !DungeonMap.enabled || !supported()) {
            if (lastKey.isNotEmpty()) { lastKey = ""; generation.incrementAndGet() }
            return false
        }
        if (com.adm.events.core.BusStats.mainThread != null && !com.adm.events.core.BusStats.isMain()) {
            EngineerClient.logger.error("[TickWave][MapPrediction] update() off the client thread ({})", Thread.currentThread().name)
            return false
        }
        val v = view() ?: return false
        val size = engine.value
        val steer = com.engineerclient.mimic.MimicFinder.steerNames.value && com.engineerclient.mimic.MimicFinder.active
        val key = v.key() + "|" + size.name + if (steer) "|m${com.engineerclient.mimic.MimicFinder.ruledLocked},${com.engineerclient.mimic.MimicFinder.ruledPlain}" else ""
        if (key == lastKey) return false
        lastKey = key
        val gen = generation.incrementAndGet()
        // one net pass off render/tick threads; newer generation drops it
        worker.execute {
            EngineerClient.safely("map prediction worker") {
                if (generation.get() != gen) return@safely
                val p = RoomNet.of(size).predict(v)
                if (generation.get() != gen) return@safely
                val namer = try { MapPredictor(v) } catch (_: Exception) { null }
                val factors = if (steer) com.engineerclient.mimic.MimicFinder.nameFactors() else null
                val steered = if (factors != null) try { MapPredictor(v) { factors[it.name] ?: 1.0 }.certainNames(p) } catch (_: Exception) { null } else null
                published = Published(p, v, key, namer?.certainNames(p), steered)
            }
        }
        return true
    }

    // Content version of certainDoors() (DoorHighlight's retained layer key): bumped when the returned list changes. The list is
    // an immutable snapshot rebuilt from one `published` read (the worker's single volatile write = safe publication of the whole
    // pass), so a different instance = different content; seen in the same frame the client first reads the new pass.
    private val certainDoorsObserved = com.engineerclient.render.overlay.ObservedVersion()
    val certainDoorsVersion: Int get() = certainDoorsObserved.value

    // wither/blood doors >= SURE between unseen tiles; previous pass's while stale. Client/render thread.
    @JvmStatic
    fun certainDoors(): List<com.adm.features.impl.dungeon.map.tile.DungeonDoor> {
        val doors = certainDoorsSnapshot()
        certainDoorsObserved.observe(doors)
        return doors
    }

    private fun certainDoorsSnapshot(): List<com.adm.features.impl.dungeon.map.tile.DungeonDoor> {
        if (!started() || !on || !DungeonMap.enabled || !supported()) return emptyList()
        val pub = published ?: return emptyList()
        val p = pub.p
        if (pub.key != lastKey || p === doorsFor) return doorsCache
        doorsFor = p
        doorsCache = p.doors.filter { it.wither >= SURE || it.blood >= SURE }.map {
            com.adm.features.impl.dungeon.map.tile.DungeonDoor(
                com.adm.utils.IVec2(it.a % W, it.a / W),
                if (it.b == it.a + 1) com.adm.features.impl.dungeon.map.tile.DoorRotation.Horizontal else com.adm.features.impl.dungeon.map.tile.DoorRotation.Vertical,
                if (it.blood >= SURE) DoorType.Blood else DoorType.Wither,
                com.adm.utils.Colors.WHITE,
            )
        }
        return doorsCache
    }

    private var doorsFor: Prediction? = null
    private var doorsCache: List<com.adm.features.impl.dungeon.map.tile.DungeonDoor> = emptyList()

    fun current(): Prediction? = if (on && DungeonMap.enabled && supported()) shown else null

    fun replacesCore(): Boolean = on && DungeonMap.enabled && supported() && shown != null

    private fun bloodTiles(known: BooleanArray): Set<Int> {
        val out = HashSet<Int>()
        for (door in DungeonScan.doors.values) {
            if (door.type != DoorType.Blood) continue
            val p = door.position; val o = door.rotation.offset
            val a = p.z * W + p.x; val b = (p.z + o.z) * W + p.x + o.x
            if (a !in 0 until W * W || b !in 0 until W * W) continue
            if (known[a] && !known[b]) out += b
            if (known[b] && !known[a]) out += a
        }
        return out
    }

    private fun knownTile(t: Int): Boolean = DungeonScan.rooms.any { r -> r.isViewable && r.tiles.any { it.z * W + it.x == t } }

    private fun knownTiles(): BooleanArray {
        val known = BooleanArray(W * W)
        for (room in DungeonScan.rooms) if (room.isViewable) for (t in room.tiles) if (t.x in 0 until W && t.z in 0 until W) known[t.z * W + t.x] = true
        return known
    }

    private fun bloodRoom(g: GuiGraphicsExtractor, t: Int) {
        val x = (t % W) * TILE; val y = (t / W) * TILE
        g.fill(x, y, x + ROOM, y + ROOM, if (lcm) LcmStyle.darker(LcmStyle.BLOOD) else DungeonMap.bloodRoomColor.rgba)
    }

    // No prediction yet: plain "?" tiles + blood room behind blood door; only if such a door exists, else false -> ADM draws own. LCM plain tiles have no "?".
    private fun drawWithoutPrediction(g: GuiGraphicsExtractor): Boolean {
        if (!on || !DungeonMap.enabled || !supported()) return false
        val known = knownTiles()
        val blood = bloodTiles(known)
        if (blood.isEmpty()) return false
        for (t in hintTiles(known)) if (t !in blood) plainTile(g, t)
        for (t in blood) bloodRoom(g, t)
        return true
    }

    // Mode OFF: all "?" in unknown colour, any floor; blood room behind blood door is known, not guessed -> still shown.
    private fun drawPlain(g: GuiGraphicsExtractor): Boolean {
        if (!DungeonMap.enabled) return false
        val known = knownTiles()
        val blood = bloodTiles(known)
        for (t in hintTiles(known)) if (t !in blood) plainTile(g, t)
        for (t in blood) bloodRoom(g, t)
        return true
    }

    private fun hintTiles(known: BooleanArray): Set<Int> {
        val out = HashSet<Int>()
        for (tile in DungeonScan.pathHints) {
            val t = tile.position.z * W + tile.position.x
            if (t in 0 until W * W && !known[t]) out += t
        }
        return out
    }

    private fun plainTile(g: GuiGraphicsExtractor, t: Int) {
        val x = (t % W) * TILE; val y = (t / W) * TILE
        g.fill(x, y, x + ROOM, y + ROOM, if (lcm) LcmStyle.UNOPENED else DungeonMap.unknownRoomColor.rgba)
        if (!lcm) icon(g, x, y)
    }

    private fun colorOf(c: Int): Color = when (c) {
        Cls.PUZZLE -> DungeonMap.puzzleRoomColor
        Cls.TRAP -> DungeonMap.trapRoomColor
        Cls.YELLOW -> DungeonMap.championRoomColor
        Cls.BLOOD -> DungeonMap.bloodRoomColor
        Cls.FAIRY -> DungeonMap.fairyRoomColor
        Cls.RARE -> DungeonMap.normalRoomColor
        else -> DungeonMap.unknownRoomColor
    }

    // dim: ADM colour darkened 0.5, or LCM colour darkened as dtMap
    private fun lcmColor(c: Int): Int = when (c) {
        Cls.PUZZLE -> LcmStyle.PUZZLE
        Cls.TRAP -> LcmStyle.TRAP
        Cls.YELLOW -> LcmStyle.CHAMPION
        Cls.BLOOD -> LcmStyle.BLOOD
        Cls.FAIRY -> LcmStyle.FAIRY
        Cls.RARE -> LcmStyle.RARE
        else -> LcmStyle.UNOPENED
    }

    private fun dim(c: Int): Int = custom(c) ?: if (lcm) LcmStyle.darker(lcmColor(c)) else colorOf(c).darker(0.5f).rgba

    private val SPECIALS = intArrayOf(Cls.PUZZLE, Cls.TRAP, Cls.YELLOW, Cls.BLOOD, Cls.FAIRY, Cls.RARE)

    private var lcm = false

    // ADM map space, 20/tile; false = nothing drawn (caller draws its own "?"). Nothing before "Starting in 1 second." + 1 s.
    @JvmStatic
    @JvmOverloads
    fun render(g: GuiGraphicsExtractor, lcm: Boolean = false): Boolean {
        if (!off && !started()) return false
        this.lcm = lcm
        // DungeonScan rooms/doors/tiles are written on the client thread only (MapScan marshals map packets there), same
        // as this draw: no concurrent modification. Was a silent CME catch; now a loud tripwire if that ever breaks.
        return try { draw(g) } catch (e: ConcurrentModificationException) {
            if (++cmeTrips <= 5) EngineerClient.logger.error("[TickWave][MapPredictionCME] draw saw DungeonScan change mid-iteration (thread {})", Thread.currentThread().name, e)
            false
        }
    }

    @JvmField var cmeTrips = 0

    private fun draw(g: GuiGraphicsExtractor): Boolean {
        if (off) return drawPlain(g)
        if (!replacesCore()) return drawWithoutPrediction(g)
        val pub = published ?: return drawWithoutPrediction(g)
        val p = pub.p
        val v = pub.view
        val known = knownTiles()
        val blood = bloodTiles(known)
        for (t in blood) bloodRoom(g, t)
        // drop blood/fairy guesses once map shows them (or blood door), or while prediction stale (current map may rule spots out)
        val stale = pub.key != lastKey
        drop.fill(false)
        drop[Cls.BLOOD] = stale || blood.isNotEmpty() || DungeonScan.rooms.any { it.isViewable && it.type == RoomType.BLOOD }
        drop[Cls.FAIRY] = stale || DungeonScan.rooms.any { it.isViewable && it.type == RoomType.FAIRY }
        val deadEndAt = minOf(deadEndChance.value, ALWAYS_DEAD_END) / 100f
        val oneAt = oneChance.value / 100f
        val bloodFairyAt = bloodFairyChance.value / 100f
        // stale prediction: every tile behind a shown door still drawn, never blank
        val hints = hintTiles(known)
        val splits = splitsOf(p)
        labelsFor(p, v)
        val dropBits = (if (drop[Cls.BLOOD]) 1 else 0) or (if (drop[Cls.FAIRY]) 2 else 0)
        val exact = exactNow
        exact.fill(false)
        if (exactRooms.value) for (r in exactGroups(p, pub.names ?: p.namedRooms, dropBits, pub.steered)) {
            val tiles = r.tiles
            if (tiles.all { known[it] }) { if (!namedOnMap(tiles[0])) roomText(g, r); continue }
            if (tiles.any { known[it] || exact[it] || it in blood }) continue
            val types = r.types ?: continue
            for (t in tiles) exact[t] = true
            exactFill(g, tiles, types, r.lcmOrder)
            roomText(g, r)
        }
        tilesFor(p, dropBits, minChance.value)
        if (exactRooms.value) for (i in shapes.indices) {
            val tiles = shapes[i]
            if (tiles.any { known[it] || exact[it] || it in blood }) continue
            val types = shapeTypes[i] ?: continue
            for (t in tiles) exact[t] = true
            exactFill(g, tiles, types, shapeLcm[i])
            for (t in tiles) splits[t]?.let { overlay(g, (t % W) * TILE, (t / W) * TILE, it, Float.NaN, false) }
        }
        val bloodDoors = bloodDoorsNow
        bloodDoors.fill(-1)
        for (t in blood) bloodDoors[t] = 1
        val inBig = inBigNow
        inBig.fill(null)
        val bigAt = bigChance.value / 100f
        for (room in p.bigRooms) {
            if (room.chance < bigAt || room.chance <= 0f || room.tiles.any { known[it] || exact[it] || it in blood || inBig[it] != null }) continue
            for (t in room.tiles) inBig[t] = room
            greyRoom(g, room.tiles)
        }
        for (t in 0 until W * W) {
            if (known[t] || t in blood) continue
            // door unknown to stale guess: plain "?" now, guess when ready
            if (stale && t in hints && t !in splits) { plainTile(g, t); continue }
            if (exact[t]) continue
            val probs = keptAt[t]
            if (probs == null || v.roomAt[t] >= 0) {
                if (t in hints) plainTile(g, t)
                continue
            }
            val x = (t % W) * TILE; val y = (t / W) * TILE
            inBig[t]?.let { room ->
                val split = splits[t]
                if (split != null || t in hints) overlay(g, x, y, split, room.chance, true)
                continue
            }
            val shownCls = shownClsAt[t]!!
            val split = splits[t]
            val deadEnd = probs[Cls.PUZZLE] + probs[Cls.TRAP] + probs[Cls.YELLOW] + probs[Cls.RARE]
            val one = probs[Cls.NORMAL]
            val bfCls = if (probs[Cls.BLOOD] >= probs[Cls.FAIRY]) Cls.BLOOD else Cls.FAIRY
            val bf = probs[bfCls]
            val isDeadEnd = deadEnd > 0f && deadEnd >= deadEndAt
            val isOne = one > 0f && one >= oneAt
            val isBloodFairy = bf > 0f && bf >= bloodFairyAt
            val best = maxOf(if (isDeadEnd) deadEnd else 0f, if (isOne) one else 0f, if (isBloodFairy) bf else 0f)
            if (isBloodFairy && bf >= best) {
                if (bfCls == Cls.BLOOD) bloodDoors[t] = if (split != null || t in hints) 1 else 0
                g.fill(x, y, x + ROOM, y + ROOM, dim(bfCls))
                overlay(g, x, y, null, bf, true)
            } else if (isDeadEnd && deadEnd >= best) {
                deadEndGuess(g, x, y, t)
                overlay(g, x, y, null, deadEnd, true)
            } else if (isOne) {
                greyRoom(g, SINGLE[t])
                overlay(g, x, y, split, one, split != null)
            } else if (split != null || t in hints) {
                g.fill(x, y, x + ROOM, y + ROOM, if (lcm) LcmStyle.UNOPENED else DungeonMap.unknownRoomColor.rgba)
                var at = x.toFloat()
                for (c in shownCls) {
                    val wdt = probs[c] * ROOM
                    g.fill(at.roundToInt(), y, (at + wdt).roundToInt().coerceAtMost(x + ROOM), y + ROOM, dim(c))
                    at += wdt
                }
                overlay(g, x, y, split, if (shownCls.isEmpty()) Float.NaN else probs[shownCls[0]], true)
            }
        }
        val doorAt = doorChance.value / 100f
        // F1-F6: blood is a dead end -> only its likeliest door, none if map shows one
        val deadEndBlood = v.rules.floor in 1..6
        for (d in p.doors) {
            if (d.chance < doorAt || d.chance <= 0f || known[d.a] || known[d.b]) continue
            if (deadEndBlood && (bloodDoors[d.a] >= 1 || bloodDoors[d.b] >= 1)) continue
            if (deadEndBlood) { if (bloodDoors[d.a] == 0) bloodDoors[d.a] = 1; if (bloodDoors[d.b] == 0) bloodDoors[d.b] = 1 }
            door(g, d)
        }
        return true
    }

    // in ADM renderDoors gap, colour by kind; LCM: blood/fairy darkened, wither black, else dark grey
    private fun door(g: GuiGraphicsExtractor, d: PredictedDoor) {
        if (lcm) {
            val color = when {
                !drop[Cls.BLOOD] && d.blood >= 0.5f * d.chance -> LcmStyle.darker(LcmStyle.BLOOD)
                !drop[Cls.FAIRY] && d.fairy >= 0.5f * d.chance -> LcmStyle.darker(LcmStyle.FAIRY)
                d.wither >= 0.5f * d.chance -> LcmStyle.WITHER
                else -> LcmStyle.UNOPENED
            }
            LcmStyle.doorAt(g, d.a % W, d.a / W, d.b == d.a + 1, color)
            return
        }
        val color = when {
            !drop[Cls.BLOOD] && d.blood >= 0.5f * d.chance -> DungeonMap.bloodDoorColor
            !drop[Cls.FAIRY] && d.fairy >= 0.5f * d.chance -> DungeonMap.fairyDoorColor
            d.wither >= 0.5f * d.chance -> DungeonMap.witherDoorColor
            else -> DungeonMap.normalDoorColor
        }
        val x = (d.a % W) * TILE; val y = (d.a / W) * TILE
        val width = com.engineerclient.mapicons.MapSizes.door()
        val half = (ROOM - width) / 2
        if (d.b == d.a + 1) g.fill(x + ROOM, y + half, x + TILE, y + half + width, color.rgba)
        else g.fill(x + half, y + ROOM, x + half + width, y + TILE, color.rgba)
    }

    private val SPLITTABLE = setOf(Cls.PUZZLE, Cls.TRAP, Cls.YELLOW, Cls.RARE, Cls.BLOOD)

    private fun splitTypes(byType: Map<Int, Double>): List<Int>? {
        val possible = byType.filter { it.value > 0.0 }
        if (possible.size > 1 && possible.keys.any { it !in SPLITTABLE }) return null
        val room = possible.values.sum()
        return possible.filter { it.value >= 0.05 * room }.entries.sortedByDescending { it.value }.take(3).map { it.key }
    }

    private val drop = BooleanArray(Cls.COUNT)

    private fun kept(q: FloatArray): FloatArray = if (drop.none { it }) q else FloatArray(q.size) { if (drop[it]) 0f else q[it] }

    // draw() caches: rebuilt only when prediction, names, drop flags or read settings change
    private val exactNow = BooleanArray(W * W)
    // per blood-shown tile: doors into it so far; -1 other tiles
    private val bloodDoorsNow = IntArray(W * W)
    private val inBigNow = arrayOfNulls<BigRoom>(W * W)
    private val SINGLE = Array(W * W) { intArrayOf(it) }
    private val PERCENT = Array(101) { "$it%" }
    private val guessColors = Array(5) { IntArray(it) }

    private var splitsFor: Prediction? = null
    private var splitsMap: Map<Int, Split> = emptyMap()

    private fun splitsOf(p: Prediction): Map<Int, Split> {
        if (p !== splitsFor) { splitsMap = p.splits.associateBy { it.tile }; splitsFor = p }
        return splitsMap
    }

    private val labels = HashMap<Split, Array<String>>()
    private var labelsP: Prediction? = null
    private var labelsV: MapView? = null
    private var labelsSecrets = false

    private fun labelsFor(p: Prediction, v: MapView) {
        val withSecrets = splitSecrets.value
        if (p === labelsP && v === labelsV && withSecrets == labelsSecrets) return
        val secretsAt = if (withSecrets) MapPredictor.splitSecrets(v, p.splits).let { s -> p.splits.indices.associate { p.splits[it].tile to s[it] } } else emptyMap()
        labels.clear()
        for (s in p.splits) {
            val sec = secretsAt[s.tile]?.let { " §b${it.roundToInt()}s" } ?: ""
            labels[s] = arrayOf(splitTop(s, true), splitTop(s, false), "§f~${s.rooms.roundToInt()}$sec")
        }
        labelsP = p; labelsV = v; labelsSecrets = withSecrets
    }

    private fun splitTop(s: Split, blood: Boolean): String {
        val parts = ArrayList<String>()
        val pz = s.expect[Cls.PUZZLE].roundToInt()
        if (pz > 0) parts += "§d${if (pz > 1) pz else ""}P"
        if (s.expect[Cls.TRAP] >= 0.5f) parts += "§6T"
        if (s.expect[Cls.YELLOW] >= 0.5f) parts += "§eY"
        if (blood && s.expect[Cls.BLOOD] >= 0.5f) parts += "§cB"
        return parts.joinToString(" ").ifEmpty { "§7-" }
    }

    private class ExactRoom(val tiles: IntArray, val types: List<Int>?, val lcmOrder: IntArray?, val sure: Boolean,
                            val sureLines: List<String>, val blankLines: List<String>, val askLines: List<String>)

    private var groupsP: Prediction? = null
    private var groupsNames: List<NamedRoom>? = null
    private var groupsDrop = -1
    private var groupsSteered: List<NamedRoom>? = null
    private var groups: List<ExactRoom> = emptyList()

    private fun exactGroups(p: Prediction, all: List<NamedRoom>, dropBits: Int, steered: List<NamedRoom>?): List<ExactRoom> {
        if (p === groupsP && all === groupsNames && dropBits == groupsDrop && steered === groupsSteered) return groups
        val guesses = steered?.groupBy { it.tiles.joinToString(",") }
        val out = ArrayList<ExactRoom>()
        for ((_, names) in all.filter { val c = typeOfPool(it.name.pool); c < 0 || !drop[c] }.groupBy { it.tiles.joinToString(",") }) {
            val tiles = names[0].tiles
            if (names.sumOf { it.chance.toDouble() } < SURE) continue
            val byType = names.groupBy { typeOfPool(it.name.pool) }.mapValues { (_, n) -> n.sumOf { it.chance.toDouble() } }
            val types = splitTypes(byType)?.ifEmpty { listOf(typeOfPool(names.maxBy { it.chance }.name.pool)) }
            // Lower and Higher Blaze are one puzzle: when it can be either, it's Blaze
            val eitherBlaze = names.filter { it.name.name in SecretNames.BLAZES && it.chance > 0f }.map { it.name.name }.distinct().size > 1
            val (bestName, bestChance) = names.groupBy { if (eitherBlaze && it.name.name in SecretNames.BLAZES) "Blaze" else it.name.name }
                .mapValues { (_, n) -> n.sumOf { it.chance.toDouble() } }.maxBy { it.value }.let { it.key to it.value }
            val secrets = names.map { it.name.secrets }.distinct().singleOrNull()
            val suffix = if (secrets != null && secrets > 0) " 0/$secrets" else ""
            fun lines(name: String) = (name + suffix).trim().split(" ").filter { it.isNotEmpty() }
            val kind = if (names.any { typeOfPool(it.name.pool) >= 0 }) null else names.map { com.engineerclient.mimic.MimicFinder.clearOf(it.name.name) }.distinct().singleOrNull()
                ?.let { when (it) { "miniboss" -> "Miniboss"; "mob" -> "Mob"; else -> null } }
            val guess = guesses?.get(tiles.joinToString(","))?.groupBy { it.name.name }?.mapValues { (_, n) -> n.sumOf { it.chance.toDouble() } }
                ?.maxByOrNull { it.value }?.takeIf { it.value > 0.5 }?.key
            val unsure = listOfNotNull(guess?.let { "$it?" }, kind).joinToString(" ")
            out += ExactRoom(tiles, types, types?.let { lcmOrder(tiles, it) }, bestChance >= SURE,
                if (bestChance >= SURE) lines(bestName) else emptyList(), lines(unsure), lines(unsure.ifEmpty { "?" }))
        }
        groups = out
        groupsP = p; groupsNames = all; groupsDrop = dropBits; groupsSteered = steered
        return out
    }

    private val LCM_ORDER = listOf(Cls.PUZZLE, Cls.TRAP, Cls.YELLOW, Cls.RARE, Cls.BLOOD)

    private fun lcmOrder(tiles: IntArray, types: List<Int>): IntArray? =
        if (tiles.size == 1 && types.isNotEmpty() && types.all { it in SPLITTABLE }) types.sortedBy { LCM_ORDER.indexOf(it) }.toIntArray() else null

    private var tilesP: Prediction? = null
    private var tilesDrop = -1
    private var tilesMin = Float.NaN
    private var shapes: List<IntArray> = emptyList()
    private var shapeTypes: Array<List<Int>?> = emptyArray()
    private var shapeLcm: Array<IntArray?> = emptyArray()
    private val keptAt = arrayOfNulls<FloatArray>(W * W)
    private val shownClsAt = arrayOfNulls<IntArray>(W * W)
    private val deadEndAdm = arrayOfNulls<IntArray>(W * W)
    private val deadEndLcm = arrayOfNulls<IntArray>(W * W)

    private fun tilesFor(p: Prediction, dropBits: Int, min: Float) {
        if (p === tilesP && dropBits == tilesDrop && min == tilesMin) return
        tilesP = null
        shapes = MapPredictor.certainShapes(p, SURE)
        shapeTypes = Array(shapes.size) { i ->
            val tiles = shapes[i]
            val q = (p.probs[tiles[0]] ?: p.raw[tiles[0]])?.let(::kept)
            if (tiles.size > 1 || q == null) listOf(-1) else {
                val byType = HashMap<Int, Double>()
                for (c in 0 until Cls.COUNT) if (q[c] > 0f) byType.merge(if (c == Cls.NORMAL || c == Cls.BIG) -1 else c, q[c].toDouble(), Double::plus)
                splitTypes(byType)
            }
        }
        shapeLcm = Array(shapes.size) { i -> shapeTypes[i]?.let { lcmOrder(shapes[i], it) } }
        for (t in 0 until W * W) {
            val probs = p.probs[t]?.let(::kept)
            keptAt[t] = probs
            if (probs == null) { shownClsAt[t] = null; deadEndAdm[t] = null; deadEndLcm[t] = null; continue }
            shownClsAt[t] = SPECIALS.filter { probs[it] >= min }.sortedByDescending { probs[it] }.take(3).toIntArray()
            // dead-end kinds (ADM order yellow, trap, puzzle, rare [5-puzzle maps]) with >= 5% of dead-end chance; top 3
            val deadEnd = probs[Cls.PUZZLE] + probs[Cls.TRAP] + probs[Cls.YELLOW] + probs[Cls.RARE]
            val types = intArrayOf(Cls.YELLOW, Cls.TRAP, Cls.PUZZLE, Cls.RARE).filter { probs[it] >= 0.05f * deadEnd }
            val keep = types.sortedByDescending { probs[it] }.take(3).toSet()
            deadEndAdm[t] = types.filter { it in keep }.toIntArray()
            // dtMap order: puzzle outside, trap, yellow middle
            deadEndLcm[t] = intArrayOf(Cls.PUZZLE, Cls.TRAP, Cls.YELLOW, Cls.RARE).filter { it in keep }.toIntArray()
        }
        tilesP = p; tilesDrop = dropBits; tilesMin = min
    }

    private fun typeOfPool(pool: Int): Int = when (pool) {
        MapStats.POOL_PUZZLE -> Cls.PUZZLE
        MapStats.POOL_TRAP -> Cls.TRAP
        MapStats.POOL_YELLOW -> Cls.YELLOW
        MapStats.POOL_BLOOD -> Cls.BLOOD
        MapStats.POOL_FAIRY -> Cls.FAIRY
        MapStats.POOL_RARE -> Cls.RARE
        else -> -1
    }

    private fun exactColor(type: Int): Int =
        if (lcm) (if (type < 0) LcmStyle.NORMAL else lcmColor(type)) and 0xFFFFFF or (exactOpacity.value * 255 / 100 shl 24)
        else Color((if (type < 0) DungeonMap.normalRoomColor else colorOf(type)).rgba, exactOpacity.value / 100f).rgba

    private fun exactFill(g: GuiGraphicsExtractor, tiles: IntArray, types: List<Int>, lcmOrder: IntArray?) {
        val x = (tiles[0] % W) * TILE; val y = (tiles[0] / W) * TILE
        if (lcm && lcmOrder != null) {
            val colors = guessColors(lcmOrder.size)
            for (i in lcmOrder.indices) colors[i] = LcmStyle.darker(lcmColor(lcmOrder[i]))
            LcmStyle.guessTile(g, x, y, colors)
            return
        }
        if (types.size <= 1 || tiles.size > 1) { fillTiles(g, tiles, exactColor(types.firstOrNull() ?: -1)); return }
        val part = ROOM / types.size
        for (i in types.indices) g.fill(x + i * part, y, if (i == types.lastIndex) x + ROOM else x + (i + 1) * part, y + ROOM, exactColor(types[i]))
    }

    private fun guessColors(n: Int): IntArray = if (n < guessColors.size) guessColors[n] else IntArray(n)

    private fun namedOnMap(t: Int): Boolean =
        DungeonScan.rooms.any { r -> r.tiles.any { it.z * W + it.x == t } && LcmStyle.knownName(r) != null }

    private fun roomText(g: GuiGraphicsExtractor, r: ExactRoom) {
        val tiles = r.tiles
        var sx = 0.0; var sz = 0.0
        for (t in tiles) { sx += ((t % W) * TILE + ROOM / 2f).toDouble(); sz += ((t / W) * TILE + ROOM / 2f).toDouble() }
        val cx = (sx / tiles.size).toFloat()
        val cz = (sz / tiles.size).toFloat()
        val lines = if (r.sure) r.sureLines else if (lcm || tiles.all { knownTile(it) }) r.blankLines else r.askLines
        val fontH = mc.font.lineHeight
        val scale = DungeonMap.textScaling
        val totalH = (lines.size - 1) * fontH * scale
        for (i in lines.indices) {
            g.pose().pushMatrix()
            g.pose().translate(cx, cz - totalH / 2f + i * fontH * scale)
            g.pose().scale(scale)
            g.centeredText(mc.font, lines[i], 0, -fontH / 2, 0xFFB4B4B4.toInt())
            g.pose().popMatrix()
        }
    }

    private fun greyRoom(g: GuiGraphicsExtractor, tiles: IntArray) =
        fillTiles(g, tiles, if (customColors.value) predRoom.value.rgba else BIG_GREY.rgba)

    private fun fillTiles(g: GuiGraphicsExtractor, tiles: IntArray, c: Int) {
        for (t in tiles) {
            val x = (t % W) * TILE; val y = (t / W) * TILE
            val right = t % W + 1 < W && t + 1 in tiles; val down = t + W in tiles
            g.fill(x, y, x + ROOM, y + ROOM, c)
            if (right) g.fill(x + ROOM, y, x + TILE, y + ROOM, c)
            if (down) g.fill(x, y + ROOM, x + ROOM, y + TILE, c)
            if (right && down && t + W + 1 in tiles) g.fill(x + ROOM, y + ROOM, x + TILE, y + TILE, c)
        }
    }

    private fun deadEndGuess(g: GuiGraphicsExtractor, x: Int, y: Int, t: Int) {
        if (lcm) {
            val types = deadEndLcm[t]!!
            val colors = guessColors(types.size)
            for (i in types.indices) colors[i] = dim(types[i])
            LcmStyle.guessTile(g, x, y, colors)
            return
        }
        val types = deadEndAdm[t]!!
        if (customColors.value) {
            // ADM layout, custom colours as-is (no extra darken)
            val part = ROOM / types.size.coerceAtLeast(1)
            for (i in types.indices) g.fill(x + i * part, y, if (i == types.lastIndex) x + ROOM else x + (i + 1) * part, y + ROOM, dim(types[i]))
            return
        }
        when (types.size) {
            1 -> g.fill(x, y, x + ROOM, y + ROOM, colorOf(types[0]).rgba)
            2 -> {
                val half = ROOM / 2
                g.fill(x, y, x + half, y + ROOM, colorOf(types[0]).darker(0.5f).rgba)
                g.fill(x + half, y, x + ROOM, y + ROOM, colorOf(types[1]).darker(0.5f).rgba)
            }
            else -> {
                val third = ROOM / 3
                g.fill(x, y, x + third, y + ROOM, colorOf(types[0]).darker(0.5f).rgba)
                g.fill(x + third, y, x + third * 2, y + ROOM, colorOf(types[1]).darker(0.5f).rgba)
                g.fill(x + third * 2, y, x + ROOM, y + ROOM, colorOf(types[2]).darker(0.5f).rgba)
            }
        }
    }

    // split label (Split Contents) else "?" if question; chance under (Show Chances). LCM: never "?", chance centred if no label.
    private fun overlay(g: GuiGraphicsExtractor, x: Int, y: Int, split: Split?, chance: Float, question: Boolean) {
        val label = split != null && splitText.value
        if (label) splitLabel(g, x, y, split!!) else if (question && !lcm) icon(g, x, y)
        if (!chance.isNaN() && chances.value) {
            val pct = (chance * 100).roundToInt()
            small(g, if (pct in 0..100) PERCENT[pct] else "$pct%", x + ROOM / 2, if (label || !lcm) y + 13 else y + 8, -1)
        }
    }

    private fun icon(g: GuiGraphicsExtractor, x: Int, y: Int) {
        if (!com.engineerclient.mapicons.MapIcons.showQuestionMarks) return
        val size = ROOM - 4
        g.blit(RenderPipelines.GUI_TEXTURED, question, x + 2, y + 2, size.toFloat(), size.toFloat(), size, size, size, size)
    }

    // "2P T Y B" (>50% likely; puzzles by expected count) over "~6" rooms (+ "23s" secrets)
    private fun splitLabel(g: GuiGraphicsExtractor, x: Int, y: Int, s: Split) {
        val l = labels[s] ?: return
        small(g, if (drop[Cls.BLOOD]) l[1] else l[0], x + ROOM / 2, y + 3, -1)
        val mimic = com.engineerclient.mimic.MimicFinder.splitChance(s.tile)
        small(g, if (mimic != null && mimic >= 0.01) l[2] + " §cM${(mimic * 100).roundToInt()}%" else l[2], x + ROOM / 2, y + 8, -1)
    }

    private fun small(g: GuiGraphicsExtractor, text: String, cx: Int, cy: Int, color: Int) {
        val scale = minOf(0.45f, (ROOM - 1f) / maxOf(1, mc.font.width(text)))
        g.pose().pushMatrix()
        g.pose().translate(cx.toFloat(), cy.toFloat())
        g.pose().scale(scale)
        g.centeredText(mc.font, text, 0, -mc.font.lineHeight / 2, color)
        g.pose().popMatrix()
    }
}
