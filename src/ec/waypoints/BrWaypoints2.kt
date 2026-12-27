package com.engineerclient.waypoints

import com.engineerclient.EngineerClient
import com.engineerclient.misc.MobSpawnSpots
import com.engineerclient.splits.DoorBlocks
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.google.gson.JsonElement
import com.mojang.brigadier.arguments.IntegerArgumentType
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.events.BlockUpdateEvent
import adm.ec.events.LevelEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.features.impl.dungeon.Highlight
import adm.ec.skyblock.DungeonScan
import adm.ec.skyblock.DoorRotation
import adm.ec.skyblock.DoorType
import adm.ec.skyblock.DungeonRoom
import adm.ec.skyblock.MapCheckmark
import adm.ec.skyblock.RoomRotation
import adm.ec.skyblock.RoomType
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.NameMemo
import adm.ec.utils.alert
import adm.ec.utils.itemId
import adm.ec.utils.itemUUID
import adm.ec.utils.render.BoxStyle
import adm.ec.utils.render.drawText
import com.engineerclient.render.overlay.BoxBatchKeys
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.engineerclient.render.overlay.OverlayTracer
import adm.ec.skyblock.DungeonUtils
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.monster.Enderman
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.io.File
import java.util.IdentityHashMap
import java.util.concurrent.Executors

// BR Roles: boxes grouping a room's starred mobs, made on undonecoffee.com/brroles, pulled from there (BoxSync). Saved room-relative -> any run/rotation.
// Mob claimed by box it overlapped most where first seen, else nearest box in its room within CLAIM_REACH. Purple; only current room; hidden when all its mobs dead or map shows cleared (never deleted).
// Roles (BrRoles): party chat "!3br 2" -> rooms rush enters via a door the site has a plan for show your boxes green numbered in kill order, your stack gold, others' hidden. Door runner ("!br d") sees none unless Door Kills.
// Door Kills After Fairy: rooms reached after fairy use doorer plans. Fairy reached = wither door into/out of fairy falls, or walking into fairy on rush.
// Mixin entry points: onDrop/onAttack/blocksContinueAttack/onUse/onScroll forward to wandUser.
object BrWaypoints2 : Module(
    name = "BR Roles",
    category = Category.custom("Engineer Client", 860, 10),
    description = "Boxes that group a room's starred mobs, shown while any of them is alive. Made on undonecoffee.com/brroles.",
    key = null,
) {

    interface WandUser {
        fun tick()
        fun onDrop(): Boolean
        fun onMove(by: Int): Boolean
        fun blocksContinueAttack(): Boolean
        fun onUse(): Boolean
    }

    // /posmsg editor when installed (`/posmsg wand` sets wand): ticked + offered every wand click/scroll/drop; true = consumed
    @Volatile var wandUser: WandUser? = null

    private enum class Killers { DUO, TRIO, QUAD }
    private enum class MyRole { ALL_BOXES, DOOR, ROLE_1, ROLE_2, ROLE_3, ROLE_4 }

    private val myRole by SelectorSetting("My Role", MyRole.ROLE_2, desc = "Your blood rush role from undonecoffee.com/brroles: only your boxes show, numbered in kill order, the next one filled in; your stack once yours are dead. Door shows none. All Boxes (or a role past the number of killers) turns roles off. Class Roles can pick it from your class instead. Party chat (!br 2, !br d) overrides both for a run.")
    private val classRoles by SelectorSetting("Class Roles", BrRoles.ClassRoles.MASTER_MODE, desc = "Your class picks your role (Archer 1, Mage 2, Berserk 3, Tank 4, Healer the door) over My Role, unless a teammate plays the same class.")

    private val killers by SelectorSetting("Killers", Killers.DUO, desc = "How many kill on blood rush, not counting the door runner. Party chat (!3br 2) overrides it for a run.")

    private val doorKills by SelectorSetting("Door Kills", BrRoles.DoorKills.NEVER, desc = "When the door runner kills too, with undonecoffee.com/brroles's Doorer kills roles: one more role than Killers (the door runner's, the last), and each room's plan goes by its wither door as well as the door the rush came in by. Never, Always, or After Fairy: only in the rooms the rush reaches after fairy.")

    private val dropBottom by BooleanSetting("Drop Bottom After Fairy", false, desc = "Once the rush reaches fairy, the killer with the highest role number gets a Clear! alert and leaves the rush to clear. The rest go on with one killer fewer and the door runner killing: quad up to fairy, then trio with the door.").withDependency { doorKills == BrRoles.DoorKills.AFTER_FAIRY }

    private val recolorDone by BooleanSetting("Recolor Done Boxes", false, desc = "A done box stays up as a normal box in Done Color, its number greyed, instead of disappearing.")
    private val doneColor by ColorSetting("Done Color", Color(121, 255, 121, 166 / 255f), true, desc = "Colour of a done box with Recolor Done Boxes on. Its alpha fades the outline; Fill Opacity still sets the faces.").withDependency { recolorDone }

    private val opacity by NumberSetting("Fill Opacity", 0.03f, 0.0..1.0, 0.01f, desc = "How solid the boxes' faces are. The next of yours to kill is filled in more.")

    private val tracer by BooleanSetting("Next Box Tracer", false, desc = "A line to the next of your boxes in the room you're in; once it's dead, to the one after.")
    private val tracerColor by ColorSetting("Tracer Color", Color(85, 255, 85, 1f), true, desc = "Colour of the Next Box Tracer.").withDependency { tracer }

    private val spawnMarkers by BooleanSetting("Starred Mobs Spawn", false, desc = "Marks where each starred mob was first seen, flat on the floor in ADM's Highlight colour.")

    private val allRooms by BooleanSetting("All Rooms", false, desc = "Shows boxes in every room. Off, only in rooms the blood rush went through.")

    private val debug by BooleanSetting("Debug", false, desc = "Says in chat, for each room the rush comes into: the door it came in by, your role, and the boxes it shows you.")

    private var wand by StringSetting("Wand", "", 256, desc = "The wand's identity.", placeholder = "").hide()

    // mini: pack miniboss spawn box (MobSpawnSpots) for site-flagged miniboss rooms w/o site boxes; never saved/numbered; every killer's
    class Box(val c: IntArray, val room: String?, val mini: Boolean = false) {
        // written to file; box placed before ADM resolves its room waits
        var saved = false

        val bb = AABB(c[0].toDouble(), c[1].toDouble(), c[2].toDouble(), c[3].toDouble(), c[4].toDouble(), c[5].toDouble())
        val top = Vec3((bb.minX + bb.maxX) / 2, bb.maxY + 0.6, (bb.minZ + bb.maxZ) / 2)
    }

    private val boxes = mutableListOf<Box>()
    // bumped whenever boxes changes; mobs' claims are kept until it does
    private var boxesVer = 0L

    // per room name: x1 y1 z1 x2 y2 z2 in room coords rotated to north (as ADM waypoints)
    private val savedFile = lazy { read() }
    private val saved: MutableMap<String, MutableList<IntArray>> by savedFile
    @Volatile private var preloadedFile = false
    private val loadedRooms = HashMap<String, String>()

    private class Mob(val spawn: AABB, val x: Double, val y: Double, val z: Double, val room: String?, var entity: Entity?, var tag: Entity?, val boss: Boolean) {
        var dead = false
        // tag removal tick; same tick as mob removal = died
        var tagGoneAt: Int? = null
        var claim: Box? = null
        var claimVer = -1L
        // flat on floor, +0.02 to avoid z-fight
        val marker = AABB(x - 0.5, y + 0.02, z - 0.5, x + 0.5, y + 0.02, z + 0.5)
    }

    private val mobs = mutableListOf<Mob>()
    private val byId = HashMap<Int, Mob>()
    private val byTag = HashMap<Int, Mob>()
    private var ticks = 0

    // ADM's Highlight: which name tags are starred mobs, and how a tag finds its mob.
    private val MOB_NAMES = listOf("Lurker", "Dreadlord", "Souleater", "Zombie", "Skeleton", "Skeletor", "Sniper", "Super Archer", "Spider", "Fels", "Withermancer", "Lost Adventurer", "Angry Archaeologist", "Frozen Adventurer")
    private val starredTag = NameMemo({ n -> val s = n.string; MOB_NAMES.any { it in s } && STARRED.matches(s) }, 4096)
    private val BOSS_NAMES = listOf("Lost Adventurer", "Angry Archaeologist", "Frozen Adventurer")
    private val STARRED = Regex("""^.*✯ .*\d{1,3}(?:,\d{3})*(?:\.\d+)?.?[❤\uE010]$""")
    private val visitedEmptyTicks = HashMap<Box, Int>()
    private val clearedEmptyBoxes = HashSet<Box>()

    private val PURPLE = Color(170, 0, 170, 1f)
    private val GOLD = Color(255, 170, 0, 1f)
    private val GREEN = Color(85, 255, 85, 1f)

    private val CONTROL_CODES = Regex("\u00a7.")
    private const val MORT = "[NPC] Mort: Here, I found this map when I first entered the dungeon."
    private const val BLOOD_DOOR = "The BLOOD DOOR has been opened!"
    private val WITHER_DOOR = Regex("""^\w+ opened a WITHER door!$""")

    private const val CLAIM_REACH = 5.0

    // max removal distance still counted as kill; see watchDeaths
    private const val DIES_WITH_TAG = 48.0
    private const val DIES_ALONE = 32.0

    init {
        on<LevelEvent.Load> {
            if (!preloadedFile) {
                preloadedFile = true
                io.execute { runCatching { savedFile.value } }
            }
            BrRoles.newRun(dungeonOver = wasInDungeon)
            wasInDungeon = false
            entryDoors.clear(); noPlanSaid.clear(); walkedIn.clear(); myTile = null
            boxes.clear(); boxesVer++; lastRebuildSig = Long.MIN_VALUE; loadedRooms.clear(); roomsSig = 0L; mobs.clear(); byId.clear(); byTag.clear(); starredTag.clear(); transforms.clear()
            visitedEmptyTicks.clear(); clearedEmptyBoxes.clear()
            shapes = emptyList(); shapesVer++; markers = emptyList(); markersHash = 0L; target = null
            rushing = false; rushRoom = null; rushed.clear(); startDoor = false; barriers.clear(); witherSides.clear(); path = emptyMap(); exits = emptyMap(); entrances = emptyMap(); lastRoom = null; lastMapPathKey = Long.MIN_VALUE
            beforeFairy = null; witherSeen = false
        }

        // raw network chat, before mods can hide it: rush starts w/ dungeon, each wither door falls on its line, ends at blood door
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) {
            if (overlay) return@onReceive
            val text = it.chatText
            mc.execute { if (!BrRoles.onChat(text)) onChat(text) }
        }

        // door falling: all its blocks -> barrier in one tick, sometimes before its chat line -> count every burst during rush
        on<BlockUpdateEvent> {
            if (rushing && updated.block == Blocks.BARRIER && old.block != Blocks.BARRIER) barriers += pos.x to pos.z
        }

        on<TickEvent.End> {
            BrRoles.settingKilling = killers.ordinal + 2
            BrRoles.settingRole = when (myRole.ordinal) { 0 -> null; 1 -> 0; else -> myRole.ordinal - 1 }
            BrRoles.classRoles = classRoles
            BrRoles.doorKills = doorKills
            BrRoles.dropBottom = dropBottom
            wandUser?.tick()
            if (!DungeonUtils.inDungeons) return@on
            if (!wasInDungeon) { pull(); BrRoles.pull() }
            wasInDungeon = true
            ticks++
            if (barriers.size >= DoorBlocks.DOOR_BLOCKS) for (d in DoorBlocks.doors(barriers)) doorFalling(tileRoom(d.a), tileRoom(d.b), d)
            barriers.clear()
            if (ticks % 10 == 0) {
                val pathKey = (DungeonScan.rooms.size.toLong() shl 32) xor
                    (DungeonScan.doors.size.toLong() shl 16) xor
                    (rushed.size.toLong() shl 8) xor
                    witherSides.size.toLong()
                if (pathKey != lastMapPathKey) {
                    lastMapPathKey = pathKey
                    mapPath()
                }
            }
            trackMyDoor()
            // walked into fairy on rush = reached, doors seen or not
            if (rushing && beforeFairy == null) DungeonUtils.currentRoom?.takeIf { it.type == RoomType.FAIRY && onRush(it.name) }?.let { reachFairy() }
            if (debug && (rushing || allRooms)) DungeonUtils.currentRoom?.name?.let { if (it != lastRoom) { lastRoom = it; debugRoom(it) } }
            if (debug) traceRoom()
            loadRooms()
            if (DungeonUtils.inClear) findStarred()
            watchDeaths()
            rebuild()
        }

        on<RenderExtractEvent>(gate = adm.ec.events.core.GateState.DUNGEON) { // gate: returns at once unless inDungeons
            if (!DungeonUtils.inDungeons) return@on
            // seen through walls. Shapes change with rebuild() (shapesVer); their colours are read live (settings can change in place)
            val shapes = shapes
            if (shapes.isNotEmpty()) {
                var colours = 0L
                for (i in shapes.indices) { val sh = shapes[i]; colours = BoxBatchKeys.mix(colours, OverlayKeys.pack(sh.fill.rgba, sh.line.rgba)) }
                shapesLayer.draw(this, OverlayKeys.versioned(OverlayKeys.L_BR_SHAPES, shapesVer, colours)) { batch ->
                    for (i in shapes.indices) {
                        val sh = shapes[i]
                        batch.filled(sh.box.bb, sh.fill, depth = false)
                        batch.outline(sh.box.bb, sh.line, depth = false)
                    }
                }
                for (i in shapes.indices) { val sh = shapes[i]; drawText(sh.label, sh.box.top, 1.5f, false) }
            }
            val markers = markers
            if (markers.isNotEmpty()) {
                val colour = hlColour?.value ?: Colors.WHITE
                val style = hlStyle?.value as? BoxStyle ?: BoxStyle.OUTLINE
                markersLayer.draw(this, OverlayKeys.versioned(OverlayKeys.L_BR_MARKERS, markersHash, colour.rgba.toLong(), style.ordinal.toLong())) { batch ->
                    for (bb in markers) batch.styled(bb, colour, style, true)
                }
            }
            target?.let { tracerLayer.draw(this, it, tracerColor, false) }
        }
    }

    private class Shape(val box: Box, val fill: Color, val line: Color, val label: String)

    private var shapes: List<Shape> = emptyList()
    private var markers: List<AABB> = emptyList()
    private var target: Vec3? = null
    // retained world overlays: shapes versioned on reassignment, markers by content (retarget reassigns an equal list every tick)
    private var shapesVer = 0L
    private var markersHash = 0L
    private val shapesLayer = OverlayLayer(OverlayOwner.BR_WAYPOINTS, "shapes")
    private val markersLayer = OverlayLayer(OverlayOwner.BR_WAYPOINTS, "markers")
    private val tracerLayer = OverlayTracer(OverlayOwner.BR_WAYPOINTS, "tracer")
    private var lastRebuildSig = Long.MIN_VALUE
    private var lastMovingMini = false

    private val hlColour: ColorSetting? by lazy {
        adm.ec.features.impl.dungeon.Highlight.settings.firstOrNull { it is ColorSetting && it.name.contains("Color", ignoreCase = true) } as? ColorSetting
    }
    private val hlStyle: SelectorSetting<*>? by lazy {
        adm.ec.features.impl.dungeon.Highlight.settings.firstOrNull { it is SelectorSetting<*> && it.name.contains("Style", ignoreCase = true) } as? SelectorSetting<*>
    }

    private val greyed = HashMap<String, String>()
    private val fills = HashMap<Long, Color>()

    private fun fill(c: Color, a: Float): Color {
        if (fills.size > 64) fills.clear()
        return fills.getOrPut((c.rgba.toLong() shl 32) or (a.toRawBits().toLong() and 0xffffffffL)) { c.withAlpha(a) }
    }

    private fun rebuildSig(): Long {
        val cur = DungeonUtils.currentRoom
        var h = boxesVer * 1_000_003L + System.identityHashCode(cur)
        h = h * 31L + (cur?.checkmark?.ordinal ?: -1)
        h = h * 31L + (if (rushing) 1 else 0) + (if (allRooms) 2 else 0) + (if (tracer) 4 else 0) + (if (spawnMarkers) 8 else 0) + (if (recolorDone) 16 else 0)
        h = h * 31L + (rushRoom?.hashCode() ?: 0)
        h = h * 31L + mobs.size
        var dead = 0
        for (i in mobs.indices) if (mobs[i].dead) dead++
        h = h * 31L + dead
        h = h * 31L + clearedEmptyBoxes.size
        h = h * 31L + (myRole.ordinal * 16 + killers.ordinal * 4 + doorKills.ordinal)
        return h
    }

    // box the tracer points at (from the last full rebuild); its shapes only change with rebuildSig
    private var nextBox: Box? = null

    private fun rebuild() {
        val sig = rebuildSig()
        if (sig == lastRebuildSig) {
            // same boxes; a patrolling miniboss target only moves the tracer (+ markers as before)
            if (lastMovingMini) retarget()
            return
        }
        lastRebuildSig = sig
        val out = ArrayList<Shape>()
        val drawn = drawn()
        for ((box, colour, label, next, done) in drawn) {
            out += if (done && recolorDone) Shape(box, fill(doneColor, opacity), doneColor, greyed.getOrPut(label) { "§7" + label.replace(CONTROL_CODES, "") })
            // faint faces (walk-through); your next box filled more
            else Shape(box, fill(colour, if (next) (opacity * 3).coerceIn(opacity + 0.15f, 1f) else opacity), colour, label)
        }
        shapes = out
        shapesVer++
        val here = DungeonUtils.currentRoom?.name
        val next = if (!tracer || here == null) null else drawn.firstOrNull { it.next && it.box.room == here }?.box
            ?: drawn.firstOrNull { !it.done && it.box.room == here }?.box
        lastMovingMini = next != null && next.mini
        nextBox = next
        retarget()
    }

    private var markersKey = Long.MIN_VALUE

    private fun retarget() {
        val next = nextBox
        // miniboss patrols off its spawn: trace the mob while loaded
        target = next?.let { b -> if (b.mini) mobs.firstOrNull { !it.dead && cachedClaim(it) === b }?.entity?.boundingBox?.center ?: b.bb.center else b.bb.center }
        // markers read the mob list and which rooms are cleared: rebuilt only when those change
        var key = if (spawnMarkers) 1L else 0L
        for (i in mobs.indices) key = key * 31L + System.identityHashCode(mobs[i])
        val rooms = DungeonScan.rooms
        for (i in rooms.indices) if (cleared(rooms[i])) key = key * 31L + rooms[i].name.hashCode()
        if (key == markersKey) return
        markersKey = key
        markers = if (!spawnMarkers || mobs.isEmpty()) emptyList() else {
            val done = DungeonScan.rooms.filter(::cleared).mapTo(HashSet()) { it.name }
            mobs.mapNotNull { m -> m.marker.takeIf { m.room !in done } }
        }
        var h = markers.size.toLong()
        for (bb in markers) {
            h = BoxBatchKeys.mix(BoxBatchKeys.mix(BoxBatchKeys.mix(h, bb.minX), bb.minY), bb.minZ)
            h = BoxBatchKeys.mix(BoxBatchKeys.mix(BoxBatchKeys.mix(h, bb.maxX), bb.maxY), bb.maxZ)
        }
        markersHash = h
    }

    init {
        ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ ->
            dispatcher.register(literal("brrole")
                .executes { BrRoles.status(); 1 }
                .then(literal("door").executes { BrRoles.claimDoor(); 1 })
                .then(argument("killing", IntegerArgumentType.integer(2, BrRoles.MAX_KILLING)).then(argument("role", IntegerArgumentType.integer(1, BrRoles.MAX_KILLING)).executes { ctx ->
                    BrRoles.claim(IntegerArgumentType.getInteger(ctx, "killing"), IntegerArgumentType.getInteger(ctx, "role"))
                    1
                })))
        }
    }

    private fun Color.withAlpha(a: Float) = Color(red, green, blue, a)

    // Shared per-tick entity index: only starred tags (classified once per name change) instead of every entity.
    private val starredCat by lazy {
        com.engineerclient.performance.EntityIndex.category("brStarred", ArmorStand::class.java) { s -> MOB_NAMES.any { it in s } && STARRED.matches(s) }
    }

    private fun findStarred() {
        val level = mc.level ?: return
        if (com.engineerclient.performance.EntityIndex.enabled) {
            val cat = starredCat
            com.engineerclient.performance.EntityIndex.ensure(level)
            val list = cat.list
            for (i in list.indices) starredTag(level, list[i].entity as ArmorStand, true)
            return
        }
        for (tag in level.entitiesForRendering()) if (tag is ArmorStand) starredTag(level, tag, false)
    }

    private fun starredTag(level: net.minecraft.client.multiplayer.ClientLevel, tag: ArmorStand, classified: Boolean) {
            if (!tag.isAlive) return
            // tag already bound to visible mob
            val bound = byTag[tag.id]
            if (bound != null && bound.tag === tag && bound.entity?.isRemoved == false) return
            if (!classified && !starredTag[tag, tag.name]) return
            val mob = level.getEntities(tag, tag.boundingBox.inflate(0.5, 2.0, 0.5).move(0.0, -1.0, 0.0)) { isMob(it) }.firstOrNull() ?: return
            val known = byId[mob.id]
            if (known != null) {
                // back in view: Hypixel keeps entity id on re-entering range
                if (known.entity == null && !known.dead) known.entity = mob
                if (known.tag !== tag) { known.tag = tag; known.tagGoneAt = null }
                byTag[tag.id] = known
                return
            }
            val name = tag.name.string
            val m = Mob(mob.boundingBox, mob.x, mob.y, mob.z, roomAt(mob.x, mob.z)?.name, mob, tag, BOSS_NAMES.any { it in name })
            mobs += m
            byId[mob.id] = m
            byTag[tag.id] = m
    }

    // From recorded runs: Hypixel sends no death (no anim, no 0 hp, tag never 0❤); mob+tag removed same tick. Out-of-view removal is farther; tag alone vanishes from ~16 blocks.
    // Dead = removed within 48 same tick as tag, or within 32 at all. Farther = out of view: keeps state, re-bound on return.
    private fun watchDeaths() {
        val player = mc.player ?: return
        for (mob in mobs) {
            val tag = mob.tag
            if (tag != null && tag.isRemoved && mob.tagGoneAt == null) mob.tagGoneAt = ticks
        }
        for (mob in mobs) {
            val e = mob.entity ?: continue
            if (!e.isRemoved) continue
            val d = kotlin.math.hypot(player.x - e.x, player.z - e.z)
            val withTag = mob.tagGoneAt?.let { ticks - it <= 1 } == true
            if (d < DIES_WITH_TAG && (withTag || d < DIES_ALONE)) mob.dead = true
            mob.entity = null
            mob.tag = null
        }
        // If a player walks right up to a live box with zero claimed alive mobs for 20t, mark it cleared so tracers advance.
        val here = DungeonUtils.currentRoom?.name
        if (here != null) {
            val aliveBoxes = HashSet<Box>()
            var seenInRoom = false
            for (mob in mobs) {
                if (mob.room == here) seenInRoom = true
                val box = cachedClaim(mob) ?: continue
                if (!mob.dead) aliveBoxes += box
            }
            for (box in boxes) {
                if (box.room != here || box in clearedEmptyBoxes) continue
                if (box in aliveBoxes) {
                    visitedEmptyTicks.remove(box)
                    continue
                }
                val c = box.bb.center
                val distSq = (player.x - c.x) * (player.x - c.x) + (player.z - c.z) * (player.z - c.z)
                if (distSq <= 14.0 * 14.0 && (seenInRoom || (visitedEmptyTicks[box] ?: 0) >= 20)) {
                    val t = (visitedEmptyTicks[box] ?: 0) + 1
                    visitedEmptyTicks[box] = t
                    if (t >= 20) clearedEmptyBoxes += box
                }
            }
        }
    }

    // current room (+ next on rush); w/o All Rooms only rush-path rooms. None if room cleared; box hides once all claimed mobs known dead (shown before any seen). Hidden != deleted.
    private fun shown(): List<Box> {
        val rooms = shownRooms()
        if (rooms.isEmpty()) return emptyList()
        val claimed = HashSet<Box>(); val alive = HashSet<Box>()
        for (mob in mobs) {
            val box = cachedClaim(mob) ?: continue
            claimed += box
            if (!mob.dead) alive += box
        }
        val open = rooms.mapTo(HashSet()) { it.name }
        return boxes.filter { it.room in open && it !in clearedEmptyBoxes && (it !in claimed || it in alive) }
    }

    private fun shownRooms() = listOfNotNull(DungeonUtils.currentRoom, rushRoom?.takeIf { rushing }?.let { n -> DungeonScan.rooms.firstOrNull { it.name == n } })
        .distinctBy { it.name }
        .filter { (allRooms || onRush(it.name)) && !cleared(it) }

    // white/green check: all mobs dead incl. unseen kills -> draw nothing
    private fun cleared(room: DungeonRoom) = room.checkmark == MapCheckmark.WHITE || room.checkmark == MapCheckmark.GREEN

    private var rushing = false
    private var rushRoom: String? = null
    // rooms rush passed: tells door's far side from near
    private val rushed = HashSet<String>()
    // awaiting start door (first rush door, out of Entrance)
    private var startDoor = false
    private val barriers = mutableListOf<Pair<Int, Int>>()
    // fairy's own door falls at start -> only doors after a wither door line are rush's
    private var witherSeen = false
    private var beforeFairy: Set<String>? = null

    private fun late(name: String?): Boolean = beforeFairy.let { it != null && name !in it }

    private fun reachFairy() {
        beforeFairy = HashSet(rushed)
        if (debug) EngineerClient.msg("§dBR debug §7the rush reached fairy §8(after ${rushed.size} rooms)")
        if (BrRoles.youDropped(true)) {
            alert("Clear!")
            EngineerClient.msg("§dBR §7past fairy: you leave the rush §8— §fClear!")
        }
    }

    private fun onChat(msg: String) {
        if (!DungeonUtils.inDungeons) return
        when {
            // dungeon start = start door falling
            msg == MORT -> { rushing = true; rushRoom = null; rushed.clear(); startDoor = true; beforeFairy = null; witherSeen = false; lastMapPathKey = Long.MIN_VALUE }
            // wither door line: start door done, seen or not. Blocks can fall 1t before line: door into fairy already taken = fairy reached.
            rushing && WITHER_DOOR.matches(msg) -> {
                startDoor = false
                witherSeen = true
                if (beforeFairy == null && DungeonScan.rooms.any { it.name == rushRoom && it.type == RoomType.FAIRY }) reachFairy()
            }
            msg == BLOOD_DOOR -> { rushing = false; rushRoom = null }
        }
    }

    // Start door = out of Entrance; after: whichever side rush hasn't been, incl. past fairy (entered via fairy's open door, no wither door into it).
    private fun doorFalling(a: DungeonRoom?, b: DungeonRoom?, door: DoorBlocks.Door) {
        val sides = listOfNotNull(a, b)
        if (startDoor) {
            // at start other doors fall too (fairy's); rush's = out of Entrance
            val entrance = sides.firstOrNull { it.type == RoomType.ENTRANCE } ?: return
            rushed += entrance.name ?: return
            startDoor = false
        }
        // wither door into/out of fairy: later rooms are past fairy
        if (witherSeen && beforeFairy == null && sides.any { it.type == RoomType.FAIRY }) reachFairy()
        val next = sides.filter { it.name != null && it.name !in rushed }.minByOrNull { if (it.type == RoomType.FAIRY) 1 else 0 } ?: return
        rushRoom = next.name
        rushed += next.name!!
        // door at midpoint of its two tiles (32 apart, first centred -185)
        entryDoors[next.name!!] = (-185 + 16 * (door.a.first + door.b.first)) to (-185 + 16 * (door.a.second + door.b.second))
    }

    private val witherSides = HashSet<DungeonRoom>()

    private var path: Map<String, Pair<Int, Int>?> = emptyMap()

    private var exits: Map<String, Pair<Int, Int>> = emptyMap()

    private var entrances: Map<String, Pair<Int, Int>> = emptyMap()

    private var lastRoom: String? = null

    private fun onRush(name: String?) = name != null && (name in path || name in rushed)

    private var lastMapPathKey = Long.MIN_VALUE

    // Rooms form a tree; every wither door + blood door lie on Entrance->Blood path -> rush rooms = rooms on path to each such door (+ Blood), entered by Entrance-side door.
    // Others not on it however early walked into. Doors from world (worldDoors: whole dungeon as loaded) + ADM map.
    private fun mapPath() {
        val links = HashMap<DungeonRoom, MutableList<Pair<DungeonRoom, Pair<Int, Int>>>>()
        worldDoors(links)
        for (door in DungeonScan.doors) {
            val a = DungeonScan.tiles.getOrNull(door.originTileIndex)?.room ?: continue
            val b = DungeonScan.tiles.getOrNull(door.destinationTileIndex)?.room ?: continue
            if (a === b) continue
            if (door.type == DoorType.WITHER || door.type == DoorType.BLOOD) { witherSides += a; witherSides += b }
            // DungeonDoor.x/z are already world coordinates in adm.ec.skyblock.DungeonScan.
            val at = door.x to door.z
            links.getOrPut(a) { mutableListOf() } += b to at
            links.getOrPut(b) { mutableListOf() } += a to at
        }
        val entrance = DungeonScan.rooms.firstOrNull { it.type == RoomType.ENTRANCE } ?: return
        val back = HashMap<DungeonRoom, Pair<DungeonRoom, Pair<Int, Int>>>()
        val queue = ArrayDeque(listOf(entrance))
        while (queue.isNotEmpty()) {
            val r = queue.removeFirst()
            for ((next, at) in links[r].orEmpty()) if (next !== entrance && next !in back) { back[next] = r to at; queue += next }
        }
        val out = HashMap<String, Pair<Int, Int>?>()
        val outOf = HashMap<String, Pair<Int, Int>>()
        entrance.name?.let { out[it] = null }
        val ends = witherSides + DungeonScan.rooms.filter { it.type == RoomType.BLOOD || it.name in rushed }
        for (end in ends) {
            var r = end
            while (r !== entrance) {
                val (prev, at) = back[r] ?: break
                r.name?.let { out[it] = at }
                prev.name?.let { outOf[it] = at }
                r = prev
            }
        }
        path = out
        exits = outOf
        entrances = back.entries.mapNotNull { (r, b) -> r.name?.let { it to b.second } }.toMap()
    }

    // Doorway at midpoint between different-room adjacent tile centres if both rows beside gap open at head height (air or door blocks) = site door map's test.
    // Coal = wither door, red terracotta = blood door. Unloaded chunks left to map.
    private fun worldDoors(links: HashMap<DungeonRoom, MutableList<Pair<DungeonRoom, Pair<Int, Int>>>>) {
        val level = mc.level ?: return
        val p = doorProbe
        for (tz in 0..5) for (tx in 0..5) for (dir in 0..1) {
            val dx = 1 - dir
            val dz = dir
            if (tx + dx > 5 || tz + dz > 5) continue
            val a = DungeonScan.tiles[tx + tz * 6].room ?: continue
            val b = DungeonScan.tiles[tx + dx + (tz + dz) * 6].room ?: continue
            if (a === b) continue
            val gx = -185 + 16 * (2 * tx + dx)
            val gz = -185 + 16 * (2 * tz + dz)
            var open = true
            var wither = false
            cells@ for (d in DOOR_OFFSETS) for (y in 70..71) {
                p.set(gx + d * dx, y, gz + d * dz)
                if (!level.isLoaded(p)) { open = false; break@cells }
                val state = level.getBlockState(p)
                val block = state.block
                val witherBlock = block == Blocks.COAL_BLOCK || block == Blocks.DYED_TERRACOTTA.red()
                if (!state.isAir && block != Blocks.BARRIER && !witherBlock) { open = false; break@cells }
                if (witherBlock) wither = true
            }
            if (!open) continue
            if (wither) { witherSides += a; witherSides += b }
            links.getOrPut(a) { mutableListOf() } += b to (gx to gz)
            links.getOrPut(b) { mutableListOf() } += a to (gx to gz)
        }
    }

    private val doorProbe = BlockPos.MutableBlockPos()
    private val DOOR_OFFSETS = intArrayOf(-2, -1, 1, 2)

    private var tracedRoom: String? = null

    private fun traceRoom() {
        val cur = DungeonUtils.currentRoom
        val key = cur?.name ?: "none"
        if (key == tracedRoom) return
        tracedRoom = key
        val name = cur?.name
        EngineerClient.logger.info(
            "[ec] br trace: room=$name checkmark=${cur?.checkmark} rushing=$rushing rushRoom=$rushRoom onRush=${onRush(name)} " +
                "placed=${name?.let { placed(it) != null }} scanRooms=${DungeonScan.rooms.size} path=${path.size} boxes=${boxes.size} " +
                "inRoom=${boxes.count { it.room == name }} shownRooms=${shownRooms().map { it.name }} shown=${shown().size} drawn=${drawn().size} " +
                "roles=${BrRoles.describe(late(name))} active=${BrRoles.active} lateRoom=${late(name)}"
        )
    }

    private fun debugRoom(name: String) {
        val door = entryOf(name) ?: return EngineerClient.msg("§dBR debug §f$name §8— " + if (onRush(name)) "on the rush, door not known yet" else "not on the rush path")
        val how = when {
            walkedIn[name] != null -> "you walked in"
            path[name] != null -> "rush path"
            entryDoors[name] != null -> "wither door seen falling"
            else -> "off the rush, Entrance side"
        }
        val room = placed(name)
        val rel = room?.getRelativeCoords(BlockPos(door.first, 0, door.second))
        val at = "§f$name §7by door §f${door.first}, ${door.second}" + (rel?.let { " §8(room ${it.x}, ${it.z})" } ?: " §8(room not placed yet)") + " §8· $how"
        val late = late(name)
        val role = "§7you: §f" + BrRoles.describe(late) + if (late) " §8(past fairy)" else ""
        val inRoom = boxes.filter { it.room == name && !it.mini }
        val wither = room?.let { witherOf(name, it) }
        val plan = if (!BrRoles.active || rel == null) null else BrRoles.planFor(name, rel.x to rel.z, wither, late)
        val shows = when {
            inRoom.isEmpty() -> "§8no boxes in this room"
            !BrRoles.active -> "§7showing §fall ${inRoom.size}"
            BrRoles.youDropped(late) -> "§7you left the rush to clear §8— showing §fall ${inRoom.size}"
            plan == null -> "§7no plan" + (if (BrRoles.doorerKills(late) && wither == null) " §8(wither door not known)" else "") + " §8— showing §fall ${inRoom.size}"
            BrRoles.playing(late) == null -> "§7on the door §8— showing §fnone"
            else -> {
                val looks = inRoom.map { number(it) to BrRoles.look(plan, number(it), late) }
                val mine = looks.mapNotNull { (n, l) -> (l as? BrRoles.Look.Mine)?.let { n to it.order } }.sortedBy { it.second }.map { it.first }
                val stack = looks.filter { it.second is BrRoles.Look.Stack }.map { it.first }
                val loose = looks.filter { it.second == null }.map { it.first }
                "§7kill §a" + mine.joinToString(" → ").ifEmpty { "none" } + " §7stack §6" + stack.joinToString().ifEmpty { "none" } +
                    (if (loose.isEmpty()) "" else " §7unassigned §d" + loose.joinToString())
            }
        }
        val boss = if (boxes.any { it.room == name && it.mini }) " §7+ §fminiboss" else ""
        EngineerClient.msg("§dBR debug §7$at\n  $role\n  $shows$boss")
    }

    private val entryDoors = HashMap<String, Pair<Int, Int>>()

    private fun entryOf(name: String) = walkedIn[name] ?: path[name] ?: entryDoors[name] ?: entrances[name]

    private val walkedIn = HashMap<String, Pair<Int, Int>>()
    private var myTile: Pair<Int, Int>? = null

    // own steps: tile -> adjacent tile of another room = through their (only) shared doorway. >1 tile jump (leap, pearl) = no door.
    private fun trackMyDoor() {
        val p = mc.player ?: return
        val tx = Math.floorDiv(p.blockX + 201, 32); val tz = Math.floorDiv(p.blockZ + 201, 32)
        val was = myTile
        if (was != null && was.first == tx && was.second == tz) return
        if (tx !in 0..5 || tz !in 0..5 || DungeonScan.tiles[tx + tz * 6].room == null) return
        val t = tx to tz
        val room = tileRoom(t)?.name ?: return
        myTile = t
        val from = was?.let { tileRoom(it)?.name } ?: return
        if (from == room || kotlin.math.abs(was.first - t.first) + kotlin.math.abs(was.second - t.second) != 1) return
        walkedIn[room] = (-185 + 16 * (was.first + t.first)) to (-185 + 16 * (was.second + t.second))
    }

    private data class Drawn(val box: Box, val colour: Color, val label: String, val next: Boolean, val done: Boolean = false)

    private val noPlanSaid = HashSet<String>()
    private var wasInDungeon = false

    private fun drawn(): List<Drawn> {
        numberAll()
        val out = ArrayList<Drawn>()
        val live = shown()
        // Recolor Done Boxes: include done boxes marked done; else live only
        val all = if (recolorDone) shownRooms().mapTo(HashSet()) { it.name }.let { names -> boxes.filter { it.room in names } } else live
        val liveSet = live.toHashSet()
        for ((room, list) in all.groupBy { it.room }) {
            val late = late(room)
            // dropped off rush to clear: roles off for you there
            val roles = BrRoles.active && !BrRoles.youDropped(late)
            val plan = if (roles) planOf(room) else null
            // every killer kills the miniboss, plan or not; door runner only when it kills
            val bosses = list.filter { it.mini }.takeIf { roles && BrRoles.playing(late) != null }.orEmpty()
            if (plan == null) {
                val roomLive = list.filter { it in liveSet }
                val nextLive = if (tracer) roomLive.firstOrNull { !it.mini } ?: roomLive.firstOrNull() else null
                for (b in list) if (b !in bosses) out += Drawn(b, PURPLE, "§d" + label(b), b === nextLive, b !in liveSet)
                val nextBoss = bosses.firstOrNull { it in liveSet }
                bosses.mapIndexedTo(out) { i, b -> Drawn(b, GREEN, "§a${i + 1}", if (nextLive != null) b === nextLive else b === nextBoss, b !in liveSet) }
                continue
            }
            if (BrRoles.playing(late) == null) continue
            val looks = list.filter { !it.mini }.map { it to BrRoles.look(plan, numbered(it), late) }
            val planned = looks.mapNotNull { (b, l) -> (l as? BrRoles.Look.Mine)?.let { b to it.order } }.sortedBy { it.second }
            val mine = planned + bosses.mapIndexed { i, b -> b to planned.size + i + 1 }
            val nextMine = mine.firstOrNull { it.first in liveSet }?.first
            val nextStack = if (nextMine == null && tracer) looks.firstOrNull { it.second is BrRoles.Look.Stack && it.first in liveSet }?.first else null
            for ((b, order) in mine) out += Drawn(b, GREEN, "§a$order", b === nextMine, b !in liveSet)
            for ((b, l) in looks) if (l is BrRoles.Look.Stack) out += Drawn(b, GOLD, "§6stack", b === nextStack, b !in liveSet)
            for ((b, l) in looks) if (l == null) out += Drawn(b, PURPLE, "§d" + numbered(b), false, b !in liveSet)
        }
        return out
    }

    private fun label(b: Box) = if (b.mini) "Miniboss" else numbered(b).toString()

    // plan for (door rush entered by, killer count). None if rush didn't enter; entered but no plan -> chat once, all boxes show.
    private fun planOf(name: String?): BrRoles.Plan? {
        name ?: return null
        val late = late(name)
        // miniboss room (1 mob, flagged on site): everyone kills it, any door
        if (BrRoles.isMini(name)) {
            val all = boxes.filter { it.room == name && !it.mini }.map { numbered(it) }
            val n = maxOf(1, BrRoles.planCount(late))
            return BrRoles.Plan(List(n) { all }, List(n) { emptyList() })
        }
        val door = entryOf(name) ?: return null
        val room = placed(name) ?: return null
        val rel = room.getRelativeCoords(BlockPos(door.first, 0, door.second))
        val plan = BrRoles.planFor(name, rel.x to rel.z, witherOf(name, room), late)
        if (plan == null && debug && noPlanSaid.add("$name $door $late")) EngineerClient.msg("§dBR §7no roles for §f$name §7from this door with §f${BrRoles.planCount(late)} §7on the plan yet §8— every box shows")
        return plan
    }

    private fun witherOf(name: String, room: DungeonRoom): Pair<Int, Int>? =
        exits[name]?.let { room.getRelativeCoords(BlockPos(it.first, 0, it.second)) }?.let { it.x to it.z }

    private fun tileRoom(t: Pair<Int, Int>): DungeonRoom? =
        if (t.first !in 0..5 || t.second !in 0..5) null else DungeonScan.tiles[t.first + t.second * 6].room

    // claim depends only on spawn pos + boxes (boxesVer)
    private fun cachedClaim(mob: Mob): Box? {
        if (mob.claimVer != boxesVer) { mob.claim = claimOf(mob); mob.claimVer = boxesVer }
        return mob.claim
    }

    private fun claimOf(mob: Mob): Box? {
        if (mob.boss) boxes.firstOrNull { it.mini && it.room == mob.room }?.let { return it }
        var best: Box? = null
        var most = 0.0
        for (box in boxes) {
            if (box.mini) continue
            val o = overlap(mob.spawn, box.bb)
            if (o > most) { most = o; best = box }
        }
        if (best != null || mob.room == null) return best
        return boxes.filter { !it.mini && it.room == mob.room && gap(mob.spawn, it.bb) <= CLAIM_REACH * CLAIM_REACH }
            .minByOrNull { gap(mob.spawn, it.bb) }
    }

    private fun gap(a: AABB, b: AABB): Double {
        val x = maxOf(0.0, maxOf(a.minX, b.minX) - minOf(a.maxX, b.maxX))
        val y = maxOf(0.0, maxOf(a.minY, b.minY) - minOf(a.maxY, b.maxY))
        val z = maxOf(0.0, maxOf(a.minZ, b.minZ) - minOf(a.maxZ, b.maxZ))
        return x * x + y * y + z * z
    }

    private fun overlap(a: AABB, b: AABB): Double {
        val x = minOf(a.maxX, b.maxX) - maxOf(a.minX, b.minX)
        val y = minOf(a.maxY, b.maxY) - maxOf(a.minY, b.minY)
        val z = minOf(a.maxZ, b.maxZ) - maxOf(a.minZ, b.minZ)
        return if (x > 0 && y > 0 && z > 0) x * y * z else 0.0
    }

    // = ADM Highlight rule except Fels: enderman "Dinnerbone" (upside down) ~3 blocks under tag, invisible but head until awake; ADM skips invisible -> endermen count regardless.
    private fun isMob(e: Entity): Boolean = when (e) {
        is ArmorStand -> false
        is WitherBoss -> false
        is Enderman -> true
        is Player -> e.uuid.version() == 2 && e != mc.player
        else -> !e.isInvisible
    }

    @JvmStatic
    fun onDrop(): Boolean = wandUser?.onDrop() == true

    @JvmStatic
    fun onAttack(): Boolean = wandUser?.onMove(+1) == true

    // held left click swallowed while face selected (no mining behind)
    @JvmStatic
    fun blocksContinueAttack(): Boolean = wandUser?.blocksContinueAttack() == true

    @JvmStatic
    fun onUse(): Boolean = wandUser?.onUse() == true

    // up = push out, down = pull in; true blocks hotbar switch
    @JvmStatic
    fun onScroll(y: Double): Boolean = y != 0.0 && wandUser?.onMove(if (y > 0) +1 else -1) == true

    // tiles 32 apart, first centred -185
    private fun roomAt(x: Double, z: Double): DungeonRoom? {
        val tx = Math.floorDiv(Math.floor(x).toInt() + 200, 32)
        val tz = Math.floorDiv(Math.floor(z).toInt() + 200, 32)
        return if (tx !in 0..5 || tz !in 0..5) null else DungeonScan.tiles[tx + tz * 6].room
    }

    // usable only w/ rotation + clay + all tiles found: until whole room in, ADM reads big room as 1x1 and guesses rotation
    // (Pipes, Pit, Waterfall, Hallway, Quartz Knight can read NORTH then WEST up to ~180t later) -> boxes would rotate wrong.
    private fun placed(name: String): DungeonRoom? = DungeonScan.rooms.firstOrNull { r ->
        r.name == name && r.rotation != null && r.clayPos != null &&
            r.tiles.size == (r.data?.shape?.tileAmount ?: r.tiles.size)
    }

    private fun transform(room: DungeonRoom): String {
        val m = transforms[room]
        if (m != null && m.rotation === room.rotation && m.clay === room.clayPos) return m.text
        val text = "${room.rotation}|${room.clayPos}"
        transforms[room] = Transform(room.rotation, room.clayPos, text)
        return text
    }

    private class Transform(val rotation: RoomRotation?, val clay: BlockPos?, val text: String)
    private val transforms = IdentityHashMap<DungeonRoom, Transform>()
    private val placedNow = HashMap<String, DungeonRoom>()
    private val roomNames = LinkedHashSet<String>()

    // place saved boxes once ADM resolves room; re-place if ADM changes its mind; boxes placed before resolve kept + saved then
    private var roomsSig = 0L

    // all loadRooms reads from DungeonScan rooms
    private fun roomsKey(): Long {
        var h = 1L + DungeonScan.rooms.size
        for (r in DungeonScan.rooms) {
            h = h * 1_000_003 + System.identityHashCode(r)
            h = h * 1_000_003 + System.identityHashCode(r.data)
            h = h * 1_000_003 + (r.rotation?.ordinal ?: -1)
            h = h * 1_000_003 + (r.clayPos?.hashCode() ?: 0)
            h = h * 1_000_003 + r.tiles.size
        }
        return h
    }

    private var packsReady = false
    private var minis: Set<String> = emptySet()

    private fun loadRooms() {
        // packs + site flags load async: re-place every room once they arrive
        if (!packsReady && MobSpawnSpots.ready()) { packsReady = true; loadedRooms.clear(); roomsSig = 0L }
        if (minis !== BrRoles.minis) { minis = BrRoles.minis; loadedRooms.clear(); roomsSig = 0L }
        val key = roomsKey()
        if (key == roomsSig) return
        roomsSig = key
        placedNow.clear()
        for (r in DungeonScan.rooms) {
            val n = r.name ?: continue
            if (r.rotation != null && r.clayPos != null && r.tiles.size == (r.data?.shape?.tileAmount ?: r.tiles.size)) placedNow.putIfAbsent(n, r)
        }
        roomNames.clear()
        roomNames.addAll(saved.keys)
        for (b in boxes) if (!b.saved) b.room?.let { roomNames += it }
        if (packsReady) roomNames.addAll(minis)
        for (name in roomNames) {
            val room = placedNow[name] ?: continue
            val t = transform(room)
            if (loadedRooms[name] == t) continue
            boxes.removeAll { it.room == name && it.saved }
            boxesVer++
            for (r in saved[name].orEmpty().sortedBy { it.getOrElse(6) { 0 } }) {
                val a = room.getRealCoords(BlockPos(r[0], r[1], r[2]))
                val b = room.getRealCoords(BlockPos(r[3], r[4], r[5]))
                boxes += Box(intArrayOf(
                    minOf(a.x, b.x), minOf(a.y, b.y), minOf(a.z, b.z),
                    maxOf(a.x, b.x) + 1, maxOf(a.y, b.y) + 1, maxOf(a.z, b.z) + 1,
                ), name).also { it.saved = true }
            }
            // MobSpawnSpots.minibossAt expects adm.ec.features.impl.dungeon.map.tile.DungeonRoom (core bridge mismatch)
            loadedRooms[name] = t
            if (boxes.any { it.room == name && !it.saved }) save(name)
        }
    }

    private fun save(name: String?): Boolean {
        if (name == null) return false
        val room = placed(name) ?: return false
        // not yet re-placed under current placement: loadRooms saves it later
        if (loadedRooms[name] != transform(room)) return false
        val mine = boxes.filter { it.room == name && !it.mini }
        val list = mine.mapIndexed { i, box ->
            val a = room.getRelativeCoords(BlockPos(box.c[0], box.c[1], box.c[2]))
            val b = room.getRelativeCoords(BlockPos(box.c[3] - 1, box.c[4] - 1, box.c[5] - 1))
            intArrayOf(a.x, a.y, a.z, b.x, b.y, b.z, i + 1)
        }
        mine.forEach { it.saved = true }
        if (list.isEmpty()) saved.remove(name) else saved[name] = list.toMutableList()
        write()
        return true
    }

    private val file get() = File(mc.gameDirectory, "config/engineerclient/brwaypoints2.json")
    private val gson = GsonBuilder().setPrettyPrinting().create()

    // 1-based creation order within room, no gaps (delete shifts later ones)
    private fun number(box: Box) = boxes.filter { it.room == box.room && !it.mini }.indexOf(box) + 1

    private val numbers = IdentityHashMap<Box, Int>()
    private val roomCounts = HashMap<String?, Int>()

    private var numbersVer = -1L

    private fun numberAll() {
        if (numbersVer == boxesVer) return
        numbersVer = boxesVer
        numbers.clear(); roomCounts.clear()
        for (b in boxes) {
            if (b.mini) continue
            val n = (roomCounts[b.room] ?: 0) + 1
            roomCounts[b.room] = n
            numbers[b] = n
        }
    }

    private fun numbered(box: Box) = numbers[box] ?: number(box)

    private fun read(): MutableMap<String, MutableList<IntArray>> = runCatching {
        rooms(JsonParser.parseString(file.readText())).mapValues { it.value.orEmpty().filterNotNull().toMutableList() }.toMutableMap()
    }.onFailure { if (file.exists()) EngineerClient.logger.info("[ec] brboxes: file unreadable: $it") }.getOrNull() ?: mutableMapOf()

    // manual parse: Gson reflective can't build int[] in generic List (26.3 Gson: "abstract class")
    private fun rooms(json: JsonElement?): Map<String, List<IntArray?>?> {
        val obj = json?.takeIf { it.isJsonObject }?.asJsonObject ?: return emptyMap()
        return obj.entrySet().associate { (name, list) ->
            name to list.takeIf { it.isJsonArray }?.asJsonArray?.map { b ->
                b.takeIf { it.isJsonArray }?.asJsonArray?.let { a -> runCatching { IntArray(a.size()) { a[it].asInt } }.getOrNull() }
            }
        }
    }

    private val io = Executors.newSingleThreadExecutor { Thread(it, "brboxes-write").apply { isDaemon = true } }

    private fun write() {
        val f = file
        val copy = LinkedHashMap(saved)
        io.execute {
            runCatching {
                f.parentFile.mkdirs()
                f.writeText(gson.toJson(copy))
            }.onFailure { e -> mc.execute { EngineerClient.msg("§cCould not save BR Roles boxes: ${e.message}") } }
        }
    }

    private var siteVersion = 0L

    private var pulledAt = 0L
    private const val PULL_EVERY = 5 * 60_000L

    // site is source of truth; local file = offline fallback. Pulled on dungeon entry, <= 1 per PULL_EVERY, off game thread.
    private fun pull() {
        val now = System.currentTimeMillis()
        if (pulledAt != 0L && now - pulledAt < PULL_EVERY) return
        pulledAt = now
        EngineerClient.logger.info("[ec] brboxes: pulling")
        BoxSync.pull { body -> parse(body)?.let { (at, rooms) -> mc.execute { adopt(at, rooms) } } }
    }

    private fun parse(body: String): Pair<Long, MutableMap<String, MutableList<IntArray>>?>? {
        val log = EngineerClient.logger
        val site = runCatching { JsonParser.parseString(body).asJsonObject }.onFailure { log.info("[ec] brboxes: not JSON: ${it.message}") }.getOrNull() ?: return null
        val at = runCatching { site["updatedAt"]?.asLong }.getOrNull() ?: 0L
        val rooms = if (at == 0L) null else runCatching { siteBoxes(rooms(site["rooms"])) }.onFailure { log.info("[ec] brboxes: rooms unreadable: $it") }.getOrNull()
        return at to rooms
    }

    private fun adopt(at: Long, rooms: MutableMap<String, MutableList<IntArray>>?) {
        val log = EngineerClient.logger
        if (at != 0L && at <= siteVersion) return log.info("[ec] brboxes: already have $at")
        savedFile.value // load local boxes before comparing age w/ site's
        if (at == 0L) return log.info("[ec] brboxes: the site's copy has no date")
        rooms ?: return
        log.info("[ec] brboxes: took the site's ${rooms.size} rooms, ${rooms.values.sumOf { it.size }} boxes")
        siteVersion = at
        saved.clear(); saved.putAll(rooms)
        val f = file
        io.execute { runCatching { f.parentFile.mkdirs(); f.writeText(gson.toJson(rooms)); f.setLastModified(at) } }
        // re-place from new copy; unsaved local ones stay
        boxes.removeAll { it.saved }
        boxesVer++
        loadedRooms.clear()
        roomsSig = 0L
    }

    // sanity filter: <= SITE_MAX_SIZE across, sane room names, <= SITE_MAX_BOXES total
    private fun siteBoxes(rooms: Map<String, List<IntArray?>?>): MutableMap<String, MutableList<IntArray>> {
        val out = HashMap<String, MutableList<IntArray>>()
        var n = 0
        for ((name, list) in rooms) {
            if (n >= SITE_MAX_BOXES) break
            if (name.isEmpty() || name.length > 64 || list == null) continue
            val ok = list.filterNotNull().filter { b -> b.size == 7 && (0..2).all { Math.abs(b[it + 3].toLong() - b[it]) <= SITE_MAX_SIZE } }.take(SITE_MAX_BOXES - n)
            n += ok.size
            if (ok.isNotEmpty()) out[name] = ok.toMutableList()
        }
        return out
    }
    private const val SITE_MAX_SIZE = 64
    private const val SITE_MAX_BOXES = 5000

    // wand identity: SkyBlock uuid > SkyBlock id > vanilla item + name
    private fun identity(stack: ItemStack): String = when {
        stack.isEmpty -> ""
        stack.itemUUID.isNotEmpty() -> "uuid:" + stack.itemUUID
        stack.itemId.isNotEmpty() -> "id:" + stack.itemId
        else -> "item:" + BuiltInRegistries.ITEM.getKey(stack.item) + "|" + stack.hoverName.string
    }
}
