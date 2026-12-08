package com.engineerclient.waypoints

import com.adm.AdmMod.mc
import com.engineerclient.misc.MobSpawnSpots
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.Category
import com.adm.features.Module
import com.adm.features.impl.dungeon.Highlight
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.utils.*
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient
import com.engineerclient.adr.ADR
import com.engineerclient.splits.DoorBlocks
import com.google.gson.*
import com.mojang.brigadier.arguments.IntegerArgumentType
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.chat.MutableComponent
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.monster.Enderman
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.io.File
import java.net.URI
import java.net.http.*
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.collections.ArrayDeque
import kotlin.math.*

private object BrRoles {
    class Plan(val roles: List<List<Int>>, val stacks: List<List<Int>>)
    enum class DoorKills { NEVER, ALWAYS, AFTER_FAIRY }
    enum class ClassRoles { MASTER_MODE, ALWAYS, OFF }
    private typealias DoorMap<K> = Map<String, Map<K, Map<Int, Plan>>>

    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
    private val pullBoxesFlag = AtomicBoolean(false); private val pullRolesFlag = AtomicBoolean(false)
    @Volatile private var plans: DoorMap<Pair<Int, Int>> = emptyMap(); @Volatile private var m7Plans: DoorMap<Pair<Int, Int>> = emptyMap()
    @Volatile private var doorerPlans: DoorMap<Pair<Pair<Int, Int>, Pair<Int, Int>>> = emptyMap(); @Volatile private var doorerM7Plans: DoorMap<Pair<Pair<Int, Int>, Pair<Int, Int>>> = emptyMap()
    @Volatile private var mini: Set<String> = emptySet(); @Volatile private var fetched = false

    @Volatile var settingKilling = 2; @Volatile var settingRole: Int? = null
    @Volatile var doorKills = DoorKills.NEVER; @Volatile var dropBottom = false; @Volatile var classRoles = ClassRoles.MASTER_MODE
    private var chatCount: Int? = null; private var chatMine: Int? = null
    private val taken = LinkedHashMap<String, Int>(); private var doorClaim: String? = null
    private val CLAIM = Regex("""^Party > (?:\[[^]]*] )?(\w{1,16}): !([2-4])?br ([1-4]|d)$""")
    private val me get() = mc.player?.gameProfile?.name()

    fun isMini(room: String) = room in mini
    val minis: Set<String> get() = mini
    fun doorerKills(late: Boolean) = doorKills == DoorKills.ALWAYS || (doorKills == DoorKills.AFTER_FAIRY && late)
    fun dropped(late: Boolean) = late && doorKills == DoorKills.AFTER_FAIRY && dropBottom && count > 0
    fun youDropped(late: Boolean) = dropped(late) && mine == count
    fun planCount(late: Boolean) = if (count == 0) 0 else count - (if (dropped(late)) 1 else 0) + if (doorerKills(late)) 1 else 0
    fun playing(late: Boolean) = if (youDropped(late)) null else mine ?: planCount(late).takeIf { doorerKills(late) && youOnDoor && it > 0 }
    val master get() = DungeonUtils.floor?.isMM == true
    private val classRole: Int? get() {
        if (classRoles == ClassRoles.OFF || (classRoles == ClassRoles.MASTER_MODE && !master)) return null
        val team = DungeonUtils.dungeonTeammates; val cls = team.firstOrNull { it.name.equals(me, true) }?.clazz ?: return null
        if (team.count { it.clazz == cls } > 1) return null
        return when (cls) { DungeonClass.ARCHER -> 1; DungeonClass.MAGE -> 2; DungeonClass.BERSERK -> 3; DungeonClass.TANK -> 4; DungeonClass.HEALER -> 0; else -> null }
    }
    private val baseRole get() = settingRole?.let { classRole ?: it }
    val count get() = if (DungeonUtils.inDungeons && DungeonUtils.dungeonTeammates.size == 1) 0 else chatCount ?: baseRole.let { if (it == null || it > settingKilling) 0 else settingKilling }
    val youOnDoor get() = doorClaim?.equals(me, true) ?: (baseRole == 0 && chatMine == null)
    val active get() = count > 0 && (youOnDoor || mine != null)
    val mine get() = if (youOnDoor) null else chatMine ?: baseRole?.takeIf { it in 1..count }
    val doorRunner get() = doorClaim ?: me.takeIf { youOnDoor }

    fun onChat(line: String): Boolean {
        val m = CLAIM.matchEntire(line) ?: return false
        val name = m.groupValues[1]; val n = m.groupValues[2].toIntOrNull(); val what = m.groupValues[3]; val you = name.equals(me, true)
        if (n != null && n != count) { taken.clear(); chatMine = null }; if (n != null) chatCount = n
        if (what == "d") {
            doorClaim = name; taken.remove(name); if (you) chatMine = null
            EngineerClient.msg(Component.literal(if (you) "§dBR §7you are on the §6door" else "§dBR §f$name §7is on the §6door").also { offer(it, you) }); return true
        }
        val killing = n ?: chatCount ?: settingKilling; val role = what.toInt(); if (role > killing) return true
        chatCount = killing; taken.remove(name); taken[name] = role; if (doorClaim.equals(name, true)) doorClaim = null; if (you) chatMine = role
        val clash = taken.filter { it.value == role && it.key != name }.keys
        val msg = Component.literal(if (you) "§dBR §7you are role §f$role §7of §f$count" else "§dBR §f$name §7is role §f$role §7of §f$count")
        if (clash.isNotEmpty()) msg.append(Component.literal(" §c(so is ${clash.joinToString()})"))
        offer(msg, you); EngineerClient.msg(msg); return true
    }

    private fun offer(line: Component, you: Boolean) {
        if (you || mine != null || youOnDoor || count == 0) return
        val parts = line as? MutableComponent ?: return; parts.append(Component.literal(" §7— yours:"))
        fun btn(t: String, c: String, h: String) = Component.literal(t).withStyle { it.withClickEvent(ClickEvent.RunCommand(c)).withHoverEvent(HoverEvent.ShowText(Component.literal(h))) }
        for (r in 1..count) {
            val h = taken.entries.firstOrNull { it.value == r }?.key
            parts.append(if (h != null) Component.literal(" §8[$r]").withStyle { it.withHoverEvent(HoverEvent.ShowText(Component.literal("§7Taken by §f$h"))) } else btn(" §a[$r]", "/brrole $count $r", "§7Say §f!${count}br $r §7in party chat"))
        }
        if (doorClaim == null) parts.append(btn(" §6[door]", "/brrole door", "§7Say §f!br d §7in party chat"))
    }

    fun claim(n: Int, role: Int) { if (n !in 2..4 || role !in 1..n) EngineerClient.msg("§c2 to 4 kill (the door runner is extra): /brrole 3 2") else sendCommand("pc !${n}br $role") }
    fun claimDoor() = sendCommand(if (count > 0) "pc !${count}br d" else "pc !br d")
    fun status() {
        if (count == 0 && doorRunner == null) return EngineerClient.msg("§dBR §7no roles yet. §f/brrole <killing> <role>§7 or §f/brrole door§7, or §f!3br 2§7 / §f!br d§7 in party chat.")
        val who = (1..count).joinToString("§7, ") { r -> "§f$r §7${taken.entries.firstOrNull { it.value == r }?.key ?: "§8free"}" }
        EngineerClient.msg("§dBR §7$count killing ${if (chatCount != null) "§8(party chat)" else "§8(settings)"}§7: $who§7, ${doorRunner?.let { "§6door §7$it" } ?: "§6door §8unknown"}" + (mine?.let { " §7· you §f$it" } ?: ""))
    }
    fun describe(late: Boolean): String {
        val from = (if (chatCount != null || doorClaim != null) "party chat" else if (classRole != null) "class" else "settings") + if (master) ", M7 roles" else ""
        return when { count == 0 -> "roles off"; youOnDoor -> (if (doorerKills(late)) "door (kills, role ${planCount(late)})" else "door") + ", $count killing ($from)"; youDropped(late) -> "role $mine of $count, dropped to clear past fairy ($from)"; mine != null -> "role $mine of $count ($from)"; else -> "no role, $count killing ($from)" }
    }
    fun newRun(over: Boolean) { if (over) { taken.clear(); chatCount = null; chatMine = null; doorClaim = null } }

    fun fetch(path: String, flag: AtomicBoolean, name: String, done: (String) -> Unit) {
        if (!flag.compareAndSet(false, true)) return
        Thread.ofVirtual().name("$name-pull").start {
            try { runCatching { val res = http.send(HttpRequest.newBuilder(URI.create("https://${ADR.SITE}$path")).timeout(Duration.ofSeconds(20)).GET().build(), HttpResponse.BodyHandlers.ofString()); if (res.statusCode() == 200) done(res.body()) }.onFailure { EngineerClient.logger.warn("[ec] $name pull failed: ${it.message}") } } finally { flag.set(false) }
        }
    }
    fun pullBoxes(done: (String) -> Unit) = fetch("/adr/api/brboxes", pullBoxesFlag, "brboxes", done)
    fun pull() {
        if (fetched) return
        fetch("/adr/api/brroles", pullRolesFlag, "brroles") { body ->
            runCatching {
                val doc = JsonParser.parseString(body).asJsonObject
                fun xz(s: String) = s.split(',').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 }?.let { it[0] to it[1] }
                fun <K> readBy(obj: JsonObject?, key: (String) -> K?): DoorMap<K> = obj?.entrySet()?.associate { (rm, doors) ->
                    rm to doors.asJsonObject.entrySet().mapNotNull { (door, counts) -> key(door)?.let { k -> k to counts.asJsonObject.entrySet().mapNotNull { (n, p) ->
                        runCatching { val o = p.asJsonObject; val rs = o["roles"].asJsonArray.map { r -> r.asJsonArray.map { it.asInt } }; val ss = o["stacks"]?.asJsonArray?.map { r -> r.asJsonArray.map { it.asInt } } ?: rs.map { emptyList() }; n.toInt() to Plan(rs, ss) }.getOrNull()
                    }.toMap() } }.toMap()
                } ?: emptyMap()
                plans = readBy(doc["rooms"]?.takeIf { it.isJsonObject }?.asJsonObject) { xz(it) }; if (plans.isEmpty()) return@fetch
                m7Plans = readBy(doc["m7"]?.takeIf { it.isJsonObject }?.asJsonObject) { xz(it) }
                mini = doc["mini"]?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()?.filter { it.value.isJsonPrimitive && it.value.asBoolean }?.map { it.key }?.toSet() ?: emptySet()
                doorerPlans = readBy(doc["doorer"]?.takeIf { it.isJsonObject }?.asJsonObject) { k -> k.split('>').takeIf { it.size == 2 }?.let { (e, w) -> xz(e)?.let { a -> xz(w)?.let { b -> a to b } } } }
                doorerM7Plans = readBy(doc["doorerM7"]?.takeIf { it.isJsonObject }?.asJsonObject) { k -> k.split('>').takeIf { it.size == 2 }?.let { (e, w) -> xz(e)?.let { a -> xz(w)?.let { b -> a to b } } } }
                fetched = true
            }
        }
    }

    fun planFor(room: String, door: Pair<Int, Int>, wither: Pair<Int, Int>?, late: Boolean): Plan? {
        if (count == 0) return null; val n = planCount(late)
        fun d(a: Pair<Int, Int>, b: Pair<Int, Int>) = abs(a.first - b.first) + abs(a.second - b.second)
        fun <K> find(t: DoorMap<K>, f: (K) -> Int) = t[room]?.let { ds -> ds.keys.minByOrNull(f)?.takeIf { f(it) <= 3 }?.let { ds[it]?.get(n) } }
        if (doorerKills(late)) return if (wither == null) null else (if (master) find(doorerM7Plans) { (e, w) -> maxOf(d(e, door), d(w, wither)) } else null) ?: find(doorerPlans) { (e, w) -> maxOf(d(e, door), d(w, wither)) }
        return (if (master) find(m7Plans) { d(it, door) } else null) ?: find(plans) { d(it, door) }
    }

    // 0+ = Mine(order), -1 = Stack, null = unassigned
    fun lookOrder(plan: Plan, number: Int, late: Boolean): Int? {
        val role = playing(late) ?: return null
        plan.roles.getOrNull(role - 1)?.indexOf(number)?.takeIf { it >= 0 }?.let { return it + 1 }
        return if (plan.stacks.getOrNull(role - 1)?.contains(number) == true) -1 else null
    }
}

object BrWaypoints2 : Module("BR Roles", null, Category.custom("Engineer Client", 860, 10), "Boxes that group a room's starred mobs, shown while any of them is alive. Made on undonecoffee.com/brroles.") {
    interface WandUser { fun tick(); fun onDrop(): Boolean; fun onMove(by: Int): Boolean; fun blocksContinueAttack(): Boolean; fun onUse(): Boolean }
    @Volatile var wandUser: WandUser? = null
    private enum class Killers { DUO, TRIO, QUAD }; private enum class MyRole { ALL_BOXES, DOOR, ROLE_1, ROLE_2, ROLE_3, ROLE_4 }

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

    class Box(c: IntArray, val room: String?, val num: Int, val mini: Boolean = false) { val bb = AABB(c[0].toDouble(), c[1].toDouble(), c[2].toDouble(), c[3].toDouble(), c[4].toDouble(), c[5].toDouble()); val top = Vec3((bb.minX + bb.maxX) / 2, bb.maxY + 0.6, (bb.minZ + bb.maxZ) / 2) }
    private class Mob(val spawn: AABB, x: Double, y: Double, z: Double, val room: String?, var entity: Entity?, var tag: Entity?, val boss: Boolean) { var dead = false; var tagGoneAt: Int? = null; var claim: Box? = null; var claimVer = -1L; val marker = AABB(x - 0.5, y + 0.02, z - 0.5, x + 0.5, y + 0.02, z + 0.5) }
    private class Shape(val box: Box, val fill: Color, val line: Color, val label: String)

    private val boxes = mutableListOf<Box>(); private var boxesVer = 0L; private val savedFile = lazy { read() }; private val saved: MutableMap<String, MutableList<IntArray>> by savedFile; @Volatile private var preloadedFile = false
    private val loadedRooms = HashMap<String, Pair<RoomRotation?, BlockPos?>>(); private val mobs = mutableListOf<Mob>(); private val byId = HashMap<Int, Mob>(); private val byTag = HashMap<Int, Mob>()
    private var ticks = 0; private var roomsSig = 0L; private var wasInDungeon = false; private val placedNow = HashMap<String, DungeonRoom>()
    private var packsReady = false; private var minis: Set<String> = emptySet(); private val roomNames = LinkedHashSet<String>()
    private val MOB_NAMES = listOf("Lurker", "Dreadlord", "Souleater", "Zombie", "Skeleton", "Skeletor", "Sniper", "Super Archer", "Spider", "Fels", "Withermancer", "Lost Adventurer", "Angry Archaeologist", "Frozen Adventurer")
    private val BOSS_NAMES = listOf("Lost Adventurer", "Angry Archaeologist", "Frozen Adventurer")
    private val starredTag = NameMemo({ n -> val s = n.string; MOB_NAMES.any { it in s } && Regex("^.*✯ .*\\d{1,3}(?:,\\d{3})*(?:\\.\\d+)?.?❤$").matches(s) }, 4096)
    private val PURPLE = Color(170, 0, 170, 1f); private val GOLD = Color(255, 170, 0, 1f); private val GREEN = Color(85, 255, 85, 1f)
    private var shapes: List<Shape> = emptyList(); private var markers: List<AABB> = emptyList(); private var target: Vec3? = null
    private val hlColour by lazy { Highlight.settings["Highlight color"] as? ColorSetting }; private val hlStyle by lazy { Highlight.settings["Render Style"] as? SelectorSetting<*> }
    private val greyed = HashMap<String, String>(); private val fills = HashMap<Long, Color>(); private val doorProbe = BlockPos.MutableBlockPos()
    private var rushing = false; private var rushRoom: String? = null; private val rushed = HashSet<String>(); private var startDoor = false
    private val barriers = mutableListOf<Pair<Int, Int>>(); private var witherSeen = false; private var beforeFairy: Set<String>? = null
    private val witherSides = HashSet<DungeonRoom>(); private var path: Map<String, Pair<Int, Int>?> = emptyMap(); private var exits: Map<String, Pair<Int, Int>> = emptyMap(); private var entrances: Map<String, Pair<Int, Int>> = emptyMap()
    private val entryDoors = HashMap<String, Pair<Int, Int>>(); private val walkedIn = HashMap<String, Pair<Int, Int>>(); private var myTile: Pair<Int, Int>? = null
    private var lastRoom: String? = null; private var tracedRoom: String? = null; private val noPlanSaid = HashSet<String>()
    private var siteVersion = 0L; private var pulledAt = 0L; private val io = Executors.newSingleThreadExecutor { Thread(it, "brboxes-write").apply { isDaemon = true } }
    private val file get() = File(mc.gameDirectory, "config/engineerclient/brwaypoints2.json")

    init {
        on<LevelEvent.Load> {
            if (!preloadedFile) { preloadedFile = true; io.execute { runCatching { savedFile.value } } }
            BrRoles.newRun(wasInDungeon); wasInDungeon = false; entryDoors.clear(); noPlanSaid.clear(); walkedIn.clear(); myTile = null
            boxes.clear(); boxesVer++; loadedRooms.clear(); roomsSig = 0L; mobs.clear(); byId.clear(); byTag.clear(); starredTag.clear()
            shapes = emptyList(); markers = emptyList(); target = null; rushing = false; rushRoom = null; rushed.clear(); startDoor = false
            barriers.clear(); witherSides.clear(); path = emptyMap(); exits = emptyMap(); entrances = emptyMap(); lastRoom = null; beforeFairy = null; witherSeen = false
        }
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) { if (!overlay) { val text = it.chatText; mc.execute { if (!BrRoles.onChat(text)) onChat(text) } } }
        on<BlockUpdateEvent> { if (rushing && updated.block == Blocks.BARRIER && old.block != Blocks.BARRIER) barriers += pos.x to pos.z }
        on<TickEvent.End> {
            BrRoles.settingKilling = killers.ordinal + 2; BrRoles.settingRole = when (myRole.ordinal) { 0 -> null; 1 -> 0; else -> myRole.ordinal - 1 }
            BrRoles.classRoles = classRoles; BrRoles.doorKills = doorKills; BrRoles.dropBottom = dropBottom; wandUser?.tick()
            if (!DungeonUtils.inDungeons) return@on
            if (!wasInDungeon) { pull(); BrRoles.pull() }; wasInDungeon = true; ticks++
            if (barriers.size >= DoorBlocks.DOOR_BLOCKS) for (d in DoorBlocks.doors(barriers)) doorFalling(tileRoom(d.a), tileRoom(d.b), d)
            barriers.clear(); if (ticks % 10 == 0) mapPath(); trackMyDoor()
            if (rushing && beforeFairy == null) DungeonUtils.currentRoom?.takeIf { it.type == RoomType.FAIRY && onRush(it.name) }?.let { reachFairy() }
            if (debug && (rushing || allRooms)) DungeonUtils.currentRoom?.name?.let { if (it != lastRoom) { lastRoom = it; debugRoom(it) } }
            if (debug) traceRoom(); loadRooms(); if (DungeonUtils.inClear) findStarred(); watchDeaths(); rebuild()
        }
        on<RenderExtractEvent> {
            if (!DungeonUtils.inDungeons) return@on
            for (sh in shapes) { drawFilledBox(sh.box.bb, sh.fill, false); drawWireFrameBox(sh.box.bb, sh.line, depth = false); drawText(sh.label, sh.box.top, 1.5f, false) }
            if (markers.isNotEmpty()) { val c = hlColour?.value ?: Colors.WHITE; val s = hlStyle?.value as? BoxStyle ?: BoxStyle.OUTLINE; for (bb in markers) drawStyledBox(bb, c, s, true) }
            target?.let { drawTracer(it, tracerColor, false) }
        }
        ClientCommandRegistrationCallback.EVENT.register { d, _ ->
            d.register(literal("brrole").executes { BrRoles.status(); 1 }.then(literal("door").executes { BrRoles.claimDoor(); 1 })
                .then(argument("killing", IntegerArgumentType.integer(2, 4)).then(argument("role", IntegerArgumentType.integer(1, 4)).executes {
                    BrRoles.claim(IntegerArgumentType.getInteger(it, "killing"), IntegerArgumentType.getInteger(it, "role")); 1
                })))
        }
    }

    private fun fill(c: Color, a: Float): Color { if (fills.size > 64) fills.clear(); return fills.getOrPut((c.rgba.toLong() shl 32) or (a.toRawBits().toLong() and 0xffffffffL)) { Color(c.red, c.green, c.blue, a) } }
    private fun rebuild() {
        val out = ArrayList<Shape>(); val rooms = shownRooms(); val open = rooms.mapTo(HashSet()) { it.name }; val claimed = HashSet<Box>(); val alive = HashSet<Box>()
        if (rooms.isNotEmpty()) for (m in mobs) { val b = cachedClaim(m) ?: continue; claimed += b; if (!m.dead) alive += b }
        val live = if (rooms.isEmpty()) emptyList() else boxes.filter { it.room in open && (it !in claimed || it in alive) }; val liveSet = live.toHashSet()
        var nextBox: Box? = null; val here = DungeonUtils.currentRoom?.name
        fun add(b: Box, c: Color, l: String, next: Boolean, done: Boolean) {
            if (next && b.room == here && nextBox == null) nextBox = b
            out += if (done && recolorDone) Shape(b, fill(doneColor, opacity), doneColor, greyed.getOrPut(l) { "§7" + l.replace(Regex("§."), "") })
            else Shape(b, fill(c, if (next) (opacity * 3).coerceIn(opacity + 0.15f, 1f) else opacity), c, l)
        }
        for ((room, list) in (if (recolorDone) boxes.filter { it.room in open } else live).groupBy { it.room }) {
            val late = late(room); val roles = BrRoles.active && !BrRoles.youDropped(late); val plan = if (roles) planOf(room) else null
            val bosses = list.filter { it.mini }.takeIf { roles && BrRoles.playing(late) != null }.orEmpty()
            if (plan == null) {
                for (b in list) if (b !in bosses) add(b, PURPLE, "§d" + if (b.mini) "Miniboss" else b.num.toString(), false, b !in liveSet)
                val next = bosses.firstOrNull { it in liveSet }
                bosses.forEachIndexed { i, b -> add(b, GREEN, "§a${i + 1}", b === next, b !in liveSet) }
                continue
            }
            if (BrRoles.playing(late) == null) continue
            val looks = list.filter { !it.mini }.map { it to BrRoles.lookOrder(plan, it.num, late) }
            val planned = looks.filter { (it.second ?: -1) > 0 }.sortedBy { it.second!! }
            val mine = planned.map { it.first to it.second!! } + bosses.mapIndexed { i, b -> b to planned.size + i + 1 }
            val next = mine.firstOrNull { it.first in liveSet }?.first
            for ((b, ord) in mine) add(b, GREEN, "§a$ord", b === next, b !in liveSet)
            for ((b, l) in looks) if (l == -1) add(b, GOLD, "§6stack", false, b !in liveSet) else if (l == null) add(b, PURPLE, "§d${b.num}", false, b !in liveSet)
        }
        shapes = out
        target = if (!tracer) null else nextBox?.let { b -> if (b.mini) mobs.firstOrNull { !it.dead && cachedClaim(it) === b }?.entity?.boundingBox?.center ?: b.bb.center else b.bb.center }
        markers = if (!spawnMarkers || mobs.isEmpty()) emptyList() else DungeonScan.rooms.filter(::cleared).mapTo(HashSet()) { it.name }.let { d -> mobs.mapNotNull { m -> m.marker.takeIf { m.room !in d } } }
    }

    private fun findStarred() {
        val level = mc.level ?: return
        for (tag in level.entitiesForRendering()) {
            if (tag !is ArmorStand || !tag.isAlive) continue
            val bound = byTag[tag.id]; if (bound != null && bound.tag === tag && bound.entity?.isRemoved == false) continue
            if (!starredTag[tag, tag.name]) continue
            val mob = level.getEntities(tag, tag.boundingBox.move(0.0, -1.0, 0.0)) { it !is ArmorStand && it !is WitherBoss && (it is Enderman || (it is Player && it.uuid.version() == 2 && it != mc.player) || !it.isInvisible) }.firstOrNull() ?: continue
            val known = byId[mob.id]
            if (known != null) { if (known.entity == null && !known.dead) known.entity = mob; if (known.tag !== tag) { known.tag = tag; known.tagGoneAt = null }; byTag[tag.id] = known; continue }
            val name = tag.name.string
            Mob(mob.boundingBox, mob.x, mob.y, mob.z, roomAt(mob.x, mob.z)?.name, mob, tag, BOSS_NAMES.any { it in name }).let { mobs += it; byId[mob.id] = it; byTag[tag.id] = it }
        }
    }

    private fun watchDeaths() {
        val player = mc.player ?: return
        for (m in mobs) {
            m.tag?.let { if (it.isRemoved && m.tagGoneAt == null) m.tagGoneAt = ticks }
            val e = m.entity ?: continue; if (!e.isRemoved) continue; val d = hypot(player.x - e.x, player.z - e.z)
            if (d < 48.0 && (m.tagGoneAt?.let { ticks - it <= 1 } == true || d < 32.0)) m.dead = true
            m.entity = null; m.tag = null
        }
    }

    private fun shownRooms() = listOfNotNull(DungeonUtils.currentRoom, rushRoom?.takeIf { rushing }?.let { n -> DungeonScan.rooms.firstOrNull { it.name == n } }).distinctBy { it.name }.filter { (allRooms || onRush(it.name)) && !cleared(it) }
    private fun cleared(room: DungeonRoom) = room.checkmark == MapCheckmark.WHITE || room.checkmark == MapCheckmark.GREEN
    private fun late(name: String?) = beforeFairy.let { it != null && name !in it }
    private fun reachFairy() {
        beforeFairy = HashSet(rushed); if (debug) EngineerClient.msg("§dBR debug §7the rush reached fairy §8(after ${rushed.size} rooms)")
        if (BrRoles.youDropped(true)) { alert("Clear!"); EngineerClient.msg("§dBR §7past fairy: you leave the rush §8— §fClear!") }
    }
    private fun onChat(msg: String) {
        if (!DungeonUtils.inDungeons) return
        when {
            msg == "[NPC] Mort: Here, I found this map when I first entered the dungeon." -> { rushing = true; rushRoom = null; rushed.clear(); startDoor = true; beforeFairy = null; witherSeen = false }
            rushing && Regex("""^\w+ opened a WITHER door!$""").matches(msg) -> { startDoor = false; witherSeen = true; if (beforeFairy == null && DungeonScan.rooms.any { it.name == rushRoom && it.type == RoomType.FAIRY }) reachFairy() }
            msg == "The BLOOD DOOR has been opened!" -> { rushing = false; rushRoom = null }
        }
    }
    private fun doorFalling(a: DungeonRoom?, b: DungeonRoom?, door: DoorBlocks.Door) {
        val sides = listOfNotNull(a, b)
        if (startDoor) { val ent = sides.firstOrNull { it.type == RoomType.ENTRANCE } ?: return; rushed += ent.name ?: return; startDoor = false }
        if (witherSeen && beforeFairy == null && sides.any { it.type == RoomType.FAIRY }) reachFairy()
        val next = sides.filter { it.name != null && it.name !in rushed }.minByOrNull { if (it.type == RoomType.FAIRY) 1 else 0 } ?: return
        rushRoom = next.name; rushed += next.name!!; entryDoors[next.name!!] = (-185 + 16 * (door.a.first + door.b.first)) to (-185 + 16 * (door.a.second + door.b.second))
    }
    private fun onRush(name: String?) = name != null && (name in path || name in rushed)

    private fun mapPath() {
        val links = HashMap<DungeonRoom, MutableList<Pair<DungeonRoom, Pair<Int, Int>>>>()
        val level = mc.level; val p = doorProbe
        if (level != null) for (tz in 0..5) for (tx in 0..5) for (dir in 0..1) {
            val dx = 1 - dir; val dz = dir; if (tx + dx > 5 || tz + dz > 5) continue
            val a = DungeonScan.tiles[tx + tz * 6].room ?: continue; val b = DungeonScan.tiles[tx + dx + (tz + dz) * 6].room ?: continue; if (a === b) continue
            val gx = -185 + 16 * (2 * tx + dx); val gz = -185 + 16 * (2 * tz + dz); var open = true; var wither = false
            cells@ for (d in intArrayOf(-2, -1, 1, 2)) for (y in 70..71) {
                p.set(gx + d * dx, y, gz + d * dz); if (!level.isLoaded(p)) { open = false; break@cells }
                val st = level.getBlockState(p); val bl = st.block; val wb = bl == Blocks.COAL_BLOCK || bl == Blocks.DYED_TERRACOTTA.red()
                if (!st.isAir && bl != Blocks.BARRIER && !wb) { open = false; break@cells }; if (wb) wither = true
            }
            if (!open) continue; if (wither) { witherSides += a; witherSides += b }
            links.getOrPut(a) { mutableListOf() } += b to (gx to gz); links.getOrPut(b) { mutableListOf() } += a to (gx to gz)
        }
        for (door in DungeonScan.doors.values) {
            val a = DungeonScan.tiles.getOrNull(door.originTileIndex)?.room ?: continue; val b = DungeonScan.tiles.getOrNull(door.destinationTileIndex)?.room ?: continue; if (a === b) continue
            if (door.type == DoorType.Wither || door.type == DoorType.Blood) { witherSides += a; witherSides += b }
            val at = (-185 + 16 * (2 * door.position.x + door.rotation.offset.x)) to (-185 + 16 * (2 * door.position.z + door.rotation.offset.z))
            links.getOrPut(a) { mutableListOf() } += b to at; links.getOrPut(b) { mutableListOf() } += a to at
        }
        val entrance = DungeonScan.rooms.firstOrNull { it.type == RoomType.ENTRANCE } ?: return
        val back = HashMap<DungeonRoom, Pair<DungeonRoom, Pair<Int, Int>>>(); val queue = ArrayDeque(listOf(entrance))
        while (queue.isNotEmpty()) { val r = queue.removeFirst(); for ((next, at) in links[r].orEmpty()) if (next !== entrance && next !in back) { back[next] = r to at; queue += next } }
        val out = HashMap<String, Pair<Int, Int>?>(); val outOf = HashMap<String, Pair<Int, Int>>(); entrance.name?.let { out[it] = null }
        for (end in witherSides + DungeonScan.rooms.filter { it.type == RoomType.BLOOD || it.name in rushed }) {
            var r = end; while (r !== entrance) { val (prev, at) = back[r] ?: break; r.name?.let { out[it] = at }; prev.name?.let { outOf[it] = at }; r = prev }
        }
        path = out; exits = outOf; entrances = back.entries.mapNotNull { (r, b) -> r.name?.let { it to b.second } }.toMap()
    }

    private fun traceRoom() {
        val cur = DungeonUtils.currentRoom; val key = cur?.name ?: "none"; if (key == tracedRoom) return; tracedRoom = key; val n = cur?.name
        EngineerClient.logger.info("[ec] br trace: room=$n checkmark=${cur?.checkmark} rushing=$rushing rushRoom=$rushRoom onRush=${onRush(n)} placed=${n?.let { placed(it) != null }} path=${path.size} boxes=${boxes.size} roles=${BrRoles.describe(late(n))}")
    }

    private fun debugRoom(name: String) {
        val door = entryOf(name) ?: return EngineerClient.msg("§dBR debug §f$name §8— " + if (onRush(name)) "on the rush, door not known yet" else "not on the rush path")
        val how = when { walkedIn[name] != null -> "you walked in"; path[name] != null -> "rush path"; entryDoors[name] != null -> "wither door seen falling"; else -> "off the rush, Entrance side" }
        val room = placed(name); val rel = room?.getRelativeCoords(BlockPos(door.first, 0, door.second)); val late = late(name)
        val inRoom = boxes.filter { it.room == name && !it.mini }; val wither = exits[name]?.let { room?.getRelativeCoords(BlockPos(it.first, 0, it.second)) }?.let { it.x to it.z }
        val plan = if (!BrRoles.active || rel == null) null else BrRoles.planFor(name, rel.x to rel.z, wither, late)
        val shows = when {
            inRoom.isEmpty() -> "§8no boxes in this room"; !BrRoles.active -> "§7showing §fall ${inRoom.size}"
            BrRoles.youDropped(late) -> "§7you left the rush to clear §8— showing §fall ${inRoom.size}"
            plan == null -> "§7no plan" + (if (BrRoles.doorerKills(late) && wither == null) " §8(wither door not known)" else "") + " §8— showing §fall ${inRoom.size}"
            BrRoles.playing(late) == null -> "§7on the door §8— showing §fnone"
            else -> {
                val looks = inRoom.map { it.num to BrRoles.lookOrder(plan, it.num, late) }
                val mine = looks.filter { (it.second ?: -1) > 0 }.sortedBy { it.second!! }.map { it.first }
                val stack = looks.filter { it.second == -1 }.map { it.first }; val loose = looks.filter { it.second == null }.map { it.first }
                "§7kill §a" + mine.joinToString(" → ").ifEmpty { "none" } + " §7stack §6" + stack.joinToString().ifEmpty { "none" } + (if (loose.isEmpty()) "" else " §7unassigned §d" + loose.joinToString())
            }
        }
        val boss = if (boxes.any { it.room == name && it.mini }) " §7+ §fminiboss" else ""
        EngineerClient.msg("§dBR debug §7§f$name §7by door §f${door.first}, ${door.second}${rel?.let { " §8(room ${it.x}, ${it.z})" } ?: " §8(room not placed yet)"} §8· $how\n  §7you: §f${BrRoles.describe(late)}${if (late) " §8(past fairy)" else ""}\n  $shows$boss")
    }

    private fun entryOf(name: String) = walkedIn[name] ?: path[name] ?: entryDoors[name] ?: entrances[name]
    private fun trackMyDoor() {
        val p = mc.player ?: return; val t = Math.floorDiv(p.blockX + 201, 32) to Math.floorDiv(p.blockZ + 201, 32); val was = myTile; if (was == t) return
        val room = tileRoom(t)?.name ?: return; myTile = t; val from = was?.let { tileRoom(it)?.name } ?: return
        if (from != room && abs(was.first - t.first) + abs(was.second - t.second) == 1) walkedIn[room] = (-185 + 16 * (was.first + t.first)) to (-185 + 16 * (was.second + t.second))
    }

    private fun planOf(name: String?): BrRoles.Plan? {
        name ?: return null; val late = late(name)
        if (BrRoles.isMini(name)) return BrRoles.Plan(List(maxOf(1, BrRoles.planCount(late))) { boxes.filter { it.room == name && !it.mini }.map { it.num } }, List(maxOf(1, BrRoles.planCount(late))) { emptyList() })
        val door = entryOf(name) ?: return null; val room = placed(name) ?: return null; val rel = room.getRelativeCoords(BlockPos(door.first, 0, door.second))
        val wither = exits[name]?.let { room.getRelativeCoords(BlockPos(it.first, 0, it.second)) }?.let { it.x to it.z }
        val plan = BrRoles.planFor(name, rel.x to rel.z, wither, late)
        if (plan == null && debug && noPlanSaid.add("$name $door $late")) EngineerClient.msg("§dBR §7no roles for §f$name §7from this door with §f${BrRoles.planCount(late)} §7on the plan yet §8— every box shows")
        return plan
    }

    private fun tileRoom(t: Pair<Int, Int>) = if (t.first !in 0..5 || t.second !in 0..5) null else DungeonScan.tiles[t.first + t.second * 6].room
    private fun roomAt(x: Double, z: Double) = tileRoom(Math.floorDiv(floor(x).toInt() + 200, 32) to Math.floorDiv(floor(z).toInt() + 200, 32))
    private fun cachedClaim(m: Mob): Box? { if (m.claimVer != boxesVer) { m.claim = claimOf(m); m.claimVer = boxesVer }; return m.claim }
    private fun claimOf(m: Mob): Box? {
        if (m.boss) boxes.firstOrNull { it.mini && it.room == m.room }?.let { return it }
        var best: Box? = null; var most = 0.0
        for (b in boxes) {
            if (b.mini) continue
            val x = minOf(m.spawn.maxX, b.bb.maxX) - maxOf(m.spawn.minX, b.bb.minX); val y = minOf(m.spawn.maxY, b.bb.maxY) - maxOf(m.spawn.minY, b.bb.minY); val z = minOf(m.spawn.maxZ, b.bb.maxZ) - maxOf(m.spawn.minZ, b.bb.minZ)
            val o = if (x > 0 && y > 0 && z > 0) x * y * z else 0.0; if (o > most) { most = o; best = b }
        }
        if (best != null || m.room == null) return best
        var bestGap = 25.0
        for (b in boxes) if (!b.mini && b.room == m.room) {
            val x = maxOf(0.0, maxOf(m.spawn.minX, b.bb.minX) - minOf(m.spawn.maxX, b.bb.maxX)); val y = maxOf(0.0, maxOf(m.spawn.minY, b.bb.minY) - minOf(m.spawn.maxY, b.bb.maxY)); val z = maxOf(0.0, maxOf(m.spawn.minZ, b.bb.minZ) - minOf(m.spawn.maxZ, b.bb.maxZ))
            val g = x * x + y * y + z * z; if (g <= bestGap) { bestGap = g; best = b }
        }
        return best
    }

    @JvmStatic fun onDrop() = wandUser?.onDrop() == true
    @JvmStatic fun onAttack() = wandUser?.onMove(+1) == true
    @JvmStatic fun blocksContinueAttack() = wandUser?.blocksContinueAttack() == true
    @JvmStatic fun onUse() = wandUser?.onUse() == true
    @JvmStatic fun onScroll(y: Double) = y != 0.0 && wandUser?.onMove(if (y > 0) +1 else -1) == true
    private fun placed(name: String) = DungeonScan.rooms.firstOrNull { r -> r.name == name && r.rotation != null && r.clayPos != null && r.tiles.size == (r.data?.shape?.tileAmount ?: r.tiles.size) }

    private fun loadRooms() {
        if (!packsReady && MobSpawnSpots.ready()) { packsReady = true; loadedRooms.clear(); roomsSig = 0L }
        if (minis !== BrRoles.minis) { minis = BrRoles.minis; loadedRooms.clear(); roomsSig = 0L }
        var key = 1L + DungeonScan.rooms.size
        for (r in DungeonScan.rooms) { key = key * 1_000_003 + System.identityHashCode(r); key = key * 1_000_003 + System.identityHashCode(r.data); key = key * 1_000_003 + (r.rotation?.ordinal ?: -1); key = key * 1_000_003 + (r.clayPos?.hashCode() ?: 0); key = key * 1_000_003 + r.tiles.size }
        if (key == roomsSig) return; roomsSig = key; placedNow.clear()
        for (r in DungeonScan.rooms) { val n = r.name ?: continue; if (r.rotation != null && r.clayPos != null && r.tiles.size == (r.data?.shape?.tileAmount ?: r.tiles.size)) placedNow.putIfAbsent(n, r) }
        roomNames.clear(); roomNames.addAll(saved.keys); if (packsReady) roomNames.addAll(minis)
        for (name in roomNames) {
            val room = placedNow[name] ?: continue; val t = room.rotation to room.clayPos; if (loadedRooms[name] == t) continue
            boxes.removeAll { it.room == name }; boxesVer++
            saved[name].orEmpty().sortedBy { it.getOrElse(6) { 0 } }.forEachIndexed { idx, r ->
                val a = room.getRealCoords(BlockPos(r[0], r[1], r[2])); val b = room.getRealCoords(BlockPos(r[3], r[4], r[5]))
                boxes += Box(intArrayOf(minOf(a.x, b.x), minOf(a.y, b.y), minOf(a.z, b.z), maxOf(a.x, b.x) + 1, maxOf(a.y, b.y) + 1, maxOf(a.z, b.z) + 1), name, idx + 1)
            }
            if (packsReady && name in minis && saved[name].isNullOrEmpty()) MobSpawnSpots.minibossAt(room)?.let { p ->
                boxes += Box(intArrayOf(p.x - 1, p.y, p.z - 1, p.x + 2, p.y + 2, p.z + 2), name, 0, mini = true)
            }
            loadedRooms[name] = t
        }
    }

    private fun read(): MutableMap<String, MutableList<IntArray>> = runCatching { rooms(JsonParser.parseString(file.readText())).mapValues { it.value.orEmpty().filterNotNull().toMutableList() }.toMutableMap() }.getOrNull() ?: mutableMapOf()
    private fun rooms(json: JsonElement?) = json?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()?.associate { (name, list) ->
        name to list.takeIf { it.isJsonArray }?.asJsonArray?.map { b -> b.takeIf { it.isJsonArray }?.asJsonArray?.let { a -> runCatching { IntArray(a.size()) { a[it].asInt } }.getOrNull() } }
    } ?: emptyMap()

    private fun pull() {
        val now = System.currentTimeMillis(); if (pulledAt != 0L && now - pulledAt < 300_000L) return; pulledAt = now
        BrRoles.pullBoxes { body ->
            val site = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull() ?: return@pullBoxes
            val at = runCatching { site["updatedAt"]?.asLong }.getOrNull() ?: 0L
            val parsed = if (at == 0L) null else runCatching {
                val out = HashMap<String, MutableList<IntArray>>(); var n = 0
                for ((name, list) in rooms(site["rooms"])) {
                    if (n >= 5000) break; if (name.isEmpty() || name.length > 64 || list == null) continue
                    val ok = list.filterNotNull().filter { b -> b.size == 7 && (0..2).all { abs(b[it + 3].toLong() - b[it]) <= 64 } }.take(5000 - n)
                    n += ok.size; if (ok.isNotEmpty()) out[name] = ok.toMutableList()
                }; out
            }.getOrNull()
            mc.execute {
                if (at != 0L && at <= siteVersion) return@execute; savedFile.value; if (at == 0L || parsed == null) return@execute
                siteVersion = at; saved.clear(); saved.putAll(parsed)
                val f = file; io.execute { runCatching { f.parentFile.mkdirs(); f.writeText(Gson().toJson(parsed)); f.setLastModified(at) } }
                boxes.clear(); boxesVer++; loadedRooms.clear(); roomsSig = 0L
            }
        }
    }
}
