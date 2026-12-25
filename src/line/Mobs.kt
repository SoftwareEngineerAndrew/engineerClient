package adm.line

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.ints.IntList
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.*
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.MobCategory
import net.minecraft.world.entity.Pose as McPose
import net.minecraft.world.entity.PositionPath
import net.minecraft.world.phys.Vec3
import java.util.Optional
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot

// Dungeon mobs, minibosses, bosses, and NPCs (every living mob plus non-v4 player NPCs such as Shadow Assassins,
// Dreadlords, Adventurers, Watcher Undeads). Floating health-bar armor stands are folded onto their parent mob
// (mob.tag / mob.taghp) and Withermancer +1/+2 orbiting skull props are absorbed onto their parent Withermancer.
// Encodes 100% bit-exact lossless trajectories & state via:
//   1. mob.spawn / mob.pspawn (1/32 coords, 1/8000 vel, same-tick deltas, 1-entity burst bundling of Data/Motion/Gear/Attr)
//   2. mob.mv (1/32 step/move/turn/noop with delta angles + folded trailing Head) + mob.head0/headsame/headb/headd
//   3. mob.msame / mob.mprev / mob.mvel / mob.vdg / mob.vdxz / mob.vy / mob.vd18 (1/8000 velocity-space physics & deltas)
//   4. mob.sync0 / mob.syncr (predicted bit-exact ordered-int/long SyncRes)
//   5. Canonical AttrDefs + Lehmer permutation (mob.attrp) and batched per-run GearDefs (mob.gearsd).
object Mobs {
    var stats: HashMap<String, Int>? = null

    private const val GRAV_Y = -0.0783739241897089
    private val GRAV_Y_BITS = java.lang.Double.doubleToRawLongBits(GRAV_Y)
    private const val DRAG_98 = 0.9800000190734863
    private const val MAX_Q = 32766.0
    private val MOB_DRAGS = doubleArrayOf(0.546, 0.91, DRAG_98, 0.0)

    private class Mob(
        val entityId: Int,
        val slot: Int,
        val type: EntityType<*>,
        var x: Double,
        var y: Double,
        var z: Double,
        var yaw: Float = 0f,
        var pitch: Float = 0f,
        var yawB: Int = 0,
        var pitchB: Int = 0,
        var headB: Int = 0,
        var vx: Double = 0.0,
        var vy: Double = 0.0,
        var vz: Double = 0.0,
        var svx: Int = 0,
        var svy: Int = 0,
        var svz: Int = 0,
        var has18: Boolean = true,
        var hasMotion: Boolean = false,
        var lastDx: Double = 0.0,
        var lastDy: Double = 0.0,
        var lastDz: Double = 0.0,
        var standId: Int = -1,
        var prop1: Int = -1,
        var prop2: Int = -1,
        var tagName: String? = null,
        var tagHp: String? = null,
        var lastData: Datas? = null,
        var hasRiders: Boolean = false,
    )

    private class Stand(
        val entityId: Int,
        var x: Double,
        var y: Double,
        var z: Double,
        var tagName: String? = null,
        var tagHp: String? = null,
    )

    private class PendingSpawn(
        val entityId: Int,
        val tick: Int,
        val slot: Int,
        val uuid: UUID?, // non-null for player NPC (mob.pspawn)
        val kind: Int,   // < 0 for player NPC
        val x32: Int,
        val y32: Int,
        val z32: Int,
        val rotMode: Int,
        val yaw: Int,
        val pitch: Int,
        val head: Int,
        val hasSpawnVel: Boolean,
        val svx: Int,
        val svy: Int,
        val svz: Int,
        val spawnData: Int,
    ) {
        var dataDef: Int = -1
        var trailMotion: Int = 0 // 0=none, 1=still, 2=grav, 3=v18
        var tvx: Int = 0
        var tvy: Int = 0
        var tvz: Int = 0
        var gearSlots: IntArrayList? = null
        var gearItems: ArrayList<Item?>? = null
        var attrDef: Int = -1
        var attrPerm: Long = 0L
    }

    private class PendingMove(
        val entityId: Int,
        val tick: Int,
        val slot: Int,
        val kind: Int,
        val ground: Int,
        val dx: Int,
        val dy: Int,
        val dz: Int,
        val dyaw: Int,
        val dpitch: Int,
    ) {
        var headMode: Int = 0
        var dhead: Int = 0
    }

    private class PendingGear(
        val entityId: Int,
        val tick: Int,
        val slot: Int,
    ) {
        val slots = IntArrayList(5)
        val items = ArrayList<Item?>(5)
    }

    private class PendingRefresh(
        val entityId: Int,
        val tick: Int,
        val slot: Int,
    ) {
        var attrDef: Int = -1
        var attrPerm: Long = 0L
        var gearSlots: IntArrayList? = null
        var gearItems: ArrayList<Item?>? = null
        var headMode: Int = 0
        var dhead: Int = 0
    }

    private val active = Int2ObjectOpenHashMap<Mob>()
    private val freeSlots = IntArrayList()
    private var nextSlot = 0

    // At most ONE pending buffer is active at any moment; flushed on any unrelated write / tick end / log end.
    private var pendingSpawn: PendingSpawn? = null
    private var pendingMove: PendingMove? = null
    private var pendingGear: PendingGear? = null
    private var pendingRefresh: PendingRefresh? = null
    private var flushing = false

    // Shared lockstep state with Mobs.Reader.
    private val seenUuids = HashMap<UUID, Int>()
    private var hasPrevSpawn = false
    private var prevSpawnTick = 0
    private var prevSpawnX32 = 0
    private var prevSpawnY32 = 0
    private var prevSpawnZ32 = 0

    private var hasLastMot = false
    private var lastMotVx = 0.0
    private var lastMotVy = 0.0
    private var lastMotVz = 0.0
    private var lastMotSvx = 0
    private var lastMotSvy = 0
    private var lastMotSvz = 0
    private var lastMotHas18 = false

    private var lastSyncDy = 0.0

    // Reusable scratch arrays (zero allocation on hot paths).
    private val tmpD = DoubleArray(3)
    private val tmpI = IntArray(3)

    // Candidate nametag armor stands (dropped or promoted to Withermancer prop if they receive gear).
    private val stands = Int2ObjectOpenHashMap<Stand>()
    // Bound nametag standEntityId -> mobEntityId (-1 when absent).
    private val boundStand = Int2IntOpenHashMap().apply { defaultReturnValue(-1) }
    // Withermancer orbiting skull prop stands (+1/+2) absorbed onto their parent mob.
    private val propStands = IntOpenHashSet()
    // Stands whose parent mob already despawned, so their trailing Gone/updates are still absorbed.
    private val orphanStands = IntOpenHashSet()
    // HP stands whose custom_name arrived before their parent mob entered view.
    private val pendingStands = Int2ObjectOpenHashMap<Stand>()

    fun reset() {
        active.clear()
        freeSlots.clear()
        nextSlot = 0
        pendingSpawn = null
        pendingMove = null
        pendingGear = null
        pendingRefresh = null
        flushing = false
        seenUuids.clear()
        hasPrevSpawn = false
        prevSpawnTick = 0
        prevSpawnX32 = 0
        prevSpawnY32 = 0
        prevSpawnZ32 = 0
        hasLastMot = false
        lastMotVx = 0.0; lastMotVy = 0.0; lastMotVz = 0.0
        lastMotSvx = 0; lastMotSvy = 0; lastMotSvz = 0
        lastMotHas18 = false
        lastSyncDy = 0.0
        stands.clear()
        boundStand.clear()
        propStands.clear()
        orphanStands.clear()
        pendingStands.clear()
    }

    fun flush() {
        if (flushing) return
        val ps = pendingSpawn
        if (ps != null) {
            pendingSpawn = null
            flushing = true
            try {
                emitPendingSpawn(ps)
            } finally {
                flushing = false
            }
            return
        }
        val pm = pendingMove
        if (pm != null) {
            pendingMove = null
            flushing = true
            try {
                writeAt(pm.tick, MobMv(MobMoveData(pm.slot, pm.kind, pm.ground, pm.dx, pm.dy, pm.dz, pm.dyaw, pm.dpitch, pm.headMode, pm.dhead)))
            } finally {
                flushing = false
            }
            return
        }
        val pg = pendingGear
        if (pg != null) {
            pendingGear = null
            flushing = true
            try {
                val gl = GearList(pg.slots.toIntArray(), pg.items.toTypedArray())
                val def = GearDefs.ensure(gl) { writeAt(pg.tick, it) }
                if (def != null) {
                    writeAt(pg.tick, MobGearsd(pg.slot, def))
                } else {
                    for (i in gl.slots.indices) {
                        writeAt(pg.tick, MobGear(pg.slot, GearList(intArrayOf(gl.slots[i]), arrayOf(gl.items[i]))))
                    }
                }
            } finally {
                flushing = false
            }
            return
        }
        val pr = pendingRefresh
        if (pr != null) {
            pendingRefresh = null
            flushing = true
            try {
                if (pr.attrDef == -1 && pr.gearSlots == null && pr.headMode == 0) {
                    writeAt(pr.tick, MobDatar(pr.slot))
                } else {
                    var gearDef = -1
                    var overflowGear: GearList? = null
                    val gs = pr.gearSlots
                    if (gs != null && !gs.isEmpty) {
                        val gl = GearList(gs.toIntArray(), pr.gearItems!!.toTypedArray())
                        val def = GearDefs.ensure(gl) { writeAt(pr.tick, it) }
                        if (def != null) gearDef = def else overflowGear = gl
                    }
                    writeAt(pr.tick, MobRefresh(MobRefreshData(pr.slot, pr.attrDef, pr.attrPerm, gearDef, pr.headMode, pr.dhead)))
                    if (overflowGear != null) {
                        for (i in overflowGear.slots.indices) {
                            writeAt(pr.tick, MobGear(pr.slot, GearList(intArrayOf(overflowGear.slots[i]), arrayOf(overflowGear.items[i]))))
                        }
                    }
                }
            } finally {
                flushing = false
            }
        }
    }

    private fun emitPendingSpawn(ps: PendingSpawn) {
        var gearDef = -1
        var overflowGear: GearList? = null
        val gs = ps.gearSlots
        if (gs != null && !gs.isEmpty) {
            val gl = GearList(gs.toIntArray(), ps.gearItems!!.toTypedArray())
            val def = GearDefs.ensure(gl) { writeAt(ps.tick, it) }
            if (def != null) gearDef = def else overflowGear = gl
        }

        val dx = ps.x32.toLong() - prevSpawnX32.toLong()
        val dy = ps.y32.toLong() - prevSpawnY32.toLong()
        val dz = ps.z32.toLong() - prevSpawnZ32.toLong()
        val canDelta = hasPrevSpawn &&
            dx in Int.MIN_VALUE..Int.MAX_VALUE && dy in Int.MIN_VALUE..Int.MAX_VALUE && dz in Int.MIN_VALUE..Int.MAX_VALUE
        val deltaSameTick = canDelta && (prevSpawnTick == ps.tick ||
            zzSize(dx.toInt()) + zzSize(dy.toInt()) + zzSize(dz.toInt()) < zzSize(ps.x32) + zzSize(ps.y32) + zzSize(ps.z32))
        val wx = if (deltaSameTick) dx.toInt() else ps.x32
        val wy = if (deltaSameTick) dy.toInt() else ps.y32
        val wz = if (deltaSameTick) dz.toInt() else ps.z32

        hasPrevSpawn = true
        prevSpawnTick = ps.tick
        prevSpawnX32 = ps.x32
        prevSpawnY32 = ps.y32
        prevSpawnZ32 = ps.z32

        val data = MobSpawnData(
            ps.slot, ps.kind, deltaSameTick, wx, wy, wz,
            ps.rotMode, ps.yaw, ps.pitch, ps.head,
            ps.hasSpawnVel, ps.svx, ps.svy, ps.svz, ps.spawnData,
            ps.dataDef, ps.trailMotion, ps.tvx, ps.tvy, ps.tvz,
            gearDef, ps.attrDef, ps.attrPerm,
        )
        val line: Line = if (ps.uuid != null) {
            val idx = seenUuids[ps.uuid]
            if (idx != null) MobPspawnr(idx, data)
            else { seenUuids[ps.uuid] = seenUuids.size; MobPspawn(ps.uuid, data) }
        } else MobSpawn(data)
        writeAt(ps.tick, line)

        if (overflowGear != null) {
            for (i in overflowGear.slots.indices) {
                writeAt(ps.tick, MobGear(ps.slot, GearList(intArrayOf(overflowGear.slots[i]), arrayOf(overflowGear.items[i]))))
            }
        }
    }

    fun away() {
        flush()
        if (active.isNotEmpty()) {
            val out = IntArray(active.size)
            var i = 0
            val it = active.values.iterator()
            while (it.hasNext()) out[i++] = it.next().slot
            write(MobOut(out))
        }
        reset()
    }

    fun hasMob(id: Int) = Rooms.on && active.containsKey(id)
    fun slotOf(id: Int): Int = if (!Rooms.on) -1 else active.get(id)?.slot ?: -1
    fun isAbsorbedStand(id: Int) = Rooms.on && (boundStand.containsKey(id) || propStands.contains(id) || orphanStands.contains(id))

    fun isMobType(type: EntityType<*>, uuid: UUID): Boolean =
        if (type === EntityTypes.PLAYER) uuid.version() != 4
        else type.category !== MobCategory.MISC || type === EntityTypes.IRON_GOLEM || type === EntityTypes.SNOW_GOLEM || type === EntityTypes.VILLAGER

    fun spawn(p: ClientboundAddEntityPacket): Boolean {
        if (!Rooms.on) return false
        val type = p.getType()
        val id = p.getId()
        if (type === EntityTypes.ARMOR_STAND) {
            if (!boundStand.containsKey(id) && !propStands.contains(id) && !orphanStands.contains(id)) {
                stands.put(id, Stand(id, p.getX(), p.getY(), p.getZ()))
            }
            return false
        }
        if (!isMobType(type, p.getUUID())) return false
        val yaw = angle(p.getYRot())
        val pitch = angle(p.getXRot())
        val head = angle(p.getYHeadRot())
        if (yaw == NO || pitch == NO || head == NO) return false
        val kind = BuiltInRegistries.ENTITY_TYPE.getId(type)
        if (kind < 0) return false

        flush()
        Projectiles.flush()
        Stands.flush()

        val x = p.getX(); val y = p.getY(); val z = p.getZ()
        val yawB = yaw and 255; val pitchB = pitch and 255; val headB = head and 255
        val yawF = unpack(yaw); val pitchF = unpack(pitch)
        val m = p.getMovement()
        val isZeroV = sameBits(m.x, 0.0) && sameBits(m.y, 0.0) && sameBits(m.z, 0.0)
        val hasV = !isZeroV
        val v18Ok = isZeroV || to18(m.x, m.y, m.z, tmpI, tmpD)
        val svx = if (isZeroV) 0 else if (v18Ok) tmpI[0] else 0
        val svy = if (isZeroV) 0 else if (v18Ok) tmpI[1] else 0
        val svz = if (isZeroV) 0 else if (v18Ok) tmpI[2] else 0
        val data = p.getData()

        val existing = active.get(id)
        val mob = if (existing != null) {
            existing.x = x; existing.y = y; existing.z = z
            existing.yaw = yawF; existing.pitch = pitchF
            existing.yawB = yawB; existing.pitchB = pitchB; existing.headB = headB
            existing.vx = m.x; existing.vy = m.y; existing.vz = m.z
            existing.svx = svx; existing.svy = svy; existing.svz = svz
            existing.has18 = v18Ok; existing.hasMotion = hasV
            existing.lastDx = 0.0; existing.lastDy = 0.0; existing.lastDz = 0.0
            existing
        } else {
            val slot = if (freeSlots.isEmpty) nextSlot++ else freeSlots.removeInt(freeSlots.size - 1)
            Mob(
                id, slot, type, x, y, z,
                yaw = yawF, pitch = pitchF, yawB = yawB, pitchB = pitchB, headB = headB,
                vx = m.x, vy = m.y, vz = m.z, svx = svx, svy = svy, svz = svz,
                has18 = v18Ok, hasMotion = hasV,
            ).also { active.put(id, it) }
        }

        val x32L = Math.round(x * 32.0)
        val y32L = Math.round(y * 32.0)
        val z32L = Math.round(z * 32.0)
        val pos32Ok = x32L in Int.MIN_VALUE..Int.MAX_VALUE &&
            y32L in Int.MIN_VALUE..Int.MAX_VALUE &&
            z32L in Int.MIN_VALUE..Int.MAX_VALUE &&
            sameBits(x32L.toInt() / 32.0, x) &&
            sameBits(y32L.toInt() / 32.0, y) &&
            sameBits(z32L.toInt() / 32.0, z)

        if (pos32Ok && v18Ok) {
            val rotMode = when {
                yawB == 0 && pitchB == 0 && headB == 0 -> 0
                pitchB == 0 && headB == yawB -> 1
                headB == yawB -> 2
                else -> 3
            }
            val isPlayer = type === EntityTypes.PLAYER
            pendingSpawn = PendingSpawn(
                id, Encoder.tick, mob.slot,
                if (isPlayer) p.getUUID() else null,
                if (isPlayer) -1 else kind,
                x32L.toInt(), y32L.toInt(), z32L.toInt(),
                rotMode,
                if (rotMode == 0) 0 else yawB,
                if (rotMode >= 2) pitchB else 0,
                if (rotMode == 0) 0 else if (rotMode == 3) headB else yawB,
                hasV, svx, svy, svz, data,
            )
        } else {
            val still = !hasV && data == 0
            if (type === EntityTypes.PLAYER) {
                if (still) write(MobPnew(mob.slot, p.getUUID(), x, y, z, yawB, pitchB, headB))
                else write(MobPnewv(mob.slot, p.getUUID(), x, y, z, yawB, pitchB, headB, doubleArrayOf(m.x, m.y, m.z), data))
            } else {
                if (still) write(MobNew(mob.slot, kind, x, y, z, yawB, pitchB, headB))
                else write(MobNewv(mob.slot, kind, x, y, z, yawB, pitchB, headB, doubleArrayOf(m.x, m.y, m.z), data))
            }
        }

        if (existing == null && !pendingStands.isEmpty()) {
            tryAttachPending(mob)
        }
        return true
    }

    fun move(p: ClientboundMoveEntityPacket): Boolean {
        if (!Rooms.on) return false
        val id = Peek.id(p)
        if (isAbsorbedStand(id)) {
            note(if (propStands.contains(id)) "mobs: prop absorbed" else "mobs: stand absorbed")
            return true
        }
        val cand = stands.get(id)
        if (cand != null) {
            val d = p.getPositionDelta()
            if (d is VecDelta.Linear) {
                cand.x += d.xa() / 4096.0
                cand.y += d.ya() / 4096.0
                cand.z += d.za() / 4096.0
            }
            return false
        }
        val mob = active.get(id) ?: return false
        val d = p.getPositionDelta() as? VecDelta.Linear ?: return false
        val hasRot = p.hasRotation()
        var yaw = 0; var pitch = 0
        if (hasRot) {
            yaw = angle(p.getYRot())
            pitch = angle(p.getXRot())
            if (yaw == NO || pitch == NO) return false
        }

        flush()
        Projectiles.flush()
        Stands.flush()

        val g = if (p.isOnGround()) 1 else 0
        val dx = d.xa().toInt(); val dy = d.ya().toInt(); val dz = d.za().toInt()
        val fdx = dx / 4096.0; val fdy = dy / 4096.0; val fdz = dz / 4096.0
        mob.x += fdx; mob.y += fdy; mob.z += fdz
        mob.lastDx = fdx; mob.lastDy = fdy; mob.lastDz = fdz

        val exact32 = (dx and 127) == 0 && (dy and 127) == 0 && (dz and 127) == 0 &&
            (dx shr 7) in -128..127 && (dy shr 7) in -128..127 && (dz shr 7) in -128..127

        if (!hasRot) {
            if (dx == 0 && dy == 0 && dz == 0) {
                pendingMove = PendingMove(id, Encoder.tick, mob.slot, 3, g, 0, 0, 0, 0, 0)
            } else if (exact32) {
                pendingMove = PendingMove(id, Encoder.tick, mob.slot, 0, g, dx shr 7, dy shr 7, dz shr 7, 0, 0)
            } else {
                write(MobStep(mob.slot, g, dx, dy, dz))
            }
            return true
        }

        val yawB = yaw and 255; val pitchB = pitch and 255
        val dyaw = (yawB - mob.yawB) and 255
        val dpitch = (pitchB - mob.pitchB) and 255
        mob.yawB = yawB; mob.pitchB = pitchB
        mob.yaw = unpack(yaw); mob.pitch = unpack(pitch)

        if (dx == 0 && dy == 0 && dz == 0) {
            pendingMove = PendingMove(id, Encoder.tick, mob.slot, 2, g, 0, 0, 0, dyaw, dpitch)
        } else if (exact32) {
            pendingMove = PendingMove(id, Encoder.tick, mob.slot, 1, g, dx shr 7, dy shr 7, dz shr 7, dyaw, dpitch)
        } else {
            write(MobMove(mob.slot, g, dx, dy, dz, yawB, pitchB))
        }
        return true
    }

    fun sync(p: ClientboundEntityPositionSyncPacket): Boolean {
        if (!Rooms.on) return false
        val id = p.id()
        if (isAbsorbedStand(id)) {
            note(if (propStands.contains(id)) "mobs: prop absorbed" else "mobs: stand absorbed")
            return true
        }
        val cand = stands.get(id)
        if (cand != null) {
            if (p.hasPosition()) {
                val e = p.position().endPosition()
                cand.x = e.x; cand.y = e.y; cand.z = e.z
            }
            return false
        }
        val mob = active.get(id) ?: return false
        if (p.position() !is PositionPath.Linear || !p.hasPosition() || !p.hasRotation()) return false

        flush()

        val e = p.position().endPosition()
        val ex = e.x; val ey = e.y; val ez = e.z
        val eyaw = p.yRot(); val epitch = p.xRot()
        val g = if (p.onGround()) 1 else 0

        if (sameBits(ex, mob.x) && sameBits(ey, mob.y) && sameBits(ez, mob.z) &&
            eyaw.toRawBits() == mob.yaw.toRawBits() && epitch.toRawBits() == mob.pitch.toRawBits()
        ) {
            mob.lastDx = 0.0; mob.lastDy = 0.0; mob.lastDz = 0.0
            lastSyncDy = 0.0
            write(MobSync0(mob.slot, g))
            return true
        }

        val axO = doubleToOrdered(ex); val ayO = doubleToOrdered(ey); val azO = doubleToOrdered(ez)
        val ayawO = floatToOrdered(eyaw); val apitchO = floatToOrdered(epitch)

        var bestMode = 0
        var bestCost = Int.MAX_VALUE
        var bestDx = 0L; var bestDy = 0L; var bestDz = 0L
        var bestDyaw = 0; var bestDpitch = 0

        for (mode in 0..3) {
            val px: Double; val py: Double; val pz: Double
            val pyaw: Float; val ppitch: Float
            when (mode) {
                0 -> { px = mob.x; py = mob.y; pz = mob.z; pyaw = mob.yaw; ppitch = mob.pitch }
                1 -> { px = mob.x + mob.lastDx; py = mob.y + mob.lastDy; pz = mob.z + mob.lastDz; pyaw = mob.yaw; ppitch = mob.pitch }
                2 -> { px = mob.x + mob.vx; py = mob.y + mob.vy; pz = mob.z + mob.vz; pyaw = mob.yaw; ppitch = mob.pitch }
                else -> { px = mob.x; py = mob.y + lastSyncDy; pz = mob.z; pyaw = 0f; ppitch = 0f }
            }
            val dx = axO - doubleToOrdered(px)
            val dy = ayO - doubleToOrdered(py)
            val dz = azO - doubleToOrdered(pz)
            val dyaw = ayawO - floatToOrdered(pyaw)
            val dpitch = apitchO - floatToOrdered(ppitch)
            val cost = leLongLen(dx) + leLongLen(dy) + leLongLen(dz) + leIntLen(dyaw) + leIntLen(dpitch)
            if (cost < bestCost) {
                bestCost = cost; bestMode = mode
                bestDx = dx; bestDy = dy; bestDz = dz; bestDyaw = dyaw; bestDpitch = dpitch
                if (cost == 0) break
            }
        }

        mob.lastDx = ex - mob.x; mob.lastDy = ey - mob.y; mob.lastDz = ez - mob.z
        lastSyncDy = mob.lastDy
        mob.x = ex; mob.y = ey; mob.z = ez
        mob.yaw = eyaw; mob.pitch = epitch
        val ay = angle(eyaw); if (ay != NO) mob.yawB = ay and 255
        val ap = angle(epitch); if (ap != NO) mob.pitchB = ap and 255

        write(MobSyncr(mob.slot, SyncRes(bestDx, bestDy, bestDz, bestDyaw, bestDpitch, g, bestMode)))
        return true
    }

    fun head(p: ClientboundRotateHeadPacket): Boolean {
        if (!Rooms.on) return false
        val id = Peek.id(p)
        if (isAbsorbedStand(id)) {
            note(if (propStands.contains(id)) "mobs: prop absorbed" else "mobs: stand absorbed")
            return true
        }
        val mob = active.get(id) ?: return false
        val yaw = angle(p.getYHeadRot())
        if (yaw == NO) return false
        val y = yaw and 255

        // Try folding into an immediately-preceding same-mob same-tick MobMv or PendingRefresh!
        val pm = pendingMove
        if (pm != null && pm.entityId == id && pm.tick == Encoder.tick && pm.headMode == 0) {
            when {
                y == mob.yawB -> pm.headMode = 1
                y == mob.headB -> pm.headMode = 2
                y == 0 -> pm.headMode = 3
                else -> { pm.headMode = 4; pm.dhead = (y - mob.headB) and 255 }
            }
            mob.headB = y
            flush()
            return true
        }
        val pr = pendingRefresh
        if (pr != null && pr.entityId == id && pr.tick == Encoder.tick && pr.headMode == 0) {
            when {
                y == mob.yawB -> pr.headMode = 1
                y == mob.headB -> pr.headMode = 2
                y == 0 -> pr.headMode = 3
                else -> { pr.headMode = 4; pr.dhead = (y - mob.headB) and 255 }
            }
            mob.headB = y
            flush()
            return true
        }

        flush()

        when {
            y == 0 -> write(MobHead0(mob.slot))
            y == mob.headB -> write(MobHeadsame(mob.slot))
            y == mob.yawB -> write(MobHeadb(mob.slot))
            else -> write(MobHeadd(mob.slot, (y - mob.headB) and 255))
        }
        mob.headB = y
        return true
    }

    fun motion(p: ClientboundSetEntityMotionPacket): Boolean {
        if (!Rooms.on) return false
        val id = p.id()
        if (isAbsorbedStand(id)) {
            note(if (propStands.contains(id)) "mobs: prop absorbed" else "mobs: stand absorbed")
            return true
        }
        val mob = active.get(id) ?: return false
        val m = p.movement()
        val vx = m.x; val vy = m.y; val vz = m.z
        val isZero = sameBits(vx, 0.0) && sameBits(vy, 0.0) && sameBits(vz, 0.0)
        val isGrav = sameBits(vx, 0.0) && sameBits(vz, 0.0) && java.lang.Double.doubleToRawLongBits(vy) == GRAV_Y_BITS

        // Try absorbing into active pendingSpawn for this same entity.
        val ps = pendingSpawn
        if (ps != null && ps.entityId == id && ps.tick == Encoder.tick &&
            ps.trailMotion == 0 && ps.gearSlots == null && ps.attrDef == -1
        ) {
            if (isZero) {
                ps.trailMotion = 1
                onMobStill(mob)
                return true
            }
            if (isGrav) {
                ps.trailMotion = 2
                onMobGrav(mob)
                return true
            }
            if (to18(vx, vy, vz, tmpI, tmpD)) {
                ps.trailMotion = 3
                ps.tvx = tmpI[0]; ps.tvy = tmpI[1]; ps.tvz = tmpI[2]
                onMobMotion18(mob, tmpI[0], tmpI[1], tmpI[2], vx, vy, vz, updateGlobal = true)
                return true
            }
        }

        flush()

        if (isZero) {
            onMobStill(mob)
            write(MobStill(mob.slot))
            return true
        }
        if (isGrav) {
            onMobGrav(mob)
            write(MobGrav(mob.slot))
            return true
        }
        if (mob.hasMotion && sameBits(vx, mob.vx) && sameBits(vy, mob.vy) && sameBits(vz, mob.vz)) {
            write(MobMsame(mob.slot))
            return true
        }
        if (hasLastMot && sameBits(vx, lastMotVx) && sameBits(vy, lastMotVy) && sameBits(vz, lastMotVz)) {
            mob.vx = lastMotVx; mob.vy = lastMotVy; mob.vz = lastMotVz
            mob.svx = lastMotSvx; mob.svy = lastMotSvy; mob.svz = lastMotSvz
            mob.has18 = lastMotHas18; mob.hasMotion = true
            write(MobMprev(mob.slot))
            return true
        }

        if (to18(vx, vy, vz, tmpI, tmpD)) {
            val asx = tmpI[0]; val asy = tmpI[1]; val asz = tmpI[2]
            // Try exact or ±1 living-entity drag/gravity physics (mob.mvel = 3 B, mob.vd1 = 4 B)
            if (mob.hasMotion && mob.has18) {
                val res = findMobPhys(mob.svx, mob.svy, mob.svz, asx, asy, asz, vx, vy, vz)
                if (res >= 0) {
                    val hdr = res and 255
                    val code = res ushr 8
                    if (code == 0) {
                        onMobMotion18(mob, tmpI[0], tmpI[1], tmpI[2], vx, vy, vz, updateGlobal = true)
                        write(MobMvel(mob.slot, hdr))
                    } else {
                        onMobMotion18(mob, asx, asy, asz, vx, vy, vz, updateGlobal = true)
                        write(MobVd1(mob.slot, hdr, code - 1))
                    }
                    return true
                }
            }
            val pvx = if (mob.has18) mob.svx else 0
            val pvy = if (mob.has18) mob.svy else 0
            val pvz = if (mob.has18) mob.svz else 0
            val dvx = asx - pvx
            val dvz = asz - pvz
            onMobMotion18(mob, asx, asy, asz, vx, vy, vz, updateGlobal = true)
            when {
                asy == -627 -> write(MobVdg(mob.slot, dvx, dvz))
                asy == 0 -> write(MobVdxz(mob.slot, dvx, dvz))
                asx == 0 && asz == 0 -> write(MobVy(mob.slot, asy - predMobVy(pvy)))
                else -> write(MobVd18(mob.slot, dvx, asy - predMobVy(pvy), dvz))
            }
            return true
        }

        mob.vx = vx; mob.vy = vy; mob.vz = vz
        mob.svx = 0; mob.svy = 0; mob.svz = 0
        mob.has18 = false; mob.hasMotion = true
        setLastMot(vx, vy, vz, 0, 0, 0, false)
        write(MobMotion(mob.slot, doubleArrayOf(vx, vy, vz)))
        return true
    }

    fun hurt(p: ClientboundHurtAnimationPacket): Boolean {
        val mob = mobOf(p.id()) ?: return false
        if (p.yaw().toRawBits() != 0) return false
        flush()
        write(MobHurt(mob.slot))
        return true
    }

    fun swing(p: ClientboundSwingAnimationPacket): Boolean {
        val mob = mobOf(p.entityId()) ?: return false
        val hand = HANDS.indexOf(p.hand().name)
        if (hand < 0 || p.animation().toString() != WHACK) return false
        flush()
        write(MobSwing(mob.slot, hand))
        return true
    }

    fun entityEvent(p: ClientboundEntityEventPacket): Boolean {
        val mob = mobOf(Peek.id(p)) ?: return false
        flush()
        write(MobEvent(mob.slot, p.getEventId().toInt() and 255))
        return true
    }

    fun effect(p: ClientboundUpdateMobEffectPacket): Boolean {
        val mob = mobOf(p.getEntityId()) ?: return false
        val effId = BuiltInRegistries.MOB_EFFECT.getId(p.getEffect().value())
        val f = (if (p.isEffectVisible()) 1 else 0) or (if (p.isEffectAmbient()) 2 else 0) or
            (if (p.effectShowsIcon()) 4 else 0) or (if (p.shouldBlend()) 8 else 0)
        if (effId < 0 || p.getEffectAmplifier() < 0) return false
        flush()
        write(MobEffect(mob.slot, effId, p.getEffectAmplifier(), p.getEffectDurationTicks(), f))
        return true
    }

    fun noEffect(p: ClientboundRemoveMobEffectPacket): Boolean {
        val mob = mobOf(p.entityId()) ?: return false
        val effId = BuiltInRegistries.MOB_EFFECT.getId(p.effect().value())
        if (effId < 0) return false
        flush()
        write(MobNoeffect(mob.slot, effId))
        return true
    }

    // Carrier bats (and any mob carrying tracked projectiles such as door/crusher falling blocks).
    fun riders(p: ClientboundSetPassengersPacket): Boolean {
        if (!Rooms.on) return false
        val veh = p.getVehicle()
        if (isAbsorbedStand(veh)) {
            note(if (propStands.contains(veh)) "mobs: prop absorbed" else "mobs: stand absorbed")
            return true
        }
        val mob = mobOf(veh) ?: return false
        val ps = p.getPassengers()
        val slots = IntArray(ps.size)
        var allProj = true
        for (i in ps.indices) {
            val s = Projectiles.slotOf(ps[i])
            if (s < 0) { allProj = false; break }
            slots[i] = s
        }
        if (allProj) {
            flush()
            mob.hasRiders = slots.isNotEmpty()
            write(MobRide(mob.slot, slots))
            return true
        }
        if (!mob.hasRiders && ps.all { EntityRefs.pack(it) < 0 }) return true
        return false
    }

    // Fast path for nametag / Withermancer-prop armor stand Data directly off the MC packet.
    fun standData(p: ClientboundSetEntityDataPacket): Boolean {
        if (!Rooms.on) return false
        val id = p.id()
        if (propStands.contains(id)) {
            note("mobs: prop absorbed")
            return true
        }
        if (orphanStands.contains(id)) {
            note("mobs: stand absorbed")
            return true
        }
        val boundMobId = boundStand.get(id)
        val cand = if (boundMobId == -1) stands.get(id) else null
        if (boundMobId == -1 && cand == null) return false

        var plain: String? = null
        for (item in p.packedItems()) {
            if (item.id() == 2) {
                val v = item.value()
                if (v is Optional<*>) {
                    val c = v.orElse(null)
                    if (c is Component) plain = c.string
                }
                break
            }
        }

        if (boundMobId != -1) {
            if (plain != null) {
                val mob = active.get(boundMobId)
                if (mob != null) updateTag(mob, plain)
            }
            note("mobs: stand absorbed")
            return true
        }

        if (plain == null) return false
        val parsed = parseHpTag(plain) ?: return false
        val mob = findMobForStand(cand!!, parsed.first)
        if (mob != null) {
            bindStand(cand, mob, parsed.first, parsed.second, pending = false)
            return true
        }
        cand.tagName = parsed.first
        cand.tagHp = parsed.second
        pendingStands.put(id, cand)
        return false
    }

    fun standAttributes(id: Int): Boolean {
        if (!isAbsorbedStand(id)) return false
        note(if (propStands.contains(id)) "mobs: prop absorbed" else "mobs: stand absorbed")
        return true
    }

    // Called on armor_stand Gear: detects Withermancer +1/+2 orbiting skull props and absorbs them;
    // any other geared stand (decoration, pet) is removed from HP-stand candidates.
    fun standGear(id: Int): Boolean {
        if (!Rooms.on) return false
        if (propStands.contains(id) || orphanStands.contains(id)) {
            note("mobs: prop absorbed")
            return true
        }
        val s = stands.remove(id)
        pendingStands.remove(id)
        if (s != null) {
            val m1 = active.get(id - 1)
            val m2 = active.get(id - 2)
            val owner = when {
                m1 != null && m1.type === EntityTypes.WITHER_SKELETON && hypot(s.x - m1.x, s.z - m1.z) <= 2.5 -> m1
                m2 != null && m2.type === EntityTypes.WITHER_SKELETON && hypot(s.x - m2.x, s.z - m2.z) <= 2.5 -> m2
                else -> null
            }
            if (owner != null) {
                propStands.add(id)
                if (owner.prop1 == -1) owner.prop1 = id else if (owner.prop2 == -1) owner.prop2 = id
                Stands.absorbedByMobs(id)
                note("mobs: bound props")
                note("mobs: prop absorbed")
                return true
            }
        }
        return false
    }

    private const val SPRINT_MOD = "minecraft:sprinting 0.30000001192092896 ADD_MULTIPLIED_TOTAL"
    private val POSES = McPose.entries

    fun data(e: Data): Boolean {
        val mob = mobOf(e.id) ?: return false
        if (e.values.size == 1) {
            val d = e.values[0]
            when {
                d.index == 0 && d.type == 0 && d.value is Byte -> { flush(); write(MobFlags(mob.slot, d.value.toInt() and 255)); return true }
                d.index == 6 && d.type == 20 && d.value is String -> {
                    val idx = POSES.indexOfFirst { it.name == d.value }
                    if (idx >= 0) { flush(); write(MobPose(mob.slot, idx)); return true }
                }
                d.index == 9 && d.type == 3 && d.value is Float -> { flush(); write(MobHp(mob.slot, d.value)); return true }
            }
        }
        if (e.values.any { it.index !in 0..255 || it.type !in 0..255 }) return false

        // Try absorbing into active pendingSpawn for this same entity (before trailMotion/gear/attr).
        val ps = pendingSpawn
        val canAbsorb = ps != null && ps.entityId == e.id && ps.tick == Encoder.tick &&
            ps.dataDef == -1 && ps.trailMotion == 0 && ps.gearSlots == null && ps.attrDef == -1 && mob.lastData == null

        if (canAbsorb) {
            val prevFlushing = flushing
            flushing = true
            val def: Int?
            val cur: Datas
            try {
                for (d in e.values) {
                    val v = d.value
                    if (v is Item) Items.ensure(v, ::write)
                }
                cur = Datas(IntArray(e.values.size) { e.values[it].index },
                    IntArray(e.values.size) { e.values[it].type }, Array(e.values.size) { e.values[it].value })
                def = DataDefs.ensure(cur, ::write)
            } finally {
                flushing = prevFlushing
            }
            mob.lastData = cur
            if (def != null) {
                ps!!.dataDef = def
                return true
            }
            flush()
            write(MobData(mob.slot, cur))
            return true
        }

        flush()
        for (d in e.values) {
            val v = d.value
            if (v is Item) Items.ensure(v, ::write)
        }
        val cur = Datas(IntArray(e.values.size) { e.values[it].index },
            IntArray(e.values.size) { e.values[it].type }, Array(e.values.size) { e.values[it].value })

        val prev = mob.lastData
        if (prev != null) {
            if (prev.same(cur)) {
                Projectiles.flush()
                Stands.flush()
                pendingRefresh = PendingRefresh(e.id, Encoder.tick, mob.slot)
                return true
            }
            if (prev.idx.contentEquals(cur.idx) && prev.types.contentEquals(cur.types)) {
                var diff = 0
                for (i in cur.vals.indices) if (!sameVal(prev.vals[i], cur.vals[i])) diff++
                if (diff in 1..4) {
                    val pi = IntArray(diff); val pt = IntArray(diff); val pv = arrayOfNulls<Any?>(diff)
                    var k = 0
                    for (i in cur.vals.indices) if (!sameVal(prev.vals[i], cur.vals[i])) {
                        pi[k] = cur.idx[i]; pt[k] = cur.types[i]; pv[k] = cur.vals[i]; k++
                    }
                    mob.lastData = cur
                    write(MobDatap(mob.slot, Datas(pi, pt, pv)))
                    return true
                }
            }
        }

        mob.lastData = cur
        val def = DataDefs.ensure(cur, ::write)
        if (def != null) write(MobDatad(mob.slot, def))
        else write(MobData(mob.slot, cur))
        return true
    }

    fun attributes(e: Attributes): Boolean {
        val mob = mobOf(e.id) ?: return false
        val vs = e.values
        if (vs.size == 1 && vs[0].id == "minecraft:max_health" && vs[0].modifiers.isEmpty()) {
            flush()
            write(MobMaxhp(mob.slot, vs[0].base))
            return true
        }
        if (vs.size == 2) {
            val a = vs[0]; val b = vs[1]
            val spdFirst = a.id == "minecraft:movement_speed" && b.id == "minecraft:max_health"
            val hpFirst = a.id == "minecraft:max_health" && b.id == "minecraft:movement_speed"
            if (spdFirst || hpFirst) {
                val spd = if (spdFirst) a else b
                val hp = if (spdFirst) b else a
                if (hp.modifiers.isEmpty() && (spd.modifiers.isEmpty() || (spd.modifiers.size == 1 && spd.modifiers[0] == SPRINT_MOD))) {
                    flush()
                    val f = (if (spd.modifiers.isNotEmpty()) 1 else 0) or (if (hpFirst) 2 else 0)
                    write(MobSpeed(mob.slot, spd.base, f, hp.base))
                    return true
                }
            }
        }

        val attrs = Attrs(Array(vs.size) { vs[it].id },
            DoubleArray(vs.size) { vs[it].base }, Array(vs.size) { vs[it].modifiers })

        val ps = pendingSpawn
        if (ps != null && ps.entityId == e.id && ps.tick == Encoder.tick && ps.attrDef == -1) {
            val prevFlushing = flushing
            flushing = true
            val res = try {
                AttrDefs.ensureCanonical(attrs, ::write)
            } finally {
                flushing = prevFlushing
            }
            if (res != null) {
                ps.attrDef = res.first
                ps.attrPerm = res.second
                return true
            }
            flush()
            write(MobAttributes(mob.slot, attrs))
            return true
        }

        val pr = pendingRefresh
        if (pr != null && pr.entityId == e.id && pr.tick == Encoder.tick &&
            pr.attrDef == -1 && pr.gearSlots == null && pr.headMode == 0
        ) {
            val prevFlushing = flushing
            flushing = true
            val res = try {
                AttrDefs.ensureCanonical(attrs, ::write)
            } finally {
                flushing = prevFlushing
            }
            if (res != null) {
                pr.attrDef = res.first
                pr.attrPerm = res.second
                return true
            }
            flush()
            write(MobAttributes(mob.slot, attrs))
            return true
        }

        flush()
        val res = AttrDefs.ensureCanonical(attrs, ::write)
        if (res != null) {
            if (res.second == 0L) write(MobAttrd(mob.slot, res.first))
            else write(MobAttrp(mob.slot, res.first, res.second))
        } else {
            write(MobAttributes(mob.slot, attrs))
        }
        return true
    }

    fun gear(e: Gear): Boolean {
        val mob = mobOf(e.id) ?: return false
        val tick = Encoder.tick

        // 1-slot Gear packets can be absorbed into pendingSpawn or batched into pendingGear (GearDefs)!
        if (e.slots.size == 1) {
            val slotOrd = EquipmentSlot.valueOf(e.slots[0]).ordinal
            val item = e.items[0]

            val ps = pendingSpawn
            if (ps != null && ps.entityId == e.id && ps.tick == tick && ps.attrDef == -1) {
                val prevFlushing = flushing
                flushing = true
                try {
                    Items.ensure(item, ::write)
                } finally {
                    flushing = prevFlushing
                }
                val gs = ps.gearSlots ?: IntArrayList(5).also { ps.gearSlots = it; ps.gearItems = ArrayList(5) }
                gs.add(slotOrd)
                ps.gearItems!!.add(item)
                return true
            }

            val pr = pendingRefresh
            if (pr != null && pr.entityId == e.id && pr.tick == tick && pr.headMode == 0) {
                val prevFlushing = flushing
                flushing = true
                try {
                    Items.ensure(item, ::write)
                } finally {
                    flushing = prevFlushing
                }
                val gs = pr.gearSlots ?: IntArrayList(5).also { pr.gearSlots = it; pr.gearItems = ArrayList(5) }
                gs.add(slotOrd)
                pr.gearItems!!.add(item)
                return true
            }

            val pg = pendingGear
            if (pg != null && pg.entityId == e.id && pg.tick == tick) {
                val prevFlushing = flushing
                flushing = true
                try {
                    Items.ensure(item, ::write)
                } finally {
                    flushing = prevFlushing
                }
                pg.slots.add(slotOrd)
                pg.items.add(item)
                return true
            }

            flush()
            Projectiles.flush()
            Stands.flush()
            Items.ensure(item, ::write)
            pendingGear = PendingGear(e.id, tick, mob.slot).also {
                it.slots.add(slotOrd)
                it.items.add(item)
            }
            return true
        }

        flush()
        for (it in e.items) Items.ensure(it, ::write)
        val slots = IntArray(e.slots.size) { EquipmentSlot.valueOf(e.slots[it]).ordinal }
        write(MobGear(mob.slot, GearList(slots, e.items.toTypedArray())))
        return true
    }

    // Removes mobs, bound/orphan HP stands, Withermancer props, projectiles, stands, displays, and misc entities.
    // Returns true when at least one known entity ID was removed (remaining unknown IDs are MC client no-ops).
    fun gone(
        ids: IntList,
        mateRemoved: (Int) -> Boolean,
        projRemoved: (Int) -> Boolean,
        standRemoved: (Int) -> Boolean,
        dispRemoved: (Int) -> Boolean,
        miscRemoved: (Int) -> Boolean,
    ): Boolean {
        if (!Rooms.on) return false
        flush()
        Projectiles.flush()
        Stands.flush()
        var anyHandled = false
        var outSlots: IntArrayList? = null
        for (i in 0 until ids.size) {
            val id = ids.getInt(i)
            if (mateRemoved(id)) { anyHandled = true; continue }
            val boundMobId = boundStand.remove(id)
            if (boundMobId != -1) {
                active.get(boundMobId)?.let { if (it.standId == id) it.standId = -1 }
                stands.remove(id)
                pendingStands.remove(id)
                note("mobs: stand absorbed")
                anyHandled = true
                continue
            }
            if (propStands.remove(id)) {
                stands.remove(id)
                pendingStands.remove(id)
                note("mobs: prop absorbed")
                anyHandled = true
                continue
            }
            if (orphanStands.remove(id)) {
                stands.remove(id)
                pendingStands.remove(id)
                note("mobs: stand absorbed")
                anyHandled = true
                continue
            }
            if (active.containsKey(id)) {
                flush()
                val mob = active.remove(id)!!
                if (mob.standId != -1 && boundStand.remove(mob.standId) != -1) orphanStands.add(mob.standId)
                if (mob.prop1 != -1 && propStands.remove(mob.prop1)) orphanStands.add(mob.prop1)
                if (mob.prop2 != -1 && propStands.remove(mob.prop2)) orphanStands.add(mob.prop2)
                if (outSlots == null) outSlots = IntArrayList(4)
                outSlots.add(mob.slot)
                freeSlots.add(mob.slot)
                anyHandled = true
                continue
            }
            if (projRemoved(id)) { anyHandled = true; continue }
            if (standRemoved(id)) { stands.remove(id); pendingStands.remove(id); anyHandled = true; continue }
            if (dispRemoved(id)) { anyHandled = true; continue }
            if (miscRemoved(id)) { anyHandled = true; continue }
            stands.remove(id)
            pendingStands.remove(id)
        }
        if (outSlots != null) write(MobOut(outSlots.toIntArray()))
        Projectiles.flushOut()
        Stands.flushOut()
        Displays.flushOut()
        MiscEntities.flushOut()
        return anyHandled
    }

    private fun tryAttachPending(mob: Mob) {
        for (d in ID_OFFSETS) {
            val s = pendingStands.get(mob.entityId + d) ?: continue
            val xz = hypot(s.x - mob.x, s.z - mob.z)
            val dy = s.y - mob.y
            if (xz <= 4.0 && dy in -0.5..5.5) {
                pendingStands.remove(s.entityId)
                bindStand(s, mob, s.tagName!!, s.tagHp!!, pending = true)
                return
            }
        }
    }

    private fun findMobForStand(s: Stand, baseName: String): Mob? {
        var best: Mob? = null
        var bestDist = Double.MAX_VALUE
        for (d in ID_OFFSETS) {
            val m = active.get(s.entityId - d) ?: continue
            val xz = hypot(s.x - m.x, s.z - m.z)
            val dy = s.y - m.y
            if (xz <= 4.0 && dy in -0.5..5.5 && xz < bestDist) {
                best = m; bestDist = xz
            }
        }
        if (best != null) return best

        val wantSa = baseName.contains("Shadow Assassin")
        var bestScore = Double.MAX_VALUE
        val it = active.values.iterator()
        while (it.hasNext()) {
            val m = it.next()
            val xz = hypot(s.x - m.x, s.z - m.z)
            if (xz > 2.5) continue
            val dy = s.y - m.y
            if (dy !in -0.5..5.5) continue
            if (wantSa && m.type !== EntityTypes.PLAYER) continue
            var score = xz + abs(dy - expectedDy(m.type))
            if (m.standId != -1) score += 5.0
            if (score < bestScore) { best = m; bestScore = score }
        }
        return best
    }

    private fun bindStand(s: Stand, mob: Mob, name: String, hp: String, pending: Boolean) {
        if (mob.standId != -1 && mob.standId != s.entityId) {
            boundStand.remove(mob.standId)
        }
        mob.standId = s.entityId
        boundStand.put(s.entityId, mob.entityId)
        stands.remove(s.entityId)
        Stands.absorbedByMobs(s.entityId)
        emitTag(mob, name, hp)
        note("mobs: bound stands")
        if (pending) note("mobs: bound pending stands")
        val diff = s.entityId - mob.entityId
        if (diff !in 1..3) note("mobs: bound spatial stands")
        if (name.contains("Shadow Assassin")) note("mobs: bound sa stands")
    }

    private fun updateTag(mob: Mob, plain: String) {
        val parsed = parseHpTag(plain) ?: return
        emitTag(mob, parsed.first, parsed.second)
    }

    private fun emitTag(mob: Mob, name: String, hp: String) {
        if (mob.tagName != name) {
            flush()
            mob.tagName = name
            mob.tagHp = hp
            write(MobTag(mob.slot, name, hp))
        } else if (mob.tagHp != hp) {
            flush()
            mob.tagHp = hp
            write(MobTaghp(mob.slot, hp))
        }
    }

    private fun expectedDy(type: EntityType<*>): Double = when (type) {
        EntityTypes.ZOMBIE -> 2.09
        EntityTypes.PLAYER -> 2.13
        EntityTypes.SKELETON -> 2.19
        EntityTypes.WITHER_SKELETON -> 2.50
        EntityTypes.ENDERMAN -> 3.09
        EntityTypes.WITHER -> 4.38
        EntityTypes.SILVERFISH -> 0.38
        EntityTypes.CAVE_SPIDER -> 0.78
        else -> 2.1
    }

    internal fun parseHpTag(s: String): Pair<String, String>? {
        val len = s.length
        if (len < 4 || s[len - 1] != '❤') return null
        val sp = s.lastIndexOf(' ', len - 2)
        if (sp <= 0) return null
        val hpStart = sp + 1
        val hpEnd = len - 1
        if (!isHpToken(s, hpStart, hpEnd)) return null
        var nameEnd = sp
        while (nameEnd > 0 && s[nameEnd - 1] == ' ') nameEnd--
        if (nameEnd == 0) return null
        return s.substring(0, nameEnd) to s.substring(hpStart, hpEnd)
    }

    private fun isHpToken(s: String, start: Int, end: Int): Boolean {
        if (start >= end) return false
        val slash = s.indexOf('/', start)
        return if (slash in start until end) {
            isHpPart(s, start, slash) && isHpPart(s, slash + 1, end)
        } else {
            isHpPart(s, start, end)
        }
    }

    private fun isHpPart(s: String, start: Int, end: Int): Boolean {
        if (start >= end) return false
        var limit = end
        val last = s[end - 1]
        if (last == 'k' || last == 'K' || last == 'm' || last == 'M' || last == 'b' || last == 'B') limit--
        if (start >= limit) return false
        var digits = 0
        for (i in start until limit) {
            val c = s[i]
            if (c in '0'..'9') digits++
            else if (c != ',' && c != '.') return false
        }
        return digits > 0
    }

    private fun mobOf(id: Int): Mob? = if (!Rooms.on) null else active.get(id)

    private fun onMobStill(mob: Mob) {
        mob.vx = 0.0; mob.vy = 0.0; mob.vz = 0.0
        mob.svx = 0; mob.svy = 0; mob.svz = 0
        mob.has18 = true; mob.hasMotion = true
    }

    private fun onMobGrav(mob: Mob) {
        mob.vx = 0.0; mob.vy = GRAV_Y; mob.vz = 0.0
        mob.svx = 0; mob.svy = -627; mob.svz = 0
        mob.has18 = true; mob.hasMotion = true
    }

    private fun onMobMotion18(mob: Mob, svx: Int, svy: Int, svz: Int, vx: Double, vy: Double, vz: Double, updateGlobal: Boolean) {
        mob.vx = vx; mob.vy = vy; mob.vz = vz
        mob.svx = svx; mob.svy = svy; mob.svz = svz
        mob.has18 = true; mob.hasMotion = true
        if (updateGlobal) setLastMot(vx, vy, vz, svx, svy, svz, true)
    }

    private fun setLastMot(vx: Double, vy: Double, vz: Double, svx: Int, svy: Int, svz: Int, has18: Boolean) {
        hasLastMot = true
        lastMotVx = vx; lastMotVy = vy; lastMotVz = vz
        lastMotSvx = svx; lastMotSvy = svy; lastMotSvz = svz
        lastMotHas18 = has18
    }

    // Living-entity drag/gravity physics search in 1/8000 velocity space.
    // Returns -1 on miss, `hdr` (0..255) on exact 0-error match (writes matched (psx,psy,psz) to tmpI),
    // or `((code + 1) shl 8) or hdr` on ±1 residual match.
    private fun findMobPhys(
        svx0: Int, svy0: Int, svz0: Int,
        asx: Int, asy: Int, asz: Int,
        vx: Double, vy: Double, vz: Double,
    ): Int {
        var bestVd1 = -1
        for (dm in 0..3) {
            val dr = MOB_DRAGS[dm]
            for (gm in 0..2) {
                var x = svx0 / 8000.0; var y = svy0 / 8000.0; var z = svz0 / 8000.0
                for (steps in 1..8) {
                    x *= dr; z *= dr
                    y = when (gm) {
                        0 -> (y - 0.08) * DRAG_98
                        1 -> -0.0784000015258789
                        else -> 0.0
                    }
                    val psx = (x * 8000.0).toInt().coerceIn(-31199, 31199)
                    val psy = (y * 8000.0).toInt().coerceIn(-31199, 31199)
                    val psz = (z * 8000.0).toInt().coerceIn(-31199, 31199)
                    val dx = asx - psx; val dy = asy - psy; val dz = asz - psz
                    if (dx in -2..2 && dy in -2..2 && dz in -2..2) {
                        lpFrom18(psx, psy, psz, tmpD)
                        if (sameBits(tmpD[0], vx) && sameBits(tmpD[1], vy) && sameBits(tmpD[2], vz)) {
                            tmpI[0] = psx; tmpI[1] = psy; tmpI[2] = psz
                            return (dm shl 5) or (gm shl 3) or (steps - 1)
                        }
                        if (bestVd1 < 0 && dx in -1..1 && dy in -1..1 && dz in -1..1) {
                            val hdr = (dm shl 5) or (gm shl 3) or (steps - 1)
                            val code = (dx + 1) * 9 + (dy + 1) * 3 + (dz + 1)
                            bestVd1 = ((code + 1) shl 8) or hdr
                        }
                    }
                }
            }
        }
        return bestVd1
    }

    internal fun stepMob18(svx0: Int, svy0: Int, svz0: Int, hdr: Int, out: IntArray) {
        val dm = (hdr ushr 5) and 3
        val gm = (hdr ushr 3) and 3
        val steps = (hdr and 7) + 1
        val dr = MOB_DRAGS[dm]
        var x = svx0 / 8000.0; var y = svy0 / 8000.0; var z = svz0 / 8000.0
        for (i in 0 until steps) {
            x *= dr; z *= dr
            y = when (gm) {
                0 -> (y - 0.08) * DRAG_98
                1 -> -0.0784000015258789
                else -> 0.0
            }
        }
        out[0] = (x * 8000.0).toInt().coerceIn(-31199, 31199)
        out[1] = (y * 8000.0).toInt().coerceIn(-31199, 31199)
        out[2] = (z * 8000.0).toInt().coerceIn(-31199, 31199)
    }

    internal fun predMobVy(prevSvy: Int): Int = (((prevSvy / 8000.0 - 0.08) * DRAG_98) * 8000.0).toInt()

    // --- Low-level LpVec3, 1/8000, IEEE-754 ordered & length helpers ---

    private fun lpPackUnit(d: Double): Int = Math.round((d * 0.5 + 0.5) * MAX_Q).toInt()
    private fun lpUnpack(q: Int, sd: Double): Double = (minOf(q and 32767, 32766).toDouble() * 2.0 / MAX_Q - 1.0) * sd

    internal fun lpFrom18(svx: Int, svy: Int, svz: Int, out: DoubleArray) {
        if (svx == 0 && svy == 0 && svz == 0) { out[0] = 0.0; out[1] = 0.0; out[2] = 0.0; return }
        val x = svx / 8000.0; val y = svy / 8000.0; val z = svz / 8000.0
        val m = maxOf(abs(x), maxOf(abs(y), abs(z)))
        if (m < 3.051944088384301E-5) { out[0] = 0.0; out[1] = 0.0; out[2] = 0.0; return }
        val sd = ceil(m).toLong().toDouble()
        out[0] = lpUnpack(lpPackUnit(x / sd), sd)
        out[1] = lpUnpack(lpPackUnit(y / sd), sd)
        out[2] = lpUnpack(lpPackUnit(z / sd), sd)
    }

    private fun findAxis18(approx: Int, target: Double, sd: Double): Int {
        if (approx in -32768..32767 && sameBits(lpUnpack(lpPackUnit(approx / 8000.0 / sd), sd), target)) return approx
        for (d in 1..2) {
            val a = approx - d
            if (a in -32768..32767 && sameBits(lpUnpack(lpPackUnit(a / 8000.0 / sd), sd), target)) return a
            val b = approx + d
            if (b in -32768..32767 && sameBits(lpUnpack(lpPackUnit(b / 8000.0 / sd), sd), target)) return b
        }
        return NO
    }

    internal fun to18(vx: Double, vy: Double, vz: Double, out: IntArray, tmp: DoubleArray): Boolean {
        val sx = Math.round(vx * 8000.0)
        val sy = Math.round(vy * 8000.0)
        val sz = Math.round(vz * 8000.0)
        if (sx !in -32768..32767 || sy !in -32768..32767 || sz !in -32768..32767) return false
        val ix = sx.toInt(); val iy = sy.toInt(); val iz = sz.toInt()
        lpFrom18(ix, iy, iz, tmp)
        if (sameBits(tmp[0], vx) && sameBits(tmp[1], vy) && sameBits(tmp[2], vz)) {
            out[0] = ix; out[1] = iy; out[2] = iz
            return true
        }
        val m = maxOf(abs(vx), maxOf(abs(vy), abs(vz)))
        if (m < 3.051944088384301E-5) return false
        val sd = ceil(m).toLong().toDouble()
        val bx = findAxis18(ix, vx, sd); if (bx == NO) return false
        val by = findAxis18(iy, vy, sd); if (by == NO) return false
        val bz = findAxis18(iz, vz, sd); if (bz == NO) return false
        lpFrom18(bx, by, bz, tmp)
        if (sameBits(tmp[0], vx) && sameBits(tmp[1], vy) && sameBits(tmp[2], vz)) {
            out[0] = bx; out[1] = by; out[2] = bz
            return true
        }
        return false
    }

    internal fun doubleToOrdered(d: Double): Long {
        val b = java.lang.Double.doubleToRawLongBits(d)
        return if (b < 0) b.inv() else b xor Long.MIN_VALUE
    }

    internal fun orderedToDouble(o: Long): Double {
        val b = if (o >= 0) o.inv() else o xor Long.MIN_VALUE
        return java.lang.Double.longBitsToDouble(b)
    }

    internal fun floatToOrdered(f: Float): Int {
        val b = f.toRawBits()
        return if (b < 0) b.inv() else b xor Int.MIN_VALUE
    }

    internal fun orderedToFloat(o: Int): Float {
        val b = if (o >= 0) o.inv() else o xor Int.MIN_VALUE
        return Float.fromBits(b)
    }

    internal fun leLongLen(v: Long): Int {
        if (v == 0L) return 0
        for (k in 1..7) {
            val shift = (8 - k) * 8
            if ((v shl shift) shr shift == v) return k
        }
        return 8
    }

    internal fun leIntLen(v: Int): Int {
        if (v == 0) return 0
        for (k in 1..3) {
            val shift = (4 - k) * 8
            if ((v shl shift) shr shift == v) return k
        }
        return 4
    }

    internal fun zzSize(v: Int): Int {
        val u = (v shl 1) xor (v shr 31)
        return when {
            u and 0x7f.inv() == 0 -> 1
            u and 0x3fff.inv() == 0 -> 2
            u and 0x1fffff.inv() == 0 -> 3
            u and 0x0fffffff.inv() == 0 -> 4
            else -> 5
        }
    }

    private fun sameBits(a: Double, b: Double) = java.lang.Double.doubleToRawLongBits(a) == java.lang.Double.doubleToRawLongBits(b)

    private val ID_OFFSETS = intArrayOf(1, 3, 2)
    private val HANDS = listOf("MAIN_HAND", "OFF_HAND")
    private const val WHACK = "SwingAnimation[type=WHACK, duration=6]"

    private fun write(l: Line) = writeAt(Encoder.tick, l)

    private fun writeAt(tick: Int, l: Line) {
        Log.write(tick, l)
        stats?.let { s ->
            s.merge("mobs: lines " + l.formName, 1, Int::plus)
            s.merge("mobs: bytes " + l.formName, Log.bytes, Int::plus)
            s.merge("mobs: bytes", Log.bytes, Int::plus)
        }
    }

    private fun note(k: String) { stats?.merge(k, 1, Int::plus) }

    private const val NO = Int.MIN_VALUE

    private fun angle(a: Float): Int {
        val k = Math.round(a * 256f / 360f)
        return if (k in -128..127 && unpack(k).toRawBits() == a.toRawBits()) k else NO
    }

    private fun unpack(b: Int) = b.toByte() * 360 / 256.0f

    // Expands mob.* log lines back into exact MC events (entity id = -10000 - slot) for verification.
    class Reader {
        private class State(
            var x: Double,
            var y: Double,
            var z: Double,
            var yaw: Float,
            var pitch: Float,
            var yawB: Int,
            var pitchB: Int,
            var headB: Int,
            var vx: Double = 0.0,
            var vy: Double = 0.0,
            var vz: Double = 0.0,
            var svx: Int = 0,
            var svy: Int = 0,
            var svz: Int = 0,
            var has18: Boolean = true,
            var lastDx: Double = 0.0,
            var lastDy: Double = 0.0,
            var lastDz: Double = 0.0,
        )

        private val states = Int2ObjectOpenHashMap<State>()
        private val lastData = Int2ObjectOpenHashMap<Datas>()
        private val seenUuids = ArrayList<UUID>()
        private val tmpD = DoubleArray(3)
        private val tmpI = IntArray(3)
        private var prevSpawnX32 = 0
        private var prevSpawnY32 = 0
        private var prevSpawnZ32 = 0
        private var lastMotVx = 0.0
        private var lastMotVy = 0.0
        private var lastMotVz = 0.0
        private var lastMotSvx = 0
        private var lastMotSvy = 0
        private var lastMotSvz = 0
        private var lastMotHas18 = false
        private var lastSyncDy = 0.0

        fun reset() {
            states.clear()
            lastData.clear()
            seenUuids.clear()
            prevSpawnX32 = 0; prevSpawnY32 = 0; prevSpawnZ32 = 0
            lastMotVx = 0.0; lastMotVy = 0.0; lastMotVz = 0.0
            lastMotSvx = 0; lastMotSvy = 0; lastMotSvz = 0
            lastMotHas18 = false
            lastSyncDy = 0.0
        }

        private fun expandSpawn(s: MobSpawnData, uuid: UUID, typeStr: String, into: MutableList<Event>) {
            val absX32 = if (s.deltaSameTick) prevSpawnX32 + s.x32 else s.x32
            val absY32 = if (s.deltaSameTick) prevSpawnY32 + s.y32 else s.y32
            val absZ32 = if (s.deltaSameTick) prevSpawnZ32 + s.z32 else s.z32
            prevSpawnX32 = absX32; prevSpawnY32 = absY32; prevSpawnZ32 = absZ32

            val x = absX32 / 32.0; val y = absY32 / 32.0; val z = absZ32 / 32.0
            val yawF = unpack(s.yaw); val pitchF = unpack(s.pitch); val headF = unpack(s.head)
            if (s.hasSpawnVel) lpFrom18(s.svx, s.svy, s.svz, tmpD) else { tmpD[0] = 0.0; tmpD[1] = 0.0; tmpD[2] = 0.0 }
            val vx = tmpD[0]; val vy = tmpD[1]; val vz = tmpD[2]

            val st = State(x, y, z, yawF, pitchF, s.yaw and 255, s.pitch and 255, s.head and 255, vx, vy, vz, s.svx, s.svy, s.svz, true)
            states.put(s.slot, st)

            val eid = -10000 - s.slot
            into += Spawn(eid, uuid, typeStr, x, y, z, vx, vy, vz, pitchF, yawF, headF, s.spawnData)

            if (s.dataDef >= 0) {
                val d = DataDefs.byIndex(s.dataDef)
                lastData.put(s.slot, d)
                into += Data(eid, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
            }
            when (s.trailMotion) {
                1 -> {
                    st.vx = 0.0; st.vy = 0.0; st.vz = 0.0; st.svx = 0; st.svy = 0; st.svz = 0; st.has18 = true
                    into += Motion(eid, 0.0, 0.0, 0.0)
                }
                2 -> {
                    st.vx = 0.0; st.vy = GRAV_Y; st.vz = 0.0; st.svx = 0; st.svy = -627; st.svz = 0; st.has18 = true
                    into += Motion(eid, 0.0, GRAV_Y, 0.0)
                }
                3 -> {
                    lpFrom18(s.tvx, s.tvy, s.tvz, tmpD)
                    st.vx = tmpD[0]; st.vy = tmpD[1]; st.vz = tmpD[2]
                    st.svx = s.tvx; st.svy = s.tvy; st.svz = s.tvz; st.has18 = true
                    lastMotVx = tmpD[0]; lastMotVy = tmpD[1]; lastMotVz = tmpD[2]
                    lastMotSvx = s.tvx; lastMotSvy = s.tvy; lastMotSvz = s.tvz; lastMotHas18 = true
                    into += Motion(eid, tmpD[0], tmpD[1], tmpD[2])
                }
            }
            if (s.gearDef >= 0) {
                val g = GearDefs.byIndex(s.gearDef)
                for (i in g.slots.indices) {
                    into += Gear(eid, listOf(EquipmentSlot.entries[g.slots[i]].name), listOf(g.items[i]))
                }
            }
            if (s.attrDef >= 0) {
                val a = AttrDefs.unpermute(AttrDefs.byIndex(s.attrDef), s.attrPerm)
                into += Attributes(eid, a.names.indices.map { Attribute(a.names[it], a.bases[it], a.mods[it]) })
            }
        }

        fun expand(l: Line, into: MutableList<Event>) {
            when (l) {
                is MobSpawn -> {
                    val type = BuiltInRegistries.ENTITY_TYPE.getKey(BuiltInRegistries.ENTITY_TYPE.byId(l.s.kind)).toString()
                    expandSpawn(l.s, UUID(0L, l.s.slot.toLong()), type, into)
                }
                is MobPspawn -> {
                    seenUuids.add(l.uuid)
                    expandSpawn(l.s, l.uuid, "minecraft:player", into)
                }
                is MobPspawnr -> expandSpawn(l.s, seenUuids[l.idx], "minecraft:player", into)
                is MobRefresh -> {
                    val r = l.r
                    val eid = -10000 - r.slot
                    val d = lastData.get(r.slot)!!
                    into += Data(eid, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                    if (r.attrDef >= 0) {
                        val a = AttrDefs.unpermute(AttrDefs.byIndex(r.attrDef), r.attrPerm)
                        into += Attributes(eid, a.names.indices.map { Attribute(a.names[it], a.bases[it], a.mods[it]) })
                    }
                    if (r.gearDef >= 0) {
                        val g = GearDefs.byIndex(r.gearDef)
                        for (i in g.slots.indices) {
                            into += Gear(eid, listOf(EquipmentSlot.entries[g.slots[i]].name), listOf(g.items[i]))
                        }
                    }
                    if (r.headMode != 0) {
                        val st = states.get(r.slot)!!
                        val hB = when (r.headMode) {
                            1 -> st.yawB
                            2 -> st.headB
                            3 -> 0
                            else -> (st.headB + r.dhead) and 255
                        }
                        st.headB = hB
                        into += Head(eid, unpack(hB))
                    }
                }
                is MobNew -> {
                    val yawF = unpack(l.yaw); val pitchF = unpack(l.pitch)
                    states.put(l.id, State(l.x, l.y, l.z, yawF, pitchF, l.yaw and 255, l.pitch and 255, l.head and 255))
                    val type = BuiltInRegistries.ENTITY_TYPE.getKey(BuiltInRegistries.ENTITY_TYPE.byId(l.kind)).toString()
                    into += Spawn(-10000 - l.id, UUID(0L, l.id.toLong()), type, l.x, l.y, l.z, 0.0, 0.0, 0.0,
                        pitchF, yawF, unpack(l.head), 0)
                }
                is MobNewv -> {
                    val yawF = unpack(l.yaw); val pitchF = unpack(l.pitch)
                    val ok18 = to18(l.v[0], l.v[1], l.v[2], tmpI, tmpD)
                    states.put(l.id, State(l.x, l.y, l.z, yawF, pitchF, l.yaw and 255, l.pitch and 255, l.head and 255,
                        l.v[0], l.v[1], l.v[2], if (ok18) tmpI[0] else 0, if (ok18) tmpI[1] else 0, if (ok18) tmpI[2] else 0, ok18))
                    val type = BuiltInRegistries.ENTITY_TYPE.getKey(BuiltInRegistries.ENTITY_TYPE.byId(l.kind)).toString()
                    into += Spawn(-10000 - l.id, UUID(0L, l.id.toLong()), type, l.x, l.y, l.z, l.v[0], l.v[1], l.v[2],
                        pitchF, yawF, unpack(l.head), l.data)
                }
                is MobPnew -> {
                    val yawF = unpack(l.yaw); val pitchF = unpack(l.pitch)
                    states.put(l.id, State(l.x, l.y, l.z, yawF, pitchF, l.yaw and 255, l.pitch and 255, l.head and 255))
                    into += Spawn(-10000 - l.id, l.uuid, "minecraft:player", l.x, l.y, l.z, 0.0, 0.0, 0.0,
                        pitchF, yawF, unpack(l.head), 0)
                }
                is MobPnewv -> {
                    val yawF = unpack(l.yaw); val pitchF = unpack(l.pitch)
                    val ok18 = to18(l.v[0], l.v[1], l.v[2], tmpI, tmpD)
                    states.put(l.id, State(l.x, l.y, l.z, yawF, pitchF, l.yaw and 255, l.pitch and 255, l.head and 255,
                        l.v[0], l.v[1], l.v[2], if (ok18) tmpI[0] else 0, if (ok18) tmpI[1] else 0, if (ok18) tmpI[2] else 0, ok18))
                    into += Spawn(-10000 - l.id, l.uuid, "minecraft:player", l.x, l.y, l.z, l.v[0], l.v[1], l.v[2],
                        pitchF, yawF, unpack(l.head), l.data)
                }
                is MobMv -> {
                    val m = l.m
                    val st = states.get(m.slot)!!
                    val eid = -10000 - m.slot
                    val dx = m.dx * 128; val dy = m.dy * 128; val dz = m.dz * 128
                    val fdx = dx / 4096.0; val fdy = dy / 4096.0; val fdz = dz / 4096.0
                    st.x += fdx; st.y += fdy; st.z += fdz
                    st.lastDx = fdx; st.lastDy = fdy; st.lastDz = fdz
                    val g = m.ground == 1
                    when (m.kind) {
                        0, 3 -> into += Move(eid, shortArrayOf(dx.toShort(), dy.toShort(), dz.toShort()), null, 0f, 0f, false, g)
                        1, 2 -> {
                            val yawB = (st.yawB + m.dyaw) and 255
                            val pitchB = (st.pitchB + m.dpitch) and 255
                            val yawF = unpack(yawB); val pitchF = unpack(pitchB)
                            st.yawB = yawB; st.pitchB = pitchB; st.yaw = yawF; st.pitch = pitchF
                            into += Move(eid, shortArrayOf(dx.toShort(), dy.toShort(), dz.toShort()), null, yawF, pitchF, true, g)
                        }
                    }
                    if (m.headMode != 0) {
                        val hB = when (m.headMode) {
                            1 -> st.yawB
                            2 -> st.headB
                            3 -> 0
                            else -> (st.headB + m.dhead) and 255
                        }
                        st.headB = hB
                        into += Head(eid, unpack(hB))
                    }
                }
                is MobStep -> {
                    states.get(l.id)?.let {
                        val fdx = l.dx / 4096.0; val fdy = l.dy / 4096.0; val fdz = l.dz / 4096.0
                        it.x += fdx; it.y += fdy; it.z += fdz
                        it.lastDx = fdx; it.lastDy = fdy; it.lastDz = fdz
                    }
                    into += Move(-10000 - l.id, shortArrayOf(l.dx.toShort(), l.dy.toShort(), l.dz.toShort()),
                        null, 0f, 0f, false, l.ground == 1)
                }
                is MobTurn -> {
                    val yawF = unpack(l.yaw); val pitchF = unpack(l.pitch)
                    states.get(l.id)?.let {
                        it.yawB = l.yaw and 255; it.pitchB = l.pitch and 255
                        it.yaw = yawF; it.pitch = pitchF
                        it.lastDx = 0.0; it.lastDy = 0.0; it.lastDz = 0.0
                    }
                    into += Move(-10000 - l.id, shortArrayOf(0, 0, 0), null, yawF, pitchF, true, l.ground == 1)
                }
                is MobMove -> {
                    val yawF = unpack(l.yaw); val pitchF = unpack(l.pitch)
                    states.get(l.id)?.let {
                        val fdx = l.dx / 4096.0; val fdy = l.dy / 4096.0; val fdz = l.dz / 4096.0
                        it.x += fdx; it.y += fdy; it.z += fdz
                        it.lastDx = fdx; it.lastDy = fdy; it.lastDz = fdz
                        it.yawB = l.yaw and 255; it.pitchB = l.pitch and 255
                        it.yaw = yawF; it.pitch = pitchF
                    }
                    into += Move(-10000 - l.id, shortArrayOf(l.dx.toShort(), l.dy.toShort(), l.dz.toShort()),
                        null, yawF, pitchF, true, l.ground == 1)
                }
                is MobSync0 -> {
                    val st = states.get(l.id)!!
                    st.lastDx = 0.0; st.lastDy = 0.0; st.lastDz = 0.0
                    lastSyncDy = 0.0
                    into += Sync(-10000 - l.id, st.x, st.y, st.z, null, null, st.yaw, st.pitch, true, true, l.ground == 1)
                }
                is MobSyncr -> {
                    val st = states.get(l.id)!!
                    val r = l.r
                    val px: Double; val py: Double; val pz: Double
                    val pyaw: Float; val ppitch: Float
                    when (r.flags) {
                        0 -> { px = st.x; py = st.y; pz = st.z; pyaw = st.yaw; ppitch = st.pitch }
                        1 -> { px = st.x + st.lastDx; py = st.y + st.lastDy; pz = st.z + st.lastDz; pyaw = st.yaw; ppitch = st.pitch }
                        2 -> { px = st.x + st.vx; py = st.y + st.vy; pz = st.z + st.vz; pyaw = st.yaw; ppitch = st.pitch }
                        else -> { px = st.x; py = st.y + lastSyncDy; pz = st.z; pyaw = 0f; ppitch = 0f }
                    }
                    val ex = orderedToDouble(doubleToOrdered(px) + r.dx)
                    val ey = orderedToDouble(doubleToOrdered(py) + r.dy)
                    val ez = orderedToDouble(doubleToOrdered(pz) + r.dz)
                    val eyaw = orderedToFloat(floatToOrdered(pyaw) + r.dyaw)
                    val epitch = orderedToFloat(floatToOrdered(ppitch) + r.dpitch)
                    st.lastDx = ex - st.x; st.lastDy = ey - st.y; st.lastDz = ez - st.z
                    lastSyncDy = st.lastDy
                    st.x = ex; st.y = ey; st.z = ez; st.yaw = eyaw; st.pitch = epitch
                    val ay = angle(eyaw); if (ay != NO) st.yawB = ay and 255
                    val ap = angle(epitch); if (ap != NO) st.pitchB = ap and 255
                    into += Sync(-10000 - l.id, ex, ey, ez, null, null, eyaw, epitch, true, true, r.ground == 1)
                }
                is MobSync -> {
                    states.get(l.id)?.let {
                        it.lastDx = l.x - it.x; it.lastDy = l.y - it.y; it.lastDz = l.z - it.z
                        lastSyncDy = it.lastDy
                        it.x = l.x; it.y = l.y; it.z = l.z; it.yaw = l.yaw; it.pitch = l.pitch
                        val ay = angle(l.yaw); if (ay != NO) it.yawB = ay and 255
                        val ap = angle(l.pitch); if (ap != NO) it.pitchB = ap and 255
                    }
                    into += Sync(-10000 - l.id, l.x, l.y, l.z, null, null, l.yaw, l.pitch, true, true, l.ground == 1)
                }
                is MobHead0 -> {
                    states.get(l.id)?.let { it.headB = 0 }
                    into += Head(-10000 - l.id, 0f)
                }
                is MobHeadsame -> {
                    val st = states.get(l.id)!!
                    into += Head(-10000 - l.id, unpack(st.headB))
                }
                is MobHeadb -> {
                    val st = states.get(l.id)!!
                    st.headB = st.yawB
                    into += Head(-10000 - l.id, unpack(st.headB))
                }
                is MobHeadd -> {
                    val st = states.get(l.id)!!
                    st.headB = (st.headB + l.dyaw) and 255
                    into += Head(-10000 - l.id, unpack(st.headB))
                }
                is MobHead -> {
                    states.get(l.id)?.let { it.headB = l.yaw and 255 }
                    into += Head(-10000 - l.id, unpack(l.yaw))
                }
                is MobStill -> {
                    states.get(l.id)?.let { it.vx = 0.0; it.vy = 0.0; it.vz = 0.0; it.svx = 0; it.svy = 0; it.svz = 0; it.has18 = true }
                    into += Motion(-10000 - l.id, 0.0, 0.0, 0.0)
                }
                is MobGrav -> {
                    states.get(l.id)?.let { it.vx = 0.0; it.vy = GRAV_Y; it.vz = 0.0; it.svx = 0; it.svy = -627; it.svz = 0; it.has18 = true }
                    into += Motion(-10000 - l.id, 0.0, GRAV_Y, 0.0)
                }
                is MobMsame -> {
                    val st = states.get(l.id)!!
                    into += Motion(-10000 - l.id, st.vx, st.vy, st.vz)
                }
                is MobMprev -> {
                    states.get(l.id)?.let {
                        it.vx = lastMotVx; it.vy = lastMotVy; it.vz = lastMotVz
                        it.svx = lastMotSvx; it.svy = lastMotSvy; it.svz = lastMotSvz; it.has18 = lastMotHas18
                    }
                    into += Motion(-10000 - l.id, lastMotVx, lastMotVy, lastMotVz)
                }
                is MobMvel -> {
                    val st = states.get(l.id)!!
                    stepMob18(st.svx, st.svy, st.svz, l.hdr, tmpI)
                    lpFrom18(tmpI[0], tmpI[1], tmpI[2], tmpD)
                    st.vx = tmpD[0]; st.vy = tmpD[1]; st.vz = tmpD[2]
                    st.svx = tmpI[0]; st.svy = tmpI[1]; st.svz = tmpI[2]; st.has18 = true
                    lastMotVx = tmpD[0]; lastMotVy = tmpD[1]; lastMotVz = tmpD[2]
                    lastMotSvx = tmpI[0]; lastMotSvy = tmpI[1]; lastMotSvz = tmpI[2]; lastMotHas18 = true
                    into += Motion(-10000 - l.id, tmpD[0], tmpD[1], tmpD[2])
                }
                is MobVd1 -> {
                    val st = states.get(l.id)!!
                    stepMob18(st.svx, st.svy, st.svz, l.hdr, tmpI)
                    val code = l.d
                    val sx = tmpI[0] + (code / 9 - 1)
                    val sy = tmpI[1] + ((code / 3) % 3 - 1)
                    val sz = tmpI[2] + (code % 3 - 1)
                    lpFrom18(sx, sy, sz, tmpD)
                    st.vx = tmpD[0]; st.vy = tmpD[1]; st.vz = tmpD[2]
                    st.svx = sx; st.svy = sy; st.svz = sz; st.has18 = true
                    lastMotVx = tmpD[0]; lastMotVy = tmpD[1]; lastMotVz = tmpD[2]
                    lastMotSvx = sx; lastMotSvy = sy; lastMotSvz = sz; lastMotHas18 = true
                    into += Motion(-10000 - l.id, tmpD[0], tmpD[1], tmpD[2])
                }
                is MobVdg -> {
                    val st = states.get(l.id)!!
                    val sx = (if (st.has18) st.svx else 0) + l.dvx
                    val sy = -627
                    val sz = (if (st.has18) st.svz else 0) + l.dvz
                    lpFrom18(sx, sy, sz, tmpD)
                    st.vx = tmpD[0]; st.vy = tmpD[1]; st.vz = tmpD[2]
                    st.svx = sx; st.svy = sy; st.svz = sz; st.has18 = true
                    lastMotVx = tmpD[0]; lastMotVy = tmpD[1]; lastMotVz = tmpD[2]
                    lastMotSvx = sx; lastMotSvy = sy; lastMotSvz = sz; lastMotHas18 = true
                    into += Motion(-10000 - l.id, tmpD[0], tmpD[1], tmpD[2])
                }
                is MobVdxz -> {
                    val st = states.get(l.id)!!
                    val sx = (if (st.has18) st.svx else 0) + l.dvx
                    val sy = 0
                    val sz = (if (st.has18) st.svz else 0) + l.dvz
                    lpFrom18(sx, sy, sz, tmpD)
                    st.vx = tmpD[0]; st.vy = tmpD[1]; st.vz = tmpD[2]
                    st.svx = sx; st.svy = sy; st.svz = sz; st.has18 = true
                    lastMotVx = tmpD[0]; lastMotVy = tmpD[1]; lastMotVz = tmpD[2]
                    lastMotSvx = sx; lastMotSvy = sy; lastMotSvz = sz; lastMotHas18 = true
                    into += Motion(-10000 - l.id, tmpD[0], tmpD[1], tmpD[2])
                }
                is MobVy -> {
                    val st = states.get(l.id)!!
                    val pvy = if (st.has18) st.svy else 0
                    val sy = predMobVy(pvy) + l.dvy
                    lpFrom18(0, sy, 0, tmpD)
                    st.vx = tmpD[0]; st.vy = tmpD[1]; st.vz = tmpD[2]
                    st.svx = 0; st.svy = sy; st.svz = 0; st.has18 = true
                    lastMotVx = tmpD[0]; lastMotVy = tmpD[1]; lastMotVz = tmpD[2]
                    lastMotSvx = 0; lastMotSvy = sy; lastMotSvz = 0; lastMotHas18 = true
                    into += Motion(-10000 - l.id, tmpD[0], tmpD[1], tmpD[2])
                }
                is MobVd18 -> {
                    val st = states.get(l.id)!!
                    val sx = (if (st.has18) st.svx else 0) + l.dvx
                    val sy = predMobVy(if (st.has18) st.svy else 0) + l.dvy
                    val sz = (if (st.has18) st.svz else 0) + l.dvz
                    lpFrom18(sx, sy, sz, tmpD)
                    st.vx = tmpD[0]; st.vy = tmpD[1]; st.vz = tmpD[2]
                    st.svx = sx; st.svy = sy; st.svz = sz; st.has18 = true
                    lastMotVx = tmpD[0]; lastMotVy = tmpD[1]; lastMotVz = tmpD[2]
                    lastMotSvx = sx; lastMotSvy = sy; lastMotSvz = sz; lastMotHas18 = true
                    into += Motion(-10000 - l.id, tmpD[0], tmpD[1], tmpD[2])
                }
                is MobMotion -> {
                    states.get(l.id)?.let {
                        it.vx = l.v[0]; it.vy = l.v[1]; it.vz = l.v[2]
                        it.svx = 0; it.svy = 0; it.svz = 0; it.has18 = false
                    }
                    lastMotVx = l.v[0]; lastMotVy = l.v[1]; lastMotVz = l.v[2]
                    lastMotSvx = 0; lastMotSvy = 0; lastMotSvz = 0; lastMotHas18 = false
                    into += Motion(-10000 - l.id, l.v[0], l.v[1], l.v[2])
                }
                is MobOut -> {
                    for (s in l.ids) { states.remove(s); lastData.remove(s) }
                    into += Gone(IntArray(l.ids.size) { -10000 - l.ids[it] })
                }
                is MobData -> {
                    val d = l.values
                    lastData.put(l.id, d)
                    into += Data(-10000 - l.id, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is MobDatad -> {
                    val d = DataDefs.byIndex(l.def)
                    lastData.put(l.id, d)
                    into += Data(-10000 - l.id, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is MobDatar -> {
                    val d = lastData.get(l.id)!!
                    into += Data(-10000 - l.id, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is MobDatap -> {
                    val prev = lastData.get(l.id)!!
                    val p = l.values
                    val nv = prev.vals.copyOf()
                    for (k in p.idx.indices) {
                        val pos = prev.idx.indexOf(p.idx[k])
                        nv[pos] = p.vals[k]
                    }
                    val cur = Datas(prev.idx, prev.types, nv)
                    lastData.put(l.id, cur)
                    into += Data(-10000 - l.id, cur.idx.indices.map { Datum(cur.idx[it], cur.types[it], cur.vals[it]) })
                }
                is MobFlags -> into += Data(-10000 - l.id, listOf(Datum(0, 0, l.flags.toByte())))
                is MobPose -> into += Data(-10000 - l.id, listOf(Datum(6, 20, POSES[l.pose].name)))
                is MobHp -> into += Data(-10000 - l.id, listOf(Datum(9, 3, l.hp)))
                is MobAttributes -> {
                    val a = l.values
                    into += Attributes(-10000 - l.id, a.names.indices.map { Attribute(a.names[it], a.bases[it], a.mods[it]) })
                }
                is MobAttrd -> {
                    val a = AttrDefs.byIndex(l.def)
                    into += Attributes(-10000 - l.id, a.names.indices.map { Attribute(a.names[it], a.bases[it], a.mods[it]) })
                }
                is MobAttrp -> {
                    val a = AttrDefs.unpermute(AttrDefs.byIndex(l.def), l.perm)
                    into += Attributes(-10000 - l.id, a.names.indices.map { Attribute(a.names[it], a.bases[it], a.mods[it]) })
                }
                is MobMaxhp -> into += Attributes(-10000 - l.id, listOf(Attribute("minecraft:max_health", l.hp, emptyList())))
                is MobSpeed -> {
                    val mods = if ((l.flags and 1) != 0) listOf(SPRINT_MOD) else emptyList()
                    val spd = Attribute("minecraft:movement_speed", l.base, mods)
                    val hp = Attribute("minecraft:max_health", l.maxhp, emptyList())
                    into += Attributes(-10000 - l.id, if ((l.flags and 2) != 0) listOf(hp, spd) else listOf(spd, hp))
                }
                is MobGearsd -> {
                    val g = GearDefs.byIndex(l.def)
                    val eid = -10000 - l.id
                    for (i in g.slots.indices) {
                        into += Gear(eid, listOf(EquipmentSlot.entries[g.slots[i]].name), listOf(g.items[i]))
                    }
                }
                is MobGear -> {
                    val g = l.slots
                    into += Gear(-10000 - l.id, g.slots.map { EquipmentSlot.entries[it].name }, g.items.toList())
                }
                is MobHurt -> into += Hurt(-10000 - l.id, 0f)
                is MobSwing -> into += Swing(-10000 - l.id, HANDS[l.hand], WHACK)
                is MobEvent -> into += EntityEvent(-10000 - l.id, l.code)
                is MobEffect -> {
                    val key = BuiltInRegistries.MOB_EFFECT.getKey(BuiltInRegistries.MOB_EFFECT.byId(l.effect)!!).toString()
                    into += Effect(-10000 - l.id, key, l.amplifier, l.ticks, l.flags)
                }
                is MobNoeffect -> {
                    val key = BuiltInRegistries.MOB_EFFECT.getKey(BuiltInRegistries.MOB_EFFECT.byId(l.effect)!!).toString()
                    into += NoEffect(-10000 - l.id, key)
                }
                is MobRide -> into += Riders(-10000 - l.id, IntArray(l.riders.size) { -200000 - l.riders[it] })
                else -> {}
            }
        }
    }
}
