package adm.line

import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.*
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.Pose as McPose
import net.minecraft.world.entity.PositionPath
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.Vec3
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil

// Teammates: real players in the dungeon (a version 4 uuid; Hypixel's mobs and NPCs have others), from the moment they
// come into view until they leave it. Lockstep per-mate state is shared identically by Mates and Mates.Reader.
object Mates {
    var stats: HashMap<String, Int>? = null
    private val uuids = ArrayList<UUID>()
    private val active = HashMap<Int, Int>() // entityId -> mate index
    private val stacks = HashMap<Int, HashMap<Int, ItemStack>>() // mate -> slot -> last non-cosmetic stack
    private val states = ArrayList<MateState>()
    private val tmpI = IntArray(3)
    private val tmpD = DoubleArray(3)

    private class MateState {
        var x = 0.0; var y = 0.0; var z = 0.0
        var yaw = 0f; var pitch = 0f
        var bodyYawB = 0; var pitchB = 0
        var prevBx = 0; var prevBy = 0; var prevBz = 0
        var hasPos = false
        var speedBase = 0.0; var speedMaxHp = 0.0; var hasSpeed = false
        var lastData: Datas? = null
        val lastGear = arrayOfNulls<Item?>(8)
        val hasGear = BooleanArray(8)

        fun onSpawn(sx: Double, sy: Double, sz: Double, yawB: Int, pitchByte: Int) {
            x = sx; y = sy; z = sz
            bodyYawB = yawB and 255; pitchB = pitchByte and 255
            yaw = unpack(bodyYawB); pitch = unpack(pitchB)
            prevBx = 0; prevBy = 0; prevBz = 0
            hasPos = true
        }

        fun onSync(sx: Double, sy: Double, sz: Double, syaw: Float, spitch: Float) {
            x = sx; y = sy; z = sz
            yaw = syaw; pitch = spitch
            bodyYawB = Math.round(syaw * 256f / 360f) and 255
            pitchB = Math.round(spitch * 256f / 360f) and 255
            prevBx = 0; prevBy = 0; prevBz = 0
            hasPos = true
        }

        fun onOut() {
            hasPos = false
            prevBx = 0; prevBy = 0; prevBz = 0
        }
    }

    private fun stateOf(list: ArrayList<MateState>, m: Int): MateState {
        while (list.size <= m) list += MateState()
        return list[m]
    }

    fun reset() {
        uuids.clear()
        active.clear()
        stacks.clear()
        states.clear()
    }

    fun has(id: Int) = Rooms.on && id in active
    fun slotOf(id: Int): Int = if (!Rooms.on) -1 else active[id] ?: -1

    fun spawn(p: ClientboundAddEntityPacket): Boolean {
        if (!Rooms.on || p.getType() !== EntityTypes.PLAYER || p.getUUID().version() != 4) return false
        val yaw = angle(p.getYRot())
        val pitch = angle(p.getXRot())
        if (p.getMovement() != Vec3.ZERO || p.getData() != 0 || p.getYHeadRot() != p.getYRot() || yaw == NO || pitch == NO) return false
        val known = uuids.indexOf(p.getUUID())
        val mate = if (known >= 0) known else uuids.size.also { uuids += p.getUUID() }
        val x = p.getX(); val y = p.getY(); val z = p.getZ()
        val yawB = yaw and 255; val pitchB = pitch and 255
        stateOf(states, mate).onSpawn(x, y, z, yawB, pitchB)
        val x32 = to32(x); val y32 = to32(y); val z32 = to32(z)
        if (x32 != NO && y32 != NO && z32 != NO) {
            write(if (known >= 0) MateIn32(mate, x32, y32, z32, yawB, pitchB)
                else MateNew32(p.getUUID(), x32, y32, z32, yawB, pitchB))
        } else {
            write(if (known >= 0) MateIn(mate, x, y, z, yawB, pitchB)
                else MateNew(p.getUUID(), x, y, z, yawB, pitchB))
        }
        active.entries.removeIf { it.value == mate }
        active[p.getId()] = mate
        return true
    }

    fun move(p: ClientboundMoveEntityPacket): Boolean {
        val m = mateOf(Peek.id(p)) ?: return false
        val d = p.getPositionDelta() as? VecDelta.Linear ?: return false
        val turned = p.hasRotation()
        val yaw = if (turned) angle(p.getYRot()) else 0
        val pitch = if (turned) angle(p.getXRot()) else 0
        if (yaw == NO || pitch == NO) return false
        val st = stateOf(states, m)
        val g = if (p.isOnGround()) 1 else 0
        val mg = (m shl 1) or g
        val dx = d.xa().toInt(); val dy = d.ya().toInt(); val dz = d.za().toInt()
        val yawB = yaw and 255; val pitchB = pitch and 255
        val dyaw = (yawB - st.bodyYawB) and 255
        val dpitch = (pitchB - st.pitchB) and 255

        if (dx == 0 && dy == 0 && dz == 0) {
            st.prevBx = 0; st.prevBy = 0; st.prevBz = 0
            if (turned) {
                st.bodyYawB = yawB; st.pitchB = pitchB
                st.yaw = unpack(yawB); st.pitch = unpack(pitchB)
                write(MateTurn(mg, dyaw, dpitch))
            } else {
                write(MateMnoop(mg))
            }
            return true
        }

        val exact32 = (dx and 127) == 0 && (dy and 127) == 0 && (dz and 127) == 0 &&
            (dx shr 7) in -128..127 && (dy shr 7) in -128..127 && (dz shr 7) in -128..127
        if (exact32) {
            val bx = (dx shr 7) and 255; val by = (dy shr 7) and 255; val bz = (dz shr 7) and 255
            val dbx = (bx - st.prevBx) and 255; val dby = (by - st.prevBy) and 255; val dbz = (bz - st.prevBz) and 255
            st.x += dx / 4096.0; st.y += dy / 4096.0; st.z += dz / 4096.0
            st.prevBx = bx; st.prevBy = by; st.prevBz = bz
            if (turned) {
                st.bodyYawB = yawB; st.pitchB = pitchB
                st.yaw = unpack(yawB); st.pitch = unpack(pitchB)
                if (dy == 0) write(MateMovexz(mg, dbx, dbz, dyaw, dpitch))
                else write(MateMove32(mg, dbx, dby, dbz, dyaw, dpitch))
            } else {
                if (dy == 0) write(MateStepxz(mg, dbx, dbz))
                else write(MateStep32(mg, dbx, dby, dbz))
            }
            return true
        }

        st.x += dx / 4096.0; st.y += dy / 4096.0; st.z += dz / 4096.0
        st.prevBx = 0; st.prevBy = 0; st.prevBz = 0
        if (turned) {
            st.bodyYawB = yawB; st.pitchB = pitchB
            st.yaw = unpack(yawB); st.pitch = unpack(pitchB)
        }
        write(MateMove(m, g, dx, dy, dz, if (turned) 1 else 0, yawB, pitchB))
        return true
    }

    fun sync(p: ClientboundEntityPositionSyncPacket): Boolean {
        val m = mateOf(p.id()) ?: return false
        if (p.position() !is PositionPath.Linear || !p.hasPosition() || !p.hasRotation()) return false
        val e = p.position().endPosition()
        val ex = e.x; val ey = e.y; val ez = e.z
        val eyaw = p.yRot(); val epitch = p.xRot()
        val g = if (p.onGround()) 1 else 0
        val st = stateOf(states, m)
        if (st.hasPos) {
            val x32 = to32(ex); val y32 = to32(ey); val z32 = to32(ez)
            if (x32 != NO && y32 != NO && z32 != NO) {
                val px32 = Math.round(st.x * 32.0)
                val py32 = Math.round(st.y * 32.0)
                val pz32 = Math.round(st.z * 32.0)
                val dx32 = x32.toLong() - px32
                val dy32 = y32.toLong() - py32
                val dz32 = z32.toLong() - pz32
                if (dx32 in Int.MIN_VALUE..Int.MAX_VALUE && dy32 in Int.MIN_VALUE..Int.MAX_VALUE && dz32 in Int.MIN_VALUE..Int.MAX_VALUE &&
                    sameBits((px32 + dx32) / 32.0, ex) && sameBits((py32 + dy32) / 32.0, ey) && sameBits((pz32 + dz32) / 32.0, ez)
                ) {
                    st.onSync(ex, ey, ez, eyaw, epitch)
                    write(MateSync32((m shl 1) or g, dx32.toInt(), dy32.toInt(), dz32.toInt(), eyaw, epitch))
                    return true
                }
            }
            val dx = doubleToOrdered(ex) - doubleToOrdered(st.x)
            val dy = doubleToOrdered(ey) - doubleToOrdered(st.y)
            val dz = doubleToOrdered(ez) - doubleToOrdered(st.z)
            val dyaw = floatToOrdered(eyaw) - floatToOrdered(st.yaw)
            val dpitch = floatToOrdered(epitch) - floatToOrdered(st.pitch)
            st.onSync(ex, ey, ez, eyaw, epitch)
            write(MateSyncr(m, SyncRes(dx, dy, dz, dyaw, dpitch, g, 0)))
            return true
        }
        st.onSync(ex, ey, ez, eyaw, epitch)
        write(MateSync(m, g, ex, ey, ez, eyaw, epitch))
        return true
    }

    fun head(p: ClientboundRotateHeadPacket): Boolean {
        val m = mateOf(Peek.id(p)) ?: return false
        val yaw = angle(p.getYHeadRot()).takeIf { it != NO } ?: return false
        val yawB = yaw and 255
        val st = stateOf(states, m)
        if (yawB == st.bodyYawB) write(MateHeadb(m))
        else write(MateHeadd(m, (yawB - st.bodyYawB) and 255))
        return true
    }

    // A new world or a new login takes every entity away: the teammates in view leave it.
    fun away() {
        if (active.isEmpty()) return
        val ms = active.values.toList()
        active.clear()
        for (m in ms) {
            stateOf(states, m).onOut()
            write(MateOut(m))
        }
    }

    // Removes one entity if it is a teammate, returning true when handled.
    fun remove(id: Int): Boolean {
        val m = active.remove(id) ?: return false
        stateOf(states, m).onOut()
        write(MateOut(m))
        return true
    }

    // Returns true only when every removed entity in the packet was a teammate (mixed packets keep raw.packet).
    fun gone(p: ClientboundRemoveEntitiesPacket): Boolean {
        if (active.isEmpty()) return false
        val ids = p.entityIds()
        var allMates = ids.isNotEmpty()
        for (id in ids) if (!remove(id)) allMates = false
        return allMates
    }

    private const val SPRINT_MOD = "minecraft:sprinting 0.30000001192092896 ADD_MULTIPLIED_TOTAL"
    private val POSES = McPose.entries

    fun data(e: Data): Boolean {
        val m = mateOf(e.id) ?: return false
        if (e.values.size == 1) {
            val d = e.values[0]
            when {
                d.index == 0 && d.type == 0 && d.value is Byte -> { write(MateFlags(m, d.value.toInt() and 255)); return true }
                d.index == 6 && d.type == 20 && d.value is String -> {
                    val idx = POSES.indexOfFirst { it.name == d.value }
                    if (idx >= 0) { write(MatePose(m, idx)); return true }
                }
                d.index == 9 && d.type == 3 && d.value is Float -> { write(MateHp(m, d.value)); return true }
                d.index == 17 && d.type == 3 && d.value is Float -> { write(MateAbs(m, d.value)); return true }
            }
        }
        if (e.values.any { it.index !in 0..255 || it.type !in 0..255 }) { note("mates: data out of range"); return false }
        val cur = Datas(IntArray(e.values.size) { e.values[it].index },
            IntArray(e.values.size) { e.values[it].type }, Array(e.values.size) { e.values[it].value })
        val st = stateOf(states, m)
        if (st.lastData?.same(cur) == true) {
            write(MateDatar(m))
            return true
        }
        st.lastData = cur
        write(MateData(m, cur))
        return true
    }

    fun attributes(e: Attributes): Boolean {
        val m = mateOf(e.id) ?: return false
        val vs = e.values
        if (vs.size == 1 && vs[0].id == "minecraft:max_health" && vs[0].modifiers.isEmpty()) {
            write(MateMaxhp(m, vs[0].base))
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
                    val f = (if (spd.modifiers.isNotEmpty()) 1 else 0) or (if (hpFirst) 2 else 0)
                    val st = stateOf(states, m)
                    if (st.hasSpeed && sameBits(st.speedBase, spd.base) && sameBits(st.speedMaxHp, hp.base)) {
                        write(MateSprint((m shl 2) or f))
                    } else {
                        st.speedBase = spd.base; st.speedMaxHp = hp.base; st.hasSpeed = true
                        write(MateSpeed(m, spd.base, f, hp.base))
                    }
                    return true
                }
            }
        }
        val attrs = Attrs(Array(vs.size) { vs[it].id },
            DoubleArray(vs.size) { vs[it].base }, Array(vs.size) { vs[it].modifiers })
        val def = AttrDefs.ensure(attrs, ::write)
        if (def != null) write(MateAttrd(m, def))
        else write(MateAttributes(m, attrs))
        return true
    }

    // A gear packet that only changes dye or a head's skin (animated armour/helmets) is cosmetic: skipped unless extras
    // is on, checked directly on the game's components before anything is converted to JSON.
    fun cosmetic(p: ClientboundSetEquipmentPacket): Boolean {
        if (Encoder.extras) return false
        val m = mateOf(p.getEntity()) ?: return false
        val s = stacks.getOrPut(m) { HashMap() }
        if (p.getSlots().all { e -> s[e.first.ordinal]?.let { looks(it, e.second) } == true }) {
            note("mates: cosmetic gear")
            return true
        }
        for (e in p.getSlots()) s[e.first.ordinal] = e.second.copy()
        return false
    }

    private val animated = setOf<Any>(DataComponents.DYED_COLOR, DataComponents.PROFILE)

    private fun looks(a: ItemStack, b: ItemStack): Boolean {
        if (a.item !== b.item || a.count != b.count) return false
        val pa = a.componentsPatch
        val pb = b.componentsPatch
        if (pa == pb) return false
        return pa.forget { it in animated } == pb.forget { it in animated }
    }

    fun gear(e: Gear): Boolean {
        val m = mateOf(e.id) ?: return false
        val st = stateOf(states, m)
        if (e.slots.size == 1) {
            val sl = EquipmentSlot.valueOf(e.slots[0]).ordinal
            val it = e.items[0]
            if (sl in 0..7 && st.hasGear[sl] && st.lastGear[sl] == it) {
                write(MateGearr((m shl 3) or sl))
                return true
            }
            if (sl in 0..7) { st.hasGear[sl] = true; st.lastGear[sl] = it }
            Items.ensure(it, ::write)
            write(MateGear(m, GearList(intArrayOf(sl), arrayOf(it))))
            return true
        }
        for (it in e.items) Items.ensure(it, ::write)
        val slots = IntArray(e.slots.size) { EquipmentSlot.valueOf(e.slots[it]).ordinal }
        for (k in slots.indices) {
            val sl = slots[k]
            if (sl in 0..7) { st.hasGear[sl] = true; st.lastGear[sl] = e.items[k] }
        }
        write(MateGear(m, GearList(slots, e.items.toTypedArray())))
        return true
    }

    fun effect(e: Effect): Boolean {
        val m = mateOf(e.id) ?: return false
        val eff = BuiltInRegistries.MOB_EFFECT.getValue(Identifier.parse(e.effect)) ?: return false
        val effId = BuiltInRegistries.MOB_EFFECT.getId(eff)
        if (effId < 0 || e.amplifier < 0 || e.flags !in 0..255) { note("mates: effect out of range"); return false }
        write(MateEffect(m, effId, e.amplifier, e.ticks, e.flags))
        return true
    }

    fun motion(e: Motion): Boolean {
        val m = mateOf(e.id) ?: return false
        if (sameBits(e.vx, 0.0) && sameBits(e.vy, 0.0) && sameBits(e.vz, 0.0)) {
            write(MateStill(m))
            return true
        }
        if (to18(e.vx, e.vy, e.vz, tmpI, tmpD)) {
            write(MateV18(m, tmpI[0], tmpI[1], tmpI[2]))
            return true
        }
        write(MateMotion(m, doubleArrayOf(e.vx, e.vy, e.vz)))
        return true
    }

    fun swing(e: Swing): Boolean {
        val m = mateOf(e.id) ?: return false
        val hand = HANDS.indexOf(e.hand)
        if (hand < 0 || e.animation != WHACK) { note("mates: swing of another kind"); return false }
        write(MateSwing(m, hand))
        return true
    }

    fun hurt(e: Hurt): Boolean {
        val m = mateOf(e.id) ?: return false
        if (e.yaw.toRawBits() != 0) { note("mates: hurt with a yaw"); return false }
        write(MateHurt(m))
        return true
    }

    // Hypixel's mining progress on a block, in 255ths: only with extras (the block's own change says it broke).
    fun mine(e: Breaking): Boolean {
        val m = mateOf(e.id) ?: return false
        if (!Encoder.extras) return true
        if (e.progress !in 0..255) { note("mates: mining progress"); return false }
        write(MateMine(m, e.x, e.y, e.z, e.progress))
        return true
    }

    private fun mateOf(id: Int): Int? = if (!Rooms.on) null else active[id]

    private val HANDS = listOf("MAIN_HAND", "OFF_HAND")
    private const val WHACK = "SwingAnimation[type=WHACK, duration=6]"

    private fun write(l: Line) {
        Encoder.write(l)
        stats?.let { s ->
            s.merge("mates: lines " + l.formName, 1, Int::plus)
            s.merge("mates: bytes " + l.formName, Log.bytes, Int::plus)
            s.merge("mates: bytes", Log.bytes, Int::plus)
        }
    }

    private fun note(k: String) { stats?.merge(k, 1, Int::plus) }

    private const val NO = Int.MIN_VALUE
    private const val MAX_Q = 32766.0

    private fun sameBits(a: Double, b: Double) = java.lang.Double.doubleToRawLongBits(a) == java.lang.Double.doubleToRawLongBits(b)

    private fun to32(v: Double): Int {
        val r = Math.round(v * 32.0)
        return if (r in (Int.MIN_VALUE + 1)..Int.MAX_VALUE && sameBits(r.toInt() / 32.0, v)) r.toInt() else NO
    }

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

    // An angle as the game packs one into a signed byte, or NO if the float isn't one.
    private fun angle(a: Float): Int {
        val k = Math.round(a * 256f / 360f)
        return if (k in -128..127 && unpack(k).toRawBits() == a.toRawBits()) k else NO
    }

    private fun unpack(b: Int) = b.toByte() * 360 / 256.0f

    // Lines back into the events they stand for, each about the entity -1 - mate (a log has no entity ids).
    class Reader {
        private val uuids = ArrayList<UUID>()
        private val states = ArrayList<MateState>()
        private val tmpD = DoubleArray(3)

        fun reset() {
            uuids.clear()
            states.clear()
        }

        fun expand(l: Line, into: MutableList<Event>) {
            when (l) {
                is MateNew -> {
                    val m = uuids.size.also { uuids += l.uuid }
                    stateOf(states, m).onSpawn(l.x, l.y, l.z, l.yaw, l.pitch)
                    val yaw = unpack(l.yaw); val pitch = unpack(l.pitch)
                    into += Spawn(-1 - m, uuids[m], "minecraft:player", l.x, l.y, l.z, 0.0, 0.0, 0.0, pitch, yaw, yaw, 0)
                }
                is MateNew32 -> {
                    val m = uuids.size.also { uuids += l.uuid }
                    val x = l.x32 / 32.0; val y = l.y32 / 32.0; val z = l.z32 / 32.0
                    stateOf(states, m).onSpawn(x, y, z, l.yaw, l.pitch)
                    val yaw = unpack(l.yaw); val pitch = unpack(l.pitch)
                    into += Spawn(-1 - m, uuids[m], "minecraft:player", x, y, z, 0.0, 0.0, 0.0, pitch, yaw, yaw, 0)
                }
                is MateIn -> {
                    stateOf(states, l.mate).onSpawn(l.x, l.y, l.z, l.yaw, l.pitch)
                    val yaw = unpack(l.yaw); val pitch = unpack(l.pitch)
                    into += Spawn(-1 - l.mate, uuids[l.mate], "minecraft:player", l.x, l.y, l.z, 0.0, 0.0, 0.0, pitch, yaw, yaw, 0)
                }
                is MateIn32 -> {
                    val x = l.x32 / 32.0; val y = l.y32 / 32.0; val z = l.z32 / 32.0
                    stateOf(states, l.mate).onSpawn(x, y, z, l.yaw, l.pitch)
                    val yaw = unpack(l.yaw); val pitch = unpack(l.pitch)
                    into += Spawn(-1 - l.mate, uuids[l.mate], "minecraft:player", x, y, z, 0.0, 0.0, 0.0, pitch, yaw, yaw, 0)
                }
                is MateMnoop -> {
                    val m = l.mg ushr 1; val g = (l.mg and 1) == 1
                    val st = stateOf(states, m)
                    st.prevBx = 0; st.prevBy = 0; st.prevBz = 0
                    into += Move(-1 - m, shortArrayOf(0, 0, 0), null, 0f, 0f, false, g)
                }
                is MateTurn -> {
                    val m = l.mg ushr 1; val g = (l.mg and 1) == 1
                    val st = stateOf(states, m)
                    val yawB = (st.bodyYawB + l.dyaw) and 255
                    val pitchB = (st.pitchB + l.dpitch) and 255
                    val yaw = unpack(yawB); val pitch = unpack(pitchB)
                    st.bodyYawB = yawB; st.pitchB = pitchB; st.yaw = yaw; st.pitch = pitch
                    st.prevBx = 0; st.prevBy = 0; st.prevBz = 0
                    into += Move(-1 - m, shortArrayOf(0, 0, 0), null, yaw, pitch, true, g)
                }
                is MateStepxz -> {
                    val m = l.mg ushr 1; val g = (l.mg and 1) == 1
                    val st = stateOf(states, m)
                    val bx = (st.prevBx + l.dx) and 255
                    val bz = (st.prevBz + l.dz) and 255
                    val dx = bx.toByte().toInt() * 128; val dz = bz.toByte().toInt() * 128
                    st.x += dx / 4096.0; st.z += dz / 4096.0
                    st.prevBx = bx; st.prevBy = 0; st.prevBz = bz
                    into += Move(-1 - m, shortArrayOf(dx.toShort(), 0, dz.toShort()), null, 0f, 0f, false, g)
                }
                is MateStep32 -> {
                    val m = l.mg ushr 1; val g = (l.mg and 1) == 1
                    val st = stateOf(states, m)
                    val bx = (st.prevBx + l.dx) and 255
                    val by = (st.prevBy + l.dy) and 255
                    val bz = (st.prevBz + l.dz) and 255
                    val dx = bx.toByte().toInt() * 128; val dy = by.toByte().toInt() * 128; val dz = bz.toByte().toInt() * 128
                    st.x += dx / 4096.0; st.y += dy / 4096.0; st.z += dz / 4096.0
                    st.prevBx = bx; st.prevBy = by; st.prevBz = bz
                    into += Move(-1 - m, shortArrayOf(dx.toShort(), dy.toShort(), dz.toShort()), null, 0f, 0f, false, g)
                }
                is MateMovexz -> {
                    val m = l.mg ushr 1; val g = (l.mg and 1) == 1
                    val st = stateOf(states, m)
                    val bx = (st.prevBx + l.dx) and 255
                    val bz = (st.prevBz + l.dz) and 255
                    val dx = bx.toByte().toInt() * 128; val dz = bz.toByte().toInt() * 128
                    val yawB = (st.bodyYawB + l.dyaw) and 255
                    val pitchB = (st.pitchB + l.dpitch) and 255
                    val yaw = unpack(yawB); val pitch = unpack(pitchB)
                    st.x += dx / 4096.0; st.z += dz / 4096.0
                    st.prevBx = bx; st.prevBy = 0; st.prevBz = bz
                    st.bodyYawB = yawB; st.pitchB = pitchB; st.yaw = yaw; st.pitch = pitch
                    into += Move(-1 - m, shortArrayOf(dx.toShort(), 0, dz.toShort()), null, yaw, pitch, true, g)
                }
                is MateMove32 -> {
                    val m = l.mg ushr 1; val g = (l.mg and 1) == 1
                    val st = stateOf(states, m)
                    val bx = (st.prevBx + l.dx) and 255
                    val by = (st.prevBy + l.dy) and 255
                    val bz = (st.prevBz + l.dz) and 255
                    val dx = bx.toByte().toInt() * 128; val dy = by.toByte().toInt() * 128; val dz = bz.toByte().toInt() * 128
                    val yawB = (st.bodyYawB + l.dyaw) and 255
                    val pitchB = (st.pitchB + l.dpitch) and 255
                    val yaw = unpack(yawB); val pitch = unpack(pitchB)
                    st.x += dx / 4096.0; st.y += dy / 4096.0; st.z += dz / 4096.0
                    st.prevBx = bx; st.prevBy = by; st.prevBz = bz
                    st.bodyYawB = yawB; st.pitchB = pitchB; st.yaw = yaw; st.pitch = pitch
                    into += Move(-1 - m, shortArrayOf(dx.toShort(), dy.toShort(), dz.toShort()), null, yaw, pitch, true, g)
                }
                is MateMove -> {
                    val turned = l.turned == 1
                    val st = stateOf(states, l.mate)
                    st.x += l.dx / 4096.0; st.y += l.dy / 4096.0; st.z += l.dz / 4096.0
                    st.prevBx = 0; st.prevBy = 0; st.prevBz = 0
                    val yaw = if (turned) unpack(l.yaw) else 0f
                    val pitch = if (turned) unpack(l.pitch) else 0f
                    if (turned) { st.bodyYawB = l.yaw and 255; st.pitchB = l.pitch and 255; st.yaw = yaw; st.pitch = pitch }
                    into += Move(-1 - l.mate, shortArrayOf(l.dx.toShort(), l.dy.toShort(), l.dz.toShort()), null,
                        yaw, pitch, turned, l.ground == 1)
                }
                is MateSync32 -> {
                    val m = l.mg ushr 1; val g = (l.mg and 1) == 1
                    val st = stateOf(states, m)
                    val ex = (Math.round(st.x * 32.0) + l.dx32) / 32.0
                    val ey = (Math.round(st.y * 32.0) + l.dy32) / 32.0
                    val ez = (Math.round(st.z * 32.0) + l.dz32) / 32.0
                    st.onSync(ex, ey, ez, l.yaw, l.pitch)
                    into += Sync(-1 - m, ex, ey, ez, null, null, l.yaw, l.pitch, true, true, g)
                }
                is MateSyncr -> {
                    val st = stateOf(states, l.mate)
                    val r = l.r
                    val ex = orderedToDouble(doubleToOrdered(st.x) + r.dx)
                    val ey = orderedToDouble(doubleToOrdered(st.y) + r.dy)
                    val ez = orderedToDouble(doubleToOrdered(st.z) + r.dz)
                    val eyaw = orderedToFloat(floatToOrdered(st.yaw) + r.dyaw)
                    val epitch = orderedToFloat(floatToOrdered(st.pitch) + r.dpitch)
                    st.onSync(ex, ey, ez, eyaw, epitch)
                    into += Sync(-1 - l.mate, ex, ey, ez, null, null, eyaw, epitch, true, true, r.ground == 1)
                }
                is MateSync -> {
                    stateOf(states, l.mate).onSync(l.x, l.y, l.z, l.yaw, l.pitch)
                    into += Sync(-1 - l.mate, l.x, l.y, l.z, null, null, l.yaw, l.pitch, true, true, l.ground == 1)
                }
                is MateHeadb -> into += Head(-1 - l.mate, unpack(stateOf(states, l.mate).bodyYawB))
                is MateHeadd -> into += Head(-1 - l.mate, unpack((stateOf(states, l.mate).bodyYawB + l.dyaw) and 255))
                is MateHead -> into += Head(-1 - l.mate, unpack(l.yaw))
                is MateOut -> {
                    stateOf(states, l.mate).onOut()
                    into += Gone(intArrayOf(-1 - l.mate))
                }
                is MateData -> {
                    val d = l.values
                    stateOf(states, l.mate).lastData = d
                    into += Data(-1 - l.mate, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is MateDatar -> {
                    val d = stateOf(states, l.mate).lastData!!
                    into += Data(-1 - l.mate, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is MateFlags -> into += Data(-1 - l.mate, listOf(Datum(0, 0, l.flags.toByte())))
                is MatePose -> into += Data(-1 - l.mate, listOf(Datum(6, 20, POSES[l.pose].name)))
                is MateHp -> into += Data(-1 - l.mate, listOf(Datum(9, 3, l.hp)))
                is MateAbs -> into += Data(-1 - l.mate, listOf(Datum(17, 3, l.abs)))
                is MateAttributes -> {
                    val a = l.values
                    into += Attributes(-1 - l.mate, a.names.indices.map { Attribute(a.names[it], a.bases[it], a.mods[it]) })
                }
                is MateAttrd -> {
                    val a = AttrDefs.byIndex(l.def)
                    into += Attributes(-1 - l.mate, a.names.indices.map { Attribute(a.names[it], a.bases[it], a.mods[it]) })
                }
                is MateMaxhp -> into += Attributes(-1 - l.mate, listOf(Attribute("minecraft:max_health", l.hp, emptyList())))
                is MateSpeed -> {
                    val st = stateOf(states, l.mate)
                    st.speedBase = l.base; st.speedMaxHp = l.maxhp; st.hasSpeed = true
                    val mods = if ((l.flags and 1) != 0) listOf(SPRINT_MOD) else emptyList()
                    val spd = Attribute("minecraft:movement_speed", l.base, mods)
                    val hp = Attribute("minecraft:max_health", l.maxhp, emptyList())
                    into += Attributes(-1 - l.mate, if ((l.flags and 2) != 0) listOf(hp, spd) else listOf(spd, hp))
                }
                is MateSprint -> {
                    val m = l.mf ushr 2; val f = l.mf and 3
                    val st = stateOf(states, m)
                    val mods = if ((f and 1) != 0) listOf(SPRINT_MOD) else emptyList()
                    val spd = Attribute("minecraft:movement_speed", st.speedBase, mods)
                    val hp = Attribute("minecraft:max_health", st.speedMaxHp, emptyList())
                    into += Attributes(-1 - m, if ((f and 2) != 0) listOf(hp, spd) else listOf(spd, hp))
                }
                is MateGear -> {
                    val g = l.slots
                    val st = stateOf(states, l.mate)
                    for (k in g.slots.indices) {
                        val sl = g.slots[k]
                        if (sl in 0..7) { st.hasGear[sl] = true; st.lastGear[sl] = g.items[k] }
                    }
                    into += Gear(-1 - l.mate, g.slots.map { EquipmentSlot.entries[it].name }, g.items.toList())
                }
                is MateGearr -> {
                    val m = l.ms ushr 3; val sl = l.ms and 7
                    val st = stateOf(states, m)
                    into += Gear(-1 - m, listOf(EquipmentSlot.entries[sl].name), listOf(st.lastGear[sl]))
                }
                is MateEffect -> {
                    val key = BuiltInRegistries.MOB_EFFECT.getKey(BuiltInRegistries.MOB_EFFECT.byId(l.effect)!!).toString()
                    into += Effect(-1 - l.mate, key, l.amplifier, l.ticks, l.flags)
                }
                is MateStill -> into += Motion(-1 - l.mate, 0.0, 0.0, 0.0)
                is MateV18 -> {
                    lpFrom18(l.vx, l.vy, l.vz, tmpD)
                    into += Motion(-1 - l.mate, tmpD[0], tmpD[1], tmpD[2])
                }
                is MateMotion -> into += Motion(-1 - l.mate, l.v[0], l.v[1], l.v[2])
                is MateSwing -> into += Swing(-1 - l.mate, HANDS[l.hand], WHACK)
                is MateHurt -> into += Hurt(-1 - l.mate, 0f)
                is MateMine -> into += Breaking(-1 - l.mate, l.x, l.y, l.z, l.progress)
                else -> {}
            }
        }
    }
}
