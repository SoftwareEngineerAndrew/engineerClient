package com.engineerclient.waypoints

import com.engineerclient.EngineerClient
import com.google.gson.JsonParser
import com.adm.AdmMod.mc
import com.adm.utils.sendCommand
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import kotlin.math.abs

/**
 * Blood rush roles: who kills which of a room's BR Roles boxes, set on the site
 * (undonecoffee.com/brroles) for each room, each door the rush can come in through, and each number
 * of players killing (2-4), with a separate set for M7. Each role has its boxes, in the order
 * they are killed, and its stack: boxes it helps with once its own are done. There is always a door runner besides, who only rushes
 * the doors and kills nothing - or, with Door Kills, kills too: the site keeps those plans apart
 * (a set for M7 and one for the other floors), each for an entry door and the room's wither door,
 * with the door runner the last role. Door Kills After Fairy has the door runner kill only in rooms
 * the rush reaches after fairy ("late" rooms below), and with Drop Bottom After Fairy the highest
 * numbered killer leaves the rush there to clear: quad with the door not killing up to fairy, then
 * trio with the door killing.
 *
 * Each player sets how many kill (duo 2, trio 3, quad 4) and their own role in BR Roles's
 * settings, for a team that runs together. Party chat overrides that for a run, for pickup groups:
 * "!3br 2" is "3 of us are killing, I am role 2", "!br 2" the same at the team size already set,
 * "!br d" (or "!3br d") is "I am on the door". A claim lasts until the dungeon ends. Everyone
 * with the mod keeps track of who has what, and anyone without a role yet is offered the free ones as clickable buttons (they run /brrole).
 */
object BrRoles {

    /** One plan: each role's boxes (by box number) in kill order, and each role's stack. */
    class Plan(val roles: List<List<Int>>, val stacks: List<List<Int>>)

    /** What a box is to you, in the plan for its room. */
    sealed interface Look {
        /** Yours: the [order]th you kill. */
        data class Mine(val order: Int) : Look
        /** In your stack: help with it once yours are done. */
        data object Stack : Look
        /** Someone else's, role [role] (1...), or only in other roles' stacks (0). */
        data class Theirs(val role: Int) : Look
    }

    const val MAX_KILLING = 4

    /** room -> entry door (room x, z) -> players killing -> plan; and the same for M7. */
    @Volatile private var plans: Map<String, Map<Pair<Int, Int>, Map<Int, Plan>>> = emptyMap()
    @Volatile private var m7Plans: Map<String, Map<Pair<Int, Int>, Map<Int, Plan>>> = emptyMap()
    /** With Doorer Kills: room -> (entry door, wither door) -> everyone killing, door runner included -> plan; and M7's. */
    @Volatile private var doorerPlans: Map<String, Map<Pair<Pair<Int, Int>, Pair<Int, Int>>, Map<Int, Plan>>> = emptyMap()
    @Volatile private var doorerM7Plans: Map<String, Map<Pair<Pair<Int, Int>, Pair<Int, Int>>, Map<Int, Plan>>> = emptyMap()
    /** Miniboss rooms (one mob): every role kills every box there, from any door. */
    @Volatile private var mini: Set<String> = emptySet()

    fun isMini(room: String) = room in mini

    /** From the settings: how many kill, and your role — null for All Boxes (roles off), 0 the door. */
    @Volatile var settingKilling = 2
    @Volatile var settingRole: Int? = null
    enum class DoorKills { NEVER, ALWAYS, AFTER_FAIRY }

    /** From the settings: when the door runner kills too, with the doorer plans. */
    @Volatile var doorKills = DoorKills.NEVER
    /** From the settings: with [DoorKills.AFTER_FAIRY], the highest numbered killer leaves the rush at fairy. */
    @Volatile var dropBottom = false

    /** Whether the door runner kills in a room: always, or with After Fairy in rooms past fairy ([late]). */
    fun doorerKills(late: Boolean) = doorKills == DoorKills.ALWAYS || (doorKills == DoorKills.AFTER_FAIRY && late)

    /** Whether the highest numbered killer has dropped off the rush, in a room past fairy ([late]). */
    fun dropped(late: Boolean) = late && doorKills == DoorKills.AFTER_FAIRY && dropBottom && count > 0

    /** Whether that is you: you are not on the rush there. */
    fun youDropped(late: Boolean) = dropped(late) && mine == count

    /** How many the plans are for: those killing, and the door runner too when [doorerKills]. */
    fun planCount(late: Boolean): Int = if (count == 0) 0 else count - (if (dropped(late)) 1 else 0) + if (doorerKills(late)) 1 else 0

    /** The role whose boxes are yours: [mine], or on the door when [doorerKills] the last one. None once you dropped. */
    fun playing(late: Boolean): Int? =
        if (youDropped(late)) null else mine ?: planCount(late).takeIf { doorerKills(late) && youOnDoor && it > 0 }

    /** In master mode: the site's M7 roles. */
    val master: Boolean get() = DungeonUtils.floor?.isMM == true

    enum class ClassRoles { MASTER_MODE, ALWAYS, OFF }

    /** From the settings: when your class picks your role. */
    @Volatile var classRoles = ClassRoles.MASTER_MODE

    /**
     * Your class's role (1 Archer, 2 Mage, 3 Berserk, 4 Tank, 0 the Healer on the door) when
     * [classRoles] allows it. None when someone else in the party plays your class too: the setting decides then.
     */
    private val classRole: Int?
        get() {
            if (classRoles == ClassRoles.OFF || (classRoles == ClassRoles.MASTER_MODE && !master)) return null
            val team = DungeonUtils.dungeonTeammates
            val cls = team.firstOrNull { it.name.equals(me, ignoreCase = true) }?.clazz ?: return null
            if (team.count { it.clazz == cls } > 1) return null
            return when (cls) {
                DungeonClass.ARCHER -> 1
                DungeonClass.MAGE -> 2
                DungeonClass.BERSERK -> 3
                DungeonClass.TANK -> 4
                DungeonClass.HEALER -> 0
                else -> null
            }
        }

    /** Your role before party chat: your class's, else the setting. All Boxes keeps roles off either way. */
    private val baseRole: Int?
        get() = settingRole?.let { classRole ?: it }

    /** What party chat said this run, over the settings. */
    private var chatCount: Int? = null
    private var chatMine: Int? = null

    /**
     * How many kill: party chat's if it has said, else the setting — 0 (roles off) when your
     * setting is All Boxes, or a role the team size doesn't have.
     */
    val count: Int
        get() = if (solo) 0 else chatCount ?: baseRole.let { if (it == null || it > settingKilling) 0 else settingKilling }

    private val solo: Boolean
        get() = DungeonUtils.inDungeons && DungeonUtils.dungeonTeammates.size == 1

    /** Whether you are on the door: you said so in chat, or it is your setting and chat hasn't given you a role. */
    val youOnDoor: Boolean
        get() = doorClaim?.equals(me, ignoreCase = true) ?: (baseRole == 0 && chatMine == null)

    /** Whether roles decide what you see: there is a team size and you have a role or the door. */
    val active: Boolean
        get() = count > 0 && (youOnDoor || mine != null)

    /** Your role (1...), if you have one: claimed in chat this run, else your setting. None on the door. */
    val mine: Int?
        get() {
            if (youOnDoor) return null
            chatMine?.let { return it }
            return baseRole?.takeIf { it in 1..count }
        }
    /** Who has which role, in the order they said so. */
    private val taken = LinkedHashMap<String, Int>()
    /** Who said they are on the door. */
    private var doorClaim: String? = null

    // "Party > [MVP+] name: !3br 2", "!br d", "!3br d" — the rank bracket is absent for players without one.
    private val CLAIM = Regex("""^Party > (?:\[[^]]*] )?(\w{1,16}): !([2-4])?br ([1-4]|d)$""")

    private val me get() = mc.player?.gameProfile?.name()

    /** The door runner: who said so in chat, or you by your setting. */
    val doorRunner: String?
        get() = doorClaim ?: me.takeIf { youOnDoor }

    /** A chat line: a role claim is taken note of. True if it was one. */
    fun onChat(line: String): Boolean {
        val m = CLAIM.matchEntire(line) ?: return false
        val name = m.groupValues[1]
        val n = m.groupValues[2].toIntOrNull()
        val what = m.groupValues[3]
        val you = name.equals(me, ignoreCase = true)
        // A different count is a new sync: everyone picks again.
        if (n != null && n != count) { taken.clear(); chatMine = null }
        if (n != null) chatCount = n
        if (what == "d") {
            doorClaim = name
            taken.remove(name)
            if (you) chatMine = null
            EngineerClient.msg(Component.literal(if (you) "§dBR §7you are on the §6door" else "§dBR §f$name §7is on the §6door").also { offer(it, you) })
            return true
        }
        // "!br 2": at the team size already set, in chat or in the settings.
        val killing = n ?: chatCount ?: settingKilling
        val role = what.toInt()
        if (role > killing) return true
        chatCount = killing
        taken.remove(name)
        taken[name] = role
        if (doorClaim.equals(name, ignoreCase = true)) doorClaim = null
        if (you) chatMine = role
        val clash = taken.filter { it.value == role && it.key != name }.keys
        val line = Component.literal(if (you) "§dBR §7you are role §f$role §7of §f$count" else "§dBR §f$name §7is role §f$role §7of §f$count")
        if (clash.isNotEmpty()) line.append(Component.literal(" §c(so is ${clash.joinToString()})"))
        offer(line, you)
        EngineerClient.msg(line)
        return true
    }

    /** The free roles (and the door) as buttons, for anyone who hasn't taken one. */
    private fun offer(line: Component, you: Boolean) {
        if (you || mine != null || youOnDoor || count == 0) return
        val parts = line as? net.minecraft.network.chat.MutableComponent ?: return
        parts.append(Component.literal(" §7— yours:"))
        for (r in 1..count) {
            val holder = taken.entries.firstOrNull { it.value == r }?.key
            parts.append(if (holder != null) Component.literal(" §8[$r]").withStyle { it.withHoverEvent(HoverEvent.ShowText(Component.literal("§7Taken by §f$holder"))) }
            else button(" §a[$r]", "/brrole $count $r", "§7Say §f!${count}br $r §7in party chat"))
        }
        if (doorClaim == null) parts.append(button(" §6[door]", "/brrole door", "§7Say §f!br d §7in party chat"))
    }

    private fun button(text: String, command: String, hover: String) = Component.literal(text).withStyle {
        it.withClickEvent(ClickEvent.RunCommand(command)).withHoverEvent(HoverEvent.ShowText(Component.literal(hover)))
    }

    /** Takes role [role] of [n] for the party: says so in party chat, which everyone (you too) reads back. */
    fun claim(n: Int, role: Int) {
        if (n !in 2..MAX_KILLING || role !in 1..n) return EngineerClient.msg("§c2 to $MAX_KILLING kill (the door runner is extra): /brrole 3 2")
        sendCommand("pc !${n}br $role")
    }

    fun claimDoor() = sendCommand(if (count > 0) "pc !${count}br d" else "pc !br d")

    /** The roles as they stand, for /brrole with nothing after it. */
    fun status() {
        if (count == 0 && doorRunner == null) return EngineerClient.msg("§dBR §7no roles yet. §f/brrole <killing> <role>§7 or §f/brrole door§7, or §f!3br 2§7 / §f!br d§7 in party chat.")
        val who = (1..count).joinToString("§7, ") { r -> "§f$r §7${taken.entries.firstOrNull { it.value == r }?.key ?: "§8free"}" }
        val door = doorRunner?.let { "§6door §7$it" } ?: "§6door §8unknown"
        val from = if (chatCount != null) "§8(party chat)" else "§8(settings)"
        EngineerClient.msg("§dBR §7$count killing $from§7: $who§7, $door" + (mine?.let { " §7· you §f$it" } ?: ""))
    }

    /** Your role as it stands and where it came from, for debug: "role 2 of 3 (settings)". [late]: past fairy. */
    fun describe(late: Boolean = false): String {
        val from = (if (chatCount != null || doorClaim != null) "party chat" else if (classRole != null) "class" else "settings") + if (master) ", M7 roles" else ""
        return when {
            count == 0 -> "roles off"
            youOnDoor -> (if (doorerKills(late)) "door (kills, role ${planCount(late)})" else "door") + ", $count killing ($from)"
            youDropped(late) -> "role $mine of $count, dropped to clear past fairy ($from)"
            mine != null -> "role $mine of $count ($from)"
            else -> "no role, $count killing ($from)"
        }
    }

    /**
     * A new world. Roles claimed in party chat last until the dungeon they were for is over
     * ([dungeonOver]), then everyone is back on their settings — a claim made before warping in
     * still counts once you are in.
     */
    fun newRun(dungeonOver: Boolean) {
        if (dungeonOver) { taken.clear(); chatCount = null; chatMine = null; doorClaim = null }
    }

    // --- the plans (the site's brroles.json) -----------------------------------------------------

    /** The roles have been fetched this launch. */
    @Volatile private var fetched = false

    /**
     * Fetches the site's roles - once a launch: they change rarely, so a new set is picked up the
     * next time the game starts. Until a fetch works (offline, the site down) each dungeon entered tries
     * again.
     */
    fun pull() {
        if (fetched) return
        // Parse on the virtual worker thread and publish via @Volatile fields so dungeon entry never stalls the render thread.
        BoxSync.pullRoles { body -> adopt(body) }
    }

    private fun adopt(body: String) {
        // All read before any of it is taken (and the fetch counted as done): a malformed document
        // leaves the roles as they were, and the next dungeon tries again.
        val got = runCatching {
            val doc = JsonParser.parseString(body).asJsonObject
            val rooms = read(doc["rooms"]?.takeIf { it.isJsonObject }?.asJsonObject ?: return)
            val m7 = doc["m7"]?.takeIf { it.isJsonObject }?.asJsonObject?.let { read(it) } ?: emptyMap()
            val mn = doc["mini"]?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()?.filter { it.value.isJsonPrimitive && it.value.asBoolean }?.map { it.key }?.toSet() ?: emptySet()
            val doorer = doc["doorer"]?.takeIf { it.isJsonObject }?.asJsonObject?.let { readDoorer(it) } ?: emptyMap()
            val doorerM7 = doc["doorerM7"]?.takeIf { it.isJsonObject }?.asJsonObject?.let { readDoorer(it) } ?: emptyMap()
            listOf(rooms, m7, mn, doorer, doorerM7)
        }.onFailure { EngineerClient.logger.warn("[ec] brroles: the site's roles couldn't be read: ${it.message}") }.getOrNull() ?: return
        @Suppress("UNCHECKED_CAST")
        run {
            plans = got[0] as Map<String, Map<Pair<Int, Int>, Map<Int, Plan>>>
            m7Plans = got[1] as Map<String, Map<Pair<Int, Int>, Map<Int, Plan>>>
            mini = got[2] as Set<String>
            doorerPlans = got[3] as Map<String, Map<Pair<Pair<Int, Int>, Pair<Int, Int>>, Map<Int, Plan>>>
            doorerM7Plans = got[4] as Map<String, Map<Pair<Pair<Int, Int>, Pair<Int, Int>>, Map<Int, Plan>>>
        }
        fetched = true
    }

    private fun read(rooms: com.google.gson.JsonObject): Map<String, Map<Pair<Int, Int>, Map<Int, Plan>>> =
        readBy(rooms) { door -> xz(door) }

    /** The doorer sets: each plan keyed "entry x,z>wither x,z". */
    private fun readDoorer(rooms: com.google.gson.JsonObject): Map<String, Map<Pair<Pair<Int, Int>, Pair<Int, Int>>, Map<Int, Plan>>> =
        readBy(rooms) { key -> key.split('>').takeIf { it.size == 2 }?.let { (e, w) -> xz(e)?.let { a -> xz(w)?.let { b -> a to b } } } }

    private fun xz(s: String): Pair<Int, Int>? = s.split(',').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 }?.let { it[0] to it[1] }

    private fun <K> readBy(rooms: com.google.gson.JsonObject, key: (String) -> K?): Map<String, Map<K, Map<Int, Plan>>> {
        val out = HashMap<String, Map<K, Map<Int, Plan>>>()
        for ((room, doors) in rooms.entrySet()) {
            val byDoor = HashMap<K, Map<Int, Plan>>()
            for ((door, counts) in doors.asJsonObject.entrySet()) {
                val k = key(door) ?: continue
                val byCount = HashMap<Int, Plan>()
                for ((n, p) in counts.asJsonObject.entrySet()) runCatching {
                    val o = p.asJsonObject
                    val roles = o["roles"].asJsonArray.map { r -> r.asJsonArray.map { it.asInt } }
                    val stacks = o["stacks"]?.asJsonArray?.map { r -> r.asJsonArray.map { it.asInt } } ?: roles.map { emptyList() }
                    byCount[n.toInt()] = Plan(roles, stacks)
                }
                byDoor[k] = byCount
            }
            out[room] = byDoor
        }
        return out
    }

    /**
     * The plan for a room entered through a door (in the room's own coordinates), for the number
     * killing now — the door the site has nearest, if it is within a few blocks. When the door
     * runner kills there ([late]: the room is past fairy), the doorer plan for that door and the
     * room's wither door ([wither], null if not known: no plan). Null without one, or before the
     * party has synced.
     */
    fun planFor(room: String, door: Pair<Int, Int>, wither: Pair<Int, Int>?, late: Boolean): Plan? {
        if (count == 0) return null
        val n = planCount(late)
        if (doorerKills(late)) {
            if (wither == null) return null
            if (master) doorerIn(doorerM7Plans, room, door, wither, n)?.let { return it }
            return doorerIn(doorerPlans, room, door, wither, n)
        }
        // In master mode the M7 roles, else (none set for this room yet) the other floors'.
        if (master) planIn(m7Plans, room, door, n)?.let { return it }
        return planIn(plans, room, door, n)
    }

    private fun planIn(table: Map<String, Map<Pair<Int, Int>, Map<Int, Plan>>>, room: String, door: Pair<Int, Int>, n: Int): Plan? {
        val doors = table[room] ?: return null
        val near = doors.keys.minByOrNull { abs(it.first - door.first) + abs(it.second - door.second) } ?: return null
        if (abs(near.first - door.first) + abs(near.second - door.second) > 3) return null
        return doors[near]?.get(n)
    }

    private fun doorerIn(table: Map<String, Map<Pair<Pair<Int, Int>, Pair<Int, Int>>, Map<Int, Plan>>>, room: String, door: Pair<Int, Int>, wither: Pair<Int, Int>, n: Int): Plan? {
        val doors = table[room] ?: return null
        fun d(a: Pair<Int, Int>, b: Pair<Int, Int>) = abs(a.first - b.first) + abs(a.second - b.second)
        val near = doors.keys.minByOrNull { d(it.first, door) + d(it.second, wither) } ?: return null
        if (d(near.first, door) > 3 || d(near.second, wither) > 3) return null
        return doors[near]?.get(n)
    }

    /** What box [number] is to you in [plan], in a room past fairy or not ([late]); null if the plan leaves it out. */
    fun look(plan: Plan, number: Int, late: Boolean): Look? {
        val role = playing(late)
        if (role != null) {
            plan.roles.getOrNull(role - 1)?.indexOf(number)?.takeIf { it >= 0 }?.let { return Look.Mine(it + 1) }
            if (plan.stacks.getOrNull(role - 1)?.contains(number) == true) return Look.Stack
        }
        plan.roles.indexOfFirst { number in it }.takeIf { it >= 0 }?.let { return Look.Theirs(it + 1) }
        if (plan.stacks.any { number in it }) return Look.Theirs(0)
        return null
    }
}
