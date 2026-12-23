package adm.line

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import it.unimi.dsi.fastutil.ints.IntArrayList
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.*
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.PositionPath
import net.minecraft.world.phys.Vec3
import java.util.UUID

// Packs any active entity ID into a compact tagged slot uint: (slot shl 3) or tag.
// Returns -1 for unknown, dead, or cosmetic-dropped entities (MC skips null passengers).
object EntityRefs {
    const val TAG_SELF = 0
    const val TAG_MATE = 1
    const val TAG_MOB = 2
    const val TAG_PROJ = 3
    const val TAG_STAND = 4
    const val TAG_MISC = 5
    const val TAG_DISP = 6

    const val SELF_READER_ID = -1000000

    private val EMPTY_INTS = IntArray(0)

    fun pack(id: Int): Int {
        if (You.isSelf(id)) return TAG_SELF
        Mates.slotOf(id).let { if (it >= 0) return (it shl 3) or TAG_MATE }
        Mobs.slotOf(id).let { if (it >= 0) return (it shl 3) or TAG_MOB }
        Projectiles.slotOf(id).let { if (it >= 0) return (it shl 3) or TAG_PROJ }
        Stands.activeSlotOf(id).let { if (it >= 0) return (it shl 3) or TAG_STAND }
        MiscEntities.slotOf(id).let { if (it >= 0) return (it shl 3) or TAG_MISC }
        Displays.activeSlotOf(id).let { if (it >= 0) return (it shl 3) or TAG_DISP }
        return -1
    }

    fun packRiders(ps: IntArray): IntArray {
        if (ps.isEmpty()) return EMPTY_INTS
        var n = 0
        for (r in ps) if (pack(r) >= 0) n++
        if (n == 0) return EMPTY_INTS
        val out = IntArray(n)
        var k = 0
        for (r in ps) {
            val code = pack(r)
            if (code >= 0) out[k++] = code
        }
        return out
    }

    fun unpack(code: Int): Int {
        val slot = code ushr 3
        return when (code and 7) {
            TAG_SELF -> SELF_READER_ID
            TAG_MATE -> -1 - slot
            TAG_MOB -> -10000 - slot
            TAG_PROJ -> -200000 - slot
            TAG_STAND -> -400000 - slot
            TAG_MISC -> -800000 - slot
            TAG_DISP -> -600000 - slot
            else -> -900000 - slot
        }
    }
}

// Remaining real entity types not covered by Mates, Mobs, Projectiles, Stands, or Displays:
// item_frame, end_crystal, minecart, painting, splash_potion (and any other non-living misc entity).
object MiscEntities {
    var stats: HashMap<String, Int>? = null

    private class Misc(
        val entityId: Int,
        val slot: Int,
        var lastData: Datas? = null,
        var hasRiders: Boolean = false,
    )

    private val active = Int2ObjectOpenHashMap<Misc>()
    private val freeSlots = IntArrayList()
    private val pendingOut = IntArrayList()
    private var nextSlot = 0

    fun reset() {
        active.clear()
        freeSlots.clear()
        pendingOut.clear()
        nextSlot = 0
    }

    fun away() {
        if (active.isNotEmpty()) {
            val out = IntArray(active.size)
            var i = 0
            val it = active.values.iterator()
            while (it.hasNext()) out[i++] = it.next().slot
            write(MiscOut(out))
        }
        reset()
    }

    fun has(id: Int) = Rooms.on && active.containsKey(id)
    fun slotOf(id: Int): Int = if (!Rooms.on) -1 else active.get(id)?.slot ?: -1

    fun isMiscType(type: EntityType<*>, uuid: UUID): Boolean =
        !(type === EntityTypes.PLAYER && uuid.version() == 4) &&
        !Mobs.isMobType(type, uuid) &&
        !Projectiles.isProjType(type) &&
        type !== EntityTypes.ARMOR_STAND &&
        !Displays.isDisplayType(type)

    fun spawn(p: ClientboundAddEntityPacket): Boolean {
        if (!Rooms.on) return false
        val type = p.getType()
        if (!isMiscType(type, p.getUUID())) return false
        val yaw = angle(p.getYRot())
        val pitch = angle(p.getXRot())
        val head = angle(p.getYHeadRot())
        if (yaw == NO || pitch == NO || head == NO) return false
        val kind = BuiltInRegistries.ENTITY_TYPE.getId(type)
        if (kind < 0) return false

        val id = p.getId()
        val existing = active.get(id)
        val slot = if (existing != null) {
            existing.lastData = null
            existing.hasRiders = false
            existing.slot
        } else {
            val s = if (freeSlots.isEmpty) nextSlot++ else freeSlots.removeInt(freeSlots.size - 1)
            active.put(id, Misc(id, s))
            s
        }

        val m = p.getMovement()
        val data = p.getData()
        if (m == Vec3.ZERO) {
            write(MiscNew(slot, kind, p.getX(), p.getY(), p.getZ(), yaw and 255, pitch and 255, head and 255, data))
        } else {
            write(MiscNewv(slot, kind, p.getX(), p.getY(), p.getZ(), yaw and 255, pitch and 255, head and 255, doubleArrayOf(m.x, m.y, m.z), data))
        }
        return true
    }

    fun move(p: ClientboundMoveEntityPacket): Boolean {
        if (!Rooms.on) return false
        val m = active.get(Peek.id(p)) ?: return false
        val d = p.getPositionDelta() as? VecDelta.Linear ?: return false
        val dx = d.xa().toInt(); val dy = d.ya().toInt(); val dz = d.za().toInt()
        val g = if (p.isOnGround()) 1 else 0
        if (!p.hasRotation()) {
            write(MiscMstep(m.slot, g, dx, dy, dz))
            return true
        }
        val yaw = angle(p.getYRot())
        val pitch = angle(p.getXRot())
        if (yaw == NO || pitch == NO) return false
        if (dx == 0 && dy == 0 && dz == 0) write(MiscMturn(m.slot, g, yaw and 255, pitch and 255))
        else write(MiscMove(m.slot, g, dx, dy, dz, yaw and 255, pitch and 255))
        return true
    }

    fun sync(p: ClientboundEntityPositionSyncPacket): Boolean {
        if (!Rooms.on) return false
        val m = active.get(p.id()) ?: return false
        if (p.position() !is PositionPath.Linear || !p.hasPosition() || !p.hasRotation()) return false
        val e = p.position().endPosition()
        write(MiscSync(m.slot, if (p.onGround()) 1 else 0, e.x, e.y, e.z, p.yRot(), p.xRot()))
        return true
    }

    fun head(p: ClientboundRotateHeadPacket): Boolean {
        if (!Rooms.on) return false
        val m = active.get(Peek.id(p)) ?: return false
        val yaw = angle(p.getYHeadRot())
        if (yaw == NO) return false
        write(MiscHead(m.slot, yaw and 255))
        return true
    }

    fun motion(p: ClientboundSetEntityMotionPacket): Boolean {
        if (!Rooms.on) return false
        val m = active.get(p.id()) ?: return false
        val v = p.movement()
        if (v.x == 0.0 && v.y == 0.0 && v.z == 0.0) write(MiscStill(m.slot))
        else write(MiscMotion(m.slot, doubleArrayOf(v.x, v.y, v.z)))
        return true
    }

    fun dataPacket(p: ClientboundSetEntityDataPacket): Boolean {
        if (!Rooms.on) return false
        val m = active.get(p.id()) ?: return false
        val items = p.packedItems()
        val n = items.size
        val idx = IntArray(n); val types = IntArray(n); val vals = arrayOfNulls<Any?>(n)
        for (i in 0 until n) {
            val d = Values.datum(items[i])
            if (d.index !in 0..255 || d.type !in 0..255) return false
            if (d.value is Item) Items.ensure(d.value, ::write)
            idx[i] = d.index; types[i] = d.type; vals[i] = d.value
        }
        val cur = Datas(idx, types, vals)
        val prev = m.lastData
        if (prev != null && prev.same(cur)) {
            write(MiscDatar(m.slot))
            return true
        }
        m.lastData = cur
        val def = DataDefs.ensure(cur, ::write)
        if (def != null) write(MiscDatad(m.slot, def))
        else write(MiscData(m.slot, cur))
        return true
    }

    fun riders(p: ClientboundSetPassengersPacket): Boolean {
        if (!Rooms.on) return false
        val m = active.get(p.getVehicle()) ?: return false
        val packed = EntityRefs.packRiders(p.getPassengers())
        if (packed.isEmpty() && !m.hasRiders) return true
        m.hasRiders = packed.isNotEmpty()
        write(MiscRide(m.slot, packed))
        return true
    }

    fun entityEvent(p: ClientboundEntityEventPacket): Boolean {
        if (!Rooms.on) return false
        val m = active.get(Peek.id(p)) ?: return false
        write(MiscEvent(m.slot, p.getEventId().toInt() and 255))
        return true
    }

    fun take(p: ClientboundTakeItemEntityPacket): Boolean {
        if (!Rooms.on || p.getAmount() < 0) return false
        write(MiscTake(p.getItemId(), p.getPlayerId(), p.getAmount()))
        return true
    }

    fun removeOne(id: Int): Boolean {
        val m = active.remove(id) ?: return false
        pendingOut.add(m.slot)
        freeSlots.add(m.slot)
        return true
    }

    fun flushOut() {
        if (!pendingOut.isEmpty) {
            write(MiscOut(pendingOut.toIntArray()))
            pendingOut.clear()
        }
    }

    private fun write(l: Line) {
        Encoder.write(l)
        stats?.let { s ->
            s.merge("misc: lines " + l.formName, 1, Int::plus)
            s.merge("misc: bytes " + l.formName, Log.bytes, Int::plus)
            s.merge("misc: bytes", Log.bytes, Int::plus)
        }
    }

    private const val NO = Int.MIN_VALUE
    private fun angle(a: Float): Int {
        val k = Math.round(a * 256f / 360f)
        return if (k in -128..127 && unpack(k).toRawBits() == a.toRawBits()) k else NO
    }
    private fun unpack(b: Int) = b.toByte() * 360 / 256.0f

    class Reader {
        private val lastData = Int2ObjectOpenHashMap<Datas>()

        fun reset() = lastData.clear()

        fun expand(l: Line, into: MutableList<Event>) {
            when (l) {
                is MiscNew -> {
                    val type = BuiltInRegistries.ENTITY_TYPE.getKey(BuiltInRegistries.ENTITY_TYPE.byId(l.kind)).toString()
                    into += Spawn(-800000 - l.id, UUID(0L, l.id.toLong()), type, l.x, l.y, l.z, 0.0, 0.0, 0.0,
                        unpack(l.pitch), unpack(l.yaw), unpack(l.head), l.data)
                }
                is MiscNewv -> {
                    val type = BuiltInRegistries.ENTITY_TYPE.getKey(BuiltInRegistries.ENTITY_TYPE.byId(l.kind)).toString()
                    into += Spawn(-800000 - l.id, UUID(0L, l.id.toLong()), type, l.x, l.y, l.z, l.v[0], l.v[1], l.v[2],
                        unpack(l.pitch), unpack(l.yaw), unpack(l.head), l.data)
                }
                is MiscMstep -> into += Move(-800000 - l.id, shortArrayOf(l.dx.toShort(), l.dy.toShort(), l.dz.toShort()),
                    null, 0f, 0f, false, l.ground == 1)
                is MiscMturn -> into += Move(-800000 - l.id, shortArrayOf(0, 0, 0),
                    null, unpack(l.yaw), unpack(l.pitch), true, l.ground == 1)
                is MiscMove -> into += Move(-800000 - l.id, shortArrayOf(l.dx.toShort(), l.dy.toShort(), l.dz.toShort()),
                    null, unpack(l.yaw), unpack(l.pitch), true, l.ground == 1)
                is MiscSync -> into += Sync(-800000 - l.id, l.x, l.y, l.z, null, null, l.yaw, l.pitch, true, true, l.ground == 1)
                is MiscHead -> into += Head(-800000 - l.id, unpack(l.yaw))
                is MiscStill -> into += Motion(-800000 - l.id, 0.0, 0.0, 0.0)
                is MiscMotion -> into += Motion(-800000 - l.id, l.v[0], l.v[1], l.v[2])
                is MiscDatad -> {
                    val d = DataDefs.byIndex(l.def)
                    lastData.put(l.id, d)
                    into += Data(-800000 - l.id, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is MiscDatar -> {
                    val d = lastData.get(l.id)!!
                    into += Data(-800000 - l.id, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is MiscData -> {
                    val d = l.values
                    lastData.put(l.id, d)
                    into += Data(-800000 - l.id, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is MiscRide -> into += Riders(-800000 - l.id, IntArray(l.riders.size) { EntityRefs.unpack(l.riders[it]) })
                is MiscEvent -> into += EntityEvent(-800000 - l.id, l.code)
                is MiscOut -> {
                    for (s in l.ids) lastData.remove(s)
                    into += Gone(IntArray(l.ids.size) { -800000 - l.ids[it] })
                }
                is MiscTake -> into += Pickup(l.item, l.collector, l.count)
                else -> {}
            }
        }
    }
}
