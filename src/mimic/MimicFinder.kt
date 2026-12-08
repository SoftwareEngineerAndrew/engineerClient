package com.engineerclient.mimic

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.impl.dungeon.map.*
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.utils.*
import com.adm.utils.skyblock.MORT_REGEX
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient
import com.engineerclient.dungeon.SecretWaypoints
import com.engineerclient.dungeonpack.pack.secrets.*
import com.engineerclient.mappred.*
import com.engineerclient.party.PartyChat
import com.engineerclient.pov.PoseShare
import com.engineerclient.terminals.TermDoneWarning
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.tags.FluidTags
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.*
import java.nio.ByteBuffer
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.*

object MimicOdds {
    class Part(val key: Any, val locked: Double, val plain: Double)
    fun perSite(n: Double, m: Double): Pair<Double, Double> {
        if (n <= 0.0) return 0.0 to (if (m > 0.0) 1.0 / m else 0.0)
        val fail = 2.0.pow(-n); return (1 - fail) / n to (if (m > 0.0) fail / m else 0.0)
    }
    fun odds(parts: List<Part>, n: Double, m: Double): Map<Any, Double> {
        val (wl, wp) = perSite(n, m)
        val mass = parts.associate { it.key to it.locked * wl + it.plain * wp }
        val total = mass.values.sum(); return if (total <= 0.0) emptyMap() else mass.mapValues { it.value / total }
    }
    fun notFound(n: Double, m: Double, ruledL: Double, ruledP: Double): Double =
        perSite(n, m).let { (wl, wp) -> (1 - ruledL * wl - ruledP * wp).coerceIn(0.0, 1.0) }
}

object MimicFinder {
    private val dropdown = DropdownSetting("Mimic Prediction", desc = "The chance each room and split holds the Mimic.")
    private val enabled = BooleanSetting("Mimic Chances", true, desc = "Colours a room likely to hold the Mimic and adds its chance to split labels.").withDependency { dropdown.value }
    val packWanted: Boolean get() = enabled.value
    private val threshold = NumberSetting("Mimic Chance", 50, 1..100, 1, unit = "%", desc = "A room this likely to hold the Mimic gets the Mimic Room colour.").withDependency { dropdown.value && enabled.value }
    private val message = BooleanSetting("Mimic Message", true, desc = "Says the Mimic's room in party chat once it's certain.").withDependency { dropdown.value && enabled.value }
    val steerNames = BooleanSetting("Mimic Steers Names", false, desc = "Exact Last Rooms guesses names with chests the Mimic could still be in.").withDependency { dropdown.value && enabled.value }

    private const val PLAIN: Byte = 1; private const val TRAPPED: Byte = 2; private const val MOB: Byte = 4; private const val SENT: Byte = 5
    private const val RANGE = 80.0; private const val NEAR = 10.0; private const val TURN_TICKS = 30
    private val OWN_TRAPPED = setOf("Buttons", "Dueces", "Slime", "Redstone Key")

    private val seen = ConcurrentHashMap<BlockPos, Byte>()
    @Volatile private var found: BlockPos? = null; @Volatile private var mimicRoom: DungeonRoom? = null
    @Volatile private var run = 0; private var mortTick = -1L; @Volatile private var sent = false
    private var certainAt = -1L; private var ticks = 0; private var linked: Set<String> = emptySet()

    private class Sites(val data: Any?, val rotation: Any?, val clay: BlockPos?, val tiles: Int, val list: List<SecretWaypoints.ChestSite>)
    private val roomSites = IdentityHashMap<DungeonRoom, Sites>(); private var rooms: List<DungeonRoom> = emptyList()
    private var sites: Map<DungeonRoom, List<SecretWaypoints.ChestSite>?> = emptyMap(); private var roomsPrint = 0L; private var pending = false
    private val misses = HashMap<BlockPos, Int>(); private var looks = 0; private var lastRoom: DungeonRoom? = null
    private val mimicName = NameMemo { name -> name.string.let { it.contains("Mimic") && !it.contains(" 0❤") } }
    private var roomOdds: Map<DungeonRoom, Double> = IdentityHashMap(); private var splitOdds: Map<Int, Double> = emptyMap()
    private val blockedAt = HashMap<BlockPos, Long>()
    @Volatile var ruledLocked = 0; private set; @Volatile var ruledPlain = 0; private set
    @Volatile private var totals = doubleArrayOf(0.0, 0.0, 0.0, 0.0)

    fun install() {
        listOf(dropdown, enabled, threshold, message, steerNames).forEach(DungeonMap::registerSetting)
        on<LevelEvent.Load> { reset() }
        on<MessageEvent.Chat> {
            if (MORT_REGEX.matches(message) && mortTick < 0) mortTick = mc().level?.gameTime ?: 0L
            if (message.startsWith("Party > ") && message.contains(": Mimic is in ")) sent = true
        }
        on<TickEvent.End> { EngineerClient.safely("mimic finder") { tick() } }
        on<UseItemOnPostEvent> { EngineerClient.safely("mimic finder click") { clicked(hitResult.blockPos) } }
        EventBus.subscribe(this)
    }

    private fun mc() = EngineerClient.mc
    private fun reset() {
        run++; seen.clear(); found = null; mimicRoom = null; mortTick = -1L; sent = false; certainAt = -1L
        roomOdds = IdentityHashMap(); splitOdds = emptyMap(); linked = emptySet()
        roomSites.clear(); rooms = emptyList(); sites = emptyMap(); roomsPrint = 0L; pending = false
        misses.clear(); lastRoom = null; blockedAt.clear(); ruledLocked = 0; ruledPlain = 0; totals = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
    }

    val active: Boolean get() = enabled.value && DungeonUtils.inClear && (DungeonUtils.floor?.floorNumber ?: 0) >= 6 && !DungeonUtils.mimicKilled
    fun roomColor(room: DungeonRoom): Color? {
        if (!enabled.value || !DungeonUtils.inClear || (DungeonUtils.floor?.floorNumber ?: 0) < 6) return null
        val known = mimicRoom ?: found?.let { tileOf(it)?.let(::roomAt) }?.also { mimicRoom = it }
        if (known != null) return if (room === known) DungeonMap.mimicRoomColor else null
        return if (active && (roomOdds[room] ?: 0.0) * 100 >= threshold.value - 1e-6) DungeonMap.mimicRoomColor else null
    }
    fun splitChance(tile: Int): Double? = if (active) splitOdds[tile] else null

    private fun tick() {
        if (!active || ++ticks % 5 != 0) return
        val level = mc().level ?: return; val player = mc().player ?: return
        if (mortTick < 0) { if (DungeonScan.rooms.any { it.walkedInto && it.type != RoomType.ENTRANCE }) mortTick = level.gameTime else return }
        refreshSites()
        val here = DungeonUtils.currentRoom
        if (here !== lastRoom) { lastRoom = here; if (here != null) sitesOf(here)?.forEach { misses.remove(it.pos) } }
        if (level.gameTime - mortTick >= 10) look(level, player.eyePosition, sites)
        val now = PoseShare.linkedNames.toSet()
        if (now != linked) { if ((now - linked).isNotEmpty()) for ((p, s) in seen) share(p, s); linked = now }
        if (ticks % 10 == 0) work(level, rooms, sites)
    }

    private fun sitesOf(room: DungeonRoom): List<SecretWaypoints.ChestSite>? {
        val c = roomSites[room]
        if (c != null && c.data === room.data && c.rotation == room.rotation && c.clay == room.clayPos && c.tiles == room.tiles.size) return c.list
        return SecretWaypoints.chestSites(room)?.also { roomSites[room] = Sites(room.data, room.rotation, room.clayPos, room.tiles.size, it) }
    }

    private fun refreshSites() {
        val all = DungeonScan.rooms; var h = all.size.toLong()
        for (r in all) {
            h = h * 31 + System.identityHashCode(r); h = h * 31 + r.type.ordinal * 2 + if (r.isViewable) 1 else 0
            h = h * 31 + System.identityHashCode(r.data) + (r.rotation?.ordinal ?: -1) + r.tiles.size * 7 + (r.clayPos?.hashCode() ?: 0)
        }
        if (h == roomsPrint && !pending) return
        roomsPrint = h; rooms = all.filter { it.isViewable && it.type != RoomType.TRAP }
        sites = rooms.associateWith(::sitesOf); pending = sites.values.any { it == null }
    }

    private fun chestKind(level: Level, pos: BlockPos, room: DungeonRoom, site: SecretWaypoints.ChestSite): Byte = level.getBlockState(pos).let { st ->
        when { st.`is`(Blocks.TRAPPED_CHEST) -> if (site.extra && room.name in OWN_TRAPPED) 0 else TRAPPED; st.`is`(Blocks.CHEST) -> PLAIN; else -> 0 }
    }

    private var lookCursor = 0
    private const val MAX_RAYS_PER_TICK = 8

    private fun look(level: ClientLevel, eye: Vec3, sites: Map<DungeonRoom, List<SecretWaypoints.ChestSite>?>) {
        val eyeCell = (floor(eye.x * 2.0).toLong() and 0xFFFFFL) or ((floor(eye.y * 2.0).toLong() and 0xFFFFFL) shl 20) or ((floor(eye.z * 2.0).toLong() and 0xFFFFFL) shl 40)
        val range2 = RANGE * RANGE; val near2 = NEAR * NEAR; looks++
        var total = 0
        for ((_, list) in sites) if (list != null) total += list.size
        if (total > 0) {
            val start = lookCursor % total
            var idx = 0
            var raysUsed = 0
            outer@ for (pass in 0..1) {
                for ((room, list) in sites) {
                    if (list == null) continue
                    for (s in list) {
                        val cur = idx++
                        if (if (pass == 0) cur < start else cur >= start) continue
                        if (seen.containsKey(s.pos)) continue
                        val miss = misses[s.pos] ?: 0; val dx = s.pos.x + 0.5 - eye.x; val dy = s.pos.y + 0.5 - eye.y; val dz = s.pos.z + 0.5 - eye.z
                        val d2 = dx * dx + dy * dy + dz * dz
                        if (miss >= 4 && d2 > near2 && looks % (1 shl (miss - 3).coerceAtMost(4)) != 0) continue
                        if (d2 > range2 || !level.isLoaded(s.pos)) continue
                        val what = chestKind(level, s.pos, room, s); if (what == 0.toByte() || blockedAt[s.pos] == eyeCell) continue
                        raysUsed++
                        if (!visible(level, eye, s.pos)) {
                            blockedAt[s.pos] = eyeCell; misses[s.pos] = miss + 1
                        } else {
                            blockedAt.remove(s.pos); mark(s.pos, what, true)
                        }
                        if (raysUsed >= MAX_RAYS_PER_TICK) {
                            lookCursor = (cur + 1) % total
                            break@outer
                        }
                    }
                }
                idx = 0
            }
            if (raysUsed < MAX_RAYS_PER_TICK) lookCursor = 0
        }
        if (found != null) return
        for (e in level.entitiesForRendering()) {
            if (e !is net.minecraft.world.entity.decoration.ArmorStand && e !is net.minecraft.world.entity.monster.zombie.Zombie) continue
            val edx = e.x - eye.x; val edy = e.y + 0.5 - eye.y; val edz = e.z - eye.z; if (edx * edx + edy * edy + edz * edz > range2) continue
            val name = e.customName ?: continue; if (!mimicName[e, name]) continue
            val point = Vec3(e.x, e.y + 0.5, e.z); if (!ray(level, eye, point, BlockPos.containing(point))) continue
            val site = sites.values.asSequence().filterNotNull().flatten().filter { seen[it.pos] != PLAIN }
                .minByOrNull { Vec3.atCenterOf(it.pos).distanceToSqr(e.position()) }?.takeIf { Vec3.atCenterOf(it.pos).distanceToSqr(e.position()) <= 16.0 } ?: continue
            mark(site.pos, MOB, true); break
        }
    }

    private fun clicked(pos: BlockPos) {
        if (!active || seen.containsKey(pos)) return
        val level = mc().level ?: return
        val (room, site) = sites.entries.firstNotNullOfOrNull { (r, list) -> list?.firstOrNull { it.pos == pos }?.let { r to it } } ?: return
        chestKind(level, pos, room, site).takeIf { it != 0.toByte() }?.let { mark(pos, it, true) }
    }

    private fun mark(pos: BlockPos, what: Byte, mine: Boolean) {
        val p = pos.immutable(); seen[p] = what; if (what != PLAIN && found == null) found = p; if (mine) share(p, what)
    }

    private fun share(pos: BlockPos, what: Byte) = PoseShare.shareReliable(
        ByteBuffer.allocate(15).put(TermDoneWarning.KIND.toByte()).put(TermDoneWarning.MIMIC.toByte()).put(what).putInt(pos.x).putInt(pos.y).putInt(pos.z).array()
    )

    fun heard(b: ByteBuffer) {
        if (b.remaining() != 13) return
        val what = b.get(); val pos = BlockPos(b.int, b.int, b.int)
        if (what == SENT) { sent = true; return }
        if ((what != PLAIN && what != TRAPPED && what != MOB) || tileOf(pos) == null) return
        val r = run; mc().execute { if (run == r && active && !seen.containsKey(pos)) mark(pos, what, false) }
    }

    private fun visible(level: Level, eye: Vec3, target: BlockPos): Boolean {
        val x = target.x.toDouble(); val y = target.y.toDouble(); val z = target.z.toDouble()
        return ray(level, eye, Vec3(x + .5, y + .5, z + .5), target) || ray(level, eye, Vec3(x + .15, y + .8, z + .15), target) ||
            ray(level, eye, Vec3(x + .85, y + .8, z + .85), target) || ray(level, eye, Vec3(x + .15, y + .8, z + .85), target) || ray(level, eye, Vec3(x + .85, y + .8, z + .15), target)
    }

    private fun ray(level: Level, from: Vec3, to: Vec3, target: BlockPos): Boolean {
        val d = to.subtract(from); var x = floor(from.x).toInt(); var y = floor(from.y).toInt(); var z = floor(from.z).toInt()
        val sx = sign(d.x).toInt(); val sy = sign(d.y).toInt(); val sz = sign(d.z).toInt()
        fun first(o: Double, v: Double, s: Int) = if (s == 0) Double.MAX_VALUE else ((if (s > 0) floor(o) + 1 else floor(o)) - o) / v
        var tx = first(from.x, d.x, sx); var ty = first(from.y, d.y, sy); var tz = first(from.z, d.z, sz)
        val dx = if (sx == 0) Double.MAX_VALUE else abs(1 / d.x); val dy = if (sy == 0) Double.MAX_VALUE else abs(1 / d.y); val dz = if (sz == 0) Double.MAX_VALUE else abs(1 / d.z)
        val pos = BlockPos.MutableBlockPos()
        repeat(400) {
            pos.set(x, y, z); if (pos == target) return true
            val st = level.getBlockState(pos); if (st.fluidState.`is`(FluidTags.LAVA)) return false
            if (!st.isAir && !st.`is`(Blocks.BARRIER)) {
                val shape = st.getVisualShape(level, pos, CollisionContext.empty())
                if (shape === Shapes.block() || (!shape.isEmpty && shape.clip(from, to, pos) != null)) return false
            }
            if (tx >= 1 && ty >= 1 && tz >= 1) return false
            when { tx <= ty && tx <= tz -> { x += sx; tx += dx }; ty <= tz -> { y += sy; ty += dy }; else -> { z += sz; tz += dz } }
        }
        return false
    }

    private fun tileOf(pos: BlockPos): Int? {
        val tx = Math.floorDiv(pos.x + 200, 32); val tz = Math.floorDiv(pos.z + 200, 32)
        return if (tx in 0..5 && tz in 0..5) tz * 6 + tx else null
    }
    private fun roomAt(tile: Int): DungeonRoom? = DungeonScan.rooms.firstOrNull { r -> r.tiles.any { it.z * 6 + it.x == tile } }

    private fun work(level: Level, rooms: List<DungeonRoom>, sites: Map<DungeonRoom, List<SecretWaypoints.ChestSite>?>) {
        val f = found
        if (f != null) {
            val room = tileOf(f)?.let(::roomAt); if (room != null) mimicRoom = room
            roomOdds = IdentityHashMap<DungeonRoom, Double>().also { m -> room?.let { m[it] = 1.0 } }; splitOdds = emptyMap()
            room?.name?.let { announce(level, it) }; return
        }
        val avg = PoolSites.get() ?: return; val parts = ArrayList<MimicOdds.Part>()
        var n = 0.0; var m = 0.0; var rl = 0; var rp = 0; var unplaced = false
        for (room in rooms) {
            val list = sites[room]
            if (list != null) {
                var ol = 0; var op = 0
                for (s in list) { if (s.locked) n++ else m++; if (seen[s.pos] == PLAIN) { if (s.locked) rl++ else rp++ } else if (s.locked) ol++ else op++ }
                parts += MimicOdds.Part(room, ol.toDouble(), op.toDouble())
            } else {
                unplaced = true; val pool = poolOf(room) ?: continue
                n += avg.locked[pool]; m += avg.plain[pool]; parts += MimicOdds.Part(room, avg.locked[pool], avg.plain[pool])
            }
        }
        var unknown = false; val p = MapPrediction.current()
        if (p != null) for (s in p.splits) {
            if (roomAt(s.tile)?.isViewable == true) continue
            val l = (0 until Cls.COUNT).sumOf { s.expect[it] * avg.byCls(it, true) }; val pl = (0 until Cls.COUNT).sumOf { s.expect[it] * avg.byCls(it, false) }
            if (l + pl > 0.0) { unknown = true; n += l; m += pl; parts += MimicOdds.Part(s.tile, l, pl) }
        } else {
            val known = DungeonScan.rooms.filter { it.isViewable }.flatMap { r -> r.tiles.map { it.z * 6 + it.x } }.toSet()
            val left = (FloorRules.of(DungeonUtils.floor?.floorNumber ?: 0)?.let { it.w * it.h } ?: 36) - known.size
            if (left > 0) { unknown = true; n += left * avg.perTileLocked; m += left * avg.perTilePlain; parts += MimicOdds.Part(-1, left * avg.perTileLocked, left * avg.perTilePlain) }
        }
        val odds = MimicOdds.odds(parts, n, m)
        roomOdds = IdentityHashMap<DungeonRoom, Double>().also { r -> for ((k, v) in odds) if (k is DungeonRoom) r[k] = v }
        splitOdds = odds.filterKeys { it is Int && it >= 0 }.mapKeys { it.key as Int }
        ruledLocked = rl; ruledPlain = rp; totals = doubleArrayOf(n, m, rl.toDouble(), rp.toDouble())
        if (!unknown && !unplaced) {
            val only = odds.filterValues { it > 0.0 }.keys.singleOrNull() as? DungeonRoom
            if (only != null) mimicRoom = only; only?.name?.let { announce(level, it) }
        }
    }

    private fun announce(level: Level, room: String) {
        if (sent) return
        if (certainAt < 0) certainAt = level.gameTime
        val me = mc().user.name.lowercase(); val rank = (PoseShare.linkedNames + me).distinct().sorted().indexOf(me)
        if (level.gameTime - certainAt < rank * TURN_TICKS || !message.value) return
        sent = true; PartyChat.say("Mimic is in $room"); share(found ?: BlockPos.ZERO, SENT)
    }

    private fun poolOf(room: DungeonRoom): Int? = when (room.type) {
        RoomType.NORMAL, RoomType.RARE -> MapView.shapeOf(room.tiles.map { it.z * 6 + it.x }.distinct().toIntArray(), 6)?.let {
            if (it != Shape.ONE) it.ordinal else if (room.type == RoomType.RARE && room.data != null) MapStats.POOL_RARE else MapStats.POOL_1X1
        }
        RoomType.PUZZLE -> MapStats.POOL_PUZZLE; RoomType.CHAMPION -> MapStats.POOL_YELLOW; RoomType.BLOOD -> MapStats.POOL_BLOOD
        RoomType.FAIRY -> MapStats.POOL_FAIRY; RoomType.ENTRANCE -> MapStats.POOL_ENTRANCE; else -> null
    }

    fun nameFactors(): Map<String, Double>? {
        if (!steerNames.value || !active || found != null) return null
        val avg = PoolSites.get() ?: return null; val (n, m, rl, rp) = totals
        if (rl + rp <= 0.0) return null
        val base = MimicOdds.notFound(n, m, rl, rp); if (base <= 0.0) return null
        return avg.byName.mapValues { (_, s) -> MimicOdds.notFound(n + s.first, m + s.second, rl, rp) / base }
    }
    private operator fun DoubleArray.component4() = this[3]
    fun clearOf(name: String): String? = SecretWaypoints.pack?.designsByName(name)?.firstOrNull()?.clear

    class PoolSites(val locked: DoubleArray, val plain: DoubleArray, val byName: Map<String, Pair<Int, Int>>) {
        private val bigLocked: Double; private val bigPlain: Double; val perTileLocked: Double; val perTilePlain: Double
        init {
            val big = MapStats.NAMES.filter { it.pool < MapStats.POOL_1X1 }; val w = big.sumOf { it.seen.toDouble() }.coerceAtLeast(1.0)
            bigLocked = big.sumOf { it.seen * locked[it.pool] } / w; bigPlain = big.sumOf { it.seen * plain[it.pool] } / w
            val maps = MapStats.NAMES.filter { it.pool == MapStats.POOL_ENTRANCE }.sumOf { it.seen }.coerceAtLeast(1)
            perTileLocked = MapStats.NAMES.sumOf { it.seen.toDouble() * (byName[it.name]?.first ?: 0) } / maps / 36
            perTilePlain = MapStats.NAMES.sumOf { it.seen.toDouble() * (byName[it.name]?.second ?: 0) } / maps / 36
        }
        fun byCls(c: Int, lockedSites: Boolean): Double = (if (lockedSites) locked else plain).let { a ->
            when (c) {
                Cls.NORMAL -> a[MapStats.POOL_1X1]; Cls.BIG -> if (lockedSites) bigLocked else bigPlain; Cls.PUZZLE -> a[MapStats.POOL_PUZZLE]
                Cls.YELLOW -> a[MapStats.POOL_YELLOW]; Cls.RARE -> a[MapStats.POOL_RARE]; Cls.BLOOD -> a[MapStats.POOL_BLOOD]; Cls.FAIRY -> a[MapStats.POOL_FAIRY]; else -> 0.0
            }
        }
        companion object {
            @Volatile private var made: PoolSites? = null
            fun get(): PoolSites? {
                made?.let { return it }
                val pack = SecretWaypoints.pack ?: return null; val secrets = SecretPack.bundled; val byName = HashMap<String, Pair<Int, Int>>()
                for (n in MapStats.NAMES) {
                    if (n.pool == MapStats.POOL_TRAP) continue
                    val d = pack.designsByName(n.name).firstOrNull()?.let { secrets.design(it.id) } ?: continue
                    val puzzle = n.pool == MapStats.POOL_PUZZLE
                    val chests = d.sites.filter { (it.type == SecretType.CHEST || it.type == SecretType.LOCKED_CHEST) && !(puzzle && it.id.startsWith('x')) }
                    byName[n.name] = chests.count { it.type == SecretType.LOCKED_CHEST } to chests.count { it.type == SecretType.CHEST }
                }
                val locked = DoubleArray(MapStats.POOLS); val plain = DoubleArray(MapStats.POOLS)
                for (p in 0 until MapStats.POOLS) {
                    val names = MapStats.NAMES.filter { it.pool == p }; val w = names.sumOf { it.seen.toDouble() }; if (w <= 0) continue
                    locked[p] = names.sumOf { it.seen * (byName[it.name]?.first ?: 0).toDouble() } / w
                    plain[p] = names.sumOf { it.seen * (byName[it.name]?.second ?: 0).toDouble() } / w
                }
                return PoolSites(locked, plain, byName).also { made = it }
            }
        }
    }
}
