package com.engineerclient.mappred

import com.adm.AdmMod.mc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.impl.dungeon.map.*
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.utils.*
import com.adm.utils.Color.Companion.darker
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient
import com.engineerclient.lcm.LcmStyle
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

object MapPrediction {
    private enum class Mode { ADM, BASIC, OFF }
    private val mode = SelectorSetting("Room Prediction", Mode.ADM, desc = "ADM: unknown rooms coloured by their chances, from the rules every recorded map of the floor follows, updated as rooms open. Basic: a simple guess. Off: no guesses, every unknown tile in the unknown room colour (the blood room behind a blood door still shows). Added by engineerClient.")
    private val on: Boolean get() = mode.value == Mode.ADM
    private val off: Boolean get() = mode.value == Mode.OFF
    private val engine = SelectorSetting("Prediction Engine", RoomNet.Size.BEST, desc = "Best is the most exact; Balanced, Fast and Fastest take less time per room.").withDependency { on }
    @JvmStatic val netSize: RoomNet.Size get() = engine.value
    private val splitText = BooleanSetting("Split Contents", true, desc = "On each \"?\" behind a door: what that side of the map holds (puzzles P, trap T, yellow Y, blood B; a letter shows when it's more likely there than not) and about how many rooms.").withDependency { on }
    private val splitSecrets = BooleanSetting("Split Secrets", true, desc = "With Split Contents: about how many secrets that side of the map holds (blue), from the rooms it probably has and, once you've found a secret, the dungeon's secret total. Only a guess; it doesn't change the room prediction.").withDependency { on && splitText.value }
    private val chances = BooleanSetting("Show Chances", false, desc = "The most likely special room's chance on each \"?\" tile.").withDependency { on }
    private val minChance = NumberSetting("Min Chance", 0.3f, 0.1..0.9, 0.05f, desc = "A room type shows on a \"?\" tile only from this chance up.").withDependency { on }
    private const val ALWAYS_DEAD_END = 95
    private val deadEndDropdown = DropdownSetting("Dead End Prediction", desc = "Tiles that are probably a puzzle, trap, yellow or rare room (a 1x1 dead end; blood and fairy have their own) drawn as ADM's guess tile: the types it can be, in their colours, with a \"?\".").withDependency { on }
    private val deadEndChance = NumberSetting("Dead End Chance", 60, 0..100, 1, unit = "%", desc = "How sure the prediction has to be that a tile is a puzzle, trap, yellow or rare 1x1 before it gets ADM's guess tile. From $ALWAYS_DEAD_END% it always does, whatever this is set to.").withDependency { on && deadEndDropdown.value }
    private val bloodFairyDropdown = DropdownSetting("Blood & Fairy Prediction", desc = "Tiles that are probably the blood room or the fairy room drawn as a guess tile in its colour (red, pink) with a \"?\".").withDependency { on }
    private val bloodFairyChance = NumberSetting("Blood & Fairy Chance", 60, 0..100, 1, unit = "%", desc = "How sure the prediction has to be that a tile is blood or the fairy room before it's marked.").withDependency { on && bloodFairyDropdown.value }
    private val bigDropdown = DropdownSetting("Big Room Prediction", desc = "A big room the prediction is sure of drawn greyed out at its whole size.").withDependency { on }
    private val bigChance = NumberSetting("Big Room Chance", 70, 0..100, 1, unit = "%", desc = "How sure the prediction has to be of a big room's size and place before it's drawn.").withDependency { on && bigDropdown.value }
    private val oneDropdown = DropdownSetting("1x1 Room Prediction", desc = "A tile the prediction is sure is a normal 1x1 room (not a dead end, so not a puzzle, trap or yellow) drawn greyed out, like the big rooms.").withDependency { on }
    private val oneChance = NumberSetting("1x1 Room Chance", 70, 0..100, 1, unit = "%", desc = "How sure the prediction has to be that a tile is a normal 1x1 room before it's drawn.").withDependency { on && oneDropdown.value }
    private val doorDropdown = DropdownSetting("Door Prediction", desc = "Doors between rooms nobody has opened yet, where the prediction is sure of them: black on the way to blood, red the blood door, pink where the fairy room opens.").withDependency { on }
    private val doorChance = NumberSetting("Door Chance", 70, 0..100, 1, unit = "%", desc = "How sure the prediction has to be of a door before it's drawn.").withDependency { on && doorDropdown.value }
    private val exactRooms = BooleanSetting("Exact Last Rooms", true, desc = "Once the secrets the tab list counts leave only one way for the last rooms to be (their size, place and name: every room name comes up once a map), they're drawn in full with their name and secrets.").withDependency { on }
    private val exactOpacity = NumberSetting("Exact Last Rooms Opacity", 75, 0..100, 1, unit = "%", desc = "How solid the rooms Exact Last Rooms draws are (their names and secrets stay fully visible).").withDependency { on && exactRooms.value }
    private val colorsDropdown = DropdownSetting("Prediction Colors", desc = "The colours predicted rooms are drawn in. Off, they follow the map's own room colours (ADM's, or LCM Colors in LCM Style), darkened.").withDependency { on }
    private val customColors = BooleanSetting("Custom Prediction Colors", false, desc = "Draws predicted rooms in the colours below instead of the map's room colours, in ADM's look and LCM Style alike.").withDependency { on && colorsDropdown.value }
    private val predPuzzle = predColor("Puzzle", LcmStyle.darker(0xFF750085.toInt()), "a predicted puzzle room")
    private val predTrap = predColor("Trap", LcmStyle.darker(0xFFD87F33.toInt()), "a predicted trap room")
    private val predYellow = predColor("Yellow", LcmStyle.darker(0xFFFEDF00.toInt()), "a predicted yellow (miniboss) room")
    private val predRare = predColor("Rare", LcmStyle.darker(0xFFFFCB59.toInt()), "a predicted rare room")
    private val predBlood = predColor("Blood", LcmStyle.darker(0xFFFF0000.toInt()), "a predicted blood room")
    private val predFairy = predColor("Fairy", LcmStyle.darker(0xFFF4138B.toInt()), "a predicted fairy room")
    private val predRoom = predColor("Room", 0xFF555555.toInt(), "a big or 1x1 room the prediction is sure of")

    private fun predColor(type: String, default: Int, what: String) =
        ColorSetting("Predicted $type", Color(default), true, desc = "Custom Prediction Colors' colour for $what.").withDependency { on && colorsDropdown.value && customColors.value }

    private fun custom(c: Int): Int? = if (!customColors.value) null else when (c) {
        Cls.PUZZLE -> predPuzzle; Cls.TRAP -> predTrap; Cls.YELLOW -> predYellow; Cls.RARE -> predRare; Cls.BLOOD -> predBlood; Cls.FAIRY -> predFairy; else -> null
    }?.value?.rgba

    private val question = Identifier.fromNamespaceAndPath("engineerclient", "map/question.png")
    @Volatile private var shown: Prediction? = null; @Volatile private var shownView: MapView? = null
    @Volatile private var shownNames: List<NamedRoom>? = null; @Volatile private var shownSteered: List<NamedRoom>? = null
    @Volatile private var shownKey = ""; private var lastKey = ""; @Volatile private var mapChanged = false
    private val generation = AtomicInteger()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "engineerclient-map-prediction").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private val pathDoors = HashMap<Int, Byte>()
    private const val W = 6; private const val TILE = 20; private const val SURE = 0.995f
    private val ROOM: Int get() = if (lcm) 16 else com.engineerclient.mapicons.MapSizes.room()
    private val BIG_GREY = Color(85, 85, 85, 1f)
    private var startAt = 0L
    private var doorsFor: Prediction? = null; private var doorsCache: List<DungeonDoor> = emptyList()

    fun install() {
        listOf(mode, engine, splitText, splitSecrets, chances, minChance, deadEndDropdown, deadEndChance, bloodFairyDropdown, bloodFairyChance, bigDropdown, bigChance, oneDropdown, oneChance, doorDropdown, doorChance, exactRooms, exactOpacity,
            colorsDropdown, customColors, predPuzzle, predTrap, predYellow, predRare, predBlood, predFairy, predRoom).forEach(DungeonMap::registerSetting)
        on<MapUpdateEvent> { mapChanged = true }
        on<CheckmarkUpdateEvent> { mapChanged = true }
        on<TickEvent.End> { if (mc.player != null && (mapChanged || (mc.level?.gameTime ?: 0L) % 20L == 0L)) { mapChanged = false; EngineerClient.safely("map prediction") { update() } } }
        on<LevelEvent.Load> { reset() }
        on<MessageEvent.Chat> { if (message == "Starting in 1 second.") startAt = System.currentTimeMillis() + 1000L }
        SubscribeWhile.add(this, { mapChanged = true }, ::reset) { DungeonMap.enabled }
    }

    private fun reset() {
        generation.incrementAndGet(); shown = null; shownView = null; shownNames = null; shownSteered = null
        shownKey = ""; lastKey = ""; doorsFor = null; doorsCache = emptyList(); pathDoors.clear(); startAt = 0L
    }
    private fun started(): Boolean = (startAt != 0L && System.currentTimeMillis() >= startAt) || DungeonScan.rooms.any { it.isViewable && it.type != RoomType.ENTRANCE }
    private fun rules(): FloorRules? = FloorRules.of(DungeonUtils.floor?.floorNumber ?: 0)
    private fun supported(): Boolean = DungeonUtils.inClear && rules() != null

    private fun view(): MapView? {
        val rules = rules() ?: return null; val puzzles = DungeonUtils.puzzleCount; if (puzzles <= 0) return null
        val v = MapView(W, W, puzzles, rules)
        for (room in DungeonScan.rooms) {
            if (!room.isViewable || room.tiles.isEmpty()) continue
            val kind = when (room.type) {
                RoomType.ENTRANCE -> Kind.ENTRANCE; RoomType.NORMAL -> Kind.NORMAL
                RoomType.RARE -> if (room.data == null) Kind.NORMAL else Kind.RARE
                RoomType.PUZZLE -> Kind.PUZZLE; RoomType.TRAP -> Kind.TRAP; RoomType.CHAMPION -> Kind.YELLOW
                RoomType.BLOOD -> Kind.BLOOD; RoomType.FAIRY -> Kind.FAIRY; else -> continue
            }
            v.addRoom(kind, room.tiles.map { it.z * W + it.x }.distinct().toIntArray(), LcmStyle.knownName(room)) ?: return null
        }
        if (v.kinds.none { it == Kind.ENTRANCE }) return null
        v.secretTotals = SecretNames.totals(DungeonUtils.secretCount, DungeonUtils.secretPercentage)
        v.puzzleSlots = com.engineerclient.misc.TabPuzzles.read().slots.map { it.name }
        val doors = HashMap<Int, Byte>()
        for (door in DungeonScan.doors.values) {
            val p = door.position; val o = door.rotation.offset
            val a = p.z * W + p.x; val b = (p.z + o.z) * W + p.x + o.x
            if (a !in 0 until W * W || b !in 0 until W * W) continue
            val k = when (door.type) { DoorType.Wither -> Edge.WITHER; DoorType.Blood -> Edge.BLOOD; DoorType.Fairy -> Edge.FAIRY; else -> Edge.DOOR }
            val pk = minOf(a, b) * 64 + maxOf(a, b); doors[pk] = k; if (k != Edge.DOOR) pathDoors[pk] = k
        }
        v.closeEdges { a, b -> (minOf(a, b) * 64 + maxOf(a, b)).let { pathDoors[it] ?: doors[it] } }
        return v.connectedPart()
    }

    private fun update() {
        if (!on || !DungeonMap.enabled || !supported()) { if (lastKey.isNotEmpty()) { lastKey = ""; generation.incrementAndGet() }; return }
        val v = try { view() } catch (_: ConcurrentModificationException) { null } ?: return
        val size = engine.value
        val steer = com.engineerclient.mimic.MimicFinder.steerNames.value && com.engineerclient.mimic.MimicFinder.active
        val key = v.key() + "|" + size.name + if (steer) "|m${com.engineerclient.mimic.MimicFinder.ruledLocked},${com.engineerclient.mimic.MimicFinder.ruledPlain}" else ""
        if (key == lastKey) return
        lastKey = key; val gen = generation.incrementAndGet()
        worker.execute {
            EngineerClient.safely("map prediction worker") {
                if (generation.get() != gen) return@safely
                val p = RoomNet.of(size).predict(v); if (generation.get() != gen) return@safely
                val namer = try { MapPredictor(v) } catch (_: Exception) { null }
                val factors = if (steer) com.engineerclient.mimic.MimicFinder.nameFactors() else null
                val steered = factors?.let { f -> try { MapPredictor(v) { f[it.name] ?: 1.0 }.certainNames(p) } catch (_: Exception) { null } }
                shown = p; shownView = v; shownKey = key; shownNames = namer?.certainNames(p); shownSteered = steered
            }
        }
    }

    @JvmStatic fun certainDoors(): List<DungeonDoor> {
        if (!started() || !on || !DungeonMap.enabled || !supported()) return emptyList()
        val p = shown ?: return emptyList()
        if (shownKey != lastKey || p === doorsFor) return doorsCache
        doorsFor = p
        return p.doors.filter { it.wither >= SURE || it.blood >= SURE }.map {
            DungeonDoor(IVec2(it.a % W, it.a / W), if (it.b == it.a + 1) DoorRotation.Horizontal else DoorRotation.Vertical,
                if (it.blood >= SURE) DoorType.Blood else DoorType.Wither, Colors.WHITE)
        }.also { doorsCache = it }
    }

    fun current(): Prediction? = if (on && DungeonMap.enabled && supported()) shown else null
    fun replacesCore(): Boolean = on && DungeonMap.enabled && supported() && shown != null

    private inline fun hasBit(mask: Long, t: Int): Boolean = (mask and (1L shl t)) != 0L
    private inline fun bitLoop(mask: Long, action: (Int) -> Unit) {
        var m = mask; while (m != 0L) { val t = java.lang.Long.numberOfTrailingZeros(m); action(t); m = m and (m - 1L) }
    }
    private fun tileMask(tiles: IntArray): Long { var m = 0L; for (t in tiles) m = m or (1L shl t); return m }

    private fun bloodMask(known: Long): Long {
        var out = 0L
        for (door in DungeonScan.doors.values) if (door.type == DoorType.Blood) {
            val p = door.position; val o = door.rotation.offset
            val a = p.z * W + p.x; val b = (p.z + o.z) * W + p.x + o.x
            if (a in 0 until W * W && b in 0 until W * W) {
                val ka = hasBit(known, a); val kb = hasBit(known, b)
                if (ka && !kb) out = out or (1L shl b); if (kb && !ka) out = out or (1L shl a)
            }
        }
        return out
    }

    private fun knownMask(): Long {
        var known = 0L
        for (room in DungeonScan.rooms) if (room.isViewable) for (t in room.tiles) if (t.x in 0 until W && t.z in 0 until W) known = known or (1L shl (t.z * W + t.x))
        return known
    }

    private fun hintMask(known: Long): Long {
        var out = 0L
        for (tile in DungeonScan.pathHints) { val t = tile.position.z * W + tile.position.x; if (t in 0 until W * W && !hasBit(known, t)) out = out or (1L shl t) }
        return out
    }

    private fun bloodRoom(g: GuiGraphicsExtractor, t: Int) {
        val x = (t % W) * TILE; val y = (t / W) * TILE
        g.fill(x, y, x + ROOM, y + ROOM, if (lcm) LcmStyle.darker(LcmStyle.BLOOD) else DungeonMap.bloodRoomColor.rgba)
    }

    private fun plainTile(g: GuiGraphicsExtractor, t: Int) {
        val x = (t % W) * TILE; val y = (t / W) * TILE
        g.fill(x, y, x + ROOM, y + ROOM, if (lcm) LcmStyle.UNOPENED else DungeonMap.unknownRoomColor.rgba)
        if (!lcm) icon(g, x, y)
    }

    private fun drawFallback(g: GuiGraphicsExtractor, requireBlood: Boolean): Boolean {
        if (!DungeonMap.enabled || (requireBlood && (!on || !supported()))) return false
        val known = knownMask(); val blood = bloodMask(known)
        if (requireBlood && blood == 0L) return false
        bitLoop(hintMask(known) and blood.inv()) { plainTile(g, it) }
        bitLoop(blood) { bloodRoom(g, it) }
        return true
    }

    private fun colorOf(c: Int): Color = when (c) {
        Cls.PUZZLE -> DungeonMap.puzzleRoomColor; Cls.TRAP -> DungeonMap.trapRoomColor; Cls.YELLOW -> DungeonMap.championRoomColor
        Cls.BLOOD -> DungeonMap.bloodRoomColor; Cls.FAIRY -> DungeonMap.fairyRoomColor; Cls.RARE -> DungeonMap.normalRoomColor; else -> DungeonMap.unknownRoomColor
    }
    private fun lcmColor(c: Int): Int = when (c) {
        Cls.PUZZLE -> LcmStyle.PUZZLE; Cls.TRAP -> LcmStyle.TRAP; Cls.YELLOW -> LcmStyle.CHAMPION
        Cls.BLOOD -> LcmStyle.BLOOD; Cls.FAIRY -> LcmStyle.FAIRY; Cls.RARE -> LcmStyle.RARE; else -> LcmStyle.UNOPENED
    }
    private fun dim(c: Int): Int = custom(c) ?: if (lcm) LcmStyle.darker(lcmColor(c)) else with(Color.Companion) { colorOf(c).darkerRgba(0.5f) }

    private val SPECIALS = intArrayOf(Cls.PUZZLE, Cls.TRAP, Cls.YELLOW, Cls.BLOOD, Cls.FAIRY, Cls.RARE)
    private var lcm = false; private var frameKnownMask = 0L

    @JvmStatic @JvmOverloads fun render(g: GuiGraphicsExtractor, lcm: Boolean = false): Boolean {
        if (!off && !started()) return false
        this.lcm = lcm
        return try { draw(g) } catch (_: ConcurrentModificationException) { false }
    }

    private fun draw(g: GuiGraphicsExtractor): Boolean {
        if (off) return drawFallback(g, false)
        if (!replacesCore()) return drawFallback(g, true)
        val p = shown ?: return drawFallback(g, true); val v = shownView ?: return drawFallback(g, true)
        var known = 0L; var namedMask = 0L; var hasBlood = false; var hasFairy = false
        for (room in DungeonScan.rooms) {
            val viewable = room.isViewable; val named = LcmStyle.knownName(room) != null
            if (viewable) { if (room.type == RoomType.BLOOD) hasBlood = true else if (room.type == RoomType.FAIRY) hasFairy = true }
            if (viewable || named) for (t in room.tiles) if (t.x in 0 until W && t.z in 0 until W) {
                val bit = 1L shl (t.z * W + t.x); if (viewable) known = known or bit; if (named) namedMask = namedMask or bit
            }
        }
        frameKnownMask = known; val blood = bloodMask(known); bitLoop(blood) { bloodRoom(g, it) }
        val stale = shownKey != lastKey
        drop.fill(false); drop[Cls.BLOOD] = stale || blood != 0L || hasBlood; drop[Cls.FAIRY] = stale || hasFairy
        val deadEndAt = minOf(deadEndChance.value, ALWAYS_DEAD_END) / 100f
        val oneAt = oneChance.value / 100f; val bfAt = bloodFairyChance.value / 100f
        val hints = hintMask(known); val splits = splitsOf(p); labelsFor(p, v)
        val dropBits = (if (drop[Cls.BLOOD]) 1 else 0) or (if (drop[Cls.FAIRY]) 2 else 0)
        var exactMask = 0L; val occupiedMask = known or blood
        if (exactRooms.value) for (r in exactGroups(p, shownNames ?: p.namedRooms, dropBits, shownSteered)) {
            val rMask = tileMask(r.tiles)
            if ((rMask and known) == rMask) { if (!hasBit(namedMask, r.tiles[0])) roomText(g, r); continue }
            if ((rMask and (occupiedMask or exactMask)) != 0L) continue
            val types = r.types ?: continue; exactMask = exactMask or rMask
            exactFill(g, r.tiles, types, r.lcmOrder); roomText(g, r)
        }
        tilesFor(p, dropBits, minChance.value)
        if (exactRooms.value) for (i in shapes.indices) {
            val tiles = shapes[i]; val rMask = tileMask(tiles)
            if ((rMask and (occupiedMask or exactMask)) != 0L) continue
            val types = shapeTypes[i] ?: continue; exactMask = exactMask or rMask
            exactFill(g, tiles, types, shapeLcm[i])
            for (t in tiles) splits[t]?.let { overlay(g, (t % W) * TILE, (t / W) * TILE, it, Float.NaN, false) }
        }
        val bloodDoors = bloodDoorsNow.apply { fill(-1) }; bitLoop(blood) { bloodDoors[it] = 1 }
        val inBig = inBigNow.apply { fill(null) }; var inBigMask = 0L; val bigAt = bigChance.value / 100f
        for (room in p.bigRooms) {
            if (room.chance < bigAt || room.chance <= 0f) continue
            val rMask = tileMask(room.tiles); if ((rMask and (occupiedMask or exactMask or inBigMask)) != 0L) continue
            inBigMask = inBigMask or rMask; for (t in room.tiles) inBig[t] = room; greyRoom(g, room.tiles)
        }
        for (t in 0 until W * W) {
            if (hasBit(occupiedMask, t)) continue
            val isHint = hasBit(hints, t)
            if (stale && isHint && t !in splits) { plainTile(g, t); continue }
            if (hasBit(exactMask, t)) continue
            val probs = keptAt[t]; if (probs == null || v.roomAt[t] >= 0) { if (isHint) plainTile(g, t); continue }
            val x = (t % W) * TILE; val y = (t / W) * TILE
            inBig[t]?.let { room -> if (splits[t] != null || isHint) overlay(g, x, y, splits[t], room.chance, true); continue }
            val shownCls = shownClsAt[t]!!; val split = splits[t]
            val deadEnd = probs[Cls.PUZZLE] + probs[Cls.TRAP] + probs[Cls.YELLOW] + probs[Cls.RARE]; val one = probs[Cls.NORMAL]
            val bfCls = if (probs[Cls.BLOOD] >= probs[Cls.FAIRY]) Cls.BLOOD else Cls.FAIRY; val bf = probs[bfCls]
            val isDE = deadEnd > 0f && deadEnd >= deadEndAt; val isOne = one > 0f && one >= oneAt; val isBF = bf > 0f && bf >= bfAt
            val best = maxOf(if (isDE) deadEnd else 0f, if (isOne) one else 0f, if (isBF) bf else 0f)
            when {
                isBF && bf >= best -> { if (bfCls == Cls.BLOOD) bloodDoors[t] = if (split != null || isHint) 1 else 0; g.fill(x, y, x + ROOM, y + ROOM, dim(bfCls)); overlay(g, x, y, null, bf, true) }
                isDE && deadEnd >= best -> { deadEndGuess(g, x, y, t); overlay(g, x, y, null, deadEnd, true) }
                isOne -> { greyRoom(g, SINGLE[t]); overlay(g, x, y, split, one, split != null) }
                split != null || isHint -> {
                    g.fill(x, y, x + ROOM, y + ROOM, if (lcm) LcmStyle.UNOPENED else DungeonMap.unknownRoomColor.rgba)
                    var at = x.toFloat()
                    for (c in shownCls) { val wdt = probs[c] * ROOM; g.fill(at.roundToInt(), y, (at + wdt).roundToInt().coerceAtMost(x + ROOM), y + ROOM, dim(c)); at += wdt }
                    overlay(g, x, y, split, if (shownCls.isEmpty()) Float.NaN else probs[shownCls[0]], true)
                }
            }
        }
        val doorAt = doorChance.value / 100f; val deadEndBlood = v.rules.floor in 1..6
        for (d in p.doors) {
            if (d.chance < doorAt || d.chance <= 0f || hasBit(known, d.a) || hasBit(known, d.b)) continue
            if (deadEndBlood && (bloodDoors[d.a] >= 1 || bloodDoors[d.b] >= 1)) continue
            if (deadEndBlood) { if (bloodDoors[d.a] == 0) bloodDoors[d.a] = 1; if (bloodDoors[d.b] == 0) bloodDoors[d.b] = 1 }
            door(g, d)
        }
        return true
    }

    private fun door(g: GuiGraphicsExtractor, d: PredictedDoor) {
        if (lcm) {
            val c = when { !drop[Cls.BLOOD] && d.blood >= 0.5f * d.chance -> LcmStyle.darker(LcmStyle.BLOOD); !drop[Cls.FAIRY] && d.fairy >= 0.5f * d.chance -> LcmStyle.darker(LcmStyle.FAIRY); d.wither >= 0.5f * d.chance -> LcmStyle.WITHER; else -> LcmStyle.UNOPENED }
            LcmStyle.doorAt(g, d.a % W, d.a / W, d.b == d.a + 1, c); return
        }
        val c = when { !drop[Cls.BLOOD] && d.blood >= 0.5f * d.chance -> DungeonMap.bloodDoorColor; !drop[Cls.FAIRY] && d.fairy >= 0.5f * d.chance -> DungeonMap.fairyDoorColor; d.wither >= 0.5f * d.chance -> DungeonMap.witherDoorColor; else -> DungeonMap.normalDoorColor }
        val x = (d.a % W) * TILE; val y = (d.a / W) * TILE; val width = com.engineerclient.mapicons.MapSizes.door(); val half = (ROOM - width) / 2
        if (d.b == d.a + 1) g.fill(x + ROOM, y + half, x + TILE, y + half + width, c.rgba) else g.fill(x + half, y + ROOM, x + half + width, y + TILE, c.rgba)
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
    private val bloodDoorsNow = IntArray(W * W); private val inBigNow = arrayOfNulls<BigRoom>(W * W)
    private val SINGLE = Array(W * W) { intArrayOf(it) }; private val PERCENT = Array(101) { "$it%" }; private val guessColors = Array(5) { IntArray(it) }
    private var splitsFor: Prediction? = null; private var splitsMap: Map<Int, Split> = emptyMap()
    private fun splitsOf(p: Prediction): Map<Int, Split> = if (p === splitsFor) splitsMap else p.splits.associateBy { it.tile }.also { splitsMap = it; splitsFor = p }

    private val labels = HashMap<Split, Array<String>>()
    private var labelsP: Prediction? = null; private var labelsV: MapView? = null; private var labelsSecrets = false
    private fun labelsFor(p: Prediction, v: MapView) {
        val ws = splitSecrets.value; if (p === labelsP && v === labelsV && ws == labelsSecrets) return
        val secAt = if (ws) MapPredictor.splitSecrets(v, p.splits).let { s -> p.splits.indices.associate { p.splits[it].tile to s[it] } } else emptyMap()
        labels.clear()
        for (s in p.splits) {
            val sec = secAt[s.tile]?.let { " §b${it.roundToInt()}s" } ?: ""
            labels[s] = arrayOf(splitTop(s, true), splitTop(s, false), "§f~${s.rooms.roundToInt()}$sec")
        }
        labelsP = p; labelsV = v; labelsSecrets = ws
    }
    private fun splitTop(s: Split, blood: Boolean): String = buildList {
        val pz = s.expect[Cls.PUZZLE].roundToInt(); if (pz > 0) add("§d${if (pz > 1) pz else ""}P")
        if (s.expect[Cls.TRAP] >= 0.5f) add("§6T"); if (s.expect[Cls.YELLOW] >= 0.5f) add("§eY"); if (blood && s.expect[Cls.BLOOD] >= 0.5f) add("§cB")
    }.joinToString(" ").ifEmpty { "§7-" }

    private class ExactRoom(val tiles: IntArray, val types: List<Int>?, val lcmOrder: IntArray?, val sure: Boolean, val sureLines: List<String>, val blankLines: List<String>, val askLines: List<String>)
    private var groupsP: Prediction? = null; private var groupsNames: List<NamedRoom>? = null; private var groupsDrop = -1; private var groupsSteered: List<NamedRoom>? = null; private var groups: List<ExactRoom> = emptyList()

    private fun exactGroups(p: Prediction, all: List<NamedRoom>, dropBits: Int, steered: List<NamedRoom>?): List<ExactRoom> {
        if (p === groupsP && all === groupsNames && dropBits == groupsDrop && steered === groupsSteered) return groups
        val guesses = steered?.groupBy { it.tiles.joinToString(",") }
        return all.filter { val c = typeOfPool(it.name.pool); c < 0 || !drop[c] }.groupBy { it.tiles.joinToString(",") }.values.mapNotNull { names ->
            val tiles = names[0].tiles; if (names.sumOf { it.chance.toDouble() } < SURE) return@mapNotNull null
            val byType = names.groupBy { typeOfPool(it.name.pool) }.mapValues { (_, n) -> n.sumOf { it.chance.toDouble() } }
            val types = splitTypes(byType)?.ifEmpty { listOf(typeOfPool(names.maxBy { it.chance }.name.pool)) }
            val eitherBlaze = names.filter { it.name.name in SecretNames.BLAZES && it.chance > 0f }.map { it.name.name }.distinct().size > 1
            val (bestName, bestChance) = names.groupBy { if (eitherBlaze && it.name.name in SecretNames.BLAZES) "Blaze" else it.name.name }.mapValues { (_, n) -> n.sumOf { it.chance.toDouble() } }.maxBy { it.value }.let { it.key to it.value }
            val sec = names.map { it.name.secrets }.distinct().singleOrNull(); val suffix = if (sec != null && sec > 0) " 0/$sec" else ""
            fun lines(name: String) = (name + suffix).trim().split(" ").filter { it.isNotEmpty() }
            val kind = if (names.any { typeOfPool(it.name.pool) >= 0 }) null else names.map { com.engineerclient.mimic.MimicFinder.clearOf(it.name.name) }.distinct().singleOrNull()?.let { when (it) { "miniboss" -> "Miniboss"; "mob" -> "Mob"; else -> null } }
            val guess = guesses?.get(tiles.joinToString(","))?.groupBy { it.name.name }?.mapValues { (_, n) -> n.sumOf { it.chance.toDouble() } }?.maxByOrNull { it.value }?.takeIf { it.value > 0.5 }?.key
            val unsure = listOfNotNull(guess?.let { "$it?" }, kind).joinToString(" ")
            ExactRoom(tiles, types, types?.let { lcmOrder(tiles, it) }, bestChance >= SURE, if (bestChance >= SURE) lines(bestName) else emptyList(), lines(unsure), lines(unsure.ifEmpty { "?" }))
        }.also { groups = it; groupsP = p; groupsNames = all; groupsDrop = dropBits; groupsSteered = steered }
    }

    private val LCM_ORDER = listOf(Cls.PUZZLE, Cls.TRAP, Cls.YELLOW, Cls.RARE, Cls.BLOOD)
    private fun lcmOrder(tiles: IntArray, types: List<Int>): IntArray? = if (tiles.size == 1 && types.isNotEmpty() && types.all { it in SPLITTABLE }) types.sortedBy { LCM_ORDER.indexOf(it) }.toIntArray() else null

    private var tilesP: Prediction? = null; private var tilesDrop = -1; private var tilesMin = Float.NaN
    private var shapes: List<IntArray> = emptyList(); private var shapeTypes: Array<List<Int>?> = emptyArray(); private var shapeLcm: Array<IntArray?> = emptyArray()
    private val keptAt = arrayOfNulls<FloatArray>(W * W); private val shownClsAt = arrayOfNulls<IntArray>(W * W)
    private val deadEndAdm = arrayOfNulls<IntArray>(W * W); private val deadEndLcm = arrayOfNulls<IntArray>(W * W)

    private fun tilesFor(p: Prediction, dropBits: Int, min: Float) {
        if (p === tilesP && dropBits == tilesDrop && min == tilesMin) return
        tilesP = null; shapes = MapPredictor.certainShapes(p, SURE)
        shapeTypes = Array(shapes.size) { i ->
            val tiles = shapes[i]; val q = (p.probs[tiles[0]] ?: p.raw[tiles[0]])?.let(::kept)
            if (tiles.size > 1 || q == null) listOf(-1) else buildMap {
                for (c in 0 until Cls.COUNT) if (q[c] > 0f) merge(if (c == Cls.NORMAL || c == Cls.BIG) -1 else c, q[c].toDouble(), Double::plus)
            }.let(::splitTypes)
        }
        shapeLcm = Array(shapes.size) { i -> shapeTypes[i]?.let { lcmOrder(shapes[i], it) } }
        for (t in 0 until W * W) {
            val probs = p.probs[t]?.let(::kept); keptAt[t] = probs
            if (probs == null) { shownClsAt[t] = null; deadEndAdm[t] = null; deadEndLcm[t] = null; continue }
            shownClsAt[t] = SPECIALS.filter { probs[it] >= min }.sortedByDescending { probs[it] }.take(3).toIntArray()
            val de = probs[Cls.PUZZLE] + probs[Cls.TRAP] + probs[Cls.YELLOW] + probs[Cls.RARE]
            val types = intArrayOf(Cls.YELLOW, Cls.TRAP, Cls.PUZZLE, Cls.RARE).filter { probs[it] >= 0.05f * de }
            val keep = types.sortedByDescending { probs[it] }.take(3).toSet()
            deadEndAdm[t] = types.filter { it in keep }.toIntArray()
            deadEndLcm[t] = intArrayOf(Cls.PUZZLE, Cls.TRAP, Cls.YELLOW, Cls.RARE).filter { it in keep }.toIntArray()
        }
        tilesP = p; tilesDrop = dropBits; tilesMin = min
    }

    private fun typeOfPool(pool: Int): Int = when (pool) {
        MapStats.POOL_PUZZLE -> Cls.PUZZLE; MapStats.POOL_TRAP -> Cls.TRAP; MapStats.POOL_YELLOW -> Cls.YELLOW
        MapStats.POOL_BLOOD -> Cls.BLOOD; MapStats.POOL_FAIRY -> Cls.FAIRY; MapStats.POOL_RARE -> Cls.RARE; else -> -1
    }
    private fun exactColor(type: Int): Int = ((if (lcm) (if (type < 0) LcmStyle.NORMAL else lcmColor(type)) else (if (type < 0) DungeonMap.normalRoomColor else colorOf(type)).rgba) and 0xFFFFFF) or (exactOpacity.value * 255 / 100 shl 24)
    private fun guessColors(n: Int): IntArray = if (n < guessColors.size) guessColors[n] else IntArray(n)

    private fun fillStrips(g: GuiGraphicsExtractor, x: Int, y: Int, n: Int, colorAt: (Int) -> Int) {
        val part = ROOM / n.coerceAtLeast(1)
        for (i in 0 until n) g.fill(x + i * part, y, if (i == n - 1) x + ROOM else x + (i + 1) * part, y + ROOM, colorAt(i))
    }

    private fun exactFill(g: GuiGraphicsExtractor, tiles: IntArray, types: List<Int>, lcmOrder: IntArray?) {
        val x = (tiles[0] % W) * TILE; val y = (tiles[0] / W) * TILE
        if (lcm && lcmOrder != null) {
            val colors = guessColors(lcmOrder.size); for (i in lcmOrder.indices) colors[i] = LcmStyle.darker(lcmColor(lcmOrder[i]))
            LcmStyle.guessTile(g, x, y, colors); return
        }
        if (types.size <= 1 || tiles.size > 1) { fillTiles(g, tiles, exactColor(types.firstOrNull() ?: -1)); return }
        fillStrips(g, x, y, types.size) { exactColor(types[it]) }
    }

    private fun roomText(g: GuiGraphicsExtractor, r: ExactRoom) {
        var sx = 0.0; var sz = 0.0; var allKnown = true
        for (t in r.tiles) { sx += (t % W) * TILE + ROOM / 2f; sz += (t / W) * TILE + ROOM / 2f; if (!hasBit(frameKnownMask, t)) allKnown = false }
        val cx = (sx / r.tiles.size).toFloat(); val cz = (sz / r.tiles.size).toFloat()
        val lines = if (r.sure) r.sureLines else if (lcm || allKnown) r.blankLines else r.askLines
        val fontH = mc.font.lineHeight; val scale = DungeonMap.textScaling; val totalH = (lines.size - 1) * fontH * scale
        for (i in lines.indices) centeredScaled(g, lines[i], cx, cz - totalH / 2f + i * fontH * scale, scale, 0xFFB4B4B4.toInt())
    }

    private fun greyRoom(g: GuiGraphicsExtractor, tiles: IntArray) = fillTiles(g, tiles, if (customColors.value) predRoom.value.rgba else BIG_GREY.rgba)

    private fun fillTiles(g: GuiGraphicsExtractor, tiles: IntArray, c: Int) {
        val mask = tileMask(tiles)
        for (t in tiles) {
            val x = (t % W) * TILE; val y = (t / W) * TILE
            val right = t % W + 1 < W && hasBit(mask, t + 1); val down = t + W < W * W && hasBit(mask, t + W)
            g.fill(x, y, x + ROOM, y + ROOM, c)
            if (right) g.fill(x + ROOM, y, x + TILE, y + ROOM, c)
            if (down) g.fill(x, y + ROOM, x + ROOM, y + TILE, c)
            if (right && down && hasBit(mask, t + W + 1)) g.fill(x + ROOM, y + ROOM, x + TILE, y + TILE, c)
        }
    }

    private fun deadEndGuess(g: GuiGraphicsExtractor, x: Int, y: Int, t: Int) {
        if (lcm) {
            val types = deadEndLcm[t]!!; val colors = guessColors(types.size)
            for (i in types.indices) colors[i] = dim(types[i]); LcmStyle.guessTile(g, x, y, colors); return
        }
        val types = deadEndAdm[t]!!
        if (!customColors.value && types.size == 1) { g.fill(x, y, x + ROOM, y + ROOM, colorOf(types[0]).rgba); return }
        fillStrips(g, x, y, minOf(types.size, 3)) { dim(types[it]) }
    }

    private fun overlay(g: GuiGraphicsExtractor, x: Int, y: Int, split: Split?, chance: Float, question: Boolean) {
        val label = split != null && splitText.value
        if (label) splitLabel(g, x, y, split!!) else if (question && !lcm) icon(g, x, y)
        if (!chance.isNaN() && chances.value) {
            val pct = (chance * 100).roundToInt()
            small(g, if (pct in 0..100) PERCENT[pct] else "$pct%", x + ROOM / 2, if (label || !lcm) y + 13 else y + 8)
        }
    }

    private fun icon(g: GuiGraphicsExtractor, x: Int, y: Int) {
        if (!com.engineerclient.mapicons.MapIcons.showQuestionMarks) return
        val size = ROOM - 4; g.blit(RenderPipelines.GUI_TEXTURED, question, x + 2, y + 2, size.toFloat(), size.toFloat(), size, size, size, size)
    }

    private fun splitLabel(g: GuiGraphicsExtractor, x: Int, y: Int, s: Split) {
        val l = labels[s] ?: return; small(g, if (drop[Cls.BLOOD]) l[1] else l[0], x + ROOM / 2, y + 3)
        val mimic = com.engineerclient.mimic.MimicFinder.splitChance(s.tile)
        small(g, if (mimic != null && mimic >= 0.01) l[2] + " §cM${(mimic * 100).roundToInt()}%" else l[2], x + ROOM / 2, y + 8)
    }

    private fun small(g: GuiGraphicsExtractor, text: String, cx: Int, cy: Int) =
        centeredScaled(g, text, cx.toFloat(), cy.toFloat(), minOf(0.45f, (ROOM - 1f) / maxOf(1, mc.font.width(text))), -1)

    private fun centeredScaled(g: GuiGraphicsExtractor, text: String, cx: Float, cy: Float, scale: Float, color: Int) {
        g.pose().pushMatrix(); g.pose().translate(cx, cy); g.pose().scale(scale)
        g.centeredText(mc.font, text, 0, -mc.font.lineHeight / 2, color); g.pose().popMatrix()
    }
}
