package com.devgineerclient.recorder
import com.adm.events.*
import com.adm.events.core.*
import com.devgineerclient.DevgineerClient
import com.devgineerclient.mixin.MoveEntityPacketAccessor
import it.unimi.dsi.fastutil.ints.*
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.entity.EntityRenderDispatcher
import net.minecraft.client.renderer.entity.state.EntityRenderState
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.*
import net.minecraft.world.entity.*
import net.minecraft.world.entity.decoration.ItemFrame
import net.minecraft.world.entity.item.FallingBlockEntity
import net.minecraft.world.phys.Vec3
import java.util.Optional
import java.util.concurrent.*
object EntityMirror {
    private val codecs = HashMap<Int, VecDeltaCodec>(); private val types = HashMap<Int, String>()
    val packetSpawned: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    class Seed(val id: Int, val type: String, val x: Double, val y: Double, val z: Double)
    private val seeds = ConcurrentLinkedQueue<Seed>()
    fun seed(s: Seed) { seeds.add(s) }; internal fun reset() { codecs.clear(); types.clear(); packetSpawned.clear(); seeds.clear() }
    fun annotate(p: Packet<*>): String? {
        while (true) { val s = seeds.poll() ?: break; if (s.id !in codecs) codecs[s.id] = VecDeltaCodec().apply { setBase(Vec3(s.x, s.y, s.z)) }; types.putIfAbsent(s.id, s.type) }
        return when (p) {
            is ClientboundLoginPacket, is ClientboundRespawnPacket -> { reset(); null }
            is ClientboundAddEntityPacket -> { added(p.id, BuiltInRegistries.ENTITY_TYPE.getKey(p.type).toString(), p.x, p.y, p.z); null }
            is ClientboundEntityPositionSyncPacket -> sync(p.id(), p.position().endPosition())
            is ClientboundMoveEntityPacket -> move((p as MoveEntityPacketAccessor).ec_getEntityId(), p); is ClientboundRotateHeadPacket -> rotateHead(p)
            is ClientboundRemoveEntitiesPacket -> { p.entityIds.let { ids -> for (i in 0 until ids.size) removed(ids.getInt(i)) }; null }
            is ClientboundSetEntityDataPacket -> "\"etype\":${RecorderFiles.q(types[p.id()])}"
            is ClientboundTeleportEntityPacket -> if (p.relatives().let { Relative.X in it || Relative.Y in it || Relative.Z in it }) "\"absPending\":true" else abs(p.change().position()); else -> null
        }
    }
    internal fun added(id: Int, type: String, x: Double, y: Double, z: Double) { codecs[id] = VecDeltaCodec().apply { setBase(Vec3(x, y, z)) }; types[id] = type; packetSpawned.add(id) }
    internal fun removed(id: Int) { codecs.remove(id); types.remove(id) }; internal fun sync(id: Int, pos: Vec3): String { codecs.getOrPut(id) { VecDeltaCodec() }.setBase(pos); return abs(pos) }
    internal fun move(id: Int, p: ClientboundMoveEntityPacket): String? {
        val sb = StringBuilder(64)
        if (p.hasPosition()) { val c = codecs[id]; if (c == null) sb.append("\"abs\":null,\"why\":\"no base\"") else { val v = p.positionDelta.decode(c).endPosition(); c.setBase(v); sb.append(abs(v)) } }
        if (p.hasRotation()) { if (sb.isNotEmpty()) sb.append(','); sb.append("\"deg\":"); RichJson.nums(sb, p.yRot, p.xRot) }; return if (sb.isEmpty()) null else sb.toString()
    }
    internal fun rotateHead(p: ClientboundRotateHeadPacket) = StringBuilder(24).append("\"deg\":[").also { PacketJson.num(it, p.yHeadRot) }.append(']').toString()
    private fun abs(v: Vec3) = StringBuilder(64).append("\"abs\":").also { RichJson.nums(it, v.x, v.y, v.z) }.toString()
}
object EntityCapture {
    @JvmField @Volatile var movesOn = false; @JvmField @Volatile var drawnOn = false
    private val rows = EntRows(); private val drawn = DrawnTracker<Component>(); private val moves = MoveBuffer()
    private var entIds = IntArray(256); private var entData = DoubleArray(256 * EntRows.WIDTH)
    private val resnap = ArrayList<Entity>(); private var lastSession: Any? = null; private var levelRemoving = Int.MIN_VALUE
    private var kfList: List<Entity> = emptyList(); private var kfIndex = 0; private var kfChunk = 0; private var kfId = 0L
    private const val KF_PER_TICK = 100; private const val KF_MIN_PER_TICK = 8; private const val KF_BUDGET_NS = 1_000_000L; private val row = DoubleArray(EntRows.WIDTH)
    fun install() {
        ClientEntityEvents.ENTITY_LOAD.register { e, _ -> DevgineerClient.safely("recorder espawn") { onLoad(e) } }
        ClientEntityEvents.ENTITY_UNLOAD.register { e, _ -> DevgineerClient.safely("recorder egone") { onUnload(e) } }
        Rec.onKeyframe("entities") { startKeyframe() }; EventBus.subscribe(this)
    }
    init {
        on<TickEvent.End> { DevgineerClient.safely("recorder entities") { onTick() } }
        on<EntityEvent.SetData>(priority = Int.MIN_VALUE) { if (Rec.active) DevgineerClient.safely("recorder edata") { val j = J(128).n("id", entity.id).s("etype", typeId(entity)).key("vals"); PacketJson.write(j.sb, synchedDataValues, 0); Rec.emit("edata", j.toString()) } }
        on<EntityEvent.SetItemSlot>(priority = Int.MIN_VALUE) { if (Rec.active) DevgineerClient.safely("recorder eeq") { Rec.emit("eeq", "\"id\":${entity.id},\"slot\":${RecorderFiles.q(slot.getName())},\"item\":${RichJson.itemNow(stack)}") } }
    }
    private fun onLoad(e: Entity) { if (!Rec.active) return; val src = if (EntityMirror.packetSpawned.remove(e.id)) "packet" else "client"; Rec.emit("espawn", "${entity(e, false)},\"src\":\"$src\",\"at\":\"load\""); resnap.add(e) }
    @JvmStatic fun onLevelRemove(level: ClientLevel, id: Int, reason: Entity.RemovalReason?) {
        if (!Rec.active) return
        try { val e = level.getEntity(id); levelRemoving = if (e != null) id else Int.MIN_VALUE; forget(id); Rec.emit("egone", J(96).n("id", id).s("reason", reason?.name).s("src", "level").b("found", e != null).apply { e?.let { s("etype", typeId(it)) } }.toString()) } catch (t: Throwable) { DevgineerClient.logger.error("[dc] recorder egone failed", t) }
    }
    private fun onUnload(e: Entity) { if (!Rec.active) return; val id = e.id; if (id == levelRemoving) { levelRemoving = Int.MIN_VALUE; return }; forget(id); Rec.emit("egone", J(96).n("id", id).s("reason", e.removalReason?.name).s("src", "unload").s("etype", typeId(e)).toString()) }
    private fun forget(id: Int) { rows.remove(id); drawn.forget(id) }
    @JvmStatic fun onMove(e: Entity, pos: Optional<Vec3>, yRot: Optional<Float>, xRot: Optional<Float>) {
        if (!movesOn) return
        try { val p = pos.orElse(null); val y = yRot.orElse(null); val x = xRot.orElse(null); var flags = if (p != null) MoveBuffer.POS else 0; if (y != null) flags = flags or MoveBuffer.YROT; if (x != null) flags = flags or MoveBuffer.XROT; if (e.interpolation !== InterpolationHandler.NO_OP) flags = flags or MoveBuffer.INTERP; record(e.id, p?.x ?: 0.0, p?.y ?: 0.0, p?.z ?: 0.0, y ?: 0f, x ?: 0f, flags) } catch (t: Throwable) { DevgineerClient.logger.error("[dc] recorder emove failed", t) }
    }
    @JvmStatic fun onSnap(e: Entity) { if (movesOn) try { record(e.id, e.x, e.y, e.z, e.yRot, e.xRot, MoveBuffer.POS or MoveBuffer.YROT or MoveBuffer.XROT or MoveBuffer.SNAP) } catch (t: Throwable) { DevgineerClient.logger.error("[dc] recorder emove failed", t) } }
    private fun record(id: Int, x: Double, y: Double, z: Double, yRot: Float, xRot: Float, flags: Int) {
        if (Thread.currentThread() !== Rec.gameThread) { val sb = StringBuilder(96).append("\"d\":[").also { MoveBuffer().apply { add(id, x, y, z, yRot, xRot, flags); appendRows(it) } }; Rec.emit("emove", sb.append("],\"thread\":").append(RecorderFiles.q(Thread.currentThread().name)).toString()); return }
        moves.add(id, x, y, z, yRot, xRot, flags)
    }
    @JvmStatic fun onExtract(dispatcher: EntityRenderDispatcher, e: Entity, state: EntityRenderState?) { if (!drawnOn || state == null) return; try { if (dispatcher.camera?.entity() === DevgineerClient.mc.player) drawn.add(e.id, state.nameTag, state.outlineColor, state.appearsGlowing()) } catch (t: Throwable) { DevgineerClient.logger.error("[dc] recorder drawn failed", t) } }
    private fun onTick() {
        val active = Rec.active; movesOn = active && DungeonRecorder.entityTicks; drawnOn = active && DungeonRecorder.renderedEntities; if (!active) { clearAll(); return }
        Rec.session.let { s -> if (s !== lastSession) { clearAll(); lastSession = s } }
        if (moves.count > 0) { val taken = moves.take(); Rec.emitLazy("emove", 32 + taken.count * 90, "emove") { StringBuilder(taken.count * 90 + 16).append("\"d\":[").also { taken.appendRows(it) }.append(']').toString() } }
        if (resnap.isNotEmpty()) { for (e in resnap) if (!e.isRemoved) Rec.emit("espawn", "${entity(e, false)},\"at\":\"tick\""); resnap.clear() }
        if (kfIndex < kfList.size) keyframeChunk(); val level = DevgineerClient.mc.level ?: return
        if (DungeonRecorder.entityTicks) entityRows(level); if (DungeonRecorder.renderedEntities) drawnLine()
    }
    private fun clearAll() { rows.clear(); drawn.clear(); resnap.clear(); moves.clear(); kfList = emptyList(); kfIndex = 0 }
    private fun entityRows(level: ClientLevel) {
        var n = 0; val w = EntRows.WIDTH
        for (e in level.entitiesForRendering()) { try { fill(e, row) } catch (_: Throwable) { continue }; if (!rows.changed(e.id, row)) continue; if (n == entIds.size) { entIds = entIds.copyOf(n * 2); entData = entData.copyOf(n * 2 * w) }; entIds[n] = e.id; row.copyInto(entData, n * w); n++ }
        if (n == 0) return; val ids = entIds.copyOf(n); val data = entData.copyOf(n * w); if (entIds.size > 4096) { entIds = IntArray(256); entData = DoubleArray(256 * w) }
        Rec.emitLazy("ent", 32 + n * 220, "ent") { StringBuilder(n * 220 + 8).append("\"d\":[").apply { for (k in 0 until n) { if (k > 0) append(','); EntRows.append(this, ids[k], data, k * w) } }.append(']').toString() }
    }
    private fun fill(e: Entity, r: DoubleArray) {
        val living = e as? LivingEntity; val v = e.deltaMovement; val interp = e.interpolation; val active = e.isInterpolating; val b = e.positionCodec.base
        r[0] = e.x; r[1] = e.y; r[2] = e.z; r[3] = e.xo; r[4] = e.yo; r[5] = e.zo; r[6] = e.yRot.toDouble(); r[7] = e.xRot.toDouble(); r[8] = e.yHeadRot.toDouble(); r[9] = living?.yBodyRot?.toDouble() ?: Double.NaN
        r[10] = v.x; r[11] = v.y; r[12] = v.z; r[13] = if (e.onGround()) 1.0 else 0.0; r[14] = if (active) 1.0 else 0.0; r[15] = b.x; r[16] = b.y; r[17] = b.z; r[18] = living?.health?.toDouble() ?: Double.NaN
        val target = if (active) interp.target()?.position() else null; r[19] = target?.x ?: Double.NaN; r[20] = target?.y ?: Double.NaN; r[21] = target?.z ?: Double.NaN
    }
    private fun drawnLine() {
        val tags = StringBuilder(512); val ids = drawn.flush { id, c -> tags.append(if (tags.isEmpty()) ",\"tags\":[" else ",").append('[').append(id).append(','); RichJson.comp(tags, c); tags.append(']') } ?: return; if (tags.isNotEmpty()) tags.append(']')
        val out = StringBuilder(); drawn.flushOutlines { id, rgb, glow -> out.append(if (out.isEmpty()) ",\"outline\":[" else ",").append('[').append(id).append(',').append(rgb).append(',').append(glow).append(']') }; if (out.isNotEmpty()) out.append(']')
        Rec.emit("drawn", StringBuilder(ids.size * 6 + 16).append("\"ids\":[").apply { ids.forEachIndexed { i, id -> if (i > 0) append(','); append(id) } }.append(']').append(tags).append(out).toString())
    }
    private fun startKeyframe() {
        if (kfIndex < kfList.size) Rec.emit("kfent", "\"kf\":$kfId,\"i\":$kfChunk,\"total\":${kfList.size},\"last\":true,\"d\":[],\"cut\":${(kfIndex until kfList.size).joinToString(",", "[", "]") { kfList[it].id.toString() }}")
        val level = DevgineerClient.mc.level ?: return; lastSession = Rec.session; kfList = level.entitiesForRendering().toList(); kfIndex = 0; kfChunk = 0; kfId = Rec.keyframeId; rows.clear(); drawn.clear()
        if (kfList.isEmpty()) Rec.emit("kfent", "\"kf\":$kfId,\"i\":0,\"total\":0,\"last\":true,\"d\":[]") else keyframeChunk()
    }
    private fun keyframeChunk() {
        val i = kfChunk++; val t0 = System.nanoTime(); val sb = StringBuilder(32 * 1024).append("\"kf\":").append(kfId).append(",\"i\":").append(i).append(",\"total\":").append(kfList.size).append(",\"d\":[")
        val skipped = IntArrayList(); var n = 0; var k = kfIndex
        while (k < kfList.size && k - kfIndex < KF_PER_TICK && (k - kfIndex < KF_MIN_PER_TICK || System.nanoTime() - t0 < KF_BUDGET_NS)) {
            val e = kfList[k++]; if (e.isRemoved) { skipped.add(e.id); continue }; val mark = sb.length
            try { if (n > 0) sb.append(','); sb.append('{'); entity(sb, e, true); sb.append('}'); n++; e.positionCodec.base.let { b -> EntityMirror.seed(EntityMirror.Seed(e.id, typeId(e), b.x, b.y, b.z)) } } catch (_: Throwable) { sb.setLength(mark); skipped.add(e.id) }
        }
        sb.append(']'); if (!skipped.isEmpty) sb.append(",\"skipped\":").append(skipped.toIntArray().joinToString(",", "[", "]")); kfIndex = k; val last = kfIndex >= kfList.size
        sb.append(",\"last\":").append(last); if (last) { kfList = emptyList(); kfIndex = 0 }; Rec.emit("kfent", sb.toString())
    }
    private fun typeId(e: Entity): String = BuiltInRegistries.ENTITY_TYPE.getKey(e.type).toString()
    private fun entity(e: Entity, full: Boolean): String = StringBuilder(512).also { entity(it, e, full) }.toString()
    private fun entity(sb: StringBuilder, e: Entity, full: Boolean) {
        val living = e as? LivingEntity
        val j = J(512).n("id", e.id).safe("uuid") { RichJson.str(it, e.uuid.toString()) }.safe("type") { RichJson.str(it, typeId(e)) }
            .safe("pos") { RichJson.nums(it, e.x, e.y, e.z) }.safe("base") { val b = e.positionCodec.base; RichJson.nums(it, b.x, b.y, b.z) }
            .safe("rot") { RichJson.nums(it, e.yRot, e.xRot, e.yHeadRot, living?.yBodyRot) }.safe("vel") { val v = e.deltaMovement; RichJson.nums(it, v.x, v.y, v.z) }
            .safe("bb") { val b = e.boundingBox; RichJson.nums(it, b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ) }.safe("pose") { RichJson.str(it, e.pose.name) }.safe("name") { RichJson.comp(it, e.customName) }.safe("display") { RichJson.component(it, e.displayName) }
            .safe("data") { val d = e.entityData.nonDefaultValues; if (d == null) it.append("null") else PacketJson.write(it, d, 0) }
        if (living != null) j.safe("eq") { out -> out.append('{'); var first = true; for (slot in EquipmentSlot.values()) { val stack = living.getItemBySlot(slot); if (stack.isEmpty) continue; if (!first) out.append(','); first = false; PacketJson.str(out, slot.getName()); out.append(':'); RichJson.item(out, stack) }; out.append('}') }
        j.safe("vehicle") { it.append(e.vehicle?.id?.toString() ?: "null") }.safe("pass") { it.append(e.passengers.joinToString(",", "[", "]") { p -> p.id.toString() }) }
        if (living != null) j.safe("hp") { PacketJson.num(it, living.health) }.safe("maxHp") { PacketJson.num(it, living.maxHealth) }.safe("hurt") { it.append('[').append(living.hurtTime).append(',').append(living.deathTime).append(']') }
        j.safe("alive") { it.append(e.isAlive) }.safe("flags") { it.append("{\"glow\":${e.isCurrentlyGlowing},\"invis\":${e.isInvisible},\"nameVisible\":${e.isCustomNameVisible},\"silent\":${e.isSilent},\"noGravity\":${e.isNoGravity}}") }.safe("age") { it.append(e.tickCount) }
        when (e) { is ItemFrame -> j.safe("extra") { it.append("{\"item\":"); RichJson.item(it, e.item); it.append(",\"rotation\":").append(e.rotation).append('}') }; is FallingBlockEntity -> j.safe("extra") { it.append("{\"state\":"); PacketJson.str(it, BlockStateParser.serialize(e.blockState)); it.append('}') } }
        if (full && living != null) {
            val fx = runCatching { living.activeEffects }.getOrNull()
            if (fx != null && fx.isNotEmpty()) j.arr("effects", fx) { out, m -> out.append('['); PacketJson.write(out, m.effect, 0); out.append(',').append(m.amplifier).append(',').append(m.duration).append(',').append(m.isAmbient).append(',').append(m.isVisible).append(',').append(m.showIcon()).append(']') } else if (fx == null) j.safe("effects") { living.activeEffects }
            j.arr("attrs", living.attributes.syncableAttributes) { out, a -> out.append('['); PacketJson.write(out, a.attribute, 0); out.append(','); PacketJson.num(out, a.baseValue); out.append(','); PacketJson.num(out, a.value); out.append(','); PacketJson.write(out, a.modifiers, 0); out.append(']') }
        }
        sb.append(j.sb)
    }
}
internal class EntRows {
    private val cache = Int2ObjectOpenHashMap<DoubleArray>()
    fun changed(id: Int, r: DoubleArray): Boolean { val last = cache.get(id); if (last != null) { if (r.indices.all { java.lang.Double.doubleToRawLongBits(last[it]) == java.lang.Double.doubleToRawLongBits(r[it]) }) return false; r.copyInto(last) } else cache.put(id, r.copyOf()); return true }
    fun remove(id: Int) { cache.remove(id) }; fun clear() = cache.clear(); val size: Int get() = cache.size
    companion object {
        const val WIDTH = 22; private val FLOAT_COLS = booleanArrayOf(false, false, false, false, false, false, true, true, true, true, false, false, false, false, false, false, false, false, true)
        fun append(sb: StringBuilder, id: Int, r: DoubleArray, off: Int = 0) {
            sb.append('[').append(id); for (i in 0 until 19) { sb.append(','); val v = r[off + i]; when { i == 13 || i == 14 -> sb.append(v.toInt()); v.isNaN() -> sb.append("null"); FLOAT_COLS[i] -> PacketJson.num(sb, v.toFloat()); else -> PacketJson.num(sb, v) } }
            if (r[off + 14] == 1.0 && !r[off + 19].isNaN()) for (i in 19 until 22) { sb.append(','); PacketJson.num(sb, r[off + i]) }; sb.append(']')
        }
    }
}
internal class DrawnTracker<T : Any> {
    private val ids = IntArrayList(); private val seen = IntOpenHashSet(); private val tagNow = Int2ObjectOpenHashMap<T>(); private val outlineNow = Int2LongOpenHashMap()
    private val tagLast = Int2ObjectOpenHashMap<T>(); private val outlineLast = Int2LongOpenHashMap().apply { defaultReturnValue(Long.MIN_VALUE) }
    fun add(id: Int, tag: T?, outline: Int, glowing: Boolean) { if (seen.add(id)) ids.add(id); if (tag != null) tagNow.put(id, tag) else tagNow.remove(id); outlineNow.put(id, (outline.toLong() shl 1) or (if (glowing) 1L else 0L)) }
    fun flush(onTag: (Int, T?) -> Unit): IntArray? { if (ids.isEmpty) return null; return ids.toIntArray().also { out -> for (id in out) { val now = tagNow.get(id); val last = tagLast.get(id); if (now != null) { if (now != last) { tagLast.put(id, now); onTag(id, now) } } else if (last != null) { tagLast.remove(id); onTag(id, null) } } } }
    fun flushOutlines(onOutline: (Int, Int, Boolean) -> Unit) { for (i in 0 until ids.size) { val id = ids.getInt(i); val now = outlineNow.get(id); if (outlineLast.get(id) != now) { outlineLast.put(id, now); onOutline(id, (now shr 1).toInt(), (now and 1L) == 1L) } }; ids.clear(); seen.clear(); tagNow.clear(); outlineNow.clear() }
    fun forget(id: Int) { tagLast.remove(id); outlineLast.remove(id) }; fun clear() { ids.clear(); seen.clear(); tagNow.clear(); outlineNow.clear(); tagLast.clear(); outlineLast.clear() }
}
internal class MoveBuffer {
    var count = 0; private set; private var ids = IntArray(64); private var pos = DoubleArray(64 * 3); private var rot = FloatArray(64 * 2); private var flags = ByteArray(64)
    fun add(id: Int, x: Double, y: Double, z: Double, yRot: Float, xRot: Float, f: Int) { if (count == ids.size) { val n = count * 2; ids = ids.copyOf(n); pos = pos.copyOf(n * 3); rot = rot.copyOf(n * 2); flags = flags.copyOf(n) }; ids[count] = id; pos[count * 3] = x; pos[count * 3 + 1] = y; pos[count * 3 + 2] = z; rot[count * 2] = yRot; rot[count * 2 + 1] = xRot; flags[count] = f.toByte(); count++ }
    fun take() = MoveBuffer().also { it.count = count; it.ids = ids.copyOf(count); it.pos = pos.copyOf(count * 3); it.rot = rot.copyOf(count * 2); it.flags = flags.copyOf(count); clear() }
    fun clear() { count = 0; if (ids.size > 1 shl 14) { ids = IntArray(64); pos = DoubleArray(64 * 3); rot = FloatArray(64 * 2); flags = ByteArray(64) } }
    fun appendRows(sb: StringBuilder) {
        for (i in 0 until count) {
            if (i > 0) sb.append(','); val f = flags[i].toInt(); sb.append('[').append(ids[i]).append(',')
            if (f and POS == 0) sb.append("null,null,null") else { PacketJson.num(sb, pos[i * 3]); sb.append(','); PacketJson.num(sb, pos[i * 3 + 1]); sb.append(','); PacketJson.num(sb, pos[i * 3 + 2]) }
            sb.append(','); if (f and YROT == 0) sb.append("null") else PacketJson.num(sb, rot[i * 2]); sb.append(','); if (f and XROT == 0) sb.append("null") else PacketJson.num(sb, rot[i * 2 + 1])
            sb.append(',').append(if (f and INTERP != 0) 1 else 0); if (f and SNAP != 0) sb.append(",1"); sb.append(']')
        }
    }
    companion object { const val POS = 1; const val YROT = 2; const val XROT = 4; const val INTERP = 8; const val SNAP = 16 }
}
