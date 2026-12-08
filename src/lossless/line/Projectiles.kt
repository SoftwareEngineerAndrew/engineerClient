package adm.line

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import it.unimi.dsi.fastutil.ints.IntArrayList
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.*
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.PositionPath
import net.minecraft.world.phys.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.sqrt

// Falling blocks (including door/crusher blocks riding carrier bats), projectiles (arrows, wither skulls, fireballs,
// ender pearls, snowballs, eggs, fishing bobbers, fireworks), TNT, lightning bolts, XP orbs, and dropped items.
// Encodes 100% bit-exact lossless trajectories via 4 layers:
//   1. proj.spawn (1/32 coords, 1/8000 vel, same-tick deltas, 1-entity burst bundling of Motion/Data/Head(0))
//   2. proj.syncfb / proj.syncy / proj.syncr (64-bit exact free-fall + physics-predicted ordered-int/long Sync residuals)
//   3. proj.vel / proj.vd1 / proj.vdiff / proj.v18 (1/8000 velocity-space physics with arrow clamp & skull accel refinement)
//   4. proj.stills (batched zero-motion), proj.mnoop / proj.mstep32 / proj.move32 (1/32 moves), and proj.head0.
object Projectiles {
    var stats: HashMap<String, Int>? = null

    private val PROJ_TYPES: Array<EntityType<*>> = arrayOf(
        EntityTypes.FALLING_BLOCK,     // 0
        EntityTypes.ARROW,             // 1
        EntityTypes.SPECTRAL_ARROW,    // 2
        EntityTypes.WITHER_SKULL,      // 3
        EntityTypes.FIREBALL,          // 4
        EntityTypes.SMALL_FIREBALL,    // 5
        EntityTypes.TNT,               // 6
        EntityTypes.LIGHTNING_BOLT,    // 7
        EntityTypes.EXPERIENCE_ORB,    // 8
        EntityTypes.ITEM,              // 9
        EntityTypes.FISHING_BOBBER,    // 10
        EntityTypes.FIREWORK_ROCKET,   // 11
        EntityTypes.ENDER_PEARL,       // 12
        EntityTypes.SNOWBALL,          // 13
        EntityTypes.EGG,               // 14
    )

    private const val DRAG_98 = 0.9800000190734863
    private const val DRAG_95 = 0.949999988079071
    private const val DRAG_73 = 0.7300000190734863
    private const val MAX_Q = 32766.0
    private const val NO = Int.MIN_VALUE

    // Precomputed skull/fireball velocity & displacement coefficients for F = (double) 0.95f.
    // cv[0] = 0, cv[k] = (cv[k-1] + 1) * DRAG_95; ps[n] = sum_{k=0}^{n-1} cv[k].
    private val SKULL_CV = DoubleArray(129)
    private val SKULL_PS = DoubleArray(130)

    init {
        for (k in 1..128) SKULL_CV[k] = (SKULL_CV[k - 1] + 1.0) * DRAG_95
        for (k in 1..129) SKULL_PS[k] = SKULL_PS[k - 1] + SKULL_CV[k - 1]
    }

    private fun sumSkullCv(a1: Int, a2: Int): Double {
        val lo = a1.coerceIn(0, 128)
        val hi = a2.coerceIn(lo, 129)
        return SKULL_PS[hi] - SKULL_PS[lo]
    }

    private fun kindIdx(type: EntityType<*>): Int = when (type) {
        EntityTypes.FALLING_BLOCK -> 0
        EntityTypes.ARROW -> 1
        EntityTypes.SPECTRAL_ARROW -> 2
        EntityTypes.WITHER_SKULL -> 3
        EntityTypes.FIREBALL -> 4
        EntityTypes.SMALL_FIREBALL -> 5
        EntityTypes.TNT -> 6
        EntityTypes.LIGHTNING_BOLT -> 7
        EntityTypes.EXPERIENCE_ORB -> 8
        EntityTypes.ITEM -> 9
        EntityTypes.FISHING_BOBBER -> 10
        EntityTypes.FIREWORK_ROCKET -> 11
        EntityTypes.ENDER_PEARL -> 12
        EntityTypes.SNOWBALL -> 13
        EntityTypes.EGG -> 14
        else -> -1
    }

    fun isProjType(type: EntityType<*>): Boolean = kindIdx(type) >= 0

    private fun isSkull(type: EntityType<*>): Boolean =
        type === EntityTypes.WITHER_SKULL || type === EntityTypes.FIREBALL || type === EntityTypes.SMALL_FIREBALL

    private fun hasPhysics(type: EntityType<*>): Boolean =
        type === EntityTypes.FALLING_BLOCK || type === EntityTypes.ARROW || type === EntityTypes.SPECTRAL_ARROW ||
        type === EntityTypes.WITHER_SKULL || type === EntityTypes.FIREBALL || type === EntityTypes.SMALL_FIREBALL ||
        type === EntityTypes.TNT || type === EntityTypes.ITEM || type === EntityTypes.EXPERIENCE_ORB ||
        type === EntityTypes.ENDER_PEARL || type === EntityTypes.SNOWBALL || type === EntityTypes.EGG

    // Lockstep state tracked identically by both Projectiles (encoder) and Projectiles.Reader (decoder).
    private class State(
        val slot: Int,
        val type: EntityType<*>,
        var x: Double,
        var y: Double,
        var z: Double,
        var yaw: Float,
        var pitch: Float,
        var lastPosTick: Int,
        var lastVelTick: Int,
        var vx: Double,
        var vy: Double,
        var vz: Double,
        var svx: Int,
        var svy: Int,
        var svz: Int,
        var has18: Boolean,
        var hasMotion: Boolean,
    ) {
        var syncIdx: Int = 0
        var prevSyncVx: Double = vx
        var prevSyncVy: Double = vy
        var prevSyncVz: Double = vz
        var simVx: Double = vx
        var simVy: Double = vy
        var simVz: Double = vz
        var ax: Double = vx
        var ay: Double = vy
        var az: Double = vz
        var skullAge: Int = 0
        var prevSyncAge: Int = 0
    }

    private class PendingSpawn(
        val entityId: Int,
        val tick: Int,
        val slot: Int,
        val kindIdx: Int,
        val x32: Int,
        val y32: Int,
        val z32: Int,
        val hasRot: Boolean,
        val yaw: Int,
        val pitch: Int,
        val hasVel: Boolean,
        val svx: Int,
        val svy: Int,
        val svz: Int,
        val spawnData: Int,
    ) {
        var leadMotion: Int = 0 // 0=none, 1=still, 2=same
        var dataDef: Int = -1
        var trailMotion: Int = 0 // 0=none, 1=still, 2=same, 3=v18
        var tvx: Int = 0
        var tvy: Int = 0
        var tvz: Int = 0
        var head0Count: Int = 0
    }

    private val active = Int2ObjectOpenHashMap<State>()
    private val freeSlots = IntArrayList()
    private val pendingOut = IntArrayList()
    private val pendingStills = IntArrayList()
    private var pendingSpawn: PendingSpawn? = null
    private var pendingTick = 0
    private var flushing = false
    private var nextSlot = 0

    private var hasPrevSpawn = false
    private var prevSpawnTick = 0
    private var prevSpawnX32 = 0
    private var prevSpawnY32 = 0
    private var prevSpawnZ32 = 0
    private val prevSpawnData = IntArray(PROJ_TYPES.size)

    // Reusable scratch buffers (zero allocation on hot paths).
    private val tmpD = DoubleArray(3)
    private val tmpI = IntArray(3)
    private val predPos = DoubleArray(3)
    private val predRot = FloatArray(2)

    fun reset() {
        active.clear()
        freeSlots.clear()
        pendingOut.clear()
        pendingStills.clear()
        pendingSpawn = null
        pendingTick = 0
        flushing = false
        nextSlot = 0
        hasPrevSpawn = false
        prevSpawnTick = 0
        prevSpawnX32 = 0
        prevSpawnY32 = 0
        prevSpawnZ32 = 0
        prevSpawnData.fill(0)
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
        if (!pendingStills.isEmpty) {
            flushing = true
            try {
                val line: Line = if (pendingStills.size == 1) ProjStill(pendingStills.getInt(0))
                else ProjStills(pendingStills.toIntArray())
                val t = pendingTick
                pendingStills.clear()
                writeAt(t, line)
            } finally {
                flushing = false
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
            write(ProjOut(out))
        }
        reset()
    }

    fun has(id: Int) = Rooms.on && active.containsKey(id)
    fun slotOf(id: Int): Int = if (!Rooms.on) -1 else active.get(id)?.slot ?: -1

    private fun emitPendingSpawn(ps: PendingSpawn) {
        val dx = ps.x32.toLong() - prevSpawnX32.toLong()
        val dy = ps.y32.toLong() - prevSpawnY32.toLong()
        val dz = ps.z32.toLong() - prevSpawnZ32.toLong()
        val deltaSameTick = hasPrevSpawn && prevSpawnTick == ps.tick &&
            dx in Int.MIN_VALUE..Int.MAX_VALUE && dy in Int.MIN_VALUE..Int.MAX_VALUE && dz in Int.MIN_VALUE..Int.MAX_VALUE
        val wx = if (deltaSameTick) dx.toInt() else ps.x32
        val wy = if (deltaSameTick) dy.toInt() else ps.y32
        val wz = if (deltaSameTick) dz.toInt() else ps.z32
        val diffSpawnData = ps.spawnData != prevSpawnData[ps.kindIdx]
        val wData = if (diffSpawnData) ps.spawnData else 0

        hasPrevSpawn = true
        prevSpawnTick = ps.tick
        prevSpawnX32 = ps.x32
        prevSpawnY32 = ps.y32
        prevSpawnZ32 = ps.z32
        prevSpawnData[ps.kindIdx] = ps.spawnData

        writeAt(
            ps.tick,
            ProjSpawn(
                ProjSpawnData(
                    ps.slot, ps.kindIdx, deltaSameTick, wx, wy, wz,
                    ps.hasRot, if (ps.hasRot) ps.yaw else 0, if (ps.hasRot) ps.pitch else 0,
                    ps.hasVel, if (ps.hasVel) ps.svx else 0, if (ps.hasVel) ps.svy else 0, if (ps.hasVel) ps.svz else 0,
                    diffSpawnData, wData,
                    ps.leadMotion, ps.dataDef, ps.trailMotion,
                    if (ps.trailMotion == 3) ps.tvx else 0,
                    if (ps.trailMotion == 3) ps.tvy else 0,
                    if (ps.trailMotion == 3) ps.tvz else 0,
                    ps.head0Count,
                )
            )
        )
    }

    fun spawn(p: ClientboundAddEntityPacket): Boolean {
        if (!Rooms.on) return false
        val type = p.getType()
        val kIdx = kindIdx(type)
        if (kIdx < 0) return false
        val yaw = angle(p.getYRot())
        val pitch = angle(p.getXRot())
        val head = angle(p.getYHeadRot())
        if (yaw == NO || pitch == NO || head == NO) return false
        val kind = BuiltInRegistries.ENTITY_TYPE.getId(type)
        if (kind < 0) return false

        flush()
        Mobs.flush()
        Stands.flush()

        val id = p.getId()
        val x = p.getX(); val y = p.getY(); val z = p.getZ()
        val m = p.getMovement()
        val isZeroV = sameBits(m.x, 0.0) && sameBits(m.y, 0.0) && sameBits(m.z, 0.0)
        val hasV = !isZeroV
        val existing = active.get(id)
        val slot = existing?.slot ?: if (freeSlots.isEmpty) nextSlot++ else freeSlots.removeInt(freeSlots.size - 1)
        val tick = Encoder.tick

        val v18Ok = isZeroV || to18(m.x, m.y, m.z, tmpI, tmpD)
        val svx = if (isZeroV) 0 else if (v18Ok) tmpI[0] else 0
        val svy = if (isZeroV) 0 else if (v18Ok) tmpI[1] else 0
        val svz = if (isZeroV) 0 else if (v18Ok) tmpI[2] else 0

        val st = State(
            slot, type, x, y, z, unpack(yaw), unpack(pitch), tick, tick,
            m.x, m.y, m.z, svx, svy, svz, v18Ok, hasV,
        )
        active.put(id, st)

        val x32L = Math.round(x * 32.0)
        val y32L = Math.round(y * 32.0)
        val z32L = Math.round(z * 32.0)
        val pos32Ok = x32L in Int.MIN_VALUE..Int.MAX_VALUE &&
            y32L in Int.MIN_VALUE..Int.MAX_VALUE &&
            z32L in Int.MIN_VALUE..Int.MAX_VALUE &&
            sameBits(x32L.toInt() / 32.0, x) &&
            sameBits(y32L.toInt() / 32.0, y) &&
            sameBits(z32L.toInt() / 32.0, z)

        if (pos32Ok && head == 0 && p.getYHeadRot().toRawBits() == 0 && v18Ok) {
            val yawB = yaw and 255
            val pitchB = pitch and 255
            val hasRot = yawB != 0 || pitchB != 0
            pendingSpawn = PendingSpawn(
                id, tick, slot, kIdx, x32L.toInt(), y32L.toInt(), z32L.toInt(),
                hasRot, yawB, pitchB, hasV, svx, svy, svz, p.getData(),
            )
            return true
        }

        if (!hasV) {
            write(ProjNew(slot, kind, x, y, z, yaw and 255, pitch and 255, head and 255, p.getData()))
        } else {
            write(ProjNewv(slot, kind, x, y, z, yaw and 255, pitch and 255, head and 255, doubleArrayOf(m.x, m.y, m.z), p.getData()))
        }
        return true
    }

    fun motion(p: ClientboundSetEntityMotionPacket): Boolean {
        val id = p.id()
        val st = projOf(id) ?: return false
        val m = p.movement()
        val vx = m.x; val vy = m.y; val vz = m.z
        val tick = Encoder.tick
        val isZero = sameBits(vx, 0.0) && sameBits(vy, 0.0) && sameBits(vz, 0.0)
        val isSame = !isZero && st.hasMotion && sameBits(vx, st.vx) && sameBits(vy, st.vy) && sameBits(vz, st.vz)

        // Try absorbing into active pendingSpawn for this same entity.
        val ps = pendingSpawn
        if (ps != null && ps.entityId == id && ps.tick == tick && ps.head0Count == 0 && ps.trailMotion == 0) {
            if (ps.dataDef == -1 && ps.leadMotion == 0) {
                if (isZero) {
                    ps.leadMotion = 1
                    onMotionStill(st, tick)
                    return true
                }
                if (isSame) {
                    ps.leadMotion = 2
                    onMotionSame(st, tick)
                    return true
                }
                if (to18(vx, vy, vz, tmpI, tmpD)) {
                    ps.trailMotion = 3
                    ps.tvx = tmpI[0]; ps.tvy = tmpI[1]; ps.tvz = tmpI[2]
                    onMotion18(st, tmpI[0], tmpI[1], tmpI[2], vx, vy, vz, tick, 0)
                    return true
                }
            } else {
                // Either dataDef != -1 (after Data) or leadMotion != 0 (2nd Motion before Data): place in trailMotion.
                if (isZero) {
                    ps.trailMotion = 1
                    onMotionStill(st, tick)
                    return true
                }
                if (isSame) {
                    ps.trailMotion = 2
                    onMotionSame(st, tick)
                    return true
                }
                if (to18(vx, vy, vz, tmpI, tmpD)) {
                    ps.trailMotion = 3
                    ps.tvx = tmpI[0]; ps.tvy = tmpI[1]; ps.tvz = tmpI[2]
                    onMotion18(st, tmpI[0], tmpI[1], tmpI[2], vx, vy, vz, tick, 0)
                    return true
                }
            }
        }

        // 1. Exact zero velocity -> batch into pendingStills (or flush pendingSpawn first).
        if (isZero) {
            Mobs.flush()
            Stands.flush()
            if (pendingSpawn != null) flush()
            if (!pendingStills.isEmpty && pendingTick != tick) flush()
            if (pendingStills.isEmpty) pendingTick = tick
            onMotionStill(st, tick)
            pendingStills.add(st.slot)
            return true
        }

        flush()

        // 2. Exact repeat of previous velocity (2 bytes).
        if (isSame) {
            onMotionSame(st, tick)
            write(ProjSame(st.slot))
            return true
        }

        // 3. 1/8000 velocity-space physics (proj.vel / proj.vd1 / proj.vdiff / proj.v18).
        if (to18(vx, vy, vz, tmpI, tmpD)) {
            val asx = tmpI[0]; val asy = tmpI[1]; val asz = tmpI[2]
            if (st.hasMotion && st.has18 && hasPhysics(st.type)) {
                val res = searchPhysics18(st, tick, asx, asy, asz, vx, vy, vz)
                if (res != null) return true
            }
            onMotion18(st, asx, asy, asz, vx, vy, vz, tick, 0)
            write(ProjV18(st.slot, asx, asy, asz))
            return true
        }

        // 4. Fallback: exact LpVec3 velocity.
        onMotionRaw(st, vx, vy, vz, tick)
        write(ProjMotion(st.slot, doubleArrayOf(vx, vy, vz)))
        return true
    }

    private fun searchPhysics18(
        st: State,
        tick: Int,
        asx: Int, asy: Int, asz: Int,
        vx: Double, vy: Double, vz: Double,
    ): Unit? {
        val type = st.type
        val modes = modeCount18(type)
        val v18Cost = zzSize(asx) + zzSize(asy) + zzSize(asz)

        var bestVd1Hdr = -1
        var bestVd1Code = 0
        var bestVd1Steps = 0

        var bestDiffHdr = -1
        var bestDiffDx = 0; var bestDiffDy = 0; var bestDiffDz = 0
        var bestDiffCost = Int.MAX_VALUE
        var bestDiffSteps = 0

        val svx0 = st.svx; val svy0 = st.svy; val svz0 = st.svz
        val ax = st.ax; val ay = st.ay; val az = st.az

        for (mode in 0 until modes) {
            var x = svx0 / 8000.0
            var y = svy0 / 8000.0
            var z = svz0 / 8000.0
            val pinX = mode == 1 && (type === EntityTypes.ARROW || type === EntityTypes.SPECTRAL_ARROW) && abs(svx0) >= 31199
            val pinY = mode == 1 && (type === EntityTypes.ARROW || type === EntityTypes.SPECTRAL_ARROW) && abs(svy0) >= 31199
            val pinZ = mode == 1 && (type === EntityTypes.ARROW || type === EntityTypes.SPECTRAL_ARROW) && abs(svz0) >= 31199
            val isAirThenGround = mode == 2 && (type === EntityTypes.TNT || type === EntityTypes.ITEM)
            val groundF = if (type === EntityTypes.TNT) 0.686 else 0.588

            for (steps in 1..32) {
                var cx: Double; var cy: Double; var cz: Double
                if (isAirThenGround) {
                    // (steps - 1) air steps already in (x, z), now 1 ground step!
                    cx = x * groundF
                    cy = 0.0
                    cz = z * groundF
                    // Advance air state for next iteration
                    x *= DRAG_98; z *= DRAG_98
                } else {
                    when (type) {
                        EntityTypes.FALLING_BLOCK -> {
                            if (mode == 0) { y = (y - 0.04) * DRAG_98; x *= DRAG_98; z *= DRAG_98 }
                            else { x *= DRAG_98; z *= DRAG_98; y = 0.0 }
                        }
                        EntityTypes.TNT -> {
                            if (mode == 0) { y = (y - 0.04) * DRAG_98; x *= DRAG_98; z *= DRAG_98 }
                            else { x *= 0.686; z *= 0.686; y = 0.0 }
                        }
                        EntityTypes.ITEM -> {
                            if (mode == 0) { y = (y - 0.04) * DRAG_98; x *= DRAG_98; z *= DRAG_98 }
                            else { x *= 0.588; z *= 0.588; y = 0.0 }
                        }
                        EntityTypes.EXPERIENCE_ORB -> {
                            if (mode == 0) { y = (y - 0.03) * DRAG_98; x *= DRAG_98; z *= DRAG_98 }
                            else { x *= 0.588; z *= 0.588; y = 0.0 }
                        }
                        EntityTypes.ARROW, EntityTypes.SPECTRAL_ARROW -> {
                            if (mode == 2) { x *= 0.6; y = y * 0.6 - 0.05; z *= 0.6 }
                            else { x *= 0.99; y = y * 0.99 - 0.05; z *= 0.99 }
                        }
                        EntityTypes.ENDER_PEARL, EntityTypes.SNOWBALL, EntityTypes.EGG -> {
                            x *= 0.99; y = y * 0.99 - 0.03; z *= 0.99
                        }
                        EntityTypes.WITHER_SKULL, EntityTypes.FIREBALL, EntityTypes.SMALL_FIREBALL -> {
                            val f = if (mode == 0) DRAG_95 else DRAG_73
                            x = (x + ax) * f; y = (y + ay) * f; z = (z + az) * f
                        }
                    }
                    cx = x; cy = y; cz = z
                }

                val psx = if (pinX) svx0 else (cx * 8000.0).toInt().coerceIn(-31199, 31199)
                val psy = if (pinY) svy0 else (cy * 8000.0).toInt().coerceIn(-31199, 31199)
                val psz = if (pinZ) svz0 else (cz * 8000.0).toInt().coerceIn(-31199, 31199)

                val dx = asx - psx
                val dy = asy - psy
                val dz = asz - psz

                // Fast exact 0-error check (also catches LpVec3 equivalence within ±2 at scale >= 3)
                if (dx in -2..2 && dy in -2..2 && dz in -2..2) {
                    lpFrom18(psx, psy, psz, tmpD)
                    if (sameBits(tmpD[0], vx) && sameBits(tmpD[1], vy) && sameBits(tmpD[2], vz)) {
                        val hdr = ((steps - 1) and 31) or ((mode and 7) shl 5)
                        onMotion18(st, psx, psy, psz, vx, vy, vz, tick, if (isSkull(type)) steps else 0)
                        write(ProjVel(st.slot, hdr))
                        return Unit
                    }
                }

                if (bestVd1Hdr < 0 && dx in -1..1 && dy in -1..1 && dz in -1..1) {
                    bestVd1Hdr = ((steps - 1) and 31) or ((mode and 7) shl 5)
                    bestVd1Code = (dx + 1) * 9 + (dy + 1) * 3 + (dz + 1)
                    bestVd1Steps = steps
                } else if (bestVd1Hdr < 0) {
                    val c = 1 + zzSize(dx) + zzSize(dy) + zzSize(dz)
                    if (c < bestDiffCost && c < v18Cost) {
                        bestDiffCost = c
                        bestDiffHdr = ((steps - 1) and 31) or ((mode and 7) shl 5)
                        bestDiffDx = dx; bestDiffDy = dy; bestDiffDz = dz
                        bestDiffSteps = steps
                    }
                }
            }
        }

        if (bestVd1Hdr >= 0) {
            onMotion18(st, asx, asy, asz, vx, vy, vz, tick, if (isSkull(type)) bestVd1Steps else 0)
            write(ProjVd1(st.slot, bestVd1Hdr, bestVd1Code))
            return Unit
        }
        if (bestDiffHdr >= 0) {
            onMotion18(st, asx, asy, asz, vx, vy, vz, tick, if (isSkull(type)) bestDiffSteps else 0)
            write(ProjVdiff(st.slot, bestDiffHdr, bestDiffDx, bestDiffDy, bestDiffDz))
            return Unit
        }
        return null
    }

    fun move(p: ClientboundMoveEntityPacket): Boolean {
        val st = projOf(Peek.id(p)) ?: return false
        val d = p.getPositionDelta() as? VecDelta.Linear ?: return false
        val hasRot = p.hasRotation()
        var yaw = 0; var pitch = 0
        if (hasRot) {
            yaw = angle(p.getYRot())
            pitch = angle(p.getXRot())
            if (yaw == NO || pitch == NO) return false
        }

        flush()

        val g = if (p.isOnGround()) 1 else 0
        val dx = d.xa().toInt(); val dy = d.ya().toInt(); val dz = d.za().toInt()
        val tick = Encoder.tick
        onMove(st, dx, dy, dz, hasRot, if (hasRot) unpack(yaw) else 0f, if (hasRot) unpack(pitch) else 0f, tick)

        val exact32 = (dx and 127) == 0 && (dy and 127) == 0 && (dz and 127) == 0 &&
            (dx shr 7) in -128..127 && (dy shr 7) in -128..127 && (dz shr 7) in -128..127

        if (!hasRot) {
            if (dx == 0 && dy == 0 && dz == 0) write(ProjMnoop(st.slot, g))
            else if (exact32) write(ProjMstep32(st.slot, g, (dx shr 7) and 255, (dy shr 7) and 255, (dz shr 7) and 255))
            else write(ProjMstep(st.slot, g, dx, dy, dz))
            return true
        }
        if (dx == 0 && dy == 0 && dz == 0) write(ProjMturn(st.slot, g, yaw and 255, pitch and 255))
        else if (exact32) write(ProjMove32(st.slot, g, (dx shr 7) and 255, (dy shr 7) and 255, (dz shr 7) and 255, yaw and 255, pitch and 255))
        else write(ProjMove(st.slot, g, dx, dy, dz, yaw and 255, pitch and 255))
        return true
    }

    fun sync(p: ClientboundEntityPositionSyncPacket): Boolean {
        val st = projOf(p.id()) ?: return false
        if (p.position() !is PositionPath.Linear || !p.hasPosition() || !p.hasRotation()) return false

        flush()

        val e = p.position().endPosition()
        val ex = e.x; val ey = e.y; val ez = e.z
        val eyaw = p.yRot(); val epitch = p.xRot()
        val g = if (p.onGround()) 1 else 0
        val tick = Encoder.tick

        // Fast exact falling-block forms when XZ unchanged and yaw == pitch == 0f
        if (st.type === EntityTypes.FALLING_BLOCK &&
            sameBits(ex, st.x) && sameBits(ez, st.z) &&
            eyaw.toRawBits() == 0 && epitch.toRawBits() == 0
        ) {
            var ty = st.y
            var tvy = st.simVy
            for (k in 1..127) {
                tvy -= 0.04
                ty += tvy
                tvy *= DRAG_98
                if (sameBits(ty, ey)) {
                    onSyncFb(st, k, tick)
                    write(ProjSyncfb(st.slot, (k shl 1) or g))
                    return true
                }
            }
            val y32L = Math.round(ey * 32.0)
            if (y32L in Int.MIN_VALUE..Int.MAX_VALUE && sameBits(y32L.toInt() / 32.0, ey)) {
                onSyncY(st, ey, tick)
                write(ProjSyncy(st.slot, g, y32L.toInt()))
                return true
            }
        }

        // General physics-predicted bit-exact ordered residual Sync (proj.syncr)
        val dt = (tick - st.lastPosTick).coerceIn(0, 64)
        val axOrd = doubleToOrdered(ex)
        val ayOrd = doubleToOrdered(ey)
        val azOrd = doubleToOrdered(ez)
        val ayawOrd = floatToOrdered(eyaw)
        val apitchOrd = floatToOrdered(epitch)

        val nModes = syncModeCount(st.type, st.syncIdx)
        var bestCost = Int.MAX_VALUE
        var bestMode = 0
        var bestDx = 0L; var bestDy = 0L; var bestDz = 0L
        var bestDyaw = 0; var bestDpitch = 0

        for (mode in 0 until nModes) {
            predictSync(st, dt, mode, predPos, predRot)
            val dx = axOrd - doubleToOrdered(predPos[0])
            val dy = ayOrd - doubleToOrdered(predPos[1])
            val dz = azOrd - doubleToOrdered(predPos[2])
            val dyaw = ayawOrd - floatToOrdered(predRot[0])
            val dpitch = apitchOrd - floatToOrdered(predRot[1])
            val cost = leLongLen(dx) + leLongLen(dy) + leLongLen(dz) + leIntLen(dyaw) + leIntLen(dpitch)
            if (cost < bestCost) {
                bestCost = cost
                bestMode = mode
                bestDx = dx; bestDy = dy; bestDz = dz
                bestDyaw = dyaw; bestDpitch = dpitch
                if (cost == 0) break
            }
        }

        afterSyncGeneral(st, ex, ey, ez, eyaw, epitch, tick)
        write(ProjSyncr(st.slot, SyncRes(bestDx, bestDy, bestDz, bestDyaw, bestDpitch, g, bestMode)))
        return true
    }

    fun head(p: ClientboundRotateHeadPacket): Boolean {
        val id = Peek.id(p)
        val st = projOf(id) ?: return false
        val yaw = angle(p.getYHeadRot())
        if (yaw == NO) return false

        val isZero = yaw == 0 && p.getYHeadRot().toRawBits() == 0
        val ps = pendingSpawn
        if (isZero && ps != null && ps.entityId == id && ps.tick == Encoder.tick && ps.head0Count < 7) {
            ps.head0Count++
            return true
        }

        flush()

        if (isZero) write(ProjHead0(st.slot))
        else write(ProjHead(st.slot, yaw and 255))
        return true
    }

    fun data(e: Data): Boolean {
        val st = projOf(e.id) ?: return false
        if (e.values.any { it.index !in 0..255 || it.type !in 0..255 }) return false

        val ps = pendingSpawn
        val canAbsorb = ps != null && ps.entityId == e.id && ps.tick == Encoder.tick &&
            ps.dataDef == -1 && ps.trailMotion == 0 && ps.head0Count == 0

        if (canAbsorb) {
            // Emit any ItemDef/HeadDef/DataDef lines BEFORE proj.spawn without prematurely flushing pendingSpawn.
            val prevFlushing = flushing
            flushing = true
            val def: Int?
            val cur: Datas
            try {
                for (d in e.values) {
                    val v = d.value
                    if (v is Item) Items.ensure(v, ::write)
                }
                cur = Datas(
                    IntArray(e.values.size) { e.values[it].index },
                    IntArray(e.values.size) { e.values[it].type },
                    Array(e.values.size) { e.values[it].value },
                )
                def = DataDefs.ensure(cur, ::write)
            } finally {
                flushing = prevFlushing
            }
            if (def != null) {
                ps!!.dataDef = def
                return true
            }
            flush()
            write(ProjData(st.slot, cur))
            return true
        }

        flush()
        for (d in e.values) {
            val v = d.value
            if (v is Item) Items.ensure(v, ::write)
        }
        val cur = Datas(
            IntArray(e.values.size) { e.values[it].index },
            IntArray(e.values.size) { e.values[it].type },
            Array(e.values.size) { e.values[it].value },
        )
        val def = DataDefs.ensure(cur, ::write)
        if (def != null) write(ProjDatad(st.slot, def))
        else write(ProjData(st.slot, cur))
        return true
    }

    fun power(p: ClientboundProjectilePowerPacket): Boolean {
        val st = projOf(p.getId()) ?: return false
        flush()
        write(ProjPower(st.slot, p.getAccelerationPower()))
        return true
    }

    fun entityEvent(p: ClientboundEntityEventPacket): Boolean {
        val st = projOf(Peek.id(p)) ?: return false
        flush()
        write(ProjEvent(st.slot, p.getEventId().toInt() and 255))
        return true
    }

    // Called per ID inside Mobs.gone; batched out via flushOut().
    fun removeOne(id: Int): Boolean {
        val st = active.get(id) ?: return false
        flush()
        active.remove(id)
        pendingOut.add(st.slot)
        freeSlots.add(st.slot)
        return true
    }

    fun flushOut() {
        if (!pendingOut.isEmpty) {
            flush()
            write(ProjOut(pendingOut.toIntArray()))
            pendingOut.clear()
        }
    }

    private fun projOf(id: Int): State? = if (!Rooms.on) null else active.get(id)

    // --- Shared lockstep state update helpers ---

    private fun onMotionStill(s: State, tick: Int) {
        s.vx = 0.0; s.vy = 0.0; s.vz = 0.0
        s.svx = 0; s.svy = 0; s.svz = 0
        s.has18 = true; s.hasMotion = true
        s.lastVelTick = tick
        s.skullAge = 0
        if (s.lastPosTick == tick) {
            s.prevSyncVx = 0.0; s.prevSyncVy = 0.0; s.prevSyncVz = 0.0
        }
    }

    private fun onMotionSame(s: State, tick: Int) {
        s.lastVelTick = tick
    }

    private fun onMotion18(s: State, svx: Int, svy: Int, svz: Int, vx: Double, vy: Double, vz: Double, tick: Int, skullSteps: Int) {
        s.vx = vx; s.vy = vy; s.vz = vz
        s.svx = svx; s.svy = svy; s.svz = svz
        s.has18 = true; s.hasMotion = true
        if (skullSteps > 0) s.skullAge += skullSteps
        else if (isSkull(s.type)) s.skullAge += (tick - s.lastVelTick).coerceAtLeast(0)
        s.lastVelTick = tick
        if (s.lastPosTick == tick || (s.syncIdx == 0 && s.prevSyncVx == 0.0 && s.prevSyncVy == 0.0 && s.prevSyncVz == 0.0)) {
            s.prevSyncVx = vx; s.prevSyncVy = vy; s.prevSyncVz = vz
        }
    }

    private fun onMotionRaw(s: State, vx: Double, vy: Double, vz: Double, tick: Int) {
        s.vx = vx; s.vy = vy; s.vz = vz
        s.has18 = false; s.hasMotion = true
        if (isSkull(s.type)) s.skullAge += (tick - s.lastVelTick).coerceAtLeast(0)
        s.lastVelTick = tick
        if (s.lastPosTick == tick || (s.syncIdx == 0 && s.prevSyncVx == 0.0 && s.prevSyncVy == 0.0 && s.prevSyncVz == 0.0)) {
            s.prevSyncVx = vx; s.prevSyncVy = vy; s.prevSyncVz = vz
        }
    }

    private fun onMove(s: State, dx: Int, dy: Int, dz: Int, turned: Boolean, yaw: Float, pitch: Float, tick: Int) {
        s.x += dx / 4096.0
        s.y += dy / 4096.0
        s.z += dz / 4096.0
        if (turned) { s.yaw = yaw; s.pitch = pitch }
        s.lastPosTick = tick
    }

    private fun onSyncFb(s: State, k: Int, tick: Int) {
        var ty = s.y; var tvy = s.simVy
        for (i in 0 until k) {
            tvy -= 0.04
            ty += tvy
            tvy *= DRAG_98
        }
        s.y = ty; s.simVy = tvy
        s.yaw = 0f; s.pitch = 0f
        s.lastPosTick = tick; s.syncIdx++
        s.prevSyncVx = s.vx; s.prevSyncVy = s.vy; s.prevSyncVz = s.vz
    }

    private fun onSyncY(s: State, y: Double, tick: Int) {
        s.y = y; s.simVy = 0.0
        s.yaw = 0f; s.pitch = 0f
        s.lastPosTick = tick; s.syncIdx++
        s.prevSyncVx = s.vx; s.prevSyncVy = s.vy; s.prevSyncVz = s.vz
    }

    private fun afterSyncGeneral(s: State, ex: Double, ey: Double, ez: Double, eyaw: Float, epitch: Float, tick: Int) {
        val prevX = s.x; val prevY = s.y; val prevZ = s.z
        if (isSkull(s.type)) {
            if (s.syncIdx >= 1) {
                val a1 = s.prevSyncAge.coerceIn(0, 128)
                val a2 = s.skullAge.coerceIn(a1, 128)
                val c = sumSkullCv(a1, a2)
                if (c > 0.5) {
                    s.ax = (ex - prevX) / c
                    s.ay = (ey - prevY) / c
                    s.az = (ez - prevZ) / c
                }
            }
            s.prevSyncAge = s.skullAge
        }
        s.x = ex; s.y = ey; s.z = ez
        s.yaw = eyaw; s.pitch = epitch
        s.lastPosTick = tick; s.syncIdx++
        s.prevSyncVx = s.vx; s.prevSyncVy = s.vy; s.prevSyncVz = s.vz
        if (s.type === EntityTypes.FALLING_BLOCK) s.simVy = s.vy
    }

    // --- Shared 1/8000 physics & Sync prediction ---

    private fun modeCount18(type: EntityType<*>): Int = when (type) {
        EntityTypes.FALLING_BLOCK, EntityTypes.EXPERIENCE_ORB,
        EntityTypes.WITHER_SKULL, EntityTypes.FIREBALL, EntityTypes.SMALL_FIREBALL -> 2
        EntityTypes.TNT, EntityTypes.ITEM, EntityTypes.ARROW, EntityTypes.SPECTRAL_ARROW -> 3
        EntityTypes.ENDER_PEARL, EntityTypes.SNOWBALL, EntityTypes.EGG -> 1
        else -> 0
    }

    private fun step18(
        type: EntityType<*>,
        svx0: Int, svy0: Int, svz0: Int,
        ax: Double, ay: Double, az: Double,
        steps: Int, mode: Int,
        out: IntArray,
    ) {
        var x = svx0 / 8000.0
        var y = svy0 / 8000.0
        var z = svz0 / 8000.0
        val pinX = mode == 1 && (type === EntityTypes.ARROW || type === EntityTypes.SPECTRAL_ARROW) && abs(svx0) >= 31199
        val pinY = mode == 1 && (type === EntityTypes.ARROW || type === EntityTypes.SPECTRAL_ARROW) && abs(svy0) >= 31199
        val pinZ = mode == 1 && (type === EntityTypes.ARROW || type === EntityTypes.SPECTRAL_ARROW) && abs(svz0) >= 31199
        when (type) {
            EntityTypes.FALLING_BLOCK -> {
                if (mode == 0) {
                    for (i in 0 until steps) { y = (y - 0.04) * DRAG_98; x *= DRAG_98; z *= DRAG_98 }
                } else {
                    for (i in 0 until steps) { x *= DRAG_98; z *= DRAG_98 }
                    y = 0.0
                }
            }
            EntityTypes.TNT -> {
                when (mode) {
                    0 -> for (i in 0 until steps) { y = (y - 0.04) * DRAG_98; x *= DRAG_98; z *= DRAG_98 }
                    1 -> { for (i in 0 until steps) { x *= 0.686; z *= 0.686 }; y = 0.0 }
                    else -> { for (i in 0 until steps - 1) { x *= DRAG_98; z *= DRAG_98 }; x *= 0.686; z *= 0.686; y = 0.0 }
                }
            }
            EntityTypes.ITEM -> {
                when (mode) {
                    0 -> for (i in 0 until steps) { y = (y - 0.04) * DRAG_98; x *= DRAG_98; z *= DRAG_98 }
                    1 -> { for (i in 0 until steps) { x *= 0.588; z *= 0.588 }; y = 0.0 }
                    else -> { for (i in 0 until steps - 1) { x *= DRAG_98; z *= DRAG_98 }; x *= 0.588; z *= 0.588; y = 0.0 }
                }
            }
            EntityTypes.EXPERIENCE_ORB -> {
                if (mode == 0) {
                    for (i in 0 until steps) { y = (y - 0.03) * DRAG_98; x *= DRAG_98; z *= DRAG_98 }
                } else {
                    for (i in 0 until steps) { x *= 0.588; z *= 0.588 }
                    y = 0.0
                }
            }
            EntityTypes.ARROW, EntityTypes.SPECTRAL_ARROW -> {
                if (mode == 2) {
                    for (i in 0 until steps) { x *= 0.6; y = y * 0.6 - 0.05; z *= 0.6 }
                } else {
                    for (i in 0 until steps) { x *= 0.99; y = y * 0.99 - 0.05; z *= 0.99 }
                }
            }
            EntityTypes.ENDER_PEARL, EntityTypes.SNOWBALL, EntityTypes.EGG -> {
                for (i in 0 until steps) { x *= 0.99; y = y * 0.99 - 0.03; z *= 0.99 }
            }
            EntityTypes.WITHER_SKULL, EntityTypes.FIREBALL, EntityTypes.SMALL_FIREBALL -> {
                val f = if (mode == 0) DRAG_95 else DRAG_73
                for (i in 0 until steps) { x = (x + ax) * f; y = (y + ay) * f; z = (z + az) * f }
            }
        }
        out[0] = if (pinX) svx0 else (x * 8000.0).toInt().coerceIn(-31199, 31199)
        out[1] = if (pinY) svy0 else (y * 8000.0).toInt().coerceIn(-31199, 31199)
        out[2] = if (pinZ) svz0 else (z * 8000.0).toInt().coerceIn(-31199, 31199)
    }

    private fun syncModeCount(type: EntityType<*>, syncIdx: Int): Int = when (type) {
        EntityTypes.FALLING_BLOCK -> 6
        EntityTypes.TNT -> 4
        EntityTypes.ARROW, EntityTypes.SPECTRAL_ARROW -> if (syncIdx == 0) 4 else 6
        EntityTypes.WITHER_SKULL, EntityTypes.FIREBALL, EntityTypes.SMALL_FIREBALL -> if (syncIdx == 0) 3 else 4
        EntityTypes.EXPERIENCE_ORB, EntityTypes.ITEM -> 4
        else -> 2
    }

    private fun simSkullRot(yaw0: Float, pitch0: Float, ax: Double, ay: Double, az: Double, steps: Int, outRot: FloatArray) {
        var yaw = yaw0
        var pitch = pitch0
        val f1 = sqrt(ax * ax + az * az).toFloat()
        val tyaw = (atan2(az, ax) * 180.0 / PI).toFloat() + 90.0f
        val tpitch = (atan2(f1.toDouble(), ay) * 180.0 / PI).toFloat() - 90.0f
        for (i in 0 until steps) {
            var py = yaw
            var pp = pitch
            while (tpitch - pp < -180.0f) pp -= 360.0f
            while (tpitch - pp >= 180.0f) pp += 360.0f
            while (tyaw - py < -180.0f) py -= 360.0f
            while (tyaw - py >= 180.0f) py += 360.0f
            pitch = pp + (tpitch - pp) * 0.2f
            yaw = py + (tyaw - py) * 0.2f
        }
        outRot[0] = yaw
        outRot[1] = pitch
    }

    private fun predictSync(s: State, dt: Int, mode: Int, outPos: DoubleArray, outRot: FloatArray) {
        val type = s.type
        when (type) {
            EntityTypes.FALLING_BLOCK -> {
                outRot[0] = 0f; outRot[1] = 0f
                when (mode) {
                    1 -> { outPos[0] = s.x; outPos[1] = s.y; outPos[2] = s.z }
                    2 -> {
                        var px = s.x; var py = s.y; var pz = s.z
                        var vx = s.prevSyncVx / DRAG_98; var vy = s.prevSyncVy / DRAG_98 + 0.04; var vz = s.prevSyncVz / DRAG_98
                        for (i in 0 until dt) { vy -= 0.04; px += vx; py += vy; pz += vz; vx *= DRAG_98; vy *= DRAG_98; vz *= DRAG_98 }
                        outPos[0] = px; outPos[1] = py; outPos[2] = pz
                    }
                    3 -> {
                        var py = s.y; var vy = s.simVy
                        for (i in 0 until dt) { vy -= 0.04; py += vy; vy *= DRAG_98 }
                        outPos[0] = s.x; outPos[1] = py; outPos[2] = s.z
                    }
                    else -> {
                        val n = when (mode) { 4 -> dt + 1; 5 -> (dt - 1).coerceAtLeast(0); else -> dt }
                        var px = s.x; var py = s.y; var pz = s.z
                        var vx = s.prevSyncVx; var vy = s.prevSyncVy; var vz = s.prevSyncVz
                        for (i in 0 until n) { vy -= 0.04; px += vx; py += vy; pz += vz; vx *= DRAG_98; vy *= DRAG_98; vz *= DRAG_98 }
                        outPos[0] = px; outPos[1] = py; outPos[2] = pz
                    }
                }
            }
            EntityTypes.TNT -> {
                outRot[0] = 0f; outRot[1] = 0f
                when (mode) {
                    1 -> { outPos[0] = s.x; outPos[1] = s.y; outPos[2] = s.z }
                    2 -> {
                        var px = s.x; var pz = s.z
                        var vx = s.prevSyncVx; var vz = s.prevSyncVz
                        for (i in 0 until dt) { px += vx; pz += vz; vx *= 0.686; vz *= 0.686 }
                        outPos[0] = px; outPos[1] = s.y; outPos[2] = pz
                    }
                    else -> {
                        val n = if (mode == 3) dt + 1 else dt
                        var px = s.x; var py = s.y; var pz = s.z
                        var vx = s.prevSyncVx; var vy = s.prevSyncVy; var vz = s.prevSyncVz
                        for (i in 0 until n) { vy -= 0.04; px += vx; py += vy; pz += vz; vx *= DRAG_98; vy *= DRAG_98; vz *= DRAG_98 }
                        outPos[0] = px; outPos[1] = py; outPos[2] = pz
                    }
                }
            }
            EntityTypes.ARROW, EntityTypes.SPECTRAL_ARROW -> {
                if (s.syncIdx == 0) {
                    val vx0 = if (dt == 0) s.vx else s.vx / 0.99
                    val vy0 = if (dt == 0) s.vy else (s.vy + 0.05) / 0.99
                    val vz0 = if (dt == 0) s.vz else s.vz / 0.99
                    when (mode) {
                        0 -> {
                            val add = if (dt == 0) 0.0 else 1.0
                            outPos[0] = s.x + 0.015625 + add * vx0
                            outPos[1] = s.y + 0.015625 + add * vy0
                            outPos[2] = s.z + 0.015625 + add * vz0
                            outRot[0] = (atan2(vx0, vz0) * 180.0 / PI).toFloat()
                            outRot[1] = (atan2(vy0, hypot(vx0, vz0)) * 180.0 / PI).toFloat()
                        }
                        1 -> {
                            val add = if (dt == 0) 0.0 else 1.0
                            outPos[0] = s.x + add * vx0
                            outPos[1] = s.y + add * vy0
                            outPos[2] = s.z + add * vz0
                            outRot[0] = (atan2(vx0, vz0) * 180.0 / PI).toFloat()
                            outRot[1] = (atan2(vy0, hypot(vx0, vz0)) * 180.0 / PI).toFloat()
                        }
                        2 -> {
                            outPos[0] = s.x; outPos[1] = s.y; outPos[2] = s.z
                            outRot[0] = s.yaw; outRot[1] = s.pitch
                        }
                        else -> {
                            var px = s.x + 0.015625; var py = s.y + 0.015625; var pz = s.z + 0.015625
                            var vx = s.prevSyncVx; var vy = s.prevSyncVy; var vz = s.prevSyncVz
                            for (i in 0 until dt) { px += vx; py += vy; pz += vz; vx *= 0.99; vy = vy * 0.99 - 0.05; vz *= 0.99 }
                            outPos[0] = px; outPos[1] = py; outPos[2] = pz
                            outRot[0] = (atan2(s.vx, s.vz) * 180.0 / PI).toFloat()
                            outRot[1] = (atan2(s.vy, hypot(s.vx, s.vz)) * 180.0 / PI).toFloat()
                        }
                    }
                } else {
                    outRot[0] = s.yaw
                    when (mode) {
                        1 -> {
                            outPos[0] = s.x; outPos[1] = s.y; outPos[2] = s.z
                            outRot[1] = s.pitch
                        }
                        2 -> {
                            var px = s.x; var py = s.y; var pz = s.z
                            var vx = s.prevSyncVx; var vy = s.prevSyncVy; var vz = s.prevSyncVz
                            for (i in 0 until dt) { px += vx; py += vy; pz += vz; vx *= 0.99; vy = vy * 0.99 - 0.05; vz *= 0.99 }
                            outPos[0] = px; outPos[1] = py; outPos[2] = pz
                            outRot[1] = (atan2(vy, hypot(vx, vz)) * 180.0 / PI).toFloat()
                        }
                        4 -> {
                            outPos[0] = s.x + s.prevSyncVx; outPos[1] = s.y + s.prevSyncVy; outPos[2] = s.z + s.prevSyncVz
                            outRot[1] = s.pitch
                        }
                        5 -> {
                            var px = s.x; var py = s.y; var pz = s.z
                            var vx = s.prevSyncVx; var vy = s.prevSyncVy; var vz = s.prevSyncVz
                            for (i in 0 until 2) { px += vx; py += vy; pz += vz; vx *= 0.99; vy = vy * 0.99 - 0.05; vz *= 0.99 }
                            outPos[0] = px; outPos[1] = py; outPos[2] = pz
                            outRot[1] = (atan2(s.vy, hypot(s.vx, s.vz)) * 180.0 / PI).toFloat()
                        }
                        else -> {
                            // mode 0 & mode 3: (dt - 1) free-flight steps + partial step (s.vx, s.vy, s.vz)
                            var px = s.x; var py = s.y; var pz = s.z
                            var vx = s.prevSyncVx; var vy = s.prevSyncVy; var vz = s.prevSyncVz
                            val full = (dt - 1).coerceAtLeast(0)
                            for (i in 0 until full) { px += vx; py += vy; pz += vz; vx *= 0.99; vy = vy * 0.99 - 0.05; vz *= 0.99 }
                            if (dt >= 1) { px += s.vx; py += s.vy; pz += s.vz }
                            outPos[0] = px; outPos[1] = py; outPos[2] = pz
                            outRot[1] = if (mode == 3) s.pitch else (atan2(s.vy, hypot(s.vx, s.vz)) * 180.0 / PI).toFloat()
                        }
                    }
                }
            }
            EntityTypes.WITHER_SKULL, EntityTypes.FIREBALL, EntityTypes.SMALL_FIREBALL -> {
                if (s.syncIdx == 0) {
                    val age = s.skullAge.coerceIn(0, 128)
                    val c = sumSkullCv(0, age)
                    when (mode) {
                        0 -> {
                            outPos[0] = s.x + 0.015625 + c * s.ax
                            outPos[1] = s.y + 0.015625 + c * s.ay
                            outPos[2] = s.z + 0.015625 + c * s.az
                            simSkullRot(s.yaw, s.pitch, s.ax, s.ay, s.az, age, outRot)
                        }
                        1 -> {
                            outPos[0] = s.x + c * s.ax
                            outPos[1] = s.y + c * s.ay
                            outPos[2] = s.z + c * s.az
                            simSkullRot(s.yaw, s.pitch, s.ax, s.ay, s.az, age, outRot)
                        }
                        else -> {
                            outPos[0] = s.x; outPos[1] = s.y; outPos[2] = s.z
                            outRot[0] = s.yaw; outRot[1] = s.pitch
                        }
                    }
                } else {
                    when (mode) {
                        1 -> {
                            outPos[0] = s.x; outPos[1] = s.y; outPos[2] = s.z
                            outRot[0] = s.yaw; outRot[1] = s.pitch
                        }
                        2 -> {
                            val a1 = s.prevSyncAge.coerceIn(0, 128)
                            val a2 = (a1 + dt).coerceIn(a1, 128)
                            val c = sumSkullCv(a1, a2)
                            outPos[0] = s.x + c * s.ax; outPos[1] = s.y + c * s.ay; outPos[2] = s.z + c * s.az
                            simSkullRot(s.yaw, s.pitch, s.ax, s.ay, s.az, dt, outRot)
                        }
                        3 -> {
                            val a1 = (s.prevSyncAge - 1).coerceIn(0, 128)
                            val a2 = (s.skullAge - 1).coerceIn(a1, 128)
                            val c = sumSkullCv(a1, a2)
                            outPos[0] = s.x + c * s.ax; outPos[1] = s.y + c * s.ay; outPos[2] = s.z + c * s.az
                            simSkullRot(s.yaw, s.pitch, s.ax, s.ay, s.az, (a2 - a1).coerceIn(0, 64), outRot)
                        }
                        else -> {
                            val a1 = s.prevSyncAge.coerceIn(0, 128)
                            val a2 = s.skullAge.coerceIn(a1, 128)
                            val c = sumSkullCv(a1, a2)
                            outPos[0] = s.x + c * s.ax; outPos[1] = s.y + c * s.ay; outPos[2] = s.z + c * s.az
                            simSkullRot(s.yaw, s.pitch, s.ax, s.ay, s.az, (a2 - a1).coerceIn(0, 64), outRot)
                        }
                    }
                }
            }
            EntityTypes.EXPERIENCE_ORB, EntityTypes.ITEM -> {
                outRot[0] = s.yaw; outRot[1] = 0f
                val grav = if (type === EntityTypes.EXPERIENCE_ORB) 0.03 else 0.04
                when (mode) {
                    1 -> { outPos[0] = s.x; outPos[1] = s.y; outPos[2] = s.z }
                    2 -> {
                        var px = s.x; var pz = s.z
                        var vx = s.prevSyncVx; var vz = s.prevSyncVz
                        for (i in 0 until dt) { px += vx; pz += vz; vx *= 0.588; vz *= 0.588 }
                        outPos[0] = px; outPos[1] = s.y; outPos[2] = pz
                    }
                    3 -> {
                        var px = s.x; var pz = s.z
                        var vx = s.prevSyncVx; var vz = s.prevSyncVz
                        for (i in 0 until dt) { px += vx; pz += vz; vx *= DRAG_98; vz *= DRAG_98 }
                        outPos[0] = px; outPos[1] = s.y; outPos[2] = pz
                    }
                    else -> {
                        var px = s.x; var py = s.y; var pz = s.z
                        var vx = s.prevSyncVx; var vy = s.prevSyncVy; var vz = s.prevSyncVz
                        for (i in 0 until dt) { vy -= grav; px += vx; py += vy; pz += vz; vx *= DRAG_98; vy *= DRAG_98; vz *= DRAG_98 }
                        outPos[0] = px; outPos[1] = py; outPos[2] = pz
                    }
                }
            }
            else -> {
                outRot[0] = s.yaw; outRot[1] = s.pitch
                if (mode == 1) {
                    outPos[0] = s.x; outPos[1] = s.y; outPos[2] = s.z
                } else {
                    var px = s.x; var py = s.y; var pz = s.z
                    var vx = s.prevSyncVx; var vy = s.prevSyncVy; var vz = s.prevSyncVz
                    val isThrown = type === EntityTypes.ENDER_PEARL || type === EntityTypes.SNOWBALL || type === EntityTypes.EGG
                    for (i in 0 until dt) {
                        px += vx; py += vy; pz += vz
                        if (isThrown) { vx *= 0.99; vy = vy * 0.99 - 0.03; vz *= 0.99 }
                    }
                    outPos[0] = px; outPos[1] = py; outPos[2] = pz
                }
            }
        }
    }

    // --- Low-level LpVec3, 1/8000, IEEE-754 ordered & length helpers ---

    private fun lpPackUnit(d: Double): Int = Math.round((d * 0.5 + 0.5) * MAX_Q).toInt()
    private fun lpUnpack(q: Int, sd: Double): Double = (minOf(q and 32767, 32766).toDouble() * 2.0 / MAX_Q - 1.0) * sd

    private fun lpFrom18(svx: Int, svy: Int, svz: Int, out: DoubleArray) {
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

    private fun to18(vx: Double, vy: Double, vz: Double, out: IntArray, tmp: DoubleArray): Boolean {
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

    private fun doubleToOrdered(d: Double): Long {
        val b = java.lang.Double.doubleToRawLongBits(d)
        return if (b < 0) b.inv() else b xor Long.MIN_VALUE
    }

    private fun orderedToDouble(o: Long): Double {
        val b = if (o >= 0) o.inv() else o xor Long.MIN_VALUE
        return java.lang.Double.longBitsToDouble(b)
    }

    private fun floatToOrdered(f: Float): Int {
        val b = f.toRawBits()
        return if (b < 0) b.inv() else b xor Int.MIN_VALUE
    }

    private fun orderedToFloat(o: Int): Float {
        val b = if (o >= 0) o.inv() else o xor Int.MIN_VALUE
        return Float.fromBits(b)
    }

    private fun leLongLen(v: Long): Int {
        if (v == 0L) return 0
        for (k in 1..7) {
            val shift = (8 - k) * 8
            if ((v shl shift) shr shift == v) return k
        }
        return 8
    }

    private fun leIntLen(v: Int): Int {
        if (v == 0) return 0
        for (k in 1..3) {
            val shift = (4 - k) * 8
            if ((v shl shift) shr shift == v) return k
        }
        return 4
    }

    private fun zzSize(v: Int): Int {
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

    private fun write(l: Line) = writeAt(Encoder.tick, l)

    private fun writeAt(tick: Int, l: Line) {
        Log.write(tick, l)
        stats?.let { s ->
            s.merge("proj: lines " + l.formName, 1, Int::plus)
            s.merge("proj: bytes " + l.formName, Log.bytes, Int::plus)
            s.merge("proj: bytes", Log.bytes, Int::plus)
        }
    }

    private fun angle(a: Float): Int {
        val k = Math.round(a * 256f / 360f)
        return if (k in -128..127 && unpack(k).toRawBits() == a.toRawBits()) k else NO
    }

    private fun unpack(b: Int) = b.toByte() * 360 / 256.0f

    // Expands proj.* log lines back into exact MC events (entity id = -200000 - slot) for verification.
    class Reader {
        private val states = Int2ObjectOpenHashMap<State>()
        private val tmpD = DoubleArray(3)
        private val tmpI = IntArray(3)
        private val predPos = DoubleArray(3)
        private val predRot = FloatArray(2)
        private var prevSpawnX32 = 0
        private var prevSpawnY32 = 0
        private var prevSpawnZ32 = 0
        private val prevSpawnData = IntArray(PROJ_TYPES.size)

        fun reset() {
            states.clear()
            prevSpawnX32 = 0; prevSpawnY32 = 0; prevSpawnZ32 = 0
            prevSpawnData.fill(0)
        }

        fun expand(tick: Int, l: Line, into: MutableList<Event>) {
            when (l) {
                is ProjSpawn -> {
                    val s = l.s
                    val t = PROJ_TYPES[s.kindIdx]
                    val absX32 = if (s.deltaSameTick) prevSpawnX32 + s.x32 else s.x32
                    val absY32 = if (s.deltaSameTick) prevSpawnY32 + s.y32 else s.y32
                    val absZ32 = if (s.deltaSameTick) prevSpawnZ32 + s.z32 else s.z32
                    val spawnData = if (s.diffSpawnData) s.spawnData else prevSpawnData[s.kindIdx]
                    prevSpawnX32 = absX32; prevSpawnY32 = absY32; prevSpawnZ32 = absZ32
                    prevSpawnData[s.kindIdx] = spawnData

                    val x = absX32 / 32.0; val y = absY32 / 32.0; val z = absZ32 / 32.0
                    val yawF = if (s.hasRot) unpack(s.yaw) else 0f
                    val pitchF = if (s.hasRot) unpack(s.pitch) else 0f
                    if (s.hasVel) lpFrom18(s.svx, s.svy, s.svz, tmpD) else { tmpD[0] = 0.0; tmpD[1] = 0.0; tmpD[2] = 0.0 }
                    val vx = tmpD[0]; val vy = tmpD[1]; val vz = tmpD[2]

                    val st = State(
                        s.slot, t, x, y, z, yawF, pitchF, tick, tick,
                        vx, vy, vz, s.svx, s.svy, s.svz, true, s.hasVel,
                    )
                    states.put(s.slot, st)

                    val eid = -200000 - s.slot
                    val type = BuiltInRegistries.ENTITY_TYPE.getKey(t).toString()
                    into += Spawn(eid, java.util.UUID(0L, s.slot.toLong()), type, x, y, z, vx, vy, vz, pitchF, yawF, 0f, spawnData)

                    when (s.leadMotion) {
                        1 -> { onMotionStill(st, tick); into += Motion(eid, 0.0, 0.0, 0.0) }
                        2 -> { onMotionSame(st, tick); into += Motion(eid, st.vx, st.vy, st.vz) }
                    }
                    if (s.dataDef >= 0) {
                        val d = DataDefs.byIndex(s.dataDef)
                        into += Data(eid, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                    }
                    when (s.trailMotion) {
                        1 -> { onMotionStill(st, tick); into += Motion(eid, 0.0, 0.0, 0.0) }
                        2 -> { onMotionSame(st, tick); into += Motion(eid, st.vx, st.vy, st.vz) }
                        3 -> {
                            lpFrom18(s.tvx, s.tvy, s.tvz, tmpD)
                            onMotion18(st, s.tvx, s.tvy, s.tvz, tmpD[0], tmpD[1], tmpD[2], tick, 0)
                            into += Motion(eid, tmpD[0], tmpD[1], tmpD[2])
                        }
                    }
                    for (i in 0 until s.head0Count) into += Head(eid, 0f)
                }
                is ProjNew -> {
                    val t = BuiltInRegistries.ENTITY_TYPE.byId(l.kind)
                    val yawF = unpack(l.yaw); val pitchF = unpack(l.pitch)
                    states.put(l.id, State(l.id, t, l.x, l.y, l.z, yawF, pitchF, tick, tick, 0.0, 0.0, 0.0, 0, 0, 0, true, false))
                    val type = BuiltInRegistries.ENTITY_TYPE.getKey(t).toString()
                    into += Spawn(-200000 - l.id, java.util.UUID(0L, l.id.toLong()), type, l.x, l.y, l.z, 0.0, 0.0, 0.0,
                        pitchF, yawF, unpack(l.head), l.data)
                }
                is ProjNewv -> {
                    val t = BuiltInRegistries.ENTITY_TYPE.byId(l.kind)
                    val yawF = unpack(l.yaw); val pitchF = unpack(l.pitch)
                    val ok18 = to18(l.v[0], l.v[1], l.v[2], tmpI, tmpD)
                    states.put(
                        l.id,
                        State(
                            l.id, t, l.x, l.y, l.z, yawF, pitchF, tick, tick,
                            l.v[0], l.v[1], l.v[2],
                            if (ok18) tmpI[0] else 0, if (ok18) tmpI[1] else 0, if (ok18) tmpI[2] else 0,
                            ok18, true,
                        )
                    )
                    val type = BuiltInRegistries.ENTITY_TYPE.getKey(t).toString()
                    into += Spawn(-200000 - l.id, java.util.UUID(0L, l.id.toLong()), type, l.x, l.y, l.z, l.v[0], l.v[1], l.v[2],
                        pitchF, yawF, unpack(l.head), l.data)
                }
                is ProjStill -> {
                    states.get(l.id)?.let { onMotionStill(it, tick) }
                    into += Motion(-200000 - l.id, 0.0, 0.0, 0.0)
                }
                is ProjStills -> {
                    for (slot in l.ids) {
                        states.get(slot)?.let { onMotionStill(it, tick) }
                        into += Motion(-200000 - slot, 0.0, 0.0, 0.0)
                    }
                }
                is ProjSame -> {
                    val s = states.get(l.id)!!
                    onMotionSame(s, tick)
                    into += Motion(-200000 - l.id, s.vx, s.vy, s.vz)
                }
                is ProjVel -> {
                    val s = states.get(l.id)!!
                    val steps = (l.hdr and 31) + 1
                    val mode = (l.hdr ushr 5) and 7
                    step18(s.type, s.svx, s.svy, s.svz, s.ax, s.ay, s.az, steps, mode, tmpI)
                    lpFrom18(tmpI[0], tmpI[1], tmpI[2], tmpD)
                    onMotion18(s, tmpI[0], tmpI[1], tmpI[2], tmpD[0], tmpD[1], tmpD[2], tick, if (isSkull(s.type)) steps else 0)
                    into += Motion(-200000 - l.id, tmpD[0], tmpD[1], tmpD[2])
                }
                is ProjVd1 -> {
                    val s = states.get(l.id)!!
                    val steps = (l.hdr and 31) + 1
                    val mode = (l.hdr ushr 5) and 7
                    step18(s.type, s.svx, s.svy, s.svz, s.ax, s.ay, s.az, steps, mode, tmpI)
                    val code = l.d
                    val dx = code / 9 - 1
                    val dy = (code / 3) % 3 - 1
                    val dz = code % 3 - 1
                    val sx = tmpI[0] + dx; val sy = tmpI[1] + dy; val sz = tmpI[2] + dz
                    lpFrom18(sx, sy, sz, tmpD)
                    onMotion18(s, sx, sy, sz, tmpD[0], tmpD[1], tmpD[2], tick, if (isSkull(s.type)) steps else 0)
                    into += Motion(-200000 - l.id, tmpD[0], tmpD[1], tmpD[2])
                }
                is ProjVdiff -> {
                    val s = states.get(l.id)!!
                    val steps = (l.hdr and 31) + 1
                    val mode = (l.hdr ushr 5) and 7
                    step18(s.type, s.svx, s.svy, s.svz, s.ax, s.ay, s.az, steps, mode, tmpI)
                    val sx = tmpI[0] + l.dx; val sy = tmpI[1] + l.dy; val sz = tmpI[2] + l.dz
                    lpFrom18(sx, sy, sz, tmpD)
                    onMotion18(s, sx, sy, sz, tmpD[0], tmpD[1], tmpD[2], tick, if (isSkull(s.type)) steps else 0)
                    into += Motion(-200000 - l.id, tmpD[0], tmpD[1], tmpD[2])
                }
                is ProjV18 -> {
                    val s = states.get(l.id)!!
                    lpFrom18(l.vx, l.vy, l.vz, tmpD)
                    onMotion18(s, l.vx, l.vy, l.vz, tmpD[0], tmpD[1], tmpD[2], tick, 0)
                    into += Motion(-200000 - l.id, tmpD[0], tmpD[1], tmpD[2])
                }
                is ProjMotion -> {
                    states.get(l.id)?.let { onMotionRaw(it, l.v[0], l.v[1], l.v[2], tick) }
                    into += Motion(-200000 - l.id, l.v[0], l.v[1], l.v[2])
                }
                is ProjSyncfb -> {
                    val s = states.get(l.id)!!
                    val k = l.kg ushr 1
                    val g = (l.kg and 1) == 1
                    onSyncFb(s, k, tick)
                    into += Sync(-200000 - l.id, s.x, s.y, s.z, null, null, 0f, 0f, true, true, g)
                }
                is ProjSyncy -> {
                    val s = states.get(l.id)!!
                    val y = l.y32 / 32.0
                    onSyncY(s, y, tick)
                    into += Sync(-200000 - l.id, s.x, y, s.z, null, null, 0f, 0f, true, true, l.ground == 1)
                }
                is ProjSyncr -> {
                    val s = states.get(l.id)!!
                    val r = l.r
                    val dt = (tick - s.lastPosTick).coerceIn(0, 64)
                    predictSync(s, dt, r.flags, predPos, predRot)
                    val ex = orderedToDouble(doubleToOrdered(predPos[0]) + r.dx)
                    val ey = orderedToDouble(doubleToOrdered(predPos[1]) + r.dy)
                    val ez = orderedToDouble(doubleToOrdered(predPos[2]) + r.dz)
                    val eyaw = orderedToFloat(floatToOrdered(predRot[0]) + r.dyaw)
                    val epitch = orderedToFloat(floatToOrdered(predRot[1]) + r.dpitch)
                    afterSyncGeneral(s, ex, ey, ez, eyaw, epitch, tick)
                    into += Sync(-200000 - l.id, ex, ey, ez, null, null, eyaw, epitch, true, true, r.ground == 1)
                }
                is ProjSync -> {
                    states.get(l.id)?.let { afterSyncGeneral(it, l.x, l.y, l.z, l.yaw, l.pitch, tick) }
                    into += Sync(-200000 - l.id, l.x, l.y, l.z, null, null, l.yaw, l.pitch, true, true, l.ground == 1)
                }
                is ProjHead0 -> into += Head(-200000 - l.id, 0f)
                is ProjHead -> into += Head(-200000 - l.id, unpack(l.yaw))
                is ProjMnoop -> {
                    states.get(l.id)?.let { onMove(it, 0, 0, 0, false, 0f, 0f, tick) }
                    into += Move(-200000 - l.id, shortArrayOf(0, 0, 0), null, 0f, 0f, false, l.ground == 1)
                }
                is ProjMstep32 -> {
                    val dx = l.dx.toByte().toInt() * 128
                    val dy = l.dy.toByte().toInt() * 128
                    val dz = l.dz.toByte().toInt() * 128
                    states.get(l.id)?.let { onMove(it, dx, dy, dz, false, 0f, 0f, tick) }
                    into += Move(-200000 - l.id, shortArrayOf(dx.toShort(), dy.toShort(), dz.toShort()), null, 0f, 0f, false, l.ground == 1)
                }
                is ProjMove32 -> {
                    val dx = l.dx.toByte().toInt() * 128
                    val dy = l.dy.toByte().toInt() * 128
                    val dz = l.dz.toByte().toInt() * 128
                    val yawF = unpack(l.yaw); val pitchF = unpack(l.pitch)
                    states.get(l.id)?.let { onMove(it, dx, dy, dz, true, yawF, pitchF, tick) }
                    into += Move(-200000 - l.id, shortArrayOf(dx.toShort(), dy.toShort(), dz.toShort()), null, yawF, pitchF, true, l.ground == 1)
                }
                is ProjMstep -> {
                    states.get(l.id)?.let { onMove(it, l.dx, l.dy, l.dz, false, 0f, 0f, tick) }
                    into += Move(-200000 - l.id, shortArrayOf(l.dx.toShort(), l.dy.toShort(), l.dz.toShort()),
                        null, 0f, 0f, false, l.ground == 1)
                }
                is ProjMturn -> {
                    val yawF = unpack(l.yaw); val pitchF = unpack(l.pitch)
                    states.get(l.id)?.let { onMove(it, 0, 0, 0, true, yawF, pitchF, tick) }
                    into += Move(-200000 - l.id, shortArrayOf(0, 0, 0), null, yawF, pitchF, true, l.ground == 1)
                }
                is ProjMove -> {
                    val yawF = unpack(l.yaw); val pitchF = unpack(l.pitch)
                    states.get(l.id)?.let { onMove(it, l.dx, l.dy, l.dz, true, yawF, pitchF, tick) }
                    into += Move(-200000 - l.id, shortArrayOf(l.dx.toShort(), l.dy.toShort(), l.dz.toShort()),
                        null, yawF, pitchF, true, l.ground == 1)
                }
                is ProjDatad -> {
                    val d = DataDefs.byIndex(l.def)
                    into += Data(-200000 - l.id, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is ProjData -> {
                    val d = l.values
                    into += Data(-200000 - l.id, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is ProjPower -> into += Power(-200000 - l.id, l.power)
                is ProjEvent -> into += EntityEvent(-200000 - l.id, l.code)
                is ProjOut -> {
                    for (s in l.ids) states.remove(s)
                    into += Gone(IntArray(l.ids.size) { -200000 - l.ids[it] })
                }
                else -> {}
            }
        }
    }
}
