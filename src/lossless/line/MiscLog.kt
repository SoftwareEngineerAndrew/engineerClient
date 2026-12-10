package adm.line

import io.netty.buffer.Unpooled
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.nbt.ByteTag
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.IntTag
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.ComponentSerialization
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.common.ServerboundPongPacket
import net.minecraft.network.protocol.game.*
import net.minecraft.world.clock.ClockNetworkState
import net.minecraft.world.clock.WorldClock
import net.minecraft.world.entity.PositionMoveRotation
import net.minecraft.world.entity.Relative
import net.minecraft.world.entity.player.Abilities
import net.minecraft.world.level.block.Blocks as McBlocks
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.saveddata.maps.MapDecoration
import net.minecraft.world.level.saveddata.maps.MapId
import net.minecraft.world.level.saveddata.maps.MapItemSavedData
import net.minecraft.world.phys.Vec3
import java.util.Optional

// Stateful 100%-lossless encoder and lockstep Reader for session, map-item, block-misc, and clientbound You packets:
//   - ClientboundPingPacket (sess.ping1 / sess.ping)
//   - ClientboundSetTimePacket (sess.time20 / sess.time)
//   - ClientboundBlockChangedAckPacket (sess.ack1 / sess.ack)
//   - ClientboundBlockEntityDataPacket (block.bedef / block.be3 / block.be)
//   - ClientboundBlockEventPacket (block.evz / block.ev0 / block.ev)
//   - ClientboundMapItemDataPacket (map.meta / map.decor / map.px)
//   - ClientboundSetHealthPacket, ClientboundSetExperiencePacket, ClientboundPlayerAbilitiesPacket, ClientboundPlayerPositionPacket
object MiscLog {
    var stats: HashMap<String, Int>? = null
    // Verification tap for MiscCheck (null during ADM_TIME / live play -> zero overhead).
    var rawTap: ((Packet<*>) -> Unit)? = null

    private val EMPTY_BYTES = ByteArray(0)
    private val write = Encoder.write

    private class BeKey(val typeId: Int, val nbt: ByteArray) {
        private val h = typeId * 31 + nbt.contentHashCode()
        override fun hashCode() = h
        override fun equals(other: Any?) = other is BeKey && typeId == other.typeId && nbt.contentEquals(other.nbt)
    }

    private class MapState {
        var hasMeta = false
        var scale: Byte = 0
        var locked = false
        var prevDecor: List<MapDecoration>? = null
        val pixels = ByteArray(16384)
    }

    // Ping / Pong state
    private var prevPing = 0
    private var prevPong = 0

    // Chunk unload state
    private var lastForgetX = 0
    private var lastForgetZ = 0

    // Chunk-embedded BlockEntity dedup: BlockPos.asLong -> (defId << 16) | (rot & 0xffff)
    private val seenBePos = Long2LongOpenHashMap(1024).apply { defaultReturnValue(Long.MIN_VALUE) }

    // SetTime state
    private var hasTime = false
    private var prevGameTime = 0L
    private var prevClocks: LinkedHashMap<Holder<WorldClock>, ClockNetworkState>? = null

    // BlockChangedAck state
    private var prevAck = -1

    // BlockEntityData state
    private val beDefs = HashMap<BeKey, Int>()
    private var nextBeDef = 0
    private var lastBeX = 0
    private var lastBeY = 0
    private var lastBeZ = 0

    // BlockEvent state (for pale_oak_sapling(0,0) delta coordinates)
    private var lastEvX = 0
    private var lastEvY = 0
    private var lastEvZ = 0

    // MapItemData per-mapId state
    private val maps = Int2ObjectOpenHashMap<MapState>()

    // You clientbound state
    private var hasHp = false
    private var lastHpBits = 0
    private var lastFood = 0
    private var lastSatBits = 0

    private var hasXp = false
    private var lastXpProgBits = 0
    private var lastXpTotal = 0
    private var lastXpLevel = 0

    // Scratch buffers
    private val encBuf = Unpooled.buffer(1024)
    private val blobOut = LogOut()

    fun reset() {
        prevPing = 0
        prevPong = 0
        lastForgetX = 0
        lastForgetZ = 0
        seenBePos.clear()
        hasTime = false
        prevGameTime = 0L
        prevClocks = null
        prevAck = -1
        beDefs.clear()
        nextBeDef = 0
        lastBeX = 0
        lastBeY = 0
        lastBeZ = 0
        lastEvX = 0
        lastEvY = 0
        lastEvZ = 0
        maps.clear()
        hasHp = false
        lastHpBits = 0
        lastFood = 0
        lastSatBits = 0
        hasXp = false
        lastXpProgBits = 0
        lastXpTotal = 0
        lastXpLevel = 0
    }

    fun ping(p: ClientboundPingPacket): Boolean {
        if (!Rooms.on) return false
        rawTap?.invoke(p)
        val id = p.getId()
        val d = id - prevPing
        prevPing = id
        if (d == -1) {
            write(SessPing1)
            stats?.merge("misc: ping1", 1, Int::plus)
        } else {
            write(SessPing(d))
            stats?.merge("misc: ping", 1, Int::plus)
        }
        return true
    }

    fun pong(p: ServerboundPongPacket): Boolean {
        if (!Rooms.on) return false
        rawTap?.invoke(p)
        val id = p.getId()
        val d = id - prevPong
        prevPong = id
        if (d == -1) {
            write(SessPong1)
            stats?.merge("misc: pong1", 1, Int::plus)
        } else {
            write(SessPong(d))
            stats?.merge("misc: pong", 1, Int::plus)
        }
        return true
    }

    fun forgetChunk(p: ClientboundForgetLevelChunkPacket): Boolean {
        if (!Rooms.on) return false
        rawTap?.invoke(p)
        val cx = p.pos().x()
        val cz = p.pos().z()
        write(ChunkForget(cx - lastForgetX, cz - lastForgetZ))
        lastForgetX = cx
        lastForgetZ = cz
        stats?.merge("misc: forgetChunk", 1, Int::plus)
        return true
    }

    fun setTime(p: ClientboundSetTimePacket): Boolean {
        if (!Rooms.on) return false
        val gt = p.gameTime()
        val cu = p.clockUpdates()
        val pc = prevClocks
        if (hasTime && pc != null && gt == prevGameTime + 20L && cu.size == pc.size && clocksPlus20(pc, cu)) {
            rawTap?.invoke(p)
            prevGameTime = gt
            val next = LinkedHashMap<Holder<WorldClock>, ClockNetworkState>(cu.size)
            for ((k, v) in cu) next[k] = v
            prevClocks = next
            write(SessTime20)
            stats?.merge("misc: time20", 1, Int::plus)
            return true
        }
        val reg = Values.registries ?: return false
        rawTap?.invoke(p)
        encBuf.clear()
        ClientboundSetTimePacket.STREAM_CODEC.encode(RegistryFriendlyByteBuf(encBuf, reg), p)
        val data = ByteArray(encBuf.readableBytes()).also { encBuf.readBytes(it) }
        hasTime = true
        prevGameTime = gt
        val next = LinkedHashMap<Holder<WorldClock>, ClockNetworkState>(cu.size)
        for ((k, v) in cu) next[k] = v
        prevClocks = next
        write(SessTime(data))
        stats?.merge("misc: time", 1, Int::plus)
        return true
    }

    private fun clocksPlus20(
        prev: LinkedHashMap<Holder<WorldClock>, ClockNetworkState>,
        cur: Map<Holder<WorldClock>, ClockNetworkState>,
    ): Boolean {
        for ((k, v) in cur) {
            val pv = prev[k] ?: return false
            if (v.totalTicks() != pv.totalTicks() + 20L ||
                v.partialTick().toRawBits() != pv.partialTick().toRawBits() ||
                v.rate().toRawBits() != pv.rate().toRawBits()
            ) return false
        }
        return true
    }

    fun ack(p: ClientboundBlockChangedAckPacket): Boolean {
        if (!Rooms.on) return false
        val seq = p.sequence()
        if (seq < 0) return false
        rawTap?.invoke(p)
        if (seq == prevAck + 1) {
            prevAck = seq
            write(SessAck1)
            stats?.merge("misc: ack1", 1, Int::plus)
        } else {
            prevAck = seq
            write(SessAck(seq))
            stats?.merge("misc: ack", 1, Int::plus)
        }
        return true
    }

    fun blockEntity(p: ClientboundBlockEntityDataPacket): Boolean {
        if (!Rooms.on) return false
        val typeId = BuiltInRegistries.BLOCK_ENTITY_TYPE.getId(p.getType())
        if (typeId < 0) return false
        val pos = p.getPos()
        val tag = p.getTag()
        val tx = tag.get("x") as? IntTag ?: return false
        val ty = tag.get("y") as? IntTag ?: return false
        val tz = tag.get("z") as? IntTag ?: return false
        if (tx.value() != pos.x || ty.value() != pos.y || tz.value() != pos.z) return false
        val rotTag = tag.get("Rot")
        val rot = when (rotTag) {
            null -> -1
            is ByteTag -> rotTag.value().toInt() and 0xff
            else -> return false
        }
        rawTap?.invoke(p)
        val stripped = tag.copy()
        stripped.remove("x")
        stripped.remove("y")
        stripped.remove("z")
        if (rot >= 0) stripped.remove("Rot")
        val nbtBytes = encodeTag(stripped)
        val key = BeKey(typeId, nbtBytes)
        var defId = beDefs[key]
        if (defId == null) {
            defId = nextBeDef++
            beDefs[key] = defId
            write(BlockBedef(typeId, nbtBytes))
            stats?.merge("misc: bedef", 1, Int::plus)
        }
        val posKey = pos.asLong()
        seenBePos.put(posKey, (defId.toLong() shl 16) or (rot.toLong() and 0xffffL))
        val dx = pos.x - lastBeX
        val dy = pos.y - lastBeY
        val dz = pos.z - lastBeZ
        lastBeX = pos.x
        lastBeY = pos.y
        lastBeZ = pos.z
        if (rot == 3) {
            write(BlockBe3(dx, dy, dz, defId))
            stats?.merge("misc: be3", 1, Int::plus)
        } else {
            write(BlockBe(dx, dy, dz, defId, rot))
            stats?.merge("misc: be", 1, Int::plus)
        }
        return true
    }

    // Emits chunk-embedded block entities (initial skulls, signs, chests, banners in ClientboundLevelChunkWithLightPacket)
    // via block.bedef / block.be3 / block.be, deduplicating identical (pos, defId, rot) across chunk reloads.
    fun chunkBlockEntities(p: ClientboundLevelChunkWithLightPacket) {
        if (!Rooms.on) return
        p.chunkData.forEachBlockEntityTag(p.x, p.z) { pos, type, tag ->
            val typeId = BuiltInRegistries.BLOCK_ENTITY_TYPE.getId(type)
            if (typeId < 0) return@forEachBlockEntityTag
            val stripped = tag?.copy() ?: CompoundTag()
            stripped.remove("x")
            stripped.remove("y")
            stripped.remove("z")
            val rotTag = stripped.get("Rot")
            val rot = if (rotTag is ByteTag) {
                stripped.remove("Rot")
                rotTag.value().toInt() and 0xff
            } else -1
            val nbtBytes = encodeTag(stripped)
            val key = BeKey(typeId, nbtBytes)
            var defId = beDefs[key]
            if (defId == null) {
                defId = nextBeDef++
                beDefs[key] = defId
                write(BlockBedef(typeId, nbtBytes))
                stats?.merge("misc: bedef", 1, Int::plus)
            }
            val posKey = pos.asLong()
            val sig = (defId.toLong() shl 16) or (rot.toLong() and 0xffffL)
            if (seenBePos.get(posKey) == sig) return@forEachBlockEntityTag
            seenBePos.put(posKey, sig)
            val dx = pos.x - lastBeX
            val dy = pos.y - lastBeY
            val dz = pos.z - lastBeZ
            lastBeX = pos.x
            lastBeY = pos.y
            lastBeZ = pos.z
            if (rot == 3) {
                write(BlockBe3(dx, dy, dz, defId))
                stats?.merge("misc: chunk.be3", 1, Int::plus)
            } else {
                write(BlockBe(dx, dy, dz, defId, rot))
                stats?.merge("misc: chunk.be", 1, Int::plus)
            }
        }
    }

    fun blockEvent(p: ClientboundBlockEventPacket): Boolean {
        if (!Rooms.on) return false
        val pos = p.getPos()
        val blk = p.getBlock()
        val b0 = p.getB0()
        val b1 = p.getB1()
        if (blk === McBlocks.PALE_OAK_SAPLING && b0 == 0 && b1 == 0) {
            rawTap?.invoke(p)
            val dx = pos.x - lastEvX
            val dy = pos.y - lastEvY
            val dz = pos.z - lastEvZ
            lastEvX = pos.x
            lastEvY = pos.y
            lastEvZ = pos.z
            if (dx == 0 && dy == 0 && dz == 1) {
                write(BlockEvz)
                stats?.merge("misc: evz", 1, Int::plus)
            } else {
                write(BlockEv0(dx, dy, dz))
                stats?.merge("misc: ev0", 1, Int::plus)
            }
            return true
        }
        val blockId = BuiltInRegistries.BLOCK.getId(blk)
        if (blockId < 0 || b0 !in 0..255 || b1 !in 0..255) return false
        rawTap?.invoke(p)
        write(BlockEv(pos.x, pos.y, pos.z, blockId, b0, b1))
        stats?.merge("misc: ev", 1, Int::plus)
        return true
    }

    fun mapData(p: ClientboundMapItemDataPacket): Boolean {
        if (!Rooms.on) return false
        val id = p.mapId().id()
        if (id < 0) return false
        val optDecor = p.decorations()
        val optPatch = p.colorPatch()
        if (optDecor.isEmpty && optPatch.isEmpty) return false
        if (optPatch.isPresent) {
            val cp = optPatch.get()
            if (cp.startX() != 0 || cp.startY() != 0 || cp.width() != 128 || cp.height() != 128 || cp.mapColors().size != 16384) {
                return false
            }
        }
        if (optDecor.isPresent) {
            for (dec in optDecor.get()) {
                if (dec.type().kind() != Holder.Kind.REFERENCE) return false
                if (BuiltInRegistries.MAP_DECORATION_TYPE.getId(dec.type().value()) < 0) return false
                if (dec.name().isPresent && Values.registries == null) return false
            }
        }
        rawTap?.invoke(p)
        val st = maps.get(id) ?: MapState().also { maps.put(id, it) }
        if (!st.hasMeta || st.scale != p.scale() || st.locked != p.locked()) {
            st.hasMeta = true
            st.scale = p.scale()
            st.locked = p.locked()
            write(MapMeta(id, p.scale().toInt() and 0xff, if (p.locked()) 1 else 0))
            stats?.merge("misc: map.meta", 1, Int::plus)
        }
        if (optPatch.isEmpty) {
            val data = encodeDecor(st, optDecor.get())
            write(MapDecor(id, data))
            stats?.merge("misc: map.decor", 1, Int::plus)
        } else {
            val hasD = optDecor.isPresent
            val dl = if (hasD) optDecor.get() else null
            val nonEmptyD = dl != null && dl.isNotEmpty()
            val flags = (if (hasD) 1 else 0) or (if (nonEmptyD) 2 else 0)
            val decorBlob = if (nonEmptyD) encodeDecor(st, dl!!) else EMPTY_BYTES
            val patchBlob = encodePatch(st.pixels, optPatch.get().mapColors())
            write(MapPx(id, flags, decorBlob, patchBlob))
            stats?.merge("misc: map.px", 1, Int::plus)
        }
        return true
    }

    fun health(p: ClientboundSetHealthPacket): Boolean {
        if (!Rooms.on) return false
        val food = p.getFood()
        if (food < 0) return false
        rawTap?.invoke(p)
        val hp = p.getHealth()
        val sat = p.getSaturation()
        val hpBits = hp.toRawBits()
        val satBits = sat.toRawBits()
        if (hasHp && hpBits == lastHpBits && food == lastFood && satBits == lastSatBits) {
            write(YouHealth0)
            stats?.merge("misc: hp0", 1, Int::plus)
        } else {
            hasHp = true
            lastHpBits = hpBits
            lastFood = food
            lastSatBits = satBits
            write(YouHealth(hp, food, sat))
            stats?.merge("misc: hp", 1, Int::plus)
        }
        return true
    }

    fun xp(p: ClientboundSetExperiencePacket): Boolean {
        if (!Rooms.on) return false
        rawTap?.invoke(p)
        val prog = p.getExperienceProgress()
        val total = p.getTotalExperience()
        val level = p.getExperienceLevel()
        val progBits = prog.toRawBits()
        if (hasXp && progBits == lastXpProgBits && total == lastXpTotal && level == lastXpLevel) {
            write(YouXp0)
            stats?.merge("misc: xp0", 1, Int::plus)
        } else {
            hasXp = true
            lastXpProgBits = progBits
            lastXpTotal = total
            lastXpLevel = level
            write(YouXp(prog, total, level))
            stats?.merge("misc: xp", 1, Int::plus)
        }
        return true
    }

    fun abilities(p: ClientboundPlayerAbilitiesPacket): Boolean {
        if (!Rooms.on) return false
        rawTap?.invoke(p)
        val flags = (if (p.isInvulnerable()) 1 else 0) or
            (if (p.isFlying()) 2 else 0) or
            (if (p.canFly()) 4 else 0) or
            (if (p.canInstabuild()) 8 else 0)
        write(YouAbil(flags, p.getFlyingSpeed(), p.getWalkingSpeed()))
        stats?.merge("misc: abil", 1, Int::plus)
        return true
    }

    fun position(p: ClientboundPlayerPositionPacket): Boolean {
        if (!Rooms.on) return false
        val id = p.id()
        val rel = Relative.pack(p.relatives())
        if (id < 0 || rel < 0) return false
        rawTap?.invoke(p)
        val c = p.change()
        val pos = c.position()
        val vel = c.deltaMovement()
        write(YouTp(id, pos.x, pos.y, pos.z, doubleArrayOf(vel.x, vel.y, vel.z), c.yRot(), c.xRot(), rel))
        stats?.merge("misc: tp", 1, Int::plus)
        return true
    }

    private fun sameDecorMeta(a: List<MapDecoration>, b: List<MapDecoration>): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) {
            if (a[i].type() != b[i].type() || a[i].name() != b[i].name()) return false
        }
        return true
    }

    private fun encodeDecor(st: MapState, dl: List<MapDecoration>): ByteArray {
        blobOut.clear()
        val prev = st.prevDecor
        if (prev != null && sameDecorMeta(prev, dl)) {
            if (dl.size <= 7) {
                var mask = 0
                for (i in dl.indices) {
                    if (dl[i].x() != prev[i].x() || dl[i].y() != prev[i].y() || dl[i].rot() != prev[i].rot()) {
                        mask = mask or (1 shl i)
                    }
                }
                blobOut.u8(mask)
                for (i in dl.indices) {
                    if ((mask and (1 shl i)) != 0) {
                        blobOut.zz((dl[i].x() - prev[i].x()).toByte().toInt())
                        blobOut.zz((dl[i].y() - prev[i].y()).toByte().toInt())
                        blobOut.zz((dl[i].rot() - prev[i].rot()).toByte().toInt())
                    }
                }
            } else {
                blobOut.u8(0x80)
                for (i in dl.indices) {
                    blobOut.zz((dl[i].x() - prev[i].x()).toByte().toInt())
                    blobOut.zz((dl[i].y() - prev[i].y()).toByte().toInt())
                    blobOut.zz((dl[i].rot() - prev[i].rot()).toByte().toInt())
                }
            }
        } else {
            blobOut.u8(0x81)
            blobOut.varint(dl.size)
            for (dec in dl) {
                val tid = BuiltInRegistries.MAP_DECORATION_TYPE.getId(dec.type().value())
                val hasName = dec.name().isPresent
                blobOut.varint((tid shl 1) or (if (hasName) 1 else 0))
                blobOut.u8(dec.x().toInt() and 0xff)
                blobOut.u8(dec.y().toInt() and 0xff)
                blobOut.u8(dec.rot().toInt() and 0xff)
                if (hasName) blobOut.blob(encodeComponent(dec.name().get()))
            }
        }
        if (dl.isNotEmpty()) st.prevDecor = ArrayList(dl)
        return blobOut.b.copyOf(blobOut.size)
    }

    private fun decodeDecor(st: MapState, data: ByteArray): List<MapDecoration> {
        val r = LogReader().apply { of(data, data.size) }
        val hdr = r.u8()
        val list: List<MapDecoration> = when {
            hdr < 0x80 -> {
                val prev = st.prevDecor ?: error("map.decor delta without previous decorations")
                val out = ArrayList<MapDecoration>(prev.size)
                for (i in prev.indices) {
                    val p = prev[i]
                    if ((hdr and (1 shl i)) != 0) {
                        val nx = (p.x().toInt() + r.zz()).toByte()
                        val ny = (p.y().toInt() + r.zz()).toByte()
                        val nr = (p.rot().toInt() + r.zz()).toByte()
                        out += MapDecoration(p.type(), nx, ny, nr, p.name())
                    } else {
                        out += p
                    }
                }
                out
            }
            hdr == 0x80 -> {
                val prev = st.prevDecor ?: error("map.decor wide delta without previous decorations")
                val out = ArrayList<MapDecoration>(prev.size)
                for (p in prev) {
                    val nx = (p.x().toInt() + r.zz()).toByte()
                    val ny = (p.y().toInt() + r.zz()).toByte()
                    val nr = (p.rot().toInt() + r.zz()).toByte()
                    out += MapDecoration(p.type(), nx, ny, nr, p.name())
                }
                out
            }
            hdr == 0x81 -> {
                val n = r.varint()
                val out = ArrayList<MapDecoration>(n)
                repeat(n) {
                    val h = r.varint()
                    val tid = h ushr 1
                    val hasName = (h and 1) != 0
                    val type = BuiltInRegistries.MAP_DECORATION_TYPE.get(tid).orElseThrow()
                    val x = r.u8().toByte()
                    val y = r.u8().toByte()
                    val rot = r.u8().toByte()
                    val name = if (hasName) Optional.of(decodeComponent(r.blob())) else Optional.empty()
                    out += MapDecoration(type, x, y, rot, name)
                }
                out
            }
            else -> error("unknown map.decor header $hdr")
        }
        if (list.isNotEmpty()) st.prevDecor = list
        return list
    }

    private fun encodePatch(cur: ByteArray, cols: ByteArray): ByteArray {
        blobOut.clear()
        var prevEnd = 0
        var i = 0
        while (i < 16384) {
            if (cur[i] == cols[i]) {
                i++
                continue
            }
            val col = cols[i]
            var j = i + 1
            while (j < 16384 && cur[j] != cols[j] && cols[j] == col) j++
            val skip = i - prevEnd
            val runLen = j - i
            if (runLen == 1) {
                blobOut.varint(skip shl 1)
                blobOut.u8(col.toInt() and 0xff)
            } else {
                blobOut.varint((skip shl 1) or 1)
                blobOut.varint(runLen - 2)
                blobOut.u8(col.toInt() and 0xff)
            }
            prevEnd = j
            i = j
        }
        System.arraycopy(cols, 0, cur, 0, 16384)
        return if (blobOut.size == 0) EMPTY_BYTES else blobOut.b.copyOf(blobOut.size)
    }

    private fun decodePatch(cur: ByteArray, patch: ByteArray): ByteArray {
        if (patch.isNotEmpty()) {
            val r = LogReader().apply { of(patch, patch.size) }
            var idx = 0
            while (r.hasMore) {
                val h = r.varint()
                val skip = h ushr 1
                val len = if ((h and 1) != 0) r.varint() + 2 else 1
                val col = r.u8().toByte()
                idx += skip
                repeat(len) { cur[idx++] = col }
            }
        }
        return cur.copyOf()
    }

    private fun encodeTag(tag: CompoundTag): ByteArray {
        encBuf.clear()
        ByteBufCodecs.TRUSTED_COMPOUND_TAG.encode(encBuf, tag)
        return ByteArray(encBuf.readableBytes()).also { encBuf.readBytes(it) }
    }

    private fun decodeTag(bytes: ByteArray): CompoundTag =
        ByteBufCodecs.TRUSTED_COMPOUND_TAG.decode(Unpooled.wrappedBuffer(bytes))

    private fun encodeComponent(c: Component): ByteArray {
        val reg = Values.registries ?: error("MiscLog.encodeComponent without registries")
        encBuf.clear()
        ComponentSerialization.TRUSTED_STREAM_CODEC.encode(RegistryFriendlyByteBuf(encBuf, reg), c)
        return ByteArray(encBuf.readableBytes()).also { encBuf.readBytes(it) }
    }

    private fun decodeComponent(bytes: ByteArray): Component {
        val reg = Values.registries ?: error("MiscLog.decodeComponent without registries")
        return ComponentSerialization.TRUSTED_STREAM_CODEC.decode(RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(bytes), reg))
    }

    // Lockstep decoder mirroring MiscLog's state machine to reconstruct exact MC packets.
    class Reader {
        private class BeDef(val type: BlockEntityType<*>, val tag: CompoundTag)

        private var prevPing = 0
        private var prevGameTime = 0L
        private var prevClocks: LinkedHashMap<Holder<WorldClock>, ClockNetworkState>? = null
        private var prevAck = -1
        private val beDefs = ArrayList<BeDef>()
        private var lastBeX = 0
        private var lastBeY = 0
        private var lastBeZ = 0
        private var lastEvX = 0
        private var lastEvY = 0
        private var lastEvZ = 0
        private val maps = Int2ObjectOpenHashMap<MapState>()
        private var lastHp = 0f
        private var lastFood = 0
        private var lastSat = 0f
        private var lastXpProg = 0f
        private var lastXpTotal = 0
        private var lastXpLevel = 0

        fun reset() {
            prevPing = 0
            prevGameTime = 0L
            prevClocks = null
            prevAck = -1
            beDefs.clear()
            lastBeX = 0
            lastBeY = 0
            lastBeZ = 0
            lastEvX = 0
            lastEvY = 0
            lastEvZ = 0
            maps.clear()
            lastHp = 0f
            lastFood = 0
            lastSat = 0f
            lastXpProg = 0f
            lastXpTotal = 0
            lastXpLevel = 0
        }

        fun expand(l: Line, out: MutableList<Packet<*>>): Boolean {
            when (l) {
                is SessPing1 -> {
                    prevPing -= 1
                    out += ClientboundPingPacket(prevPing)
                }
                is SessPing -> {
                    prevPing += l.d
                    out += ClientboundPingPacket(prevPing)
                }
                is SessTime20 -> {
                    val pc = prevClocks ?: error("sess.time20 without prior sess.time")
                    prevGameTime += 20L
                    val next = LinkedHashMap<Holder<WorldClock>, ClockNetworkState>(pc.size)
                    for ((k, v) in pc) next[k] = ClockNetworkState(v.totalTicks() + 20L, v.partialTick(), v.rate())
                    prevClocks = next
                    out += ClientboundSetTimePacket(prevGameTime, next)
                }
                is SessTime -> {
                    val reg = Values.registries ?: error("sess.time decode without registries")
                    val p = ClientboundSetTimePacket.STREAM_CODEC.decode(RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(l.data), reg))
                    prevGameTime = p.gameTime()
                    val next = LinkedHashMap<Holder<WorldClock>, ClockNetworkState>(p.clockUpdates().size)
                    for ((k, v) in p.clockUpdates()) next[k] = v
                    prevClocks = next
                    out += p
                }
                is SessAck1 -> {
                    prevAck += 1
                    out += ClientboundBlockChangedAckPacket(prevAck)
                }
                is SessAck -> {
                    prevAck = l.seq
                    out += ClientboundBlockChangedAckPacket(l.seq)
                }
                is BlockBedef -> {
                    val type = BuiltInRegistries.BLOCK_ENTITY_TYPE.byId(l.type) ?: error("unknown block entity type ${l.type}")
                    beDefs += BeDef(type, decodeTag(l.nbt))
                }
                is BlockBe3 -> {
                    lastBeX += l.dx
                    lastBeY += l.dy
                    lastBeZ += l.dz
                    val def = beDefs[l.def]
                    val tag = def.tag.copy()
                    tag.putInt("x", lastBeX)
                    tag.putInt("y", lastBeY)
                    tag.putInt("z", lastBeZ)
                    tag.putByte("Rot", 3.toByte())
                    out += Peek.blockEntityData(BlockPos(lastBeX, lastBeY, lastBeZ), def.type, tag)
                }
                is BlockBe -> {
                    lastBeX += l.dx
                    lastBeY += l.dy
                    lastBeZ += l.dz
                    val def = beDefs[l.def]
                    val tag = def.tag.copy()
                    tag.putInt("x", lastBeX)
                    tag.putInt("y", lastBeY)
                    tag.putInt("z", lastBeZ)
                    if (l.rot >= 0) tag.putByte("Rot", l.rot.toByte())
                    out += Peek.blockEntityData(BlockPos(lastBeX, lastBeY, lastBeZ), def.type, tag)
                }
                is BlockEvz -> {
                    lastEvZ += 1
                    out += ClientboundBlockEventPacket(BlockPos(lastEvX, lastEvY, lastEvZ), McBlocks.PALE_OAK_SAPLING, 0, 0)
                }
                is BlockEv0 -> {
                    lastEvX += l.dx
                    lastEvY += l.dy
                    lastEvZ += l.dz
                    out += ClientboundBlockEventPacket(BlockPos(lastEvX, lastEvY, lastEvZ), McBlocks.PALE_OAK_SAPLING, 0, 0)
                }
                is BlockEv -> {
                    val blk = BuiltInRegistries.BLOCK.byId(l.block)
                    out += ClientboundBlockEventPacket(BlockPos(l.x, l.y, l.z), blk, l.a, l.b)
                }
                is MapMeta -> {
                    val st = maps.get(l.id) ?: MapState().also { maps.put(l.id, it) }
                    st.hasMeta = true
                    st.scale = l.scale.toByte()
                    st.locked = l.locked != 0
                }
                is MapDecor -> {
                    val st = maps.get(l.id) ?: error("map.decor without map.meta for ${l.id}")
                    val decors = decodeDecor(st, l.data)
                    out += ClientboundMapItemDataPacket(MapId(l.id), st.scale, st.locked, Optional.of(decors), Optional.empty())
                }
                is MapPx -> {
                    val st = maps.get(l.id) ?: error("map.px without map.meta for ${l.id}")
                    val hasD = (l.flags and 1) != 0
                    val nonEmptyD = (l.flags and 2) != 0
                    val optDecor: Optional<List<MapDecoration>> = when {
                        !hasD -> Optional.empty()
                        nonEmptyD -> Optional.of(decodeDecor(st, l.decor))
                        else -> Optional.of(emptyList())
                    }
                    val colors = decodePatch(st.pixels, l.patch)
                    val patch = MapItemSavedData.MapPatch(0, 0, 128, 128, colors)
                    out += ClientboundMapItemDataPacket(MapId(l.id), st.scale, st.locked, optDecor, Optional.of(patch))
                }
                is YouHealth0 -> out += ClientboundSetHealthPacket(lastHp, lastFood, lastSat)
                is YouHealth -> {
                    lastHp = l.health
                    lastFood = l.food
                    lastSat = l.sat
                    out += ClientboundSetHealthPacket(l.health, l.food, l.sat)
                }
                is YouXp0 -> out += ClientboundSetExperiencePacket(lastXpProg, lastXpTotal, lastXpLevel)
                is YouXp -> {
                    lastXpProg = l.prog
                    lastXpTotal = l.total
                    lastXpLevel = l.level
                    out += ClientboundSetExperiencePacket(l.prog, l.total, l.level)
                }
                is YouAbil -> {
                    val a = Abilities()
                    a.invulnerable = (l.flags and 1) != 0
                    a.flying = (l.flags and 2) != 0
                    a.mayfly = (l.flags and 4) != 0
                    a.instabuild = (l.flags and 8) != 0
                    a.setFlyingSpeed(l.fly)
                    a.setWalkingSpeed(l.walk)
                    out += ClientboundPlayerAbilitiesPacket(a)
                }
                is YouTp -> {
                    out += ClientboundPlayerPositionPacket(
                        l.id,
                        PositionMoveRotation(Vec3(l.x, l.y, l.z), Vec3(l.v[0], l.v[1], l.v[2]), l.yaw, l.pitch),
                        Relative.unpack(l.rel),
                    )
                }
                else -> return false
            }
            return true
        }
    }
}
