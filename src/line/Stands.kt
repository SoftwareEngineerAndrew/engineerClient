package adm.line

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.*
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.PositionPath
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.Vec3
import java.util.Base64
import java.util.Optional
import java.util.UUID

// Cosmetic and mob-quip entity filters from catalogue/entities.txt (skipped unless Encoder.extras is on).
object EntityDrops {
    val dropModels: List<String>
    val dropHeads: Set<String>
    val dropNames: Set<String>

    private val texDropCache = HashMap<String, Boolean>()
    private val urlRe = Regex("texture/([0-9a-f]+)")

    init {
        val models = ArrayList<String>()
        val heads = HashSet<String>()
        val names = HashSet<String>()
        for (raw in Catalogue.text("entities.txt")) {
            val l = raw.trim()
            if (l.isEmpty() || l.startsWith("#")) continue
            when {
                l.startsWith("drop model ") -> models += l.removePrefix("drop model ").trim()
                l.startsWith("drop head ") -> heads += l.removePrefix("drop head ").trim().lowercase()
                l.startsWith("drop name ") -> names += l.removePrefix("drop name ")
            }
        }
        dropModels = models
        dropHeads = heads
        dropNames = names
    }

    fun isDroppedModel(stack: ItemStack): Boolean {
        if (stack.isEmpty || dropModels.isEmpty()) return false
        val m = stack.get(DataComponents.ITEM_MODEL)?.toString() ?: return false
        return dropModels.any { m.startsWith(it) }
    }

    fun isDroppedHead(stack: ItemStack): Boolean {
        if (stack.isEmpty || dropHeads.isEmpty()) return false
        val prof = stack.get(DataComponents.PROFILE) ?: return false
        val tex = prof.partialProfile().properties().get("textures").firstOrNull()?.value() ?: return false
        return texDropCache.getOrPut(tex) {
            val dec = runCatching { String(Base64.getDecoder().decode(tex)) }.getOrNull() ?: return@getOrPut false
            val hash = urlRe.find(dec)?.groupValues?.get(1)?.lowercase() ?: return@getOrPut false
            hash in dropHeads
        }
    }

    fun isDroppedName(plain: String): Boolean = plain in dropNames
}

// All armor stands not absorbed by Mobs (HP nametags + Withermancer props): damage numbers, static labels/holograms,
// spinning dungeon pickups (Superboom TNT, Wither/Blood Keys, Blessings, Crystals, Power Orbs), Bonemerang, Fairies,
// and room props. Newly spawned stands stay pending within their spawn tick so Mobs absorption or cosmetic drops
// eliminate their initial Spawn/Motion/Attributes/Data(null) completely at zero log bytes.
object Stands {
    var stats: HashMap<String, Int>? = null
    var rawTap: ((Event) -> Unit)? = null

    private class Stand(
        val entityId: Int,
        val slot: Int,
        var x: Double,
        var y: Double,
        var z: Double,
        var px: Double,
        var py: Double,
        var pz: Double,
        var yaw: Float,
        var pitch: Float,
        var yawB: Int,
        var pitchB: Int,
        var lastDx32: Int = 0,
        var lastDy32: Int = 0,
        var lastDz32: Int = 0,
        var lastDy: Double = 0.0,
        var lastDyaw: Float = 0f,
        var vx: Double = 0.0,
        var vy: Double = 0.0,
        var vz: Double = 0.0,
        var svx: Int = 0,
        var svy: Int = 0,
        var svz: Int = 0,
        var has18: Boolean = true,
        var hasMotion: Boolean = false,
        var lastData: Datas? = null,
        var hasRiders: Boolean = false,
    )

    private class Pending(val spawn: ClientboundAddEntityPacket) {
        val packets = ArrayList<Any>(4)
    }

    private class PendingRide(val riders: IntArray)

    private val active = Int2ObjectOpenHashMap<Stand>()
    private val pending = Int2ObjectOpenHashMap<Pending>()
    private val dropped = IntOpenHashSet()
    private val freeSlots = IntArrayList()
    private val pendingOut = IntArrayList()
    private val pendingNoops = IntArrayList()
    private var pendingNoopsTick = 0
    private var flushing = false
    private var nextSlot = 0

    private var hasPrevSpawn = false
    private var prevSpawnTick = 0
    private var prevSpawnX32 = 0
    private var prevSpawnY32 = 0
    private var prevSpawnZ32 = 0

    private val tmpD = DoubleArray(3)
    private val tmpI = IntArray(3)

    fun reset() {
        active.clear()
        pending.clear()
        dropped.clear()
        freeSlots.clear()
        pendingOut.clear()
        pendingNoops.clear()
        pendingNoopsTick = 0
        flushing = false
        nextSlot = 0
        hasPrevSpawn = false
        prevSpawnTick = 0
        prevSpawnX32 = 0
        prevSpawnY32 = 0
        prevSpawnZ32 = 0
    }

    fun flush() {
        if (flushing || pendingNoops.isEmpty) return
        flushing = true
        try {
            val line: Line = if (pendingNoops.size == 1) StandNoop(pendingNoops.getInt(0))
            else StandNoops(pendingNoops.toIntArray())
            val t = pendingNoopsTick
            pendingNoops.clear()
            writeAt(t, line)
        } finally {
            flushing = false
        }
    }

    fun away() {
        flush()
        if (active.isNotEmpty()) {
            val out = IntArray(active.size)
            var i = 0
            val it = active.values.iterator()
            while (it.hasNext()) out[i++] = it.next().slot
            rawTap?.invoke(Gone(IntArray(out.size) { -400000 - out[it] }))
            write(StandOut(out))
        }
        reset()
    }

    fun has(id: Int) = Rooms.on && (active.containsKey(id) || pending.containsKey(id) || dropped.contains(id))

    fun activeSlotOf(id: Int): Int {
        if (!Rooms.on || dropped.contains(id)) return -1
        active.get(id)?.let { return it.slot }
        if (pending.containsKey(id)) return materialize(id)?.slot ?: -1
        return -1
    }

    // Called by Mobs when an armor stand is bound as a mob HP nametag or Withermancer orbiting skull prop.
    fun absorbedByMobs(id: Int) {
        pending.remove(id)
        dropped.remove(id)
        val s = active.remove(id)
        if (s != null) {
            flush()
            freeSlots.add(s.slot)
            rawTap?.invoke(Gone(intArrayOf(-400000 - s.slot)))
            write(StandOut(intArrayOf(s.slot)))
        }
    }

    // Flushes any stands that spawned this tick without being absorbed by Mobs or dropped as cosmetics.
    fun flushTick() {
        if (pending.isEmpty()) return
        val ids = pending.keys.toIntArray()
        for (id in ids) materialize(id)
    }

    fun spawn(p: ClientboundAddEntityPacket): Boolean {
        if (!Rooms.on || p.getType() !== EntityTypes.ARMOR_STAND) return false
        val id = p.getId()
        if (Mobs.isAbsorbedStand(id)) return true
        if (dropped.contains(id)) { note("stands: cosmetic dropped"); return true }
        val yaw = angle(p.getYRot())
        val pitch = angle(p.getXRot())
        val head = angle(p.getYHeadRot())
        if (yaw == NO || pitch == NO || head == NO) return false

        val existing = active.get(id)
        if (existing != null) {
            flush()
            val x = p.getX(); val y = p.getY(); val z = p.getZ()
            val yawB = yaw and 255; val pitchB = pitch and 255; val headB = head and 255
            val m = p.getMovement()
            val isZeroV = sameBits(m.x, 0.0) && sameBits(m.y, 0.0) && sameBits(m.z, 0.0)
            val v18Ok = isZeroV || Mobs.to18(m.x, m.y, m.z, tmpI, tmpD)
            val svx = if (isZeroV) 0 else if (v18Ok) tmpI[0] else 0
            val svy = if (isZeroV) 0 else if (v18Ok) tmpI[1] else 0
            val svz = if (isZeroV) 0 else if (v18Ok) tmpI[2] else 0
            existing.x = x; existing.y = y; existing.z = z
            existing.px = x; existing.py = y; existing.pz = z
            existing.yaw = unpack(yaw); existing.pitch = unpack(pitch)
            existing.yawB = yawB; existing.pitchB = pitchB
            existing.lastDx32 = 0; existing.lastDy32 = 0; existing.lastDz32 = 0
            existing.lastDy = 0.0; existing.lastDyaw = 0f
            existing.vx = m.x; existing.vy = m.y; existing.vz = m.z
            existing.svx = svx; existing.svy = svy; existing.svz = svz
            existing.has18 = v18Ok; existing.hasMotion = !isZeroV
            existing.lastData = null
            rawTap?.invoke(Spawn(-400000 - existing.slot, UUID(0L, existing.slot.toLong()), "minecraft:armor_stand",
                x, y, z, m.x, m.y, m.z, p.getXRot(), p.getYRot(), p.getYHeadRot(), p.getData()))
            emitSpawnSimple(existing.slot, p, yawB, pitchB, headB, !isZeroV, v18Ok, svx, svy, svz)
            return true
        }
        pending.put(id, Pending(p))
        return true
    }

    fun move(p: ClientboundMoveEntityPacket): Boolean {
        if (!Rooms.on) return false
        val id = Peek.id(p)
        if (dropped.contains(id)) { note("stands: cosmetic dropped"); return true }
        if (pending.containsKey(id)) {
            if (p.getPositionDelta() !is VecDelta.Linear) return false
            materialize(id)
        }
        val s = active.get(id) ?: return false
        return emitMove(s, p)
    }

    fun sync(p: ClientboundEntityPositionSyncPacket): Boolean {
        if (!Rooms.on) return false
        val id = p.id()
        if (dropped.contains(id)) { note("stands: cosmetic dropped"); return true }
        if (pending.containsKey(id)) {
            if (p.position() !is PositionPath.Linear || !p.hasPosition() || !p.hasRotation()) return false
            materialize(id)
        }
        val s = active.get(id) ?: return false
        return emitSync(s, p)
    }

    fun head(p: ClientboundRotateHeadPacket): Boolean {
        if (!Rooms.on) return false
        val id = Peek.id(p)
        if (dropped.contains(id)) { note("stands: cosmetic dropped"); return true }
        val yaw = angle(p.getYHeadRot())
        if (yaw == NO) return false
        pending.get(id)?.let { it.packets += p; return true }
        val s = active.get(id) ?: return false
        flush()
        rawTap?.invoke(Head(-400000 - s.slot, p.getYHeadRot()))
        write(StandHead(s.slot, yaw and 255))
        return true
    }

    fun motion(p: ClientboundSetEntityMotionPacket): Boolean {
        if (!Rooms.on) return false
        val id = p.id()
        if (dropped.contains(id)) { note("stands: cosmetic dropped"); return true }
        pending.get(id)?.let { it.packets += p; return true }
        val s = active.get(id) ?: return false
        emitMotion(s, p)
        return true
    }

    fun dataPacket(p: ClientboundSetEntityDataPacket): Boolean {
        if (!Rooms.on) return false
        val id = p.id()
        if (dropped.contains(id)) { note("stands: cosmetic dropped"); return true }
        val isPend = pending.containsKey(id)
        val isAct = !isPend && active.containsKey(id)
        if (!isPend && !isAct) return false

        // Check custom name directly on MC packet for mob quip drops before building Values.datum.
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
        if (plain != null && !Encoder.extras && EntityDrops.isDroppedName(plain)) {
            dropStand(id)
            return true
        }
        if (isPend) {
            val pend = pending.get(id)!!
            pend.packets += p
            // If a non-HP, non-quip name arrived, materialize immediately (no reason to wait for tick end).
            if (plain != null && Mobs.parseHpTag(plain) == null) materialize(id)
            return true
        }
        val s = active.get(id) ?: return false
        return emitData(s, p)
    }

    fun attributesPacket(p: ClientboundUpdateAttributesPacket): Boolean {
        if (!Rooms.on) return false
        val id = p.getEntityId()
        if (dropped.contains(id)) { note("stands: cosmetic dropped"); return true }
        pending.get(id)?.let { it.packets += p; return true }
        val s = active.get(id) ?: return false
        return emitAttributes(s.slot, p)
    }

    fun gearPacket(p: ClientboundSetEquipmentPacket): Boolean {
        if (!Rooms.on) return false
        val id = p.getEntity()
        if (dropped.contains(id)) { note("stands: cosmetic dropped"); return true }
        val isPend = pending.containsKey(id)
        val isAct = !isPend && active.containsKey(id)
        if (!isPend && !isAct) return false

        if (!Encoder.extras && p.getSlots().any { EntityDrops.isDroppedHead(it.second) || EntityDrops.isDroppedModel(it.second) }) {
            dropStand(id)
            return true
        }
        if (isPend) {
            pending.get(id)!!.packets += p
            materialize(id)
            return true
        }
        val s = active.get(id) ?: return false
        return emitGear(s.slot, p)
    }

    fun riders(p: ClientboundSetPassengersPacket): Boolean {
        if (!Rooms.on) return false
        val id = p.getVehicle()
        if (dropped.contains(id)) { note("stands: cosmetic dropped"); return true }
        val isPend = pending.containsKey(id)
        val s = if (isPend) null else active.get(id)
        if (!isPend && s == null) return false

        val packed = EntityRefs.packRiders(p.getPassengers())
        if (isPend) {
            if (packed.isNotEmpty()) pending.get(id)!!.packets += PendingRide(packed)
            return true
        }
        if (packed.isEmpty() && !s!!.hasRiders) return true
        flush()
        s!!.hasRiders = packed.isNotEmpty()
        rawTap?.invoke(Riders(-400000 - s.slot, IntArray(packed.size) { EntityRefs.unpack(packed[it]) }))
        write(StandRide(s.slot, packed))
        return true
    }

    fun removeOne(id: Int): Boolean {
        if (dropped.remove(id)) { note("stands: cosmetic dropped"); return true }
        if (pending.remove(id) != null) return true
        val s = active.remove(id) ?: return false
        flush()
        pendingOut.add(s.slot)
        freeSlots.add(s.slot)
        return true
    }

    fun flushOut() {
        if (!pendingOut.isEmpty) {
            flush()
            val arr = pendingOut.toIntArray()
            rawTap?.invoke(Gone(IntArray(arr.size) { -400000 - arr[it] }))
            write(StandOut(arr))
            pendingOut.clear()
        }
    }

    private fun dropStand(id: Int) {
        pending.remove(id)
        val s = active.remove(id)
        if (s != null) {
            flush()
            freeSlots.add(s.slot)
            rawTap?.invoke(Gone(intArrayOf(-400000 - s.slot)))
            write(StandOut(intArrayOf(s.slot)))
        }
        dropped.add(id)
        note("stands: cosmetic dropped")
    }

    private fun materialize(id: Int): Stand? {
        val pend = pending.remove(id) ?: return active.get(id)
        val sp = pend.spawn
        val yaw = angle(sp.getYRot())
        val pitch = angle(sp.getXRot())
        val head = angle(sp.getYHeadRot())
        if (yaw == NO || pitch == NO || head == NO) return null
        flush()

        val slot = if (freeSlots.isEmpty) nextSlot++ else freeSlots.removeInt(freeSlots.size - 1)
        val x = sp.getX(); val y = sp.getY(); val z = sp.getZ()
        val yawB = yaw and 255; val pitchB = pitch and 255; val headB = head and 255
        val m = sp.getMovement()
        val isZeroV = sameBits(m.x, 0.0) && sameBits(m.y, 0.0) && sameBits(m.z, 0.0)
        val hasV = !isZeroV
        val v18Ok = isZeroV || Mobs.to18(m.x, m.y, m.z, tmpI, tmpD)
        val svx = if (isZeroV) 0 else if (v18Ok) tmpI[0] else 0
        val svy = if (isZeroV) 0 else if (v18Ok) tmpI[1] else 0
        val svz = if (isZeroV) 0 else if (v18Ok) tmpI[2] else 0

        val s = Stand(
            id, slot, x, y, z, x, y, z, unpack(yaw), unpack(pitch), yawB, pitchB,
            vx = m.x, vy = m.y, vz = m.z, svx = svx, svy = svy, svz = svz, has18 = v18Ok, hasMotion = hasV,
        )
        active.put(id, s)

        val x32L = Math.round(x * 32.0)
        val y32L = Math.round(y * 32.0)
        val z32L = Math.round(z * 32.0)
        val pos32Ok = x32L in Int.MIN_VALUE..Int.MAX_VALUE &&
            y32L in Int.MIN_VALUE..Int.MAX_VALUE &&
            z32L in Int.MIN_VALUE..Int.MAX_VALUE &&
            sameBits(x32L.toInt() / 32.0, x) &&
            sameBits(y32L.toInt() / 32.0, y) &&
            sameBits(z32L.toInt() / 32.0, z)

        var startIdx = 0
        val pkts = pend.packets
        rawTap?.invoke(Spawn(-400000 - slot, UUID(0L, slot.toLong()), "minecraft:armor_stand",
            x, y, z, m.x, m.y, m.z, sp.getXRot(), sp.getYRot(), sp.getYHeadRot(), sp.getData()))
        if (pos32Ok && v18Ok) {
            var leadStill = false
            var dataDef = -1
            var attrDef = -1
            var attrPerm = 0L
            var trailStill = false
            var gearDef = -1

            // 1. Optional leading Still
            if (startIdx < pkts.size) {
                val p0 = pkts[startIdx]
                if (p0 is ClientboundSetEntityMotionPacket) {
                    val mv = p0.movement()
                    if (sameBits(mv.x, 0.0) && sameBits(mv.y, 0.0) && sameBits(mv.z, 0.0)) {
                        rawTap?.invoke(Motion(-400000 - slot, 0.0, 0.0, 0.0))
                        leadStill = true; startIdx++
                    }
                }
            }
            // 2. Optional multi-field Data(def)
            if (startIdx < pkts.size) {
                val p1 = pkts[startIdx]
                if (p1 is ClientboundSetEntityDataPacket && p1.packedItems().size > 1) {
                    val cur = decodeDatas(p1)
                    if (cur != null) {
                        val def = DataDefs.ensure(cur, ::write)
                        if (def != null) {
                            rawTap?.invoke(Data(-400000 - slot, cur.idx.indices.map { Datum(cur.idx[it], cur.types[it], cur.vals[it]) }))
                            dataDef = def; s.lastData = cur; startIdx++
                        }
                    }
                }
            }
            // 3. Optional Attributes(canonDef + perm)
            if (startIdx < pkts.size) {
                val p2 = pkts[startIdx]
                if (p2 is ClientboundUpdateAttributesPacket) {
                    val attrs = decodeAttrs(p2)
                    val res = AttrDefs.ensureCanonical(attrs, ::write)
                    if (res != null) {
                        rawTap?.invoke(Attributes(-400000 - slot, attrs.names.indices.map { Attribute(attrs.names[it], attrs.bases[it], attrs.mods[it]) }))
                        attrDef = res.first; attrPerm = res.second; startIdx++
                    }
                }
            }
            // 4. Optional trailing Still
            if (startIdx < pkts.size) {
                val p3 = pkts[startIdx]
                if (p3 is ClientboundSetEntityMotionPacket) {
                    val mv = p3.movement()
                    if (sameBits(mv.x, 0.0) && sameBits(mv.y, 0.0) && sameBits(mv.z, 0.0)) {
                        rawTap?.invoke(Motion(-400000 - slot, 0.0, 0.0, 0.0))
                        trailStill = true; startIdx++
                    }
                }
            }
            // 5. Optional first Gear(def)
            if (startIdx < pkts.size) {
                val p4 = pkts[startIdx]
                if (p4 is ClientboundSetEquipmentPacket) {
                    val gl = decodeGear(p4)
                    val def = GearDefs.ensure(gl, ::write)
                    if (def != null) {
                        rawTap?.invoke(Gear(-400000 - slot, gl.slots.map { EquipmentSlot.entries[it].name }, gl.items.toList()))
                        gearDef = def; startIdx++
                    }
                }
            }

            if (leadStill || trailStill) {
                s.vx = 0.0; s.vy = 0.0; s.vz = 0.0
                s.svx = 0; s.svy = 0; s.svz = 0
                s.has18 = true; s.hasMotion = true
            }

            val rotMode = when {
                yawB == 0 && pitchB == 0 && headB == 0 -> 0
                pitchB == 0 && headB == 0 -> 1
                headB == 0 -> 2
                else -> 3
            }
            emitStandSpawn(
                slot, x32L.toInt(), y32L.toInt(), z32L.toInt(), rotMode,
                if (rotMode == 0) 0 else yawB,
                if (rotMode >= 2) pitchB else 0,
                if (rotMode == 3) headB else 0,
                hasV, svx, svy, svz, sp.getData(),
                leadStill, dataDef, attrDef, attrPerm, trailStill, gearDef,
            )
        } else {
            emitSpawnLegacy(slot, sp, yawB, pitchB, headB)
        }

        for (k in startIdx until pkts.size) {
            when (val pkt = pkts[k]) {
                is ClientboundSetEntityMotionPacket -> emitMotion(s, pkt)
                is ClientboundSetEntityDataPacket -> emitData(s, pkt)
                is ClientboundUpdateAttributesPacket -> emitAttributes(slot, pkt)
                is ClientboundSetEquipmentPacket -> emitGear(slot, pkt)
                is ClientboundRotateHeadPacket -> {
                    val hy = angle(pkt.getYHeadRot())
                    if (hy != NO) {
                        rawTap?.invoke(Head(-400000 - slot, pkt.getYHeadRot()))
                        write(StandHead(slot, hy and 255))
                    }
                }
                is PendingRide -> {
                    s.hasRiders = pkt.riders.isNotEmpty()
                    rawTap?.invoke(Riders(-400000 - slot, IntArray(pkt.riders.size) { EntityRefs.unpack(pkt.riders[it]) }))
                    write(StandRide(slot, pkt.riders))
                }
            }
        }
        return s
    }

    private fun emitSpawnSimple(
        slot: Int, p: ClientboundAddEntityPacket, yawB: Int, pitchB: Int, headB: Int,
        hasV: Boolean, v18Ok: Boolean, svx: Int, svy: Int, svz: Int,
    ) {
        val x = p.getX(); val y = p.getY(); val z = p.getZ()
        val x32L = Math.round(x * 32.0); val y32L = Math.round(y * 32.0); val z32L = Math.round(z * 32.0)
        val pos32Ok = x32L in Int.MIN_VALUE..Int.MAX_VALUE &&
            y32L in Int.MIN_VALUE..Int.MAX_VALUE &&
            z32L in Int.MIN_VALUE..Int.MAX_VALUE &&
            sameBits(x32L.toInt() / 32.0, x) && sameBits(y32L.toInt() / 32.0, y) && sameBits(z32L.toInt() / 32.0, z)
        if (pos32Ok && v18Ok) {
            val rotMode = when {
                yawB == 0 && pitchB == 0 && headB == 0 -> 0
                pitchB == 0 && headB == 0 -> 1
                headB == 0 -> 2
                else -> 3
            }
            emitStandSpawn(
                slot, x32L.toInt(), y32L.toInt(), z32L.toInt(), rotMode,
                if (rotMode == 0) 0 else yawB,
                if (rotMode >= 2) pitchB else 0,
                if (rotMode == 3) headB else 0,
                hasV, svx, svy, svz, p.getData(),
                false, -1, -1, 0L, false, -1,
            )
        } else {
            emitSpawnLegacy(slot, p, yawB, pitchB, headB)
        }
    }

    private fun emitStandSpawn(
        slot: Int, x32: Int, y32: Int, z32: Int, rotMode: Int, yaw: Int, pitch: Int, head: Int,
        hasVel: Boolean, svx: Int, svy: Int, svz: Int, spawnData: Int,
        leadStill: Boolean, dataDef: Int, attrDef: Int, attrPerm: Long, trailStill: Boolean, gearDef: Int,
    ) {
        val tick = Encoder.tick
        val dx = x32.toLong() - prevSpawnX32.toLong()
        val dy = y32.toLong() - prevSpawnY32.toLong()
        val dz = z32.toLong() - prevSpawnZ32.toLong()
        val canDelta = hasPrevSpawn &&
            dx in Int.MIN_VALUE..Int.MAX_VALUE && dy in Int.MIN_VALUE..Int.MAX_VALUE && dz in Int.MIN_VALUE..Int.MAX_VALUE
        val deltaSameTick = canDelta && (prevSpawnTick == tick ||
            Mobs.zzSize(dx.toInt()) + Mobs.zzSize(dy.toInt()) + Mobs.zzSize(dz.toInt()) < Mobs.zzSize(x32) + Mobs.zzSize(y32) + Mobs.zzSize(z32))
        val wx = if (deltaSameTick) dx.toInt() else x32
        val wy = if (deltaSameTick) dy.toInt() else y32
        val wz = if (deltaSameTick) dz.toInt() else z32

        hasPrevSpawn = true
        prevSpawnTick = tick
        prevSpawnX32 = x32; prevSpawnY32 = y32; prevSpawnZ32 = z32

        write(StandSpawn(StandSpawnData(
            slot, deltaSameTick, wx, wy, wz, rotMode, yaw, pitch, head,
            hasVel, svx, svy, svz, spawnData, leadStill, dataDef, attrDef, attrPerm, trailStill, gearDef,
        )))
    }

    private fun emitSpawnLegacy(slot: Int, p: ClientboundAddEntityPacket, yawB: Int, pitchB: Int, headB: Int) {
        val m = p.getMovement()
        val data = p.getData()
        if (m == Vec3.ZERO && data == 0) {
            write(StandNew(slot, p.getX(), p.getY(), p.getZ(), yawB, pitchB, headB))
        } else {
            write(StandNewv(slot, p.getX(), p.getY(), p.getZ(), yawB, pitchB, headB, doubleArrayOf(m.x, m.y, m.z), data))
        }
    }

    private fun emitMove(s: Stand, p: ClientboundMoveEntityPacket): Boolean {
        val d = p.getPositionDelta() as? VecDelta.Linear ?: return false
        val dx = d.xa().toInt(); val dy = d.ya().toInt(); val dz = d.za().toInt()
        val g = if (p.isOnGround()) 1 else 0
        val hasRot = p.hasRotation()

        // Fast-path batched stand.noop (dx=dy=dz=0, no rot, ground=0)
        if (!hasRot && dx == 0 && dy == 0 && dz == 0 && g == 0) {
            Mobs.flush()
            Projectiles.flush()
            val tick = Encoder.tick
            if (!pendingNoops.isEmpty && pendingNoopsTick != tick) flush()
            if (pendingNoops.isEmpty) pendingNoopsTick = tick
            rawTap?.invoke(Move(-400000 - s.slot, shortArrayOf(0, 0, 0), null, 0f, 0f, false, false))
            pendingNoops.add(s.slot)
            return true
        }

        var yaw = 0; var pitch = 0
        if (hasRot) {
            yaw = angle(p.getYRot())
            pitch = angle(p.getXRot())
            if (yaw == NO || pitch == NO) return false
        }

        flush()
        rawTap?.invoke(Move(-400000 - s.slot, shortArrayOf(dx.toShort(), dy.toShort(), dz.toShort()), null,
            if (hasRot) p.getYRot() else 0f, if (hasRot) p.getXRot() else 0f, hasRot, g == 1))

        s.px = s.x; s.py = s.y; s.pz = s.z
        s.x += dx / 4096.0; s.y += dy / 4096.0; s.z += dz / 4096.0

        val exact32 = (dx and 127) == 0 && (dy and 127) == 0 && (dz and 127) == 0 &&
            (dx shr 7) in -128..127 && (dy shr 7) in -128..127 && (dz shr 7) in -128..127

        if (!hasRot) {
            if (exact32) {
                val dx32 = dx shr 7; val dy32 = dy shr 7; val dz32 = dz shr 7
                val ddx = (dx32 - s.lastDx32) and 255
                val ddy = (dy32 - s.lastDy32) and 255
                val ddz = (dz32 - s.lastDz32) and 255
                s.lastDx32 = dx32; s.lastDy32 = dy32; s.lastDz32 = dz32
                write(StandMstep32(s.slot, g, ddx, ddy, ddz))
            } else {
                write(StandMstep(s.slot, g, dx, dy, dz))
            }
            return true
        }

        val yawB = yaw and 255; val pitchB = pitch and 255
        val dyaw = (yawB - s.yawB) and 255
        val dpitch = (pitchB - s.pitchB) and 255
        s.yawB = yawB; s.pitchB = pitchB
        s.yaw = unpack(yaw); s.pitch = unpack(pitch)

        if (dx == 0 && dy == 0 && dz == 0) {
            write(StandMturnd(s.slot, g, dyaw, dpitch))
        } else if (exact32) {
            val dx32 = dx shr 7; val dy32 = dy shr 7; val dz32 = dz shr 7
            val ddx = (dx32 - s.lastDx32) and 255
            val ddy = (dy32 - s.lastDy32) and 255
            val ddz = (dz32 - s.lastDz32) and 255
            s.lastDx32 = dx32; s.lastDy32 = dy32; s.lastDz32 = dz32
            write(StandMove32(s.slot, g, ddx, ddy, ddz, dyaw, dpitch))
        } else {
            write(StandMove(s.slot, g, dx, dy, dz, yawB, pitchB))
        }
        return true
    }

    private fun emitSync(s: Stand, p: ClientboundEntityPositionSyncPacket): Boolean {
        if (p.position() !is PositionPath.Linear || !p.hasPosition() || !p.hasRotation()) return false
        flush()
        val e = p.position().endPosition()
        val ex = e.x; val ey = e.y; val ez = e.z
        val g = if (p.onGround()) 1 else 0
        val yaw = p.yRot(); val pitch = p.xRot()
        rawTap?.invoke(Sync(-400000 - s.slot, ex, ey, ez, null, null, yaw, pitch, true, true, g == 1))

        // 1. Exact 0-residual spinning/bobbing stand (stand.spin, 3 bytes!)
        if (sameBits(ex, s.x) && sameBits(ez, s.z) && pitch.toRawBits() == 0) {
            val ym = findSpinYMode(s.y, s.lastDy, ey)
            if (ym >= 0) {
                val yawm = findSpinYawMode(s.yaw, s.lastDyaw, yaw)
                if (yawm >= 0) {
                    afterSyncState(s, ex, ey, ez, yaw, 0f)
                    write(StandSpin(s.slot, g or (ym shl 1) or (yawm shl 4)))
                    return true
                }
            }
        }

        // 2. General predicted bit-exact ordered-int/long SyncRes (stand.syncr)
        val axO = Mobs.doubleToOrdered(ex); val ayO = Mobs.doubleToOrdered(ey); val azO = Mobs.doubleToOrdered(ez)
        val ayawO = Mobs.floatToOrdered(yaw); val apitchO = Mobs.floatToOrdered(pitch)

        var bestMode = 0
        var bestCost = Int.MAX_VALUE
        var bestDx = 0L; var bestDy = 0L; var bestDz = 0L
        var bestDyaw = 0; var bestDpitch = 0

        for (mode in 0..4) {
            val px: Double; val py: Double; val pz: Double
            val pyaw: Float; val ppitch: Float
            when (mode) {
                0 -> { px = s.x; py = s.y; pz = s.z; pyaw = s.yaw; ppitch = s.pitch }
                1 -> { px = 2.0 * s.x - s.px; py = 2.0 * s.y - s.py; pz = 2.0 * s.z - s.pz; pyaw = s.yaw + s.lastDyaw; ppitch = s.pitch }
                2 -> { px = s.x; py = nextY100(s.y, 0.01); pz = s.z; pyaw = s.yaw + 2.0f; ppitch = 0f }
                3 -> { px = s.x; py = nextY100(s.y, -0.01); pz = s.z; pyaw = s.yaw + 2.0f; ppitch = 0f }
                else -> { px = s.x; py = s.y; pz = s.z; pyaw = s.yaw + 18.0f; ppitch = 0f }
            }
            val dx = axO - Mobs.doubleToOrdered(px)
            val dy = ayO - Mobs.doubleToOrdered(py)
            val dz = azO - Mobs.doubleToOrdered(pz)
            val dyaw = ayawO - Mobs.floatToOrdered(pyaw)
            val dpitch = apitchO - Mobs.floatToOrdered(ppitch)
            val cost = Mobs.leLongLen(dx) + Mobs.leLongLen(dy) + Mobs.leLongLen(dz) + Mobs.leIntLen(dyaw) + Mobs.leIntLen(dpitch)
            if (cost < bestCost) {
                bestCost = cost; bestMode = mode
                bestDx = dx; bestDy = dy; bestDz = dz; bestDyaw = dyaw; bestDpitch = dpitch
                if (cost == 0) break
            }
        }

        afterSyncState(s, ex, ey, ez, yaw, pitch)
        write(StandSyncr(s.slot, SyncRes(bestDx, bestDy, bestDz, bestDyaw, bestDpitch, g, bestMode)))
        return true
    }

    private fun afterSyncState(s: Stand, ex: Double, ey: Double, ez: Double, yaw: Float, pitch: Float) {
        if (!sameBits(ey, s.y)) s.lastDy = ey - s.y
        val dyaw = yaw - s.yaw
        val wd = if (dyaw < -180f) dyaw + 360f else if (dyaw > 180f) dyaw - 360f else dyaw
        if (wd != 0f) s.lastDyaw = wd
        s.px = s.x; s.py = s.y; s.pz = s.z
        s.x = ex; s.y = ey; s.z = ez
        s.yaw = yaw; s.pitch = pitch
        val ay = angle(yaw); if (ay != NO) s.yawB = ay and 255
        val ap = angle(pitch); if (ap != NO) s.pitchB = ap and 255
    }

    private fun emitMotion(s: Stand, p: ClientboundSetEntityMotionPacket) {
        flush()
        val m = p.movement()
        val vx = m.x; val vy = m.y; val vz = m.z
        rawTap?.invoke(Motion(-400000 - s.slot, vx, vy, vz))
        if (sameBits(vx, 0.0) && sameBits(vy, 0.0) && sameBits(vz, 0.0)) {
            s.vx = 0.0; s.vy = 0.0; s.vz = 0.0
            s.svx = 0; s.svy = 0; s.svz = 0
            s.has18 = true; s.hasMotion = true
            write(StandStill(s.slot))
            return
        }
        if (s.hasMotion && sameBits(vx, s.vx) && sameBits(vy, s.vy) && sameBits(vz, s.vz)) {
            write(StandMsame(s.slot))
            return
        }
        if (Mobs.to18(vx, vy, vz, tmpI, tmpD)) {
            val asx = tmpI[0]; val asy = tmpI[1]; val asz = tmpI[2]
            val pvx = if (s.has18) s.svx else 0
            val pvy = if (s.has18) s.svy else 0
            val pvz = if (s.has18) s.svz else 0
            s.vx = vx; s.vy = vy; s.vz = vz
            s.svx = asx; s.svy = asy; s.svz = asz
            s.has18 = true; s.hasMotion = true
            if (asx == 0 && asz == 0) write(StandVy(s.slot, asy - pvy))
            else write(StandVd18(s.slot, asx - pvx, asy - pvy, asz - pvz))
            return
        }
        s.vx = vx; s.vy = vy; s.vz = vz
        s.svx = 0; s.svy = 0; s.svz = 0
        s.has18 = false; s.hasMotion = true
        write(StandMotion(s.slot, doubleArrayOf(vx, vy, vz)))
    }

    private fun decodeDatas(p: ClientboundSetEntityDataPacket): Datas? {
        val items = p.packedItems()
        val n = items.size
        val idx = IntArray(n); val types = IntArray(n); val vals = arrayOfNulls<Any?>(n)
        for (i in 0 until n) {
            val d = Values.datum(items[i])
            if (d.index !in 0..255 || d.type !in 0..255) return null
            if (d.value is Item) Items.ensure(d.value, ::write)
            idx[i] = d.index; types[i] = d.type; vals[i] = d.value
        }
        return Datas(idx, types, vals)
    }

    private fun decodeAttrs(p: ClientboundUpdateAttributesPacket): Attrs {
        val vs = p.getValues()
        return Attrs(
            Array(vs.size) { Values.key(vs[it].attribute()) },
            DoubleArray(vs.size) { vs[it].base() },
            Array(vs.size) { vs[it].modifiers().map { m -> "${m.id()} ${m.amount()} ${m.operation().name}" } }
        )
    }

    private fun decodeGear(p: ClientboundSetEquipmentPacket): GearList {
        val list = p.getSlots()
        val slots = IntArray(list.size)
        val items = arrayOfNulls<Item?>(list.size)
        for (i in list.indices) {
            slots[i] = list[i].first.ordinal
            val it = Values.item(list[i].second)
            Items.ensure(it, ::write)
            items[i] = it
        }
        return GearList(slots, items)
    }

    private fun emitData(s: Stand, p: ClientboundSetEntityDataPacket): Boolean {
        flush()
        val cur = decodeDatas(p) ?: return false
        rawTap?.invoke(Data(-400000 - s.slot, cur.idx.indices.map { Datum(cur.idx[it], cur.types[it], cur.vals[it]) }))
        val prev = s.lastData
        if (prev != null) {
            if (prev.same(cur)) {
                write(StandDatar(s.slot))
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
                    s.lastData = cur
                    write(StandDatap(s.slot, Datas(pi, pt, pv)))
                    return true
                }
            }
        }
        if (cur.idx.size > 1) {
            s.lastData = cur
            val def = DataDefs.ensure(cur, ::write)
            if (def != null) { write(StandDatad(s.slot, def)); return true }
        }
        write(StandData(s.slot, cur))
        return true
    }

    private fun emitAttributes(slot: Int, p: ClientboundUpdateAttributesPacket): Boolean {
        flush()
        val attrs = decodeAttrs(p)
        rawTap?.invoke(Attributes(-400000 - slot, attrs.names.indices.map { Attribute(attrs.names[it], attrs.bases[it], attrs.mods[it]) }))
        val res = AttrDefs.ensureCanonical(attrs, ::write)
        if (res != null) {
            if (res.second == 0L) write(StandAttrd(slot, res.first))
            else write(StandAttrp(slot, res.first, res.second))
        } else {
            write(StandAttributes(slot, attrs))
        }
        return true
    }

    private fun emitGear(slot: Int, p: ClientboundSetEquipmentPacket): Boolean {
        flush()
        val gl = decodeGear(p)
        rawTap?.invoke(Gear(-400000 - slot, gl.slots.map { EquipmentSlot.entries[it].name }, gl.items.toList()))
        val def = GearDefs.ensure(gl, ::write)
        if (def != null) write(StandGeard(slot, def))
        else write(StandGear(slot, gl))
        return true
    }

    private fun nextY100(y: Double, dy: Double): Double = Math.round((y + dy) * 100.0) / 100.0
    private fun nextSpinY(y: Double, dy: Double): Double {
        if (dy == 0.0) return y
        val r = Math.round(dy * 100.0)
        return if (r != 0L && kotlin.math.abs(dy - r / 100.0) < 1e-9) Math.round((y + dy) * 100.0) / 100.0 else y + dy
    }
    private fun wrapYaw(y: Float): Float = if (y >= 360f) y - 360f else if (y < 0f) y + 360f else y
    private fun sameBits(a: Double, b: Double) = java.lang.Double.doubleToRawLongBits(a) == java.lang.Double.doubleToRawLongBits(b)

    private fun applySpinY(y: Double, lastDy: Double, mode: Int): Double = when (mode) {
        0 -> nextSpinY(y, lastDy)
        1 -> nextSpinY(y, -lastDy)
        2 -> nextY100(y, 0.01)
        3 -> nextY100(y, -0.01)
        4 -> y + 0.01
        5 -> y - 0.01
        6 -> y
        else -> y + lastDy
    }

    private fun applySpinYaw(yaw: Float, lastDyaw: Float, mode: Int): Float = when (mode) {
        0 -> wrapYaw(yaw + lastDyaw)
        1 -> yaw + 2.0f
        2 -> yaw + 2.0f - 360.0f
        3 -> yaw + lastDyaw
        4 -> yaw + lastDyaw - 360.0f
        5 -> yaw
        6 -> yaw + 18.0f
        else -> yaw + 18.0f - 360.0f
    }

    private fun findSpinYMode(y: Double, lastDy: Double, target: Double): Int {
        for (m in 0..7) if (sameBits(applySpinY(y, lastDy, m), target)) return m
        return -1
    }

    private fun findSpinYawMode(yaw: Float, lastDyaw: Float, target: Float): Int {
        val tb = target.toRawBits()
        for (m in 0..7) if (applySpinYaw(yaw, lastDyaw, m).toRawBits() == tb) return m
        return -1
    }

    private fun write(l: Line) = writeAt(Encoder.tick, l)

    private fun writeAt(tick: Int, l: Line) {
        Log.write(tick, l)
        stats?.let { s ->
            s.merge("stands: lines " + l.formName, 1, Int::plus)
            s.merge("stands: bytes " + l.formName, Log.bytes, Int::plus)
            s.merge("stands: bytes", Log.bytes, Int::plus)
        }
    }

    private fun note(k: String) { stats?.merge(k, 1, Int::plus) }

    private const val NO = Int.MIN_VALUE
    private fun angle(a: Float): Int {
        val k = Math.round(a * 256f / 360f)
        return if (k in -128..127 && unpack(k).toRawBits() == a.toRawBits()) k else NO
    }
    private fun unpack(b: Int) = b.toByte() * 360 / 256.0f

    class Reader {
        private class State(
            var x: Double,
            var y: Double,
            var z: Double,
            var px: Double,
            var py: Double,
            var pz: Double,
            var yaw: Float,
            var pitch: Float,
            var yawB: Int,
            var pitchB: Int,
            var lastDx32: Int = 0,
            var lastDy32: Int = 0,
            var lastDz32: Int = 0,
            var dy: Double = 0.0,
            var dyaw: Float = 0f,
            var vx: Double = 0.0,
            var vy: Double = 0.0,
            var vz: Double = 0.0,
            var svx: Int = 0,
            var svy: Int = 0,
            var svz: Int = 0,
            var has18: Boolean = true,
            var lastData: Datas? = null,
        )
        private val states = Int2ObjectOpenHashMap<State>()
        private val tmpD = DoubleArray(3)
        private val tmpI = IntArray(3)
        private var prevSpawnX32 = 0
        private var prevSpawnY32 = 0
        private var prevSpawnZ32 = 0

        fun reset() {
            states.clear()
            prevSpawnX32 = 0; prevSpawnY32 = 0; prevSpawnZ32 = 0
        }

        private fun afterSync(s: State, ex: Double, ey: Double, ez: Double, yaw: Float, pitch: Float) {
            if (!sameBits(ey, s.y)) s.dy = ey - s.y
            val d = yaw - s.yaw
            val wd = if (d < -180f) d + 360f else if (d > 180f) d - 360f else d
            if (wd != 0f) s.dyaw = wd
            s.px = s.x; s.py = s.y; s.pz = s.z
            s.x = ex; s.y = ey; s.z = ez
            s.yaw = yaw; s.pitch = pitch
            val ay = angle(yaw); if (ay != NO) s.yawB = ay and 255
            val ap = angle(pitch); if (ap != NO) s.pitchB = ap and 255
        }

        fun expand(l: Line, into: MutableList<Event>) {
            when (l) {
                is StandSpawn -> {
                    val s = l.s
                    val absX32 = if (s.deltaSameTick) prevSpawnX32 + s.x32 else s.x32
                    val absY32 = if (s.deltaSameTick) prevSpawnY32 + s.y32 else s.y32
                    val absZ32 = if (s.deltaSameTick) prevSpawnZ32 + s.z32 else s.z32
                    prevSpawnX32 = absX32; prevSpawnY32 = absY32; prevSpawnZ32 = absZ32

                    val x = absX32 / 32.0; val y = absY32 / 32.0; val z = absZ32 / 32.0
                    val yawF = unpack(s.yaw); val pitchF = unpack(s.pitch); val headF = unpack(s.head)
                    if (s.hasVel) Mobs.lpFrom18(s.svx, s.svy, s.svz, tmpD) else { tmpD[0] = 0.0; tmpD[1] = 0.0; tmpD[2] = 0.0 }
                    val vx = tmpD[0]; val vy = tmpD[1]; val vz = tmpD[2]

                    val st = State(x, y, z, x, y, z, yawF, pitchF, s.yaw and 255, s.pitch and 255,
                        vx = vx, vy = vy, vz = vz, svx = s.svx, svy = s.svy, svz = s.svz, has18 = true)
                    states.put(s.slot, st)

                    val eid = -400000 - s.slot
                    into += Spawn(eid, UUID(0L, s.slot.toLong()), "minecraft:armor_stand", x, y, z, vx, vy, vz, pitchF, yawF, headF, s.spawnData)

                    if (s.leadStill) {
                        st.vx = 0.0; st.vy = 0.0; st.vz = 0.0; st.svx = 0; st.svy = 0; st.svz = 0; st.has18 = true
                        into += Motion(eid, 0.0, 0.0, 0.0)
                    }
                    if (s.dataDef >= 0) {
                        val d = DataDefs.byIndex(s.dataDef)
                        if (d.idx.size > 1) st.lastData = d
                        into += Data(eid, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                    }
                    if (s.attrDef >= 0) {
                        val a = AttrDefs.unpermute(AttrDefs.byIndex(s.attrDef), s.attrPerm)
                        into += Attributes(eid, a.names.indices.map { Attribute(a.names[it], a.bases[it], a.mods[it]) })
                    }
                    if (s.trailStill) {
                        st.vx = 0.0; st.vy = 0.0; st.vz = 0.0; st.svx = 0; st.svy = 0; st.svz = 0; st.has18 = true
                        into += Motion(eid, 0.0, 0.0, 0.0)
                    }
                    if (s.gearDef >= 0) {
                        val g = GearDefs.byIndex(s.gearDef)
                        into += Gear(eid, g.slots.map { EquipmentSlot.entries[it].name }, g.items.toList())
                    }
                }
                is StandNew -> {
                    val yaw = unpack(l.yaw); val pitch = unpack(l.pitch)
                    states.put(l.id, State(l.x, l.y, l.z, l.x, l.y, l.z, yaw, pitch, l.yaw and 255, l.pitch and 255))
                    into += Spawn(-400000 - l.id, UUID(0L, l.id.toLong()), "minecraft:armor_stand", l.x, l.y, l.z, 0.0, 0.0, 0.0, pitch, yaw, unpack(l.head), 0)
                }
                is StandNewv -> {
                    val yaw = unpack(l.yaw); val pitch = unpack(l.pitch)
                    val ok18 = Mobs.to18(l.v[0], l.v[1], l.v[2], tmpI, tmpD)
                    states.put(l.id, State(l.x, l.y, l.z, l.x, l.y, l.z, yaw, pitch, l.yaw and 255, l.pitch and 255,
                        vx = l.v[0], vy = l.v[1], vz = l.v[2],
                        svx = if (ok18) tmpI[0] else 0, svy = if (ok18) tmpI[1] else 0, svz = if (ok18) tmpI[2] else 0, has18 = ok18))
                    into += Spawn(-400000 - l.id, UUID(0L, l.id.toLong()), "minecraft:armor_stand", l.x, l.y, l.z, l.v[0], l.v[1], l.v[2], pitch, yaw, unpack(l.head), l.data)
                }
                is StandNoop -> into += Move(-400000 - l.id, shortArrayOf(0, 0, 0), null, 0f, 0f, false, false)
                is StandNoops -> {
                    for (slot in l.ids) into += Move(-400000 - slot, shortArrayOf(0, 0, 0), null, 0f, 0f, false, false)
                }
                is StandMstep32 -> {
                    val st = states.get(l.id)!!
                    val dx32 = ((st.lastDx32 + l.dx) and 255).toByte().toInt()
                    val dy32 = ((st.lastDy32 + l.dy) and 255).toByte().toInt()
                    val dz32 = ((st.lastDz32 + l.dz) and 255).toByte().toInt()
                    st.lastDx32 = dx32; st.lastDy32 = dy32; st.lastDz32 = dz32
                    val dx = dx32 * 128; val dy = dy32 * 128; val dz = dz32 * 128
                    st.px = st.x; st.py = st.y; st.pz = st.z
                    st.x += dx / 4096.0; st.y += dy / 4096.0; st.z += dz / 4096.0
                    into += Move(-400000 - l.id, shortArrayOf(dx.toShort(), dy.toShort(), dz.toShort()), null, 0f, 0f, false, l.ground == 1)
                }
                is StandMove32 -> {
                    val st = states.get(l.id)!!
                    val dx32 = ((st.lastDx32 + l.dx) and 255).toByte().toInt()
                    val dy32 = ((st.lastDy32 + l.dy) and 255).toByte().toInt()
                    val dz32 = ((st.lastDz32 + l.dz) and 255).toByte().toInt()
                    st.lastDx32 = dx32; st.lastDy32 = dy32; st.lastDz32 = dz32
                    val dx = dx32 * 128; val dy = dy32 * 128; val dz = dz32 * 128
                    val yawB = (st.yawB + l.yaw) and 255
                    val pitchB = (st.pitchB + l.pitch) and 255
                    val yawF = unpack(yawB); val pitchF = unpack(pitchB)
                    st.px = st.x; st.py = st.y; st.pz = st.z
                    st.x += dx / 4096.0; st.y += dy / 4096.0; st.z += dz / 4096.0
                    st.yawB = yawB; st.pitchB = pitchB; st.yaw = yawF; st.pitch = pitchF
                    into += Move(-400000 - l.id, shortArrayOf(dx.toShort(), dy.toShort(), dz.toShort()), null, yawF, pitchF, true, l.ground == 1)
                }
                is StandMturnd -> {
                    val st = states.get(l.id)!!
                    val yawB = (st.yawB + l.dyaw) and 255
                    val pitchB = (st.pitchB + l.dpitch) and 255
                    val yawF = unpack(yawB); val pitchF = unpack(pitchB)
                    st.px = st.x; st.py = st.y; st.pz = st.z
                    st.yawB = yawB; st.pitchB = pitchB; st.yaw = yawF; st.pitch = pitchF
                    into += Move(-400000 - l.id, shortArrayOf(0, 0, 0), null, yawF, pitchF, true, l.ground == 1)
                }
                is StandMstep -> {
                    states.get(l.id)?.let {
                        it.px = it.x; it.py = it.y; it.pz = it.z
                        it.x += l.dx / 4096.0; it.y += l.dy / 4096.0; it.z += l.dz / 4096.0
                    }
                    into += Move(-400000 - l.id, shortArrayOf(l.dx.toShort(), l.dy.toShort(), l.dz.toShort()), null, 0f, 0f, false, l.ground == 1)
                }
                is StandMturn -> {
                    val yaw = unpack(l.yaw); val pitch = unpack(l.pitch)
                    states.get(l.id)?.let {
                        it.px = it.x; it.py = it.y; it.pz = it.z
                        it.yawB = l.yaw and 255; it.pitchB = l.pitch and 255
                        it.yaw = yaw; it.pitch = pitch
                    }
                    into += Move(-400000 - l.id, shortArrayOf(0, 0, 0), null, yaw, pitch, true, l.ground == 1)
                }
                is StandMove -> {
                    val yaw = unpack(l.yaw); val pitch = unpack(l.pitch)
                    states.get(l.id)?.let {
                        it.px = it.x; it.py = it.y; it.pz = it.z
                        it.x += l.dx / 4096.0; it.y += l.dy / 4096.0; it.z += l.dz / 4096.0
                        it.yawB = l.yaw and 255; it.pitchB = l.pitch and 255
                        it.yaw = yaw; it.pitch = pitch
                    }
                    into += Move(-400000 - l.id, shortArrayOf(l.dx.toShort(), l.dy.toShort(), l.dz.toShort()), null, yaw, pitch, true, l.ground == 1)
                }
                is StandSpin -> {
                    val s = states.get(l.id)!!
                    val g = (l.flags and 1) == 1
                    val ym = (l.flags ushr 1) and 7
                    val yawm = (l.flags ushr 4) and 7
                    val ey = applySpinY(s.y, s.dy, ym)
                    val eyaw = applySpinYaw(s.yaw, s.dyaw, yawm)
                    afterSync(s, s.x, ey, s.z, eyaw, 0f)
                    into += Sync(-400000 - l.id, s.x, ey, s.z, null, null, eyaw, 0f, true, true, g)
                }
                is StandSyncr -> {
                    val s = states.get(l.id)!!
                    val r = l.r
                    val px: Double; val py: Double; val pz: Double
                    val pyaw: Float; val ppitch: Float
                    when (r.flags) {
                        0 -> { px = s.x; py = s.y; pz = s.z; pyaw = s.yaw; ppitch = s.pitch }
                        1 -> { px = 2.0 * s.x - s.px; py = 2.0 * s.y - s.py; pz = 2.0 * s.z - s.pz; pyaw = s.yaw + s.dyaw; ppitch = s.pitch }
                        2 -> { px = s.x; py = nextY100(s.y, 0.01); pz = s.z; pyaw = s.yaw + 2.0f; ppitch = 0f }
                        3 -> { px = s.x; py = nextY100(s.y, -0.01); pz = s.z; pyaw = s.yaw + 2.0f; ppitch = 0f }
                        else -> { px = s.x; py = s.y; pz = s.z; pyaw = s.yaw + 18.0f; ppitch = 0f }
                    }
                    val ex = Mobs.orderedToDouble(Mobs.doubleToOrdered(px) + r.dx)
                    val ey = Mobs.orderedToDouble(Mobs.doubleToOrdered(py) + r.dy)
                    val ez = Mobs.orderedToDouble(Mobs.doubleToOrdered(pz) + r.dz)
                    val eyaw = Mobs.orderedToFloat(Mobs.floatToOrdered(pyaw) + r.dyaw)
                    val epitch = Mobs.orderedToFloat(Mobs.floatToOrdered(ppitch) + r.dpitch)
                    afterSync(s, ex, ey, ez, eyaw, epitch)
                    into += Sync(-400000 - l.id, ex, ey, ez, null, null, eyaw, epitch, true, true, r.ground == 1)
                }
                is StandBob -> {
                    val s = states.get(l.id)!!
                    afterSync(s, s.x, l.y, s.z, l.yaw, 0f)
                    into += Sync(-400000 - l.id, s.x, s.y, s.z, null, null, s.yaw, 0f, true, true, l.ground == 1)
                }
                is StandSync -> {
                    states.get(l.id)?.let { afterSync(it, l.x, l.y, l.z, l.yaw, l.pitch) }
                    into += Sync(-400000 - l.id, l.x, l.y, l.z, null, null, l.yaw, l.pitch, true, true, l.ground == 1)
                }
                is StandHead -> into += Head(-400000 - l.id, unpack(l.yaw))
                is StandStill -> {
                    states.get(l.id)?.let { it.vx = 0.0; it.vy = 0.0; it.vz = 0.0; it.svx = 0; it.svy = 0; it.svz = 0; it.has18 = true }
                    into += Motion(-400000 - l.id, 0.0, 0.0, 0.0)
                }
                is StandMsame -> {
                    val st = states.get(l.id)!!
                    into += Motion(-400000 - l.id, st.vx, st.vy, st.vz)
                }
                is StandVy -> {
                    val st = states.get(l.id)!!
                    val sy = (if (st.has18) st.svy else 0) + l.dvy
                    Mobs.lpFrom18(0, sy, 0, tmpD)
                    st.vx = tmpD[0]; st.vy = tmpD[1]; st.vz = tmpD[2]
                    st.svx = 0; st.svy = sy; st.svz = 0; st.has18 = true
                    into += Motion(-400000 - l.id, tmpD[0], tmpD[1], tmpD[2])
                }
                is StandVd18 -> {
                    val st = states.get(l.id)!!
                    val sx = (if (st.has18) st.svx else 0) + l.dvx
                    val sy = (if (st.has18) st.svy else 0) + l.dvy
                    val sz = (if (st.has18) st.svz else 0) + l.dvz
                    Mobs.lpFrom18(sx, sy, sz, tmpD)
                    st.vx = tmpD[0]; st.vy = tmpD[1]; st.vz = tmpD[2]
                    st.svx = sx; st.svy = sy; st.svz = sz; st.has18 = true
                    into += Motion(-400000 - l.id, tmpD[0], tmpD[1], tmpD[2])
                }
                is StandMotion -> {
                    states.get(l.id)?.let { it.vx = l.v[0]; it.vy = l.v[1]; it.vz = l.v[2]; it.svx = 0; it.svy = 0; it.svz = 0; it.has18 = false }
                    into += Motion(-400000 - l.id, l.v[0], l.v[1], l.v[2])
                }
                is StandDatad -> {
                    val d = DataDefs.byIndex(l.def)
                    if (d.idx.size > 1) states.get(l.id)?.lastData = d
                    into += Data(-400000 - l.id, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is StandDatar -> {
                    val d = states.get(l.id)!!.lastData!!
                    into += Data(-400000 - l.id, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is StandDatap -> {
                    val s = states.get(l.id)!!
                    val prev = s.lastData!!
                    val p = l.values
                    val nv = prev.vals.copyOf()
                    for (k in p.idx.indices) nv[prev.idx.indexOf(p.idx[k])] = p.vals[k]
                    val cur = Datas(prev.idx, prev.types, nv)
                    s.lastData = cur
                    into += Data(-400000 - l.id, cur.idx.indices.map { Datum(cur.idx[it], cur.types[it], cur.vals[it]) })
                }
                is StandData -> {
                    val d = l.values
                    if (d.idx.size > 1) states.get(l.id)?.lastData = d
                    into += Data(-400000 - l.id, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is StandAttrd -> {
                    val a = AttrDefs.byIndex(l.def)
                    into += Attributes(-400000 - l.id, a.names.indices.map { Attribute(a.names[it], a.bases[it], a.mods[it]) })
                }
                is StandAttrp -> {
                    val a = AttrDefs.unpermute(AttrDefs.byIndex(l.def), l.perm)
                    into += Attributes(-400000 - l.id, a.names.indices.map { Attribute(a.names[it], a.bases[it], a.mods[it]) })
                }
                is StandAttributes -> {
                    val a = l.values
                    into += Attributes(-400000 - l.id, a.names.indices.map { Attribute(a.names[it], a.bases[it], a.mods[it]) })
                }
                is StandGeard -> {
                    val g = GearDefs.byIndex(l.def)
                    into += Gear(-400000 - l.id, g.slots.map { EquipmentSlot.entries[it].name }, g.items.toList())
                }
                is StandGear -> {
                    val g = l.slots
                    into += Gear(-400000 - l.id, g.slots.map { EquipmentSlot.entries[it].name }, g.items.toList())
                }
                is StandRide -> into += Riders(-400000 - l.id, IntArray(l.riders.size) { EntityRefs.unpack(l.riders[it]) })
                is StandOut -> {
                    for (s in l.ids) states.remove(s)
                    into += Gone(IntArray(l.ids.size) { -400000 - l.ids[it] })
                }
                else -> {}
            }
        }
    }
}

// Display entities (item_display, block_display, text_display). Cosmetic displays matching catalogue/entities.txt
// (e.g. hypixel_skyblock:item/cosmetic/* footprint flowers: 100% of item_displays in current runs) are dropped cleanly
// unless Encoder.extras is on; non-cosmetic displays (and all displays when extras is on) use data.def + compact
// disp.xform for 3-field (delay, translation, scale) transform updates.
object Displays {
    var stats: HashMap<String, Int>? = null

    private class Disp(val entityId: Int, val slot: Int, var lastData: Datas? = null)
    private class Pending(val spawn: ClientboundAddEntityPacket) { val packets = ArrayList<Any>(3) }

    private val active = Int2ObjectOpenHashMap<Disp>()
    private val pending = Int2ObjectOpenHashMap<Pending>()
    private val dropped = IntOpenHashSet()
    private val freeSlots = IntArrayList()
    private val pendingOut = IntArrayList()
    private var nextSlot = 0

    fun reset() {
        active.clear()
        pending.clear()
        dropped.clear()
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
            write(DispOut(out))
        }
        reset()
    }

    fun isDisplayType(type: EntityType<*>): Boolean =
        type === EntityTypes.ITEM_DISPLAY || type === EntityTypes.BLOCK_DISPLAY || type === EntityTypes.TEXT_DISPLAY

    fun has(id: Int) = Rooms.on && (active.containsKey(id) || pending.containsKey(id) || dropped.contains(id))

    fun activeSlotOf(id: Int): Int {
        if (!Rooms.on || dropped.contains(id)) return -1
        active.get(id)?.let { return it.slot }
        if (pending.containsKey(id)) return materialize(id)?.slot ?: -1
        return -1
    }

    fun flushTick() {
        if (pending.isEmpty()) return
        val ids = pending.keys.toIntArray()
        for (id in ids) materialize(id)
    }

    fun spawn(p: ClientboundAddEntityPacket): Boolean {
        if (!Rooms.on || !isDisplayType(p.getType())) return false
        val id = p.getId()
        if (dropped.contains(id)) { note("displays: cosmetic dropped"); return true }
        val yaw = angle(p.getYRot()); val pitch = angle(p.getXRot()); val head = angle(p.getYHeadRot())
        if (yaw == NO || pitch == NO || head == NO) return false
        if (BuiltInRegistries.ENTITY_TYPE.getId(p.getType()) < 0) return false
        val existing = active.get(id)
        if (existing != null) {
            emitSpawn(existing.slot, p, yaw, pitch, head)
            return true
        }
        pending.put(id, Pending(p))
        return true
    }

    fun motion(p: ClientboundSetEntityMotionPacket): Boolean {
        if (!Rooms.on) return false
        val id = p.id()
        if (dropped.contains(id)) { note("displays: cosmetic dropped"); return true }
        pending.get(id)?.let { it.packets += p; return true }
        val d = active.get(id) ?: return false
        emitMotion(d.slot, p)
        return true
    }

    fun move(p: ClientboundMoveEntityPacket): Boolean {
        if (!Rooms.on) return false
        val id = Peek.id(p)
        if (dropped.contains(id)) { note("displays: cosmetic dropped"); return true }
        if (pending.containsKey(id)) materialize(id)
        val disp = active.get(id) ?: return false
        val d = p.getPositionDelta() as? VecDelta.Linear ?: return false
        val g = if (p.isOnGround()) 1 else 0
        val dx = d.xa().toInt(); val dy = d.ya().toInt(); val dz = d.za().toInt()
        if (!p.hasRotation()) { write(DispMstep(disp.slot, g, dx, dy, dz)); return true }
        val yaw = angle(p.getYRot()); val pitch = angle(p.getXRot())
        if (yaw == NO || pitch == NO) return false
        write(DispMove(disp.slot, g, dx, dy, dz, yaw and 255, pitch and 255))
        return true
    }

    fun sync(p: ClientboundEntityPositionSyncPacket): Boolean {
        if (!Rooms.on) return false
        val id = p.id()
        if (dropped.contains(id)) { note("displays: cosmetic dropped"); return true }
        if (pending.containsKey(id)) materialize(id)
        val disp = active.get(id) ?: return false
        if (p.position() !is PositionPath.Linear || !p.hasPosition() || !p.hasRotation()) return false
        val e = p.position().endPosition()
        write(DispSync(disp.slot, if (p.onGround()) 1 else 0, e.x, e.y, e.z, p.yRot(), p.xRot()))
        return true
    }

    fun head(p: ClientboundRotateHeadPacket): Boolean {
        if (!Rooms.on) return false
        val id = Peek.id(p)
        if (dropped.contains(id)) { note("displays: cosmetic dropped"); return true }
        val yaw = angle(p.getYHeadRot())
        if (yaw == NO) return false
        pending.get(id)?.let { it.packets += p; return true }
        val disp = active.get(id) ?: return false
        write(DispHead(disp.slot, yaw and 255))
        return true
    }

    fun dataPacket(p: ClientboundSetEntityDataPacket): Boolean {
        if (!Rooms.on) return false
        val id = p.id()
        if (dropped.contains(id)) { note("displays: cosmetic dropped"); return true }
        val isPend = pending.containsKey(id)
        val isAct = !isPend && active.containsKey(id)
        if (!isPend && !isAct) return false

        // Zero-JSON cosmetic item_model check directly on MC's ItemStack (index 23 on item_display).
        if (!Encoder.extras) {
            for (item in p.packedItems()) {
                if (item.id() == 23) {
                    val v = item.value()
                    if (v is ItemStack && (EntityDrops.isDroppedModel(v) || EntityDrops.isDroppedHead(v))) {
                        dropDisp(id)
                        return true
                    }
                }
            }
        }
        if (isPend) {
            pending.get(id)!!.packets += p
            materialize(id)
            return true
        }
        val disp = active.get(id) ?: return false
        return emitData(disp, p)
    }

    fun removeOne(id: Int): Boolean {
        if (dropped.remove(id)) { note("displays: cosmetic dropped"); return true }
        if (pending.remove(id) != null) return true
        val disp = active.remove(id) ?: return false
        pendingOut.add(disp.slot)
        freeSlots.add(disp.slot)
        return true
    }

    fun flushOut() {
        if (!pendingOut.isEmpty) {
            write(DispOut(pendingOut.toIntArray()))
            pendingOut.clear()
        }
    }

    private fun dropDisp(id: Int) {
        pending.remove(id)
        val d = active.remove(id)
        if (d != null) {
            freeSlots.add(d.slot)
            write(DispOut(intArrayOf(d.slot)))
        }
        dropped.add(id)
        note("displays: cosmetic dropped")
    }

    private fun materialize(id: Int): Disp? {
        val pend = pending.remove(id) ?: return active.get(id)
        val sp = pend.spawn
        val yaw = angle(sp.getYRot()); val pitch = angle(sp.getXRot()); val head = angle(sp.getYHeadRot())
        if (yaw == NO || pitch == NO || head == NO) return null
        val slot = if (freeSlots.isEmpty) nextSlot++ else freeSlots.removeInt(freeSlots.size - 1)
        val d = Disp(id, slot)
        active.put(id, d)
        emitSpawn(slot, sp, yaw, pitch, head)
        for (pkt in pend.packets) {
            when (pkt) {
                is ClientboundSetEntityMotionPacket -> emitMotion(slot, pkt)
                is ClientboundSetEntityDataPacket -> emitData(d, pkt)
                is ClientboundRotateHeadPacket -> {
                    val hy = angle(pkt.getYHeadRot())
                    if (hy != NO) write(DispHead(slot, hy and 255))
                }
            }
        }
        return d
    }

    private fun emitSpawn(slot: Int, p: ClientboundAddEntityPacket, yaw: Int, pitch: Int, head: Int) {
        val kind = BuiltInRegistries.ENTITY_TYPE.getId(p.getType())
        val m = p.getMovement()
        val data = p.getData()
        if (m == Vec3.ZERO && data == 0) {
            write(DispNew(slot, kind, p.getX(), p.getY(), p.getZ(), yaw and 255, pitch and 255, head and 255))
        } else {
            write(DispNewv(slot, kind, p.getX(), p.getY(), p.getZ(), yaw and 255, pitch and 255, head and 255, doubleArrayOf(m.x, m.y, m.z), data))
        }
    }

    private fun emitMotion(slot: Int, p: ClientboundSetEntityMotionPacket) {
        val m = p.movement()
        if (m.x == 0.0 && m.y == 0.0 && m.z == 0.0) write(DispStill(slot))
        else write(DispMotion(slot, doubleArrayOf(m.x, m.y, m.z)))
    }

    private fun emitData(disp: Disp, p: ClientboundSetEntityDataPacket): Boolean {
        val items = p.packedItems()
        val n = items.size
        // Hot path: 3-entry (delay, translation, scale) transform animation update.
        if (n == 3) {
            val d0 = Values.datum(items[0]); val d1 = Values.datum(items[1]); val d2 = Values.datum(items[2])
            val v0 = d0.value; val v1 = d1.value; val v2 = d2.value
            if (d0.index == 8 && d0.type == 1 && v0 is Int &&
                d1.index == 11 && d1.type == 39 && v1 is FloatArray && v1.size == 3 &&
                d2.index == 12 && d2.type == 39 && v2 is FloatArray && v2.size == 3) {
                write(DispXform(disp.slot, v0, v1[0], v1[1], v1[2], v2[0], v2[1], v2[2]))
                return true
            }
        }
        val idx = IntArray(n); val types = IntArray(n); val vals = arrayOfNulls<Any?>(n)
        for (i in 0 until n) {
            val d = Values.datum(items[i])
            if (d.index !in 0..255 || d.type !in 0..255) return false
            if (d.value is Item) Items.ensure(d.value, ::write)
            idx[i] = d.index; types[i] = d.type; vals[i] = d.value
        }
        val cur = Datas(idx, types, vals)
        val prev = disp.lastData
        if (prev != null && prev.same(cur)) {
            write(DispDatar(disp.slot))
            return true
        }
        disp.lastData = cur
        val def = DataDefs.ensure(cur, ::write)
        if (def != null) write(DispDatad(disp.slot, def))
        else write(DispData(disp.slot, cur))
        return true
    }

    private fun write(l: Line) {
        Encoder.write(l)
        stats?.let { s ->
            s.merge("displays: lines " + l.formName, 1, Int::plus)
            s.merge("displays: bytes " + l.formName, Log.bytes, Int::plus)
            s.merge("displays: bytes", Log.bytes, Int::plus)
        }
    }

    private fun note(k: String) { stats?.merge(k, 1, Int::plus) }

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
                is DispNew -> {
                    val type = BuiltInRegistries.ENTITY_TYPE.getKey(BuiltInRegistries.ENTITY_TYPE.byId(l.kind)).toString()
                    into += Spawn(-600000 - l.id, UUID(0L, l.id.toLong()), type, l.x, l.y, l.z, 0.0, 0.0, 0.0, unpack(l.pitch), unpack(l.yaw), unpack(l.head), 0)
                }
                is DispNewv -> {
                    val type = BuiltInRegistries.ENTITY_TYPE.getKey(BuiltInRegistries.ENTITY_TYPE.byId(l.kind)).toString()
                    into += Spawn(-600000 - l.id, UUID(0L, l.id.toLong()), type, l.x, l.y, l.z, l.v[0], l.v[1], l.v[2], unpack(l.pitch), unpack(l.yaw), unpack(l.head), l.data)
                }
                is DispStill -> into += Motion(-600000 - l.id, 0.0, 0.0, 0.0)
                is DispMotion -> into += Motion(-600000 - l.id, l.v[0], l.v[1], l.v[2])
                is DispMstep -> into += Move(-600000 - l.id, shortArrayOf(l.dx.toShort(), l.dy.toShort(), l.dz.toShort()), null, 0f, 0f, false, l.ground == 1)
                is DispMove -> into += Move(-600000 - l.id, shortArrayOf(l.dx.toShort(), l.dy.toShort(), l.dz.toShort()), null, unpack(l.yaw), unpack(l.pitch), true, l.ground == 1)
                is DispSync -> into += Sync(-600000 - l.id, l.x, l.y, l.z, null, null, l.yaw, l.pitch, true, true, l.ground == 1)
                is DispHead -> into += Head(-600000 - l.id, unpack(l.yaw))
                is DispXform -> into += Data(-600000 - l.id, listOf(
                    Datum(8, 1, l.delay),
                    Datum(11, 39, floatArrayOf(l.tx, l.ty, l.tz)),
                    Datum(12, 39, floatArrayOf(l.sx, l.sy, l.sz))
                ))
                is DispDatad -> {
                    val d = DataDefs.byIndex(l.def)
                    lastData.put(l.id, d)
                    into += Data(-600000 - l.id, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is DispDatar -> {
                    val d = lastData.get(l.id)!!
                    into += Data(-600000 - l.id, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is DispData -> {
                    val d = l.values
                    lastData.put(l.id, d)
                    into += Data(-600000 - l.id, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is DispOut -> {
                    for (s in l.ids) lastData.remove(s)
                    into += Gone(IntArray(l.ids.size) { -600000 - l.ids[it] })
                }
                else -> {}
            }
        }
    }
}
