package com.engineerclient.dungeon

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.impl.dungeon.SecretClicked
import com.adm.features.impl.dungeon.map.*
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.utils.*
import com.adm.utils.Color.Companion.multiplyAlpha
import com.adm.utils.Color.Companion.multiplyAlphaRgba
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient
import com.engineerclient.dungeonpack.pack.*
import com.engineerclient.dungeonpack.pack.rooms.*
import com.engineerclient.dungeonpack.pack.secrets.*
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.pov.KnownWorld
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.*
import net.minecraft.world.item.DyeColor
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.phys.*
import java.util.*
import java.util.concurrent.CompletableFuture
import kotlin.math.abs

object SecretCounter {
    private val dropdown = DropdownSetting("Counter", desc = "The room's secret count as a HUD.")
    private val show = BooleanSetting("Show Counter", true, desc = "The room's secrets found and total; the action bar's count goes while it's on.").withDependency { dropdown.value }
    private val hud = SecretClicked.HUD("Secret Counter", "Where the counter sits.", false, 470, 300, 1.5f) { ex ->
        if (!show.value) return@HUD 0 to 0
        val (found, max) = if (ex) 3 to 5 else count?.takeIf { DungeonUtils.inClear } ?: return@HUD 0 to 0
        val code = when { found >= max -> "§a"; found == 0 -> "§c"; else -> "§e" }
        textDim("$code$found/$max", 0, 0, Colors.WHITE)
    }.withStateHash { val c = count; if (c == null || !show.value || !DungeonUtils.inClear) 0L else EngineerHudCache.mix(c.first + 1L, c.second) }.withDependency { dropdown.value }
    private val SECRETS = Regex("""\s*(§.)*\d+/\d+ Secrets"""); private val COUNT = Regex("""(\d+)/(\d+) Secrets"""); private var count: Pair<Int, Int>? = null
    fun install() {
        for (s in arrayOf(dropdown, show, hud)) SecretClicked.registerSetting(s)
        on<LevelEvent.Load> { count = null }
        on<RoomEnterEvent> { val r = room; val max = r?.data?.maxSecrets ?: 0; count = if (r == null || max <= 0) null else (if (r.checkmark == MapCheckmark.GREEN) max else r.foundSecrets ?: 0) to max }
        SubscribeWhile.add(this, { count = null }) { SecretClicked.enabled && show.value }
    }
    @JvmStatic fun overlay(c: Component): Component {
        if (!(SecretClicked.enabled && show.value && DungeonUtils.inDungeons)) return c
        val m = COUNT.find(c.string.noControlCodes) ?: return c; count = m.groupValues[1].toInt() to m.groupValues[2].toInt()
        val parts = ArrayList<Pair<Style, String>>(); c.visit({ style, text -> parts += style to text; Optional.empty<Unit>() }, Style.EMPTY)
        val range = SECRETS.find(parts.joinToString("") { it.second })?.range ?: return c
        val out = Component.empty(); var at = 0
        for ((style, text) in parts) { val start = at; at += text.length; val keep = buildString { for (i in start until at) if (i !in range) append(text[i - start]) }; if (keep.isNotEmpty()) out.append(Component.literal(keep).setStyle(style)) }
        return out
    }
}
object SecretWaypoints {
    enum class Style(private val label: String) { CELL("Devonian"), OUTLINE("Outline"), FILLED_OUTLINE("Filled Outline"), FULL_BLOCK("Full Block"); override fun toString() = label }
    private enum class Kind(val label: String, val tag: String = label) { CHEST("Chest"), ITEM("Item"), ESSENCE("Essence"), BAT("Bat"), KEY("Redstone Key", "Redstone"), LEVER("Lever") }
    private class Spot(val kind: Kind, val pos: BlockPos, val box: AABB)
    private class RoomSpots(val room: DungeonRoom, val rotation: Any?, val clay: Boolean, val tiles: Int, val core: Int?, val pack: RoomPack, val spots: List<Spot>)
    class ChestSite(val pos: BlockPos, val locked: Boolean, val extra: Boolean)
    class Located(val rot: Rot, private val placement: Placement, secrets: DesignSecrets, puzzle: Boolean) {
        val sites = if (puzzle) secrets.sites.filter { !it.id.startsWith('x') } else secrets.sites; val levers = secrets.levers
        val chests by lazy { sites.filter { it.type == SecretType.CHEST || it.type == SecretType.LOCKED_CHEST }.map { ChestSite(world(it.pos), it.type == SecretType.LOCKED_CHEST, it.id.startsWith('x')) } }
        fun world(p: Pos) = placement.toWorld(p.x, p.y, p.z).let { BlockPos(it.x, it.y, it.z) }
    }
    private val dropdown = DropdownSetting("Waypoints", desc = "Boxes every secret in the clear.")
    private val show = BooleanSetting("Secret Waypoints", false, desc = "Boxes every secret in the clear.").withDependency { dropdown.value }
    private val style = SelectorSetting("Style", Style.CELL, desc = "How each secret is drawn.").withDependency { dropdown.value && show.value }
    private val lineWidth = NumberSetting("Line Width", 2.0, 0.5..10.0, 0.5, desc = "Outline thickness.").withDependency { dropdown.value && show.value && style.value != Style.FULL_BLOCK }
    private val fillOpacity = NumberSetting("Fill Opacity", 80, 0..255, 1, desc = "How see-through the fill is.").withDependency { dropdown.value && show.value && style.value == Style.FILLED_OUTLINE }
    private val smallBoxes = BooleanSetting("Small Boxes", true, desc = "Boxes fit the secret instead of the whole block, like Devonian.").withDependency { dropdown.value && show.value }
    private val chestColor = ColorSetting("Chest Color", Color(0, 255, 0), true, desc = "Chests.").withDependency { dropdown.value && show.value }
    private val itemColor = ColorSetting("Item Color", Color(0, 0, 255), true, desc = "Items.").withDependency { dropdown.value && show.value }
    private val essenceColor = ColorSetting("Essence Color", Color(255, 0, 255), true, desc = "Wither essence.").withDependency { dropdown.value && show.value }
    private val batColor = ColorSetting("Bat Color", Color(0, 255, 150), true, desc = "Bats.").withDependency { dropdown.value && show.value }
    private val keyColor = ColorSetting("Redstone Key Color", Color(255, 0, 0), true, desc = "Redstone Key spots.").withDependency { dropdown.value && show.value }
    private val leverColor = ColorSetting("Lever Color", Color(0, 150, 255), true, desc = "Levers.").withDependency { dropdown.value && show.value }
    private val text = BooleanSetting("Secret Text", false, desc = "Names each secret.").withDependency { dropdown.value && show.value }
    private val hideCollected = BooleanSetting("Hide Collected", true, desc = "Removes a secret once it is taken.").withDependency { dropdown.value && show.value }
    private val throughWalls = BooleanSetting("Secret Through Walls", true, desc = "Draws them through walls.").withDependency { dropdown.value && show.value }
    private val currentRoomOnly = BooleanSetting("Current Room Only", true, desc = "Only the secrets of the room you're in.").withDependency { dropdown.value && show.value }
    private val hideGreen = BooleanSetting("Hide Green Rooms", true, desc = "No waypoints in a room whose checkmark is green.").withDependency { dropdown.value && show.value }
    @Volatile private var ownPack: RoomPack? = null; @Volatile private var loading = false; @Volatile private var retryAt = 0L
    private val roomsPack: RoomPack? get() = KnownWorld.roomPack ?: ownPack
    private val placed = HashMap<String, List<Spot>>(); private val sitesCache = HashMap<String, Located>()
    private val byRoom = IdentityHashMap<DungeonRoom, RoomSpots>(); private val shown = ArrayList<RoomSpots>()
    private var spots: List<Spot> = emptyList(); private val collected = HashSet<BlockPos>(); private val cores = HashMap<Pair<Int, Int>, Int>()
    private var lastChest: BlockPos? = null; private var lastChestAt = 0L; private var ticks = 0; private var lastRoom: DungeonRoom? = null
    private val blueClay by lazy { Blocks.DYED_TERRACOTTA.pick(DyeColor.BLUE) }
    val packWanted get() = SecretClicked.enabled && show.value || com.adm.features.impl.dungeon.Mimic.chestHighlightOn
    val pack: RoomPack? get() = roomsPack ?: null.also { load() }
    fun install() {
        for (s in arrayOf(dropdown, show, style, lineWidth, fillOpacity, smallBoxes, chestColor, itemColor, essenceColor, batColor, keyColor, leverColor, text, hideCollected, throughWalls, currentRoomOnly, hideGreen))
            SecretClicked.registerSetting(s)
        on<LevelEvent.Load> { reset() }
        on<TickEvent.End> {
            if (!DungeonUtils.inClear) return@on; val room = DungeonUtils.currentRoom
            if (++ticks % 10 != 0 && room === lastRoom) return@on; lastRoom = room
            val pack = roomsPack ?: return@on load(); EngineerClient.safely("secret waypoints") { refresh(room, pack) }
        }
        on<SecretPickupEvent.Interact> { val s = spots.firstOrNull { it.pos == blockPos } ?: return@on; collected += s.pos; if (s.kind == Kind.CHEST) { lastChest = s.pos; lastChestAt = System.currentTimeMillis() } }
        on<SecretPickupEvent.Item> { take(Kind.ITEM, entity.x, entity.z, 8.0) }
        on<SecretPickupEvent.Bat> { take(Kind.BAT, packet.x, packet.z, 10.0) }
        on<MessageEvent.Chat> { if (message == "That chest is locked!" && System.currentTimeMillis() - lastChestAt < 1000) lastChest?.let { collected -= it } }
        on<RenderExtractEvent> {
            if (!DungeonUtils.inClear) return@on; val depth = !throughWalls.value; val st = style.value; val width = lineWidth.value.toFloat()
            val fill = fillOpacity.value / 255f; val cam = EngineerClient.mc.gameRenderer.mainCamera().position(); val cull = !currentRoomOnly.value
            for (r in shown) {
                if (hideGreen.value && r.room.checkmark == MapCheckmark.GREEN) continue
                for (s in r.spots) {
                    if (hideCollected.value && s.pos in collected) continue
                    if (cull) { val dx = s.pos.x + 0.5 - cam.x; val dz = s.pos.z + 0.5 - cam.z; if (dx * dx + dz * dz > 4096.0) continue }
                    val c = when (s.kind) { Kind.CHEST -> chestColor.value; Kind.ITEM -> itemColor.value; Kind.ESSENCE -> essenceColor.value; Kind.BAT -> batColor.value; Kind.KEY -> keyColor.value; Kind.LEVER -> leverColor.value }
                    val box = if (smallBoxes.value) s.box else AABB(s.pos)
                    when (st) { Style.CELL, Style.OUTLINE -> drawWireFrameBox(box, c, width, depth); Style.FILLED_OUTLINE -> { fillBox(box, c, fill, depth); drawWireFrameBox(box, c, width, depth) }; Style.FULL_BLOCK -> { fillBox(box, c, 0.3f, depth); drawWireFrameBox(box, c, 2f, depth) } }
                    if (!text.value) continue
                    if (st == Style.CELL) { val at = Vec3(s.pos.x + 0.5, s.pos.y + 1.0, s.pos.z + 0.5); drawText(s.kind.tag, at, 2f * maxOf(1.0, at.distanceTo(cam) / 20.0).toFloat(), depth) }
                    else drawText(s.kind.label, Vec3(box.center.x, box.maxY + 0.3, box.center.z), 1f, depth)
                }
            }
        }
        SubscribeWhile.add(this, ::reset) { SecretClicked.enabled && show.value }
    }
    private fun reset() { placed.clear(); sitesCache.clear(); byRoom.clear(); shown.clear(); spots = emptyList(); collected.clear(); cores.clear(); lastChest = null; lastRoom = null }
    private fun RenderExtractEvent.fillBox(box: AABB, c: Color, f: Float, depth: Boolean) = if (c.alphaFloat * f >= 0.999f) drawFilledBox(box, c.multiplyAlpha(f), depth) else drawFilledBox(box, c.multiplyAlphaRgba(f), depth)
    private fun refresh(here: DungeonRoom?, pack: RoomPack) {
        var changed = false; var n = 0
        fun add(room: DungeonRoom) {
            for (i in 0 until n) if (shown[i].room === room) return
            var e = byRoom[room]; val clay = room.clayPos != null
            if (e == null || e.rotation !== room.rotation || e.clay != clay || e.tiles != room.tiles.size || e.pack !== pack || (e.core == null && core(room) != null)) { e = RoomSpots(room, room.rotation, clay, room.tiles.size, core(room), pack, spotsOf(room, pack)); byRoom[room] = e; changed = true }
            if (n < shown.size) { if (shown[n] !== e) { shown[n] = e; changed = true } } else { shown.add(e); changed = true }; n++
        }
        if (currentRoomOnly.value) here?.let(::add) else for (r in DungeonScan.rooms) add(r)
        while (shown.size > n) { shown.removeAt(shown.size - 1); changed = true }
        if (changed) spots = shown.flatMap { it.spots }
    }
    fun chestSpots(room: DungeonRoom): List<BlockPos> = (roomsPack ?: return emptyList<BlockPos>().also { load() }).let { spotsOf(room, it).mapNotNull { s -> s.pos.takeIf { s.kind == Kind.CHEST } } }
    fun chestSites(room: DungeonRoom): List<ChestSite>? = located(room)?.chests
    private inline fun <T> resolve(room: DungeonRoom, pack: RoomPack, requireClay: Boolean, crossinline build: (String, Rot, Placement, DesignSecrets) -> T): T? {
        val name = room.data?.name ?: return null; val rot = Rot.fromWord(room.rotation?.name) ?: return null
        if (requireClay) { val clay = room.clayPos ?: return null; val level = EngineerClient.mc.level ?: return null; if (name != "Fairy" && (!level.isLoaded(clay) || level.getBlockState(clay).block !== blueClay)) return null }
        else if (room.shape == RoomShape.OneByOne && room.clayPos == null && name != "Fairy") return null
        val tiles = room.tiles.map { Tile(it.x, it.z) }; if (tiles.isEmpty() || tiles.any { it.x !in 0..5 || it.z !in 0..5 }) return null
        val design = core(room)?.let { pack.designByCore(it) }?.let { pack.design(it.design) } ?: pack.designsByName(name).firstOrNull() ?: return null
        val p = try { design.place(rot, tiles) } catch (_: Exception) { return null }; val d = SecretPack.bundled.design(design.id) ?: return null
        return build("${design.id}|$rot|$tiles", rot, p, d)
    }
    fun located(room: DungeonRoom): Located? = (roomsPack ?: run { load(); return null }).let { pack -> resolve(room, pack, true) { key, rot, p, d -> sitesCache.getOrPut(key) { Located(rot, p, d, room.data?.type == RoomType.PUZZLE) } } }
    private fun spotsOf(room: DungeonRoom, pack: RoomPack): List<Spot> = resolve(room, pack, false) { key, _, p, d ->
        placed.getOrPut(key) {
            val out = ArrayList<Spot>(); val puzzle = room.data?.type == RoomType.PUZZLE
            for (s in d.sites) {
                if (s.id.startsWith('x') && (puzzle || (s.type == SecretType.ITEM && onChest(s.pos, d.sites)))) continue
                val kind = when (s.type) { SecretType.CHEST, SecretType.LOCKED_CHEST -> Kind.CHEST; SecretType.ITEM -> Kind.ITEM; SecretType.ESSENCE -> Kind.ESSENCE; SecretType.BAT -> Kind.BAT; SecretType.KEY -> continue }
                out += spot(kind, s.pos, p)
            }
            for (l in d.levers) out += spot(Kind.LEVER, l.pos, p); d.key?.skulls?.forEach { out += spot(Kind.KEY, it.first, p) }; out
        }
    } ?: emptyList()
    private fun load() {
        if (loading || System.currentTimeMillis() < retryAt) return; loading = true
        CompletableFuture.runAsync {
            val dir = PackFiles.defaultDir(); val report = PackReport()
            val p = runCatching { RoomPack.load(PackSource.resolve(dir, BundledPacks.JAR, PackFiles.cacheRootFor(dir), report, listOf(PackFiles.ROOMS_INDEX, PackFiles.ROOMS_BLOCKS)), report) }.onFailure { report.error(it.toString()) }.getOrNull()
            ownPack = p; if (p == null) { EngineerClient.logger.warn("[ec] Secret Waypoints couldn't load the rooms pack: ${report.errors().joinToString("; ")}"); retryAt = System.currentTimeMillis() + 60_000L; loading = false }
        }
    }
    private fun take(kind: Kind, x: Double, z: Double, reach: Double) {
        var best: BlockPos? = null; var bestD = reach
        for (s in spots) if (s.kind == kind && s.pos !in collected) { val d = abs(s.pos.x + 0.5 - x) + abs(s.pos.z + 0.5 - z); if (d < bestD) { bestD = d; best = s.pos } }
        best?.let { collected += it }
    }
    private fun onChest(at: Pos, sites: List<SecretSite>) = sites.any { (it.type == SecretType.CHEST || it.type == SecretType.LOCKED_CHEST) && it.pos.x == at.x && it.pos.z == at.z && at.y - it.pos.y in 1..2 }
    private fun spot(kind: Kind, c: Pos, p: Placement): Spot {
        val w = p.toWorld(c.x, c.y, c.z); val x = w.x.toDouble(); val y = w.y.toDouble(); val z = w.z.toDouble()
        val box = when (kind) { Kind.CHEST -> AABB(x + 0.0625, y, z + 0.0625, x + 0.9375, y + 0.875, z + 0.9375); Kind.LEVER -> AABB(x + 0.25, y, z + 0.25, x + 0.75, y + 0.6, z + 0.75); Kind.BAT -> AABB(x + 0.25, y + 0.25, z + 0.25, x + 0.75, y + 0.75, z + 0.75); else -> AABB(x + 0.25, y, z + 0.25, x + 0.75, y + 0.5, z + 0.75) }
        return Spot(kind, BlockPos(w.x, w.y, w.z), box)
    }
    private fun core(room: DungeonRoom): Int? {
        val cs = room.data?.cores ?: return null; val level = EngineerClient.mc.level ?: return null
        for (t in room.tiles) {
            cores[t.x to t.z]?.takeIf { it in cs }?.let { return it }
            val cx = (t.x - 6) * 2; val cz = (t.z - 6) * 2; val chunk = level.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false) as? LevelChunk ?: continue
            val core = WorldScan.getRoomCore(chunk, IVec2(cx * 16 + 7, cz * 16 + 7)).first; if (core in cs) { cores[t.x to t.z] = core; return core }
        }
        return null
    }
}
