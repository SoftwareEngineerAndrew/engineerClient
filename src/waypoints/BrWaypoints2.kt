package com.engineerclient.waypoints

import com.engineerclient.EngineerClient
import com.engineerclient.splits.DoorBlocks
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.google.gson.JsonElement
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.clickgui.settings.impl.StringSetting
import com.adm.events.BlockUpdateEvent
import com.adm.events.LevelEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.features.Category
import com.adm.features.Module
import com.adm.features.impl.dungeon.Highlight
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.DoorType
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.dungeon.map.tile.MapCheckmark
import com.adm.features.impl.dungeon.map.tile.RoomRotation
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.utils.Color
import com.adm.utils.Colors
import com.adm.utils.NameMemo
import com.adm.utils.alert
import com.adm.utils.itemId
import com.adm.utils.itemUUID
import com.adm.utils.render.drawFilledBox
import com.adm.utils.render.BoxStyle
import com.adm.utils.render.drawStyledBox
import com.adm.utils.render.drawText
import com.adm.utils.render.drawWireFrameBox
import com.adm.utils.skyblock.dungeon.DungeonUtils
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

/**
 * Boxes that group a room's starred mobs, made on undonecoffee.com/brroles and pulled from there.
 *
 * A starred mob whose body overlaps a box where it was first seen is claimed by that box (the box
 * it overlaps most, if several); one in no box goes to the nearest box in its room within 5
 * blocks. Boxes are purple and show only in the room you are in; a box hides once all its mobs
 * are dead or the map shows the room cleared (never deleted).
 *
 * Boxes are saved per room, relative to the room, so they come back in any run and any rotation.
 *
 * Roles ([BrRoles]): once the party has said who kills what ("!3br 2" in party chat), a room the
 * rush comes into through a door the site has a plan for shows your boxes green, numbered in the
 * order you kill them, and your stack gold; everyone else's are not drawn. The door runner
 * ("!br d") sees no boxes while rushing, unless Door Kills has them kill.
 *
 * Door Kills After Fairy: rooms the rush reaches after fairy use the doorer plans, the rooms
 * before it the normal ones. The rush reaches fairy when a wither door into or out of fairy falls,
 * or when you walk into fairy on the rush.
 */
object BrWaypoints2 : Module(
    name = "BR Roles",
    category = Category.custom("Engineer Client", 860, 10),
    description = "Boxes that group a room's starred mobs, shown while any of them is alive. Made on undonecoffee.com/brroles.",
    key = null,
) {

    /**
     * An editor using the wand (the /posmsg editor, where it is installed; `/posmsg wand` sets it):
     * each tick, and asked about every wand click, scroll and drop - true when it took it.
     */
    interface WandUser {
        fun tick()
        fun onDrop(): Boolean
        fun onMove(by: Int): Boolean
        fun blocksContinueAttack(): Boolean
        fun onUse(): Boolean
    }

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

    private val spawnMarkers by BooleanSetting("Starred Mobs Spawn", false, desc = "Marks where each starred mob was first seen, flat on the floor in ADM's Highlight colour.")

    private val allRooms by BooleanSetting("All Rooms", false, desc = "Shows boxes in every room. Off, only in rooms the blood rush went through.")

    private val debug by BooleanSetting("Debug", false, desc = "Says in chat, for each room the rush comes into: the door it came in by, your role, and the boxes it shows you.")

    /** Which item is the wand, saved with the config so it survives a restart. */
    private var wand by StringSetting("Wand", "", 256, desc = "The wand's identity.", placeholder = "").hide()

    // --- boxes -----------------------------------------------------------------------------------

    /** A box in the world: its corners ([BoxFaces.MIN_X]..) and the room it belongs to. */
    class Box(val c: IntArray, val room: String?) {
        /** Written to the file. A box placed before ADM has worked out its room waits to be. */
        var saved = false

        val bb = AABB(c[0].toDouble(), c[1].toDouble(), c[2].toDouble(), c[3].toDouble(), c[4].toDouble(), c[5].toDouble())
        val top = Vec3((bb.minX + bb.maxX) / 2, bb.maxY + 0.6, (bb.minZ + bb.maxZ) / 2)
    }

    private val boxes = mutableListOf<Box>()
    // bumped whenever boxes changes; mobs' claims are kept until it does
    private var boxesVer = 0L

    /**
     * Every room's boxes, by room name, as their lowest and highest block in the room's own
     * coordinates (rotated to north, as ADM's waypoints are): x1 y1 z1 x2 y2 z2.
     */
    private val savedFile = lazy { read() }
    private val saved: MutableMap<String, MutableList<IntArray>> by savedFile
    /** Each room whose boxes are in the world, and the rotation and clay block they were placed by. */
    private val loadedRooms = HashMap<String, String>()

    // --- starred mobs ----------------------------------------------------------------------------

    /**
     * A starred mob: where it was first seen, the mob and name tag entities while they are in view,
     * and whether it has died.
     */
    private class Mob(val spawn: AABB, val x: Double, val y: Double, val z: Double, val room: String?, var entity: Entity?, var tag: Entity?) {
        var dead = false
        /** The tick its name tag went, if it has — the same tick as the mob means it died. */
        var tagGoneAt: Int? = null
        /** Its box ([claimOf]), and the [boxesVer] it was worked out under. */
        var claim: Box? = null
        var claimVer = -1L
        // flat on the floor, lifted a hair so it does not flicker into the block
        val marker = AABB(x - 0.5, y + 0.02, z - 0.5, x + 0.5, y + 0.02, z + 0.5)
    }

    private val mobs = mutableListOf<Mob>()
    private val byId = HashMap<Int, Mob>()
    private val byTag = HashMap<Int, Mob>()
    private var ticks = 0

    // ADM's Highlight: which name tags are starred mobs, and how a tag finds its mob.
    private val MOB_NAMES = listOf("Lurker", "Dreadlord", "Souleater", "Zombie", "Skeleton", "Skeletor", "Sniper", "Super Archer", "Spider", "Fels", "Withermancer", "Lost Adventurer", "Angry Archaeologist", "Frozen Adventurer")
    private val starredTag = NameMemo({ n -> val s = n.string; MOB_NAMES.any { it in s } && STARRED.matches(s) }, 4096)
    private val STARRED = Regex("^.*✯ .*\\d{1,3}(?:,\\d{3})*(?:\\.\\d+)?.?❤$")

    private val PURPLE = Color(170, 0, 170, 1f)
    private val GOLD = Color(255, 170, 0, 1f)
    private val GREEN = Color(85, 255, 85, 1f)

    private val CONTROL_CODES = Regex("\u00a7.")
    private const val MORT = "[NPC] Mort: Here, I found this map when I first entered the dungeon."
    private const val BLOOD_DOOR = "The BLOOD DOOR has been opened!"
    private val WITHER_DOOR = Regex("""^\w+ opened a WITHER door!$""")

    /** A nearest box further than this from a mob does not claim it. */
    private const val CLAIM_REACH = 5.0

    // How far off a mob can vanish and still count as killed; see [watchDeaths].
    private const val DIES_WITH_TAG = 48.0
    private const val DIES_ALONE = 32.0

    init {
        on<LevelEvent.Load> {
            BrRoles.newRun(dungeonOver = wasInDungeon)
            wasInDungeon = false
            entryDoors.clear(); noPlanSaid.clear(); walkedIn.clear(); myTile = null
            boxes.clear(); boxesVer++; loadedRooms.clear(); roomsSig = 0L; mobs.clear(); byId.clear(); byTag.clear(); starredTag.clear(); transforms.clear()
            shapes = emptyList(); markers = emptyList()
            rushing = false; rushRoom = null; rushed.clear(); startDoor = false; barriers.clear(); witherSides.clear(); path = emptyMap(); exits = emptyMap(); entrances = emptyMap(); lastRoom = null
            beforeFairy = null; witherSeen = false
        }

        // Chat straight off the network, before any mod can hide it: the rush starts with the
        // dungeon, each wither door starts falling on its line, and it ends at the blood door.
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) {
            if (overlay) return@onReceive
            val text = it.chatText
            mc.execute { if (!BrRoles.onChat(text)) onChat(text) }
        }

        // A door starting to fall: its blocks all turn to barrier on one tick — sometimes before its
        // chat line, so every burst on the rush counts, not only those just after a line.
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
            if (ticks % 10 == 0) mapPath()
            trackMyDoor()
            // Walking into fairy on the rush: it has been reached, whether its doors were seen falling or not.
            if (rushing && beforeFairy == null) DungeonUtils.currentRoom?.takeIf { it.type == RoomType.FAIRY && onRush(it.name) }?.let { reachFairy() }
            if (debug && (rushing || allRooms)) DungeonUtils.currentRoom?.name?.let { if (it != lastRoom) { lastRoom = it; debugRoom(it) } }
            if (debug) traceRoom()
            loadRooms()
            if (DungeonUtils.inClear) findStarred()
            watchDeaths()
            rebuild()
        }

        on<RenderExtractEvent> {
            if (!DungeonUtils.inDungeons) return@on
            // seen through walls
            for (sh in shapes) {
                drawFilledBox(sh.box.bb, sh.fill, depth = false)
                drawWireFrameBox(sh.box.bb, sh.line, depth = false)
                drawText(sh.label, sh.box.top, 1.5f, false)
            }
            if (markers.isNotEmpty()) {
                val colour = hlColour?.value ?: Colors.WHITE
                val style = hlStyle?.value as? BoxStyle ?: BoxStyle.OUTLINE
                for (bb in markers) drawStyledBox(bb, colour, style, true)
            }
        }
    }

    private class Shape(val box: Box, val fill: Color, val line: Color, val label: String)

    // what a frame draws, worked out once a tick by rebuild
    private var shapes: List<Shape> = emptyList()
    private var markers: List<AABB> = emptyList()

    private val hlColour by lazy { Highlight.settings["Highlight color"] as? ColorSetting }
    private val hlStyle by lazy { Highlight.settings["Render Style"] as? SelectorSetting<*> }

    private val greyed = HashMap<String, String>()
    private val fills = HashMap<Long, Color>()

    private fun fill(c: Color, a: Float): Color {
        if (fills.size > 64) fills.clear()
        return fills.getOrPut((c.rgba.toLong() shl 32) or (a.toRawBits().toLong() and 0xffffffffL)) { c.withAlpha(a) }
    }

    private fun rebuild() {
        val out = ArrayList<Shape>()
        for ((box, colour, label, next, done) in drawn()) {
            // Done (Recolor Done Boxes): a whole box in Done Color, number greyed, never "next".
            out += if (done && recolorDone) Shape(box, fill(doneColor, opacity), doneColor, greyed.getOrPut(label) { "§7" + label.replace(CONTROL_CODES, "") })
            // the faces faint enough to walk through, the next one of yours to kill filled in more
            else Shape(box, fill(colour, if (next) (opacity * 3).coerceIn(opacity + 0.15f, 1f) else opacity), colour, label)
        }
        shapes = out
        markers = if (!spawnMarkers || mobs.isEmpty()) emptyList() else {
            val done = DungeonScan.rooms.filter(::cleared).mapTo(HashSet()) { it.name }
            mobs.mapNotNull { m -> m.marker.takeIf { m.room !in done } }
        }
    }

    init {
        // /brrole 3 2: take role 2 with 3 killing (says "!3br 2" in party chat). /brrole door: on the
        // door ("!br d"). /brrole: who has what.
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

    // --- starred mobs ----------------------------------------------------------------------------

    private fun findStarred() {
        val level = mc.level ?: return
        for (tag in level.entitiesForRendering()) {
            if (tag !is ArmorStand || !tag.isAlive) continue
            // already over a mob in view: nothing new to find
            val bound = byTag[tag.id]
            if (bound != null && bound.tag === tag && bound.entity?.isRemoved == false) continue
            if (!starredTag[tag, tag.name]) continue
            val mob = level.getEntities(tag, tag.boundingBox.move(0.0, -1.0, 0.0)) { isMob(it) }.firstOrNull() ?: continue
            val known = byId[mob.id]
            if (known != null) {
                // Back in view: Hypixel keeps a mob's id when it comes back into range.
                if (known.entity == null && !known.dead) known.entity = mob
                if (known.tag !== tag) { known.tag = tag; known.tagGoneAt = null }
                byTag[tag.id] = known
                continue
            }
            val m = Mob(mob.boundingBox, mob.x, mob.y, mob.z, roomAt(mob.x, mob.z)?.name, mob, tag)
            mobs += m
            byId[mob.id] = m
            byTag[tag.id] = m
        }
    }

    /**
     * Whether a mob died, going by how starred mobs behave in recorded runs.
     * Hypixel sends no death — no death animation, no health reaching zero, the tag never shows
     * 0❤ — the mob and its name tag are simply removed, on the same tick. Going out of view removes
     * them too, but further away, and a name tag also vanishes on its own from about 16 blocks
     * while the mob stays. So a mob is dead when it is removed within 48 blocks on the same tick as
     * its tag, or within 32 blocks at all. Removed further off, it is only out of view: it keeps
     * its state, and is picked up again when it comes back.
     */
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
    }

    /**
     * The boxes on screen, only ever the room you are in (or the next on the rush), and without All
     * Rooms only if it is on the blood rush's path. None once the map shows the room cleared, and a box hides once every mob it claimed
     * is known dead, showing until then — before any of its mobs are in view, too. Hidden is only
     * hidden: the box stays saved and comes back with its room next run.
     */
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
        return boxes.filter { it.room in open && (it !in claimed || it in alive) }
    }

    /**
     * The rooms whose boxes can show: the one you are in, and on blood rush the one whose door is
     * coming down ahead of you. Without All Rooms, only rooms on the blood rush's path.
     */
    private fun shownRooms() = listOfNotNull(DungeonUtils.currentRoom, rushRoom?.takeIf { rushing }?.let { n -> DungeonScan.rooms.firstOrNull { it.name == n } })
        .distinctBy { it.name }
        .filter { (allRooms || onRush(it.name)) && !cleared(it) }

    // white or green check: every mob is dead, even ones killed out of sight, so nothing of the room draws
    private fun cleared(room: DungeonRoom) = room.checkmark == MapCheckmark.WHITE || room.checkmark == MapCheckmark.GREEN

    // --- blood rush ------------------------------------------------------------------------------

    /** Between the dungeon starting and the blood door opening. */
    private var rushing = false
    /** The room the rush is heading into: the one behind the door that last started falling. */
    private var rushRoom: String? = null
    /** Rooms the rush has already been through, so a door's far side can be told from its near. */
    private val rushed = HashSet<String>()
    /** Waiting for the start door: the first rush door, the one out of Entrance. */
    private var startDoor = false
    private val barriers = mutableListOf<Pair<Int, Int>>()
    /** A wither door's line this run: doors falling from then on are the rush's, not the start's (fairy's own door falls at the start). */
    private var witherSeen = false
    /** The rooms the rush had been through when it reached fairy; null before. Every other room is past fairy ([late]). */
    private var beforeFairy: Set<String>? = null

    /** Whether a room is past fairy on the rush: Door Kills After Fairy plans go by it. */
    private fun late(name: String?): Boolean = beforeFairy.let { it != null && name !in it }

    /** The rush has reached fairy: the rooms after it are late, and with Drop Bottom After Fairy the bottom killer leaves to clear. */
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
            // The dungeon starting is the start door coming down.
            msg == MORT -> { rushing = true; rushRoom = null; rushed.clear(); startDoor = true; beforeFairy = null; witherSeen = false }
            // A wither door means the start door has been and gone, whether its blocks were seen or not.
            // Its blocks can fall a tick before the line: a door into fairy already taken is fairy reached.
            rushing && WITHER_DOOR.matches(msg) -> {
                startDoor = false
                witherSeen = true
                if (beforeFairy == null && DungeonScan.rooms.any { it.name == rushRoom && it.type == RoomType.FAIRY }) reachFairy()
            }
            msg == BLOOD_DOOR -> { rushing = false; rushRoom = null }
        }
    }

    /**
     * A door started falling between two rooms. The start door is the one out of Entrance; after
     * that it is whichever side the rush has not been through yet — past fairy too, which the rush
     * walks through by fairy's own open door and so never has a wither door into.
     */
    private fun doorFalling(a: DungeonRoom?, b: DungeonRoom?, door: DoorBlocks.Door) {
        val sides = listOfNotNull(a, b)
        if (startDoor) {
            // At the start other doors come down too (fairy's); the rush's is the one out of Entrance.
            val entrance = sides.firstOrNull { it.type == RoomType.ENTRANCE } ?: return
            rushed += entrance.name ?: return
            startDoor = false
        }
        // A wither door into or out of fairy: the rooms from here on are past it.
        if (witherSeen && beforeFairy == null && sides.any { it.type == RoomType.FAIRY }) reachFairy()
        val next = sides.filter { it.name != null && it.name !in rushed }.minByOrNull { if (it.type == RoomType.FAIRY) 1 else 0 } ?: return
        rushRoom = next.name
        rushed += next.name!!
        // The door sits halfway between its two tiles (tiles 32 blocks apart, the first centred at -185).
        entryDoors[next.name!!] = (-185 + 16 * (door.a.first + door.b.first)) to (-185 + 16 * (door.a.second + door.b.second))
    }

    /** Rooms either side of a wither or blood door the map has shown this run; open, they turn normal on it. */
    private val witherSides = HashSet<DungeonRoom>()

    /** Rooms on the rush's path by the map, and the door each is entered by (world x, z; none for Entrance). */
    private var path: Map<String, Pair<Int, Int>?> = emptyMap()

    /** Each room on the rush path and its door out along it (world x, z): its wither door (Blood's room, the blood door). */
    private var exits: Map<String, Pair<Int, Int>> = emptyMap()

    /** Every room the layout reaches, and its door on the Entrance side: what its roles go by off the rush too. */
    private var entrances: Map<String, Pair<Int, Int>> = emptyMap()

    /** For Debug: the room you were last told about. */
    private var lastRoom: String? = null

    /** Whether a room is on the blood rush: on the map's path, or behind a wither door seen falling. */
    private fun onRush(name: String?) = name != null && (name in path || name in rushed)

    /**
     * The blood rush's path. A dungeon's rooms join up as a tree — one way between any two — and
     * every wither door and the blood door is on the way from Entrance to Blood. So the rush's rooms
     * are the ones on the way from Entrance to each of those doors (and to Blood), and each is
     * entered by the door on its Entrance side. Other rooms, cleared by whoever isn't rushing, are
     * not on it however early they are walked into. The doors come from the world ([worldDoors]),
     * which has the whole dungeon from the start as far as it is loaded, and from ADM's map.
     */
    private fun mapPath() {
        val links = HashMap<DungeonRoom, MutableList<Pair<DungeonRoom, Pair<Int, Int>>>>()
        worldDoors(links)
        for (door in DungeonScan.doors.values) {
            val a = DungeonScan.tiles.getOrNull(door.originTileIndex)?.room ?: continue
            val b = DungeonScan.tiles.getOrNull(door.destinationTileIndex)?.room ?: continue
            if (a === b) continue
            if (door.type == DoorType.Wither || door.type == DoorType.Blood) { witherSides += a; witherSides += b }
            val at = (-185 + 16 * (2 * door.position.x + door.rotation.offset.x)) to (-185 + 16 * (2 * door.position.z + door.rotation.offset.z))
            links.getOrPut(a) { mutableListOf() } += b to at
            links.getOrPut(b) { mutableListOf() } += a to at
        }
        val entrance = DungeonScan.rooms.firstOrNull { it.type == RoomType.ENTRANCE } ?: return
        // Out from Entrance: each room's way back, and the door it is entered by.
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

    /**
     * The doorways between neighbouring rooms, read from the world: where two tiles of different
     * rooms meet, the doorway is halfway between their centres, and it is there if the two rows
     * either side of the gap are open at head height (air, or a wither or blood door's blocks) —
     * the same test the site's door map uses. Coal or red terracotta there is a wither or blood door.
     * Tiles in chunks not loaded are left to the map.
     */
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

    /** With Debug: one log line per room change with each link the boxes need. */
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

    /** For Debug: the room you walked into on the rush, its door, your role, and what it shows you. */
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
        val inRoom = boxes.filter { it.room == name }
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
        EngineerClient.msg("§dBR debug §7$at\n  $role\n  $shows")
    }

    /** Each room behind a wither door seen falling, and that door (world x, z). */
    private val entryDoors = HashMap<String, Pair<Int, Int>>()

    /**
     * The door a room is entered by, for its roles: the one you last walked in through. Before you
     * have (the next room while its door comes down), or if you leapt in, the rush path's door, the
     * wither door seen falling into it, or else its door on the Entrance side of the layout.
     */
    private fun entryOf(name: String) = walkedIn[name] ?: path[name] ?: entryDoors[name] ?: entrances[name]

    /** Each room you walked into, and the doorway you last came in through (world x, z). */
    private val walkedIn = HashMap<String, Pair<Int, Int>>()
    private var myTile: Pair<Int, Int>? = null

    /**
     * Your own steps between rooms: from one room's tile into the next tile over, belonging to
     * another room, is through the doorway between them — the only one two tiles can share, halfway
     * between their centres. A jump of more than one tile (a leap, a pearl) is no door.
     */
    private fun trackMyDoor() {
        val p = mc.player ?: return
        val t = Math.floorDiv(p.blockX + 201, 32) to Math.floorDiv(p.blockZ + 201, 32)
        val was = myTile
        if (was == t) return
        val room = tileRoom(t)?.name ?: return
        myTile = t
        val from = was?.let { tileRoom(it)?.name } ?: return
        if (from == room || kotlin.math.abs(was.first - t.first) + kotlin.math.abs(was.second - t.second) != 1) return
        walkedIn[room] = (-185 + 16 * (was.first + t.first)) to (-185 + 16 * (was.second + t.second))
    }

    /**
     * A box as drawn: its colour, the label over it, whether it is the next of yours to kill, and
     * whether it is done (its mobs dead or its room cleared), drawn in Done Color with Recolor Done Boxes.
     */
    private data class Drawn(val box: Box, val colour: Color, val label: String, val next: Boolean, val done: Boolean = false)

    /** Rooms already told they have no roles for this door and team size, once each per run. */
    private val noPlanSaid = HashSet<String>()
    /** Whether the world being left was a dungeon, so its party chat roles are done with. */
    private var wasInDungeon = false

    /**
     * The boxes to draw. With roles, in a room the site has a plan for: yours green, numbered in the
     * order you kill them, the next one filled in; your stack gold; others'
     * not drawn, and the door runner sees none. Boxes the plan leaves to nobody show plain. Without
     * roles, or with no plan for the door the rush came in by, every box purple with its number.
     */
    private fun drawn(): List<Drawn> {
        numberAll()
        val out = ArrayList<Drawn>()
        val live = shown()
        // With Recolor Done Boxes, the rooms' done boxes too, marked done; else only the live ones.
        val all = if (recolorDone) shownRooms().mapTo(HashSet()) { it.name }.let { names -> boxes.filter { it.room in names } } else live
        val liveSet = live.toHashSet()
        for ((room, list) in all.groupBy { it.room }) {
            val late = late(room)
            // Dropped off the rush to clear: roles are off for you there.
            val plan = if (!BrRoles.active || BrRoles.youDropped(late)) null else planOf(room)
            if (plan == null) {
                list.mapTo(out) { Drawn(it, PURPLE, "§d" + numbered(it), false, it !in liveSet) }
                continue
            }
            if (BrRoles.playing(late) == null) continue
            val looks = list.map { it to BrRoles.look(plan, numbered(it), late) }
            val mine = looks.mapNotNull { (b, l) -> (l as? BrRoles.Look.Mine)?.let { b to it.order } }.sortedBy { it.second }
            // The next to kill: your first box still alive.
            val next = mine.firstOrNull { it.first in liveSet }?.first
            for ((b, order) in mine) out += Drawn(b, GREEN, "§a$order", b === next, b !in liveSet)
            for ((b, l) in looks) if (l is BrRoles.Look.Stack) out += Drawn(b, GOLD, "§6stack", false, b !in liveSet)
            for ((b, l) in looks) if (l == null) out += Drawn(b, PURPLE, "§d" + numbered(b), false, b !in liveSet)
        }
        return out
    }

    /**
     * The site's plan for a room: the one for the door the rush came in through and the number
     * killing. None for a room the rush didn't come through; one it did but has no plan for says so
     * once in chat, as its boxes all show.
     */
    private fun planOf(name: String?): BrRoles.Plan? {
        name ?: return null
        val late = late(name)
        // A miniboss room (one mob, marked on the site): everyone kills its box, from any door.
        if (BrRoles.isMini(name)) {
            val all = boxes.filter { it.room == name }.map { numbered(it) }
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

    /** The room's wither door in its own coordinates (Door Kills plans go by it), if the rush path has it. */
    private fun witherOf(name: String, room: DungeonRoom): Pair<Int, Int>? =
        exits[name]?.let { room.getRelativeCoords(BlockPos(it.first, 0, it.second)) }?.let { it.x to it.z }

    private fun tileRoom(t: Pair<Int, Int>): DungeonRoom? =
        if (t.first !in 0..5 || t.second !in 0..5) null else DungeonScan.tiles[t.first + t.second * 6].room

    // a mob's box depends only on where it spawned and on the boxes
    private fun cachedClaim(mob: Mob): Box? {
        if (mob.claimVer != boxesVer) { mob.claim = claimOf(mob); mob.claimVer = boxesVer }
        return mob.claim
    }

    /**
     * The box a mob belongs to: the one its body overlapped most where it was first seen, or, if it
     * overlapped none, the nearest box in its room within [CLAIM_REACH] blocks. Otherwise, none.
     */
    private fun claimOf(mob: Mob): Box? {
        var best: Box? = null
        var most = 0.0
        for (box in boxes) {
            val o = overlap(mob.spawn, box.bb)
            if (o > most) { most = o; best = box }
        }
        if (best != null || mob.room == null) return best
        return boxes.filter { it.room == mob.room && gap(mob.spawn, it.bb) <= CLAIM_REACH * CLAIM_REACH }
            .minByOrNull { gap(mob.spawn, it.bb) }
    }

    /** How far apart two boxes are at their closest; 0 if they touch. */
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

    /**
     * What can sit under a starred tag: ADM's Highlight rule, except for Fels. A Fel is an
     * enderman named "Dinnerbone" (drawn upside down) about 3 blocks under its tag, and until it
     * wakes it is invisible but for its head — ADM skips invisible mobs, which would drop every
     * dormant Fel, so an enderman counts whether it can be seen or not.
     */
    private fun isMob(e: Entity): Boolean = when (e) {
        is ArmorStand -> false
        is WitherBoss -> false
        is Enderman -> true
        is Player -> e.uuid.version() == 2 && e != mc.player
        else -> !e.isInvisible
    }

    // --- input, called from the mixins -----------------------------------------------------------

    /** Drop, with the wand: for a [wandUser]. True means the drop must not happen. */
    @JvmStatic
    fun onDrop(): Boolean = wandUser?.onDrop() == true

    /** Left click: push the selected face out. True cancels the swing. */
    @JvmStatic
    fun onAttack(): Boolean = wandUser?.onMove(+1) == true

    /** Holding left click: swallowed while a face is selected, so the block behind is not mined. */
    @JvmStatic
    fun blocksContinueAttack(): Boolean = wandUser?.blocksContinueAttack() == true

    /** Right click: pull the selected face in. True cancels using the wand. */
    @JvmStatic
    fun onUse(): Boolean = wandUser?.onUse() == true

    /** Scroll: up pushes out, down pulls in. True keeps the hotbar from switching off the wand. */
    @JvmStatic
    fun onScroll(y: Double): Boolean = y != 0.0 && wandUser?.onMove(if (y > 0) +1 else -1) == true

    // --- rooms and saving ------------------------------------------------------------------------

    /** The map room a world position is in: tiles are 32 blocks apart, the first centred at -185. */
    private fun roomAt(x: Double, z: Double): DungeonRoom? {
        val tx = Math.floorDiv(Math.floor(x).toInt() + 200, 32)
        val tz = Math.floorDiv(Math.floor(z).toInt() + 200, 32)
        return if (tx !in 0..5 || tz !in 0..5) null else DungeonScan.tiles[tx + tz * 6].room
    }

    /**
     * A room ADM has worked out well enough to turn room coordinates into world ones: rotation and
     * clay block known, and every one of its tiles found. That last part matters — until the whole
     * room is in, ADM reads a big room as a 1x1 and guesses its rotation from that. Rooms such as
     * Pipes, Pit, Waterfall, Hallway and Quartz Knight can read NORTH first and only turn WEST up to
     * ~180 ticks later, and boxes placed or saved by the first guess would come out rotated.
     */
    private fun placed(name: String): DungeonRoom? = DungeonScan.rooms.firstOrNull { r ->
        r.name == name && r.rotation != null && r.clayPos != null &&
            r.tiles.size == (r.data?.shape?.tileAmount ?: r.tiles.size)
    }

    /** The rotation and clay block a room's boxes are placed by. */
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

    /**
     * Puts each saved room's boxes into the world once ADM has worked the room out, and puts them
     * again if ADM later changes its mind about the room. Boxes placed before the room was worked
     * out are kept where they are and saved now.
     */
    private var roomsSig = 0L

    // everything loadRooms reads of DungeonScan's rooms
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

    private fun loadRooms() {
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
            loadedRooms[name] = t
            if (boxes.any { it.room == name && !it.saved }) save(name)
        }
    }

    /** Saves a room's boxes as they are now. False if ADM has not worked the room out yet. */
    private fun save(name: String?): Boolean {
        if (name == null) return false
        val room = placed(name) ?: return false
        // Not yet put back by this room's current placement: [loadRooms] saves it once it has.
        if (loadedRooms[name] != transform(room)) return false
        val mine = boxes.filter { it.room == name }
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

    /**
     * A box's number: its place among its room's boxes, in the order they were made — 1, 2, 3...
     * in every room, with no gaps (deleting one moves the ones after it down).
     */
    private fun number(box: Box) = boxes.filter { it.room == box.room }.indexOf(box) + 1

    private val numbers = IdentityHashMap<Box, Int>()
    private val roomCounts = HashMap<String?, Int>()

    private var numbersVer = -1L

    /** [number] for every box at once. */
    private fun numberAll() {
        if (numbersVer == boxesVer) return
        numbersVer = boxesVer
        numbers.clear(); roomCounts.clear()
        for (b in boxes) {
            val n = (roomCounts[b.room] ?: 0) + 1
            roomCounts[b.room] = n
            numbers[b] = n
        }
    }

    private fun numbered(box: Box) = numbers[box] ?: number(box)

    /** The saved boxes: per room, each as x1 y1 z1 x2 y2 z2 and its number (its place in the room). */
    private fun read(): MutableMap<String, MutableList<IntArray>> = runCatching {
        rooms(JsonParser.parseString(file.readText())).mapValues { it.value.orEmpty().filterNotNull().toMutableList() }.toMutableMap()
    }.onFailure { if (file.exists()) EngineerClient.logger.info("[ec] brboxes: file unreadable: $it") }.getOrNull() ?: mutableMapOf()

    /**
     * Rooms of int arrays, by hand: Gson's reflective path can't make an int[] inside a generic
     * List (26.3's Gson calls it an abstract class), so nothing loaded.
     */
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

    // --- the site's copy (undonecoffee.com/brroles) -----------------------------------------------

    /** The site's copy this file last matched: its updatedAt, from a pull. */
    private var siteVersion = 0L

    private var pulledAt = 0L
    private const val PULL_EVERY = 5 * 60_000L

    /**
     * Takes the site's copy (boxes are only edited there), kept in this file for when the site can't
     * be reached. Pulled on entering a dungeon, at most every few minutes; read off the game thread.
     */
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
        savedFile.value // load this file's boxes before its age is compared with the site's
        if (at == 0L) return log.info("[ec] brboxes: the site's copy has no date")
        rooms ?: return
        log.info("[ec] brboxes: took the site's ${rooms.size} rooms, ${rooms.values.sumOf { it.size }} boxes")
        siteVersion = at
        saved.clear(); saved.putAll(rooms)
        val f = file
        io.execute { runCatching { f.parentFile.mkdirs(); f.writeText(gson.toJson(rooms)); f.setLastModified(at) } }
        // Put the boxes back from the new copy; ones placed here and not saved yet stay.
        boxes.removeAll { it.saved }
        boxesVer++
        loadedRooms.clear()
        roomsSig = 0L
    }

    /**
     * The site's boxes that make sense, the rest left out: each x1 y1 z1 x2 y2 z2 and its number,
     * at most [SITE_MAX_SIZE] blocks across, in rooms with sensible names, [SITE_MAX_BOXES] in all -
     * so a bad copy can't put huge boxes in the world or fill memory.
     */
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

    /**
     * What makes an item this item: a Skyblock item's own uuid when it has one (that exact item),
     * else its Skyblock id, else the vanilla item and its name.
     */
    private fun identity(stack: ItemStack): String = when {
        stack.isEmpty -> ""
        stack.itemUUID.isNotEmpty() -> "uuid:" + stack.itemUUID
        stack.itemId.isNotEmpty() -> "id:" + stack.itemId
        else -> "item:" + BuiltInRegistries.ITEM.getKey(stack.item) + "|" + stack.hoverName.string
    }
}
