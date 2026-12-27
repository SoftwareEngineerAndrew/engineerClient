package com.engineerclient.dungeon

import com.engineerclient.EngineerClient
import com.engineerclient.dungeonpack.pack.BundledPacks
import com.engineerclient.dungeonpack.pack.PackFiles
import com.engineerclient.dungeonpack.pack.PackReport
import com.engineerclient.dungeonpack.pack.PackSource
import com.engineerclient.dungeonpack.pack.Pos
import com.engineerclient.dungeonpack.pack.Rot
import com.engineerclient.dungeonpack.pack.Tile
import com.engineerclient.dungeonpack.pack.rooms.Placement
import com.engineerclient.dungeonpack.pack.rooms.RoomPack
import com.engineerclient.dungeonpack.pack.secrets.DesignSecrets
import com.engineerclient.dungeonpack.pack.secrets.SecretPack
import com.engineerclient.dungeonpack.pack.secrets.SecretSite
import com.engineerclient.dungeonpack.pack.secrets.SecretType
import com.engineerclient.pov.KnownWorld
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.SecretPickupEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.SubscribeWhile
import adm.ec.events.core.on
import adm.ec.features.dungeon.SecretClicked
import adm.ec.skyblock.DungeonScan
import adm.ec.skyblock.WorldScan
import adm.ec.skyblock.DungeonRoom
import adm.ec.skyblock.MapCheckmark
import adm.ec.skyblock.RoomShape
import adm.ec.skyblock.RoomType
import adm.ec.utils.Color
import adm.ec.utils.Color.Companion.multiplyAlpha
import adm.ec.utils.Color.Companion.multiplyAlphaRgba
import adm.ec.utils.IVec2
import adm.ec.utils.render.BoxBatch
import adm.ec.utils.render.drawText
import com.engineerclient.render.overlay.BoxBatchKeys
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import adm.ec.skyblock.DungeonUtils
import net.minecraft.core.BlockPos
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.IdentityHashMap
import java.util.concurrent.CompletableFuture
import kotlin.math.abs

// Visual style credit: "Devonian" style and fitted "Small Boxes" secret waypoints inspired by Devonian by Synnerz (github.com/Synnerz/devonian). Clean-room implementation.
object SecretWaypoints {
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
    private val crypts = BooleanSetting("Crypt Highlight", false, desc = "Boxes each crypt not yet blown open, until you have the 5 that count for score.").withDependency { dropdown.value }
    private val cryptColor = ColorSetting("Crypt Color", Color(255, 255, 255), true, desc = "Crypt boxes.").withDependency { dropdown.value && crypts.value }
    private val princeCrypts = BooleanSetting("Prince Crypt Color", true, desc = "Draws crypts that can spawn a Prince in a different color.").withDependency { dropdown.value && crypts.value }
    private val princeCryptColor = ColorSetting("Prince Color", Color(255, 215, 0), true, desc = "Color for Prince crypt boxes.").withDependency { dropdown.value && crypts.value && princeCrypts.value }

    enum class Style(private val label: String) { CELL("Devonian"), OUTLINE("Outline"), FILLED_OUTLINE("Filled Outline"), FULL_BLOCK("Full Block"); override fun toString() = label }

    private enum class Kind(val label: String, val tag: String = label) { CHEST("Chest"), ITEM("Item"), ESSENCE("Essence"), BAT("Bat"), KEY("Redstone Key", "Redstone"), LEVER("Lever"), CRYPT("Crypt"), PRINCE_CRYPT("Prince Crypt") }

    private class Spot(val kind: Kind, val pos: BlockPos, val box: AABB, val blocks: List<BlockPos> = emptyList())

    private val secrets get() = SecretPack.bundled
    @Volatile private var ownPack: RoomPack? = null
    @Volatile private var loading = false
    @Volatile private var retryAt = 0L
    private val roomsPack: RoomPack? get() = KnownWorld.roomPack ?: ownPack

    // cache key: rotation, clay, tiles, core, pack
    private class RoomSpots(val room: DungeonRoom, val rotation: Any?, val clay: Boolean, val tiles: Int, val core: Int?, val pack: RoomPack, val spots: List<Spot>)

    private const val CULL = 64.0
    private val placed = HashMap<String, List<Spot>>()
    private val byRoom = IdentityHashMap<DungeonRoom, RoomSpots>()
    private val shown = ArrayList<RoomSpots>()
    private var spots: List<Spot> = emptyList()
    private val collected = HashSet<BlockPos>()
    private val cores = HashMap<Pair<Int, Int>, Int>()
    private var lastChest: BlockPos? = null
    private var lastChestAt = 0L
    private var ticks = 0
    private var cryptTicks = 0
    private var lastRoom: DungeonRoom? = null
    // retained boxes (World Overlays): key = the visible spot set (after green/collected/distance filters) + look settings
    private val layer = OverlayLayer(OverlayOwner.SECRET_WAYPOINTS, "secrets")

    // Tick wave: refresh on input changes instead of every 10 t (A/B: Tick Engine > Polls > Secret Waypoints Events).
    object Tw {
        @JvmField @Volatile var events = true
        @JvmField @Volatile var shadow = false
        @JvmField var refreshes = 0L
        @JvmField var skipped = 0L
        @JvmField var mismatches = 0L
    }

    private var seenVersion = -1
    private var seenRoom: DungeonRoom? = null
    private var seenPack: RoomPack? = null
    private var seenCurrentOnly = false
    @Volatile private var worldDirty = true

    private fun inputsChanged(room: DungeonRoom?, pack: RoomPack): Boolean {
        val v = adm.ec.features.impl.dungeon.map.tile.DungeonRoom.version
        val only = currentRoomOnly.value
        val changed = worldDirty || v != seenVersion || pack !== seenPack || only != seenCurrentOnly || (only && room !== seenRoom)
        seenVersion = v; seenPack = pack; seenCurrentOnly = only; seenRoom = room; worldDirty = false
        return changed
    }

    fun install() {
        for (s in listOf(dropdown, show, style, lineWidth, fillOpacity, smallBoxes, chestColor, itemColor, essenceColor, batColor, keyColor, leverColor, text, hideCollected, throughWalls, currentRoomOnly, hideGreen,
            crypts, cryptColor, princeCrypts, princeCryptColor))
            SecretClicked.registerSetting(s)

        on<LevelEvent.Load> { reset() }

        on<TickEvent.End>(gate = adm.ec.events.core.GateState.CLEAR) { // gate: active() = inClear, checked first
            if (!active()) return@on
            val room = DungeonUtils.currentRoom
            if (!Tw.events) {
                // old path: new room immediate, else every 10t as rooms get found/rotated
                if (++ticks % 10 != 0 && room === lastRoom) return@on
                lastRoom = room
                val pack = roomsPack ?: return@on load()
                Tw.refreshes++
                EngineerClient.safely("secret waypoints") { refresh(room, pack) }
                if (crypts.value) markBlownCrypts()
                return@on
            }
            val pack = roomsPack ?: return@on load()
            if (inputsChanged(room, pack)) {
                Tw.refreshes++
                EngineerClient.safely("secret waypoints") { refresh(room, pack) }
            } else if (Tw.shadow && ++ticks % 10 == 0) {
                // old 10t poll: a change it makes was missed by the triggers
                var changed = false
                EngineerClient.safely("secret waypoints shadow") { changed = refresh(room, pack) }
                if (changed) {
                    Tw.mismatches++
                    if (Tw.mismatches <= 20) EngineerClient.logger.warn("[TickWave][SecretWaypointsShadow] 10t refresh changed shown rooms with no trigger room={} rooms={}", room?.name, DungeonScan.rooms.size)
                }
            } else Tw.skipped++
            // blown crypts: block states polled at the old refresh cadence (no trigger covers them)
            if (crypts.value && ++cryptTicks % 10 == 0) markBlownCrypts()
        }

        // Triggers for refresh(): rooms (adm.ec.features.impl.dungeon.map.tile.DungeonRoom.version: data, rotation, clay, tiles, new rooms), current room, rooms pack
        // identity, "Current Room Only", and chunks arriving (a room's core is read from its chunk).
        on<adm.ec.events.ChunkEvent.Load>(gate = adm.ec.events.core.GateState.CLEAR) { worldDirty = true }
        adm.ec.events.core.GateState.onOpened { if ((it and adm.ec.events.core.GateState.CLEAR) != 0L) worldDirty = true }

        on<SecretPickupEvent.Interact> {
            val spot = spots.firstOrNull { it.pos == blockPos } ?: return@on
            collected += spot.pos
            if (spot.kind == Kind.CHEST) { lastChest = spot.pos; lastChestAt = System.currentTimeMillis() }
        }

        on<SecretPickupEvent.Item> { val e = entity ?: return@on; take(Kind.ITEM, e.x, e.z, 8.0) }

        on<SecretPickupEvent.Bat> { val e = entity ?: return@on; take(Kind.BAT, e.x, e.z, 10.0) }

        on<MessageEvent.Chat>(chat = adm.ec.events.core.ChatKeys.exact("That chest is locked!")) {
            // locked chest still holds its secret
            if (text == "That chest is locked!" && System.currentTimeMillis() - lastChestAt < 1000) lastChest?.let { collected -= it }
        }

        on<RenderExtractEvent>(gate = adm.ec.events.core.GateState.CLEAR) { // gate: active() = inClear, checked first
            if (!active()) return@on
            val depth = !throughWalls.value
            val st = style.value
            val width = lineWidth.value.toFloat()
            val fill = fillOpacity.value / 255f
            val cam = EngineerClient.mc.gameRenderer.mainCamera().position()
            val cull = !currentRoomOnly.value
            val small = smallBoxes.value
            val secretsOn = show.value
            // crypts count for score whatever the room's checkmark or Show
            val cryptsLeft = crypts.value && DungeonUtils.cryptCount < CRYPTS_FOR_SCORE
            val princeLeft = crypts.value && princeCrypts.value && !DungeonUtils.princeKilled
            var key = OverlayKeys.versioned(
                OverlayKeys.L_SECRET_WAYPOINTS, st.ordinal.toLong(), OverlayKeys.pack(fillOpacity.value, width.toRawBits()), OverlayKeys.bits(depth, small, secretsOn, cryptsLeft),
            )
            key = BoxBatchKeys.mix(key, OverlayKeys.bits(princeLeft, princeCrypts.value).toInt())
            for (kind in Kind.entries) key = BoxBatchKeys.mix(key, colorOf(kind).rgba)
            for (i in shown.indices) {
                val r = shown[i]
                val green = hideGreen.value && r.room.checkmark == MapCheckmark.GREEN
                for (j in r.spots.indices) {
                    val s = r.spots[j]
                    val visibleSpot = when (s.kind) {
                        Kind.CRYPT -> cryptShown(s, cryptsLeft)
                        Kind.PRINCE_CRYPT -> cryptShown(s, cryptsLeft || princeLeft)
                        else -> secretsOn && !green && visible(s, cam.x, cam.z, cull)
                    }
                    if (visibleSpot) key = BoxBatchKeys.mix(key, System.identityHashCode(s))
                }
                key = BoxBatchKeys.mix(key, System.identityHashCode(r))
            }
            layer.draw(this, key) { batch ->
                for (i in shown.indices) {
                    val r = shown[i]
                    val green = hideGreen.value && r.room.checkmark == MapCheckmark.GREEN
                    for (j in r.spots.indices) {
                        val s = r.spots[j]
                        if (s.kind == Kind.CRYPT) {
                            if (cryptShown(s, cryptsLeft)) batch.outline(s.box, cryptColor.value, width, depth)
                            continue
                        }
                        if (s.kind == Kind.PRINCE_CRYPT) {
                            if (cryptShown(s, cryptsLeft || princeLeft)) {
                                val col = if (princeCrypts.value) princeCryptColor.value else cryptColor.value
                                batch.outline(s.box, col, width, depth)
                            }
                            continue
                        }
                        if (!secretsOn || green || !visible(s, cam.x, cam.z, cull)) continue
                        val c = colorOf(s.kind)
                        val box = if (small) s.box else AABB(s.pos)
                        when (st) {
                            Style.CELL, Style.OUTLINE -> batch.outline(box, c, width, depth)
                            Style.FILLED_OUTLINE -> {
                                fillBox(batch, box, c, fill, depth)
                                batch.outline(box, c, width, depth)
                            }
                            Style.FULL_BLOCK -> {
                                fillBox(batch, box, c, 0.3f, depth)
                                batch.outline(box, c, 2f, depth)
                            }
                        }
                    }
                }
            }
            if (!text.value || !secretsOn) return@on
            for (i in shown.indices) {
                val r = shown[i]
                if (hideGreen.value && r.room.checkmark == MapCheckmark.GREEN) continue
                for (j in r.spots.indices) {
                    val s = r.spots[j]
                    if ((s.kind == Kind.CRYPT || s.kind == Kind.PRINCE_CRYPT) || !visible(s, cam.x, cam.z, cull)) continue
                    val box = if (small) s.box else AABB(s.pos)
                    if (st == Style.CELL) {
                        // >20 blocks: scale w/ distance, constant screen size
                        val at = Vec3(s.pos.x + 0.5, s.pos.y + 1.0, s.pos.z + 0.5)
                        drawText(s.kind.tag, at, 2f * maxOf(1.0, at.distanceTo(cam) / 20.0).toFloat(), depth)
                    } else drawText(s.kind.label, Vec3(box.center.x, box.maxY + 0.3, box.center.z), 1f, depth)
                }
            }
        }
        SubscribeWhile.add(this, ::reset) { SecretClicked.enabled && (show.value || crypts.value) }
    }

    private fun reset() { placed.clear(); sitesCache.clear(); byRoom.clear(); shown.clear(); spots = emptyList(); collected.clear(); cores.clear(); lastChest = null; lastRoom = null; worldDirty = true; seenVersion = -1 }

    private const val CRYPTS_FOR_SCORE = 5

    private fun markBlownCrypts() {
        val level = EngineerClient.mc.level ?: return
        for (s in spots) {
            if ((s.kind != Kind.CRYPT && s.kind != Kind.PRINCE_CRYPT) || s.pos in collected) continue
            var air = 0; var loaded = 0
            for (b in s.blocks) if (level.isLoaded(b)) { loaded++; if (level.getBlockState(b).isAir) air++ }
            if (loaded > 0 && air * 2 > loaded) collected += s.pos
        }
    }

    private fun active() = DungeonUtils.inClear

    private fun cryptShown(s: Spot, cryptsLeft: Boolean) = cryptsLeft && s.pos !in collected

    // collected / distance filters shared by the boxes, their key and the labels
    private fun visible(s: Spot, camX: Double, camZ: Double, cull: Boolean): Boolean {
        if (hideCollected.value && s.pos in collected) return false
        if (cull) {
            val dx = s.pos.x + 0.5 - camX; val dz = s.pos.z + 0.5 - camZ
            if (dx * dx + dz * dz > CULL * CULL) return false
        }
        return true
    }

    // Color overload treats alpha 0.999 as opaque, rgba overload doesn't -> only those build a Color.
    private fun fillBox(batch: BoxBatch, box: AABB, c: Color, factor: Float, depth: Boolean) {
        if (c.alphaFloat * factor >= 0.999f) batch.filled(box, c.multiplyAlpha(factor), depth)
        else batch.filled(box, c.multiplyAlpha(factor), depth)
    }

    // Mimic.chestHighlightOn missing on adm.ec.core bridge
    val packWanted get() = SecretClicked.enabled && (show.value || crypts.value)

    // true when the shown rooms / their spots changed
    private fun refresh(here: DungeonRoom?, pack: RoomPack): Boolean {
        var changed = false
        var n = 0
        fun add(room: DungeonRoom) {
            for (i in 0 until n) if (shown[i].room === room) return
            var e = byRoom[room]
            val clay = room.clayPos != null
            if (e == null || e.rotation !== room.rotation || e.clay != clay || e.tiles != room.tiles.size || e.pack !== pack || (e.core == null && core(room) != null)) {
                e = RoomSpots(room, room.rotation, clay, room.tiles.size, core(room), pack, spotsOf(room, pack))
                byRoom[room] = e
                changed = true
            }
            if (n < shown.size) { if (shown[n] !== e) { shown[n] = e; changed = true } } else { shown.add(e); changed = true }
            n++
        }
        if (currentRoomOnly.value) here?.let(::add) else for (room in DungeonScan.rooms) add(room)
        while (shown.size > n) { shown.removeAt(shown.size - 1); changed = true }
        if (changed) spots = shown.flatMap { it.spots }
        return changed
    }

    fun chestSpots(room: DungeonRoom): List<BlockPos> {
        val pack = roomsPack ?: return emptyList<BlockPos>().also { load() }
        return spotsOf(room, pack).filter { it.kind == Kind.CHEST }.map { it.pos }
    }

    class ChestSite(val pos: BlockPos, val locked: Boolean, val extra: Boolean)

    private val sitesCache = HashMap<String, Located>()
    private val blueClay by lazy { net.minecraft.world.level.block.Blocks.DYED_TERRACOTTA.pick(net.minecraft.world.item.DyeColor.BLUE) }

    fun chestSites(room: DungeonRoom): List<ChestSite>? = located(room)?.chests

    // puzzle extras (x ids = reward chest) aren't secrets
    class Located(val rot: Rot, private val placement: Placement, secrets: DesignSecrets, puzzle: Boolean) {
        val sites = if (puzzle) secrets.sites.filter { !it.id.startsWith('x') } else secrets.sites
        val levers = secrets.levers
        val chests by lazy {
            sites.filter { it.type == SecretType.CHEST || it.type == SecretType.LOCKED_CHEST }
                .map { ChestSite(world(it.pos), it.type == SecretType.LOCKED_CHEST, it.id.startsWith('x')) }
        }

        fun world(p: Pos): BlockPos = placement.toWorld(p.x, p.y, p.z).let { BlockPos(it.x, it.y, it.z) }
    }

    // null until design+rotation certain (clay seen where rotation puts it)
    fun located(room: DungeonRoom): Located? {
        val pack = roomsPack ?: return null.also { load() }
        val name = room.data?.name ?: return null
        val rot = Rot.fromWord(room.rotation?.name) ?: return null
        val clay = room.clayPos
        val level = EngineerClient.mc.level ?: return null
        if (name != "Fairy" && room.rotation == adm.ec.skyblock.RoomRotation.UNKNOWN &&
            (!level.isLoaded(clay) || level.getBlockState(clay).block !== blueClay)
        ) return null
        val tiles = room.tiles.map { Tile(it.x, it.z) }
        if (tiles.isEmpty() || tiles.any { it.x !in 0..5 || it.z !in 0..5 }) return null
        val design = core(room)?.let { pack.designByCore(it) }?.let { pack.design(it.design) } ?: pack.designsByName(name).firstOrNull() ?: return null
        val key = "${design.id}|$rot|$tiles"
        sitesCache[key]?.let { return it }
        val p = try { design.place(rot, tiles) } catch (e: Exception) { return null }
        val d = secrets.design(design.id) ?: return null
        return Located(rot, p, d, room.data?.type == RoomType.PUZZLE).also { sitesCache[key] = it }
    }

    val pack: RoomPack? get() = roomsPack ?: null.also { load() }

    // Current rooms pack without triggering a load: event-driven readers recompute when it changes identity.
    fun packRef(): RoomPack? = roomsPack

    private fun load() {
        if (loading || System.currentTimeMillis() < retryAt) return
        loading = true
        CompletableFuture.runAsync {
            val dir = PackFiles.defaultDir()
            val report = PackReport()
            val pack = runCatching { RoomPack.load(PackSource.resolve(dir, BundledPacks.JAR, PackFiles.cacheRootFor(dir), report, listOf(PackFiles.ROOMS_INDEX, PackFiles.ROOMS_BLOCKS)), report) }
                .onFailure { report.error(it.toString()) }.getOrNull()
            ownPack = pack
            if (pack == null) {
                EngineerClient.logger.warn("[ec] Secret Waypoints couldn't load the rooms pack: ${report.errors().joinToString("; ")}")
                retryAt = System.currentTimeMillis() + 60_000L
                loading = false
            }
        }
    }

    // item/bat spots = spawn pos, not pickup pos -> take nearest in reach
    private fun take(kind: Kind, x: Double, z: Double, reach: Double) {
        spots.filter { it.kind == kind && it.pos !in collected && abs(it.pos.x + 0.5 - x) + abs(it.pos.z + 0.5 - z) < reach }
            .minByOrNull { abs(it.pos.x + 0.5 - x) + abs(it.pos.z + 0.5 - z) }?.let { collected += it.pos }
    }

    private fun colorOf(kind: Kind): Color = when (kind) {
        Kind.CHEST -> chestColor.value
        Kind.ITEM -> itemColor.value
        Kind.ESSENCE -> essenceColor.value
        Kind.BAT -> batColor.value
        Kind.KEY -> keyColor.value
        Kind.LEVER -> leverColor.value
        Kind.CRYPT -> cryptColor.value
        Kind.PRINCE_CRYPT -> if (princeCrypts.value) princeCryptColor.value else cryptColor.value
    }

    private val PRINCE_CRYPT_BLOCKS = setOf(
        "minecraft:gold_block",
        "minecraft:obsidian",
        "minecraft:polished_andesite",
        "minecraft:sea_lantern",
    )

    internal fun isPrinceCryptBlock(blockName: String): Boolean =
        blockName.substringBefore('[').lowercase() in PRINCE_CRYPT_BLOCKS

    private fun spotsOf(room: DungeonRoom, pack: RoomPack): List<Spot> {
        val name = room.data?.name ?: return emptyList()
        val rot = Rot.fromWord(room.rotation?.name) ?: return emptyList()
        // map-only 1x1: placeholder rotation until clay found
        if (room.shape == RoomShape.OneByOne && room.clayPos == null && name != "Fairy") return emptyList()
        val tiles = room.tiles.map { Tile(it.x, it.z) }
        if (tiles.isEmpty() || tiles.any { it.x !in 0..5 || it.z !in 0..5 }) return emptyList()
        val core = core(room)
        val design = core?.let { pack.designByCore(it) }?.let { pack.design(it.design) } ?: pack.designsByName(name).firstOrNull() ?: return emptyList()
        val key = "${design.id}|$rot|$tiles"
        placed[key]?.let { return it }
        val p = try { design.place(rot, tiles) } catch (e: Exception) { return emptyList() }
        val out = ArrayList<Spot>()
        val isPrinceRoom = name in com.engineerclient.lcm.LcmStyle.princeRooms
        val vol = if (isPrinceRoom && design.crypts.size > 1) pack.volume(design) else null
        for (c in design.crypts) {
            val isPrinceCrypt = isPrinceRoom && (
                design.crypts.size == 1 ||
                    (vol != null && c.any { pos ->
                        val lx = pos.x; val ly = pos.y - vol.y0; val lz = pos.z
                        if (lx in 0 until vol.w && ly in 0 until vol.h && lz in 0 until vol.d) {
                            isPrinceCryptBlock(vol.palette[vol.cells[(ly * vol.d + lz) * vol.w + lx].toInt() and 0xFFFF])
                        } else false
                    })
                )
            crypt(c, p, isPrinceCrypt)?.let { out += it }
        }
        val d = secrets.design(design.id) ?: return out.also { placed[key] = it }
        val puzzle = room.data?.type == RoomType.PUZZLE
        for (s in d.sites) {
            // x sites = extras: puzzle reward chest; x item on a chest isn't a secret
            if (s.id.startsWith('x') && (puzzle || (s.type == SecretType.ITEM && onChest(s.pos, d.sites)))) continue
            val kind = when (s.type) {
                SecretType.CHEST, SecretType.LOCKED_CHEST -> Kind.CHEST
                SecretType.ITEM -> Kind.ITEM
                SecretType.ESSENCE -> Kind.ESSENCE
                SecretType.BAT -> Kind.BAT
                SecretType.KEY -> continue
            }
            out += spot(kind, s.pos, p)
        }
        for (l in d.levers) out += spot(Kind.LEVER, l.pos, p)
        d.key?.skulls?.forEach { out += spot(Kind.KEY, it.first, p) }
        placed[key] = out
        return out
    }

    private fun onChest(at: Pos, sites: List<SecretSite>): Boolean = sites.any {
        (it.type == SecretType.CHEST || it.type == SecretType.LOCKED_CHEST) && it.pos.x == at.x && it.pos.z == at.z && at.y - it.pos.y in 1..2
    }

    private fun crypt(blocks: List<Pos>, p: Placement, prince: Boolean = false): Spot? {
        if (blocks.isEmpty()) return null
        val world = blocks.map { b -> p.toWorld(b.x, b.y, b.z).let { BlockPos(it.x, it.y, it.z) } }
        val box = AABB(world.minOf { it.x }.toDouble(), world.minOf { it.y }.toDouble(), world.minOf { it.z }.toDouble(),
            world.maxOf { it.x } + 1.0, world.maxOf { it.y } + 1.0, world.maxOf { it.z } + 1.0)
        return Spot(if (prince) Kind.PRINCE_CRYPT else Kind.CRYPT, world[0], box, world)
    }

    private fun spot(kind: Kind, c: Pos, p: Placement): Spot {
        val w = p.toWorld(c.x, c.y, c.z)
        val pos = BlockPos(w.x, w.y, w.z)
        val x = w.x.toDouble(); val y = w.y.toDouble(); val z = w.z.toDouble()
        val box = when (kind) {
            Kind.CHEST -> AABB(x + 0.0625, y, z + 0.0625, x + 0.9375, y + 0.875, z + 0.9375)
            Kind.ESSENCE, Kind.KEY -> AABB(x + 0.25, y, z + 0.25, x + 0.75, y + 0.5, z + 0.75)
            Kind.LEVER -> AABB(x + 0.25, y, z + 0.25, x + 0.75, y + 0.6, z + 0.75)
            Kind.ITEM -> AABB(x + 0.25, y, z + 0.25, x + 0.75, y + 0.5, z + 0.75)
            Kind.BAT -> AABB(x + 0.25, y + 0.25, z + 0.25, x + 0.75, y + 0.75, z + 0.75)
            Kind.CRYPT, Kind.PRINCE_CRYPT -> AABB(pos)
        }
        return Spot(kind, pos, box)
    }

    private fun core(room: DungeonRoom): Int? {
        val cs = room.data?.cores ?: return null
        val level = EngineerClient.mc.level ?: return null
        for (t in room.tiles) {
            cores[t.x to t.z]?.takeIf { it in cs }?.let { return it }
            val cx = (t.x - 6) * 2; val cz = (t.z - 6) * 2
            val chunk = level.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false) as? LevelChunk ?: continue
            val core = WorldScan.getRoomCore(chunk, IVec2(cx * 16 + 7, cz * 16 + 7)).first
            if (core in cs) { cores[t.x to t.z] = core; return core }
        }
        return null
    }
}
