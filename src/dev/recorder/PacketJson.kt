package com.devgineerclient.recorder
import com.adm.utils.itemId
import com.engineerclient.adr.AdrCodec
import com.google.common.collect.Multimap
import com.google.gson.JsonElement
import com.mojang.authlib.GameProfile
import com.mojang.serialization.*
import io.netty.buffer.ByteBuf
import io.netty.buffer.ByteBufUtil
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.ints.IntList
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.commands.synchronization.ArgumentUtils
import net.minecraft.core.*
import net.minecraft.core.component.*
import net.minecraft.core.particles.*
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.nbt.Tag
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.ComponentSerialization
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.*
import net.minecraft.network.protocol.cookie.ServerboundCookieResponsePacket
import net.minecraft.network.protocol.game.*
import net.minecraft.network.protocol.login.*
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.sounds.SoundEvent
import net.minecraft.world.effect.MobEffect
import net.minecraft.world.entity.*
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.item.*
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.security.MessageDigest
import java.util.*
import java.util.concurrent.ConcurrentHashMap
internal class J(cap: Int = 256) {
    val sb = StringBuilder(cap); private var first = true
    fun key(name: String): J { if (!first) sb.append(','); first = false; AdrCodec.jsonStr(sb, name); sb.append(':'); return this }
    fun s(k: String, v: String?) = key(k).also { RichJson.str(sb, v) }
    fun n(k: String, v: Int) = key(k).also { sb.append(v) }; fun n(k: String, v: Long) = key(k).also { AdrCodec.appendNum(sb, v) }
    fun n(k: String, v: Double) = key(k).also { AdrCodec.appendNum(sb, v) }; fun n(k: String, v: Float) = key(k).also { AdrCodec.appendNum(sb, v) }
    fun n(k: String, v: Number?) = key(k).also { RichJson.num(sb, v) }; fun b(k: String, v: Boolean?) = key(k).also { sb.append(v?.toString() ?: "null") }
    fun raw(k: String, json: CharSequence) = key(k).also { sb.append(json) }; fun comp(k: String, c: Component?) = key(k).also { RichJson.comp(sb, c) }
    fun item(k: String, st: ItemStack) = key(k).also { RichJson.item(sb, st) }; fun pos(k: String, p: Vec3i) = key(k).also { RichJson.nums(sb, p.x, p.y, p.z) }
    fun vec(k: String, x: Double, y: Double, z: Double) = key(k).also { RichJson.nums(sb, x, y, z) }
    inline fun obj(k: String, fill: J.() -> Unit): J { key(k); sb.append('{'); first = true; fill(); sb.append('}'); first = false; return this }
    inline fun safe(k: String, write: (StringBuilder) -> Unit): J { key(k); val m = sb.length; try { write(sb) } catch (t: Throwable) { sb.setLength(m); AdrCodec.appendError(sb, t) }; return this }
    inline fun js(k: String, crossinline v: () -> String?) = safe(k) { RichJson.str(it, v()) }
    inline fun jn(k: String, crossinline v: () -> Number?) = safe(k) { RichJson.num(it, v()) }
    inline fun jb(k: String, crossinline v: () -> Boolean?) = safe(k) { it.append(v()?.toString() ?: "null") }
    inline fun <T> arr(k: String, items: Iterable<T>?, each: (StringBuilder, T) -> Unit) = safe(k) { out -> if (items == null) out.append("null") else RichJson.arr(out, items, each) }
    override fun toString() = sb.toString()
}
object RichJson {
    fun str(sb: StringBuilder, v: String?) { if (v == null) sb.append("null") else AdrCodec.jsonStr(sb, v) }
    fun num(sb: StringBuilder, v: Number?) { if (v == null) sb.append("null") else AdrCodec.appendNum(sb, v) }
    fun comp(sb: StringBuilder, c: Component?) { if (c == null) sb.append("null") else component(sb, c) }
    inline fun <T> arr(sb: StringBuilder, items: Iterable<T>, each: (StringBuilder, T) -> Unit) { sb.append('['); var f = true; for (x in items) { if (!f) sb.append(','); f = false; each(sb, x) }; sb.append(']') }
    fun nums(sb: StringBuilder, vararg v: Number?) { sb.append('['); v.forEachIndexed { i, x -> if (i > 0) sb.append(','); num(sb, x) }; sb.append(']') }
    fun component(sb: StringBuilder, c: Component) {
        val t = c.string; sb.append("{\"t\":"); AdrCodec.jsonStr(sb, t); val j = encode(ComponentSerialization.CODEC, c).first
        if (j != null && !(j.isJsonPrimitive && j.asJsonPrimitive.isString && j.asString == t)) { val m = sb.length; try { sb.append(",\"j\":"); json(sb, j) } catch (_: Throwable) { sb.setLength(m) } }
        sb.append('}')
    }
    fun itemNow(s: ItemStack) = StringBuilder(256).also { item(it, s) }.toString()
    fun item(sb: StringBuilder, s: ItemStack) {
        if (s.isEmpty) { sb.append("null"); return }; sb.append("{\"id\":"); AdrCodec.jsonStr(sb, BuiltInRegistries.ITEM.getKey(s.item).toString()); sb.append(",\"count\":").append(s.count)
        member(sb, "sb") { val id = runCatching { s.itemId }.getOrNull(); if (id.isNullOrEmpty()) false else { AdrCodec.jsonStr(sb, id); true } }
        member(sb, "name") { AdrCodec.jsonStr(sb, s.hoverName.string); true }
        member(sb, "lore") { val l = s.get(DataComponents.LORE)?.lines(); if (l.isNullOrEmpty()) false else { arr(sb, l) { o, x -> AdrCodec.jsonStr(o, x.string) }; true } }
        val (full, err) = encode(ItemStack.OPTIONAL_CODEC, s)
        if (full != null) member(sb, "full") { json(sb, full); true } else { member(sb, "patch") { encode(DataComponentPatch.CODEC, s.componentsPatch).first?.let { json(sb, it); true } ?: false }; if (err != null) member(sb, "fullErr") { AdrCodec.jsonStr(sb, err); true } }
        member(sb, "cd") { s.get(DataComponents.CUSTOM_DATA)?.let { AdrCodec.jsonStr(sb, it.copyTag().toString()); true } ?: false }; sb.append('}')
    }
    fun template(sb: StringBuilder, t: ItemStackTemplate) {
        sb.append("{\"@c\":\"ItemStackTemplate\""); member(sb, "id") { AdrCodec.jsonStr(sb, t.item().unwrapKey().map { it.identifier().toString() }.orElse(t.item().value().toString())); true }
        sb.append(",\"count\":").append(t.count()); val (full, _) = encode(ItemStackTemplate.CODEC, t)
        if (full != null) member(sb, "full") { json(sb, full); true } else member(sb, "patch") { encode(DataComponentPatch.CODEC, t.components()).first?.let { json(sb, it); true } ?: false }; sb.append('}')
    }
    fun particle(sb: StringBuilder, p: ParticleOptions) { sb.append("{\"type\":"); str(sb, runCatching { BuiltInRegistries.PARTICLE_TYPE.getKey(p.type) }.getOrNull()?.toString()); encode(ParticleTypes.CODEC, p).first?.let { opts -> member(sb, "opts") { json(sb, opts); true } }; sb.append('}') }
    fun registryId(v: Any): String? = when (v) {
        is MenuType<*> -> BuiltInRegistries.MENU.getKey(v); is EntityType<*> -> BuiltInRegistries.ENTITY_TYPE.getKey(v); is Block -> BuiltInRegistries.BLOCK.getKey(v)
        is Item -> BuiltInRegistries.ITEM.getKey(v); is BlockEntityType<*> -> BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(v); is ParticleType<*> -> BuiltInRegistries.PARTICLE_TYPE.getKey(v)
        is DataComponentType<*> -> BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(v); is SoundEvent -> BuiltInRegistries.SOUND_EVENT.getKey(v); is MobEffect -> BuiltInRegistries.MOB_EFFECT.getKey(v); else -> null
    }?.toString()
    class LightCopy(val skyMask: LongArray, val skyEmpty: LongArray, val sky: List<ByteArray>, val blockMask: LongArray, val blockEmpty: LongArray, val block: List<ByteArray>) {
        val bytes get() = 8 * (skyMask.size + skyEmpty.size + blockMask.size + blockEmpty.size) + sky.sumOf { it.size } + block.sumOf { it.size }
    }
    fun copyLight(d: ClientboundLightUpdatePacketData) = LightCopy(d.skyYMask.toLongArray(), d.emptySkyYMask.toLongArray(), d.skyUpdates.map { it.clone() }, d.blockYMask.toLongArray(), d.emptyBlockYMask.toLongArray(), d.blockUpdates.map { it.clone() })
    fun writeLight(sb: StringBuilder, l: LightCopy, minSectionY: Int?) { sb.append("{\"sky\":"); lightLayer(sb, l.skyMask, l.skyEmpty, l.sky); sb.append(",\"block\":"); lightLayer(sb, l.blockMask, l.blockEmpty, l.block); if (minSectionY != null) sb.append(",\"y0\":").append(minSectionY - 1); sb.append('}') }
    private fun lightLayer(sb: StringBuilder, mask: LongArray, empty: LongArray, arrays: List<ByteArray>) {
        fun longs(a: LongArray) { sb.append('['); a.forEachIndexed { i, v -> if (i > 0) sb.append(','); AdrCodec.appendNum(sb, v) }; sb.append(']') }
        sb.append("{\"mask\":"); longs(mask); sb.append(",\"empty\":"); longs(empty); sb.append(",\"arrays\":{")
        val bits = BitSet.valueOf(mask); var i = bits.nextSetBit(0); var k = 0; val enc = Base64.getEncoder()
        while (i >= 0 && k < arrays.size) { if (k > 0) sb.append(','); sb.append('"').append(i).append("\":\"").append(enc.encodeToString(arrays[k++])).append('"'); i = bits.nextSetBit(i + 1) }
        sb.append('}'); if (k < arrays.size) { sb.append(",\"extra\":["); for (j in k until arrays.size) { if (j > k) sb.append(','); sb.append('"').append(enc.encodeToString(arrays[j])).append('"') }; sb.append(']') }; sb.append('}')
    }
    fun b64(sb: StringBuilder, bytes: ByteArray) { sb.append("{\"len\":").append(bytes.size).append(",\"b64\":\"").append(Base64.getEncoder().encodeToString(bytes)).append("\"}") }
    fun json(sb: StringBuilder, e: JsonElement?) {
        when {
            e == null || e.isJsonNull -> sb.append("null")
            e.isJsonPrimitive -> e.asJsonPrimitive.let { p -> when { p.isBoolean -> sb.append(p.asBoolean); p.isNumber -> AdrCodec.appendNum(sb, p.asNumber); else -> AdrCodec.jsonStr(sb, p.asString) } }
            e.isJsonArray -> arr(sb, e.asJsonArray) { o, x -> json(o, x) }
            else -> { sb.append('{'); var f = true; for ((k, x) in e.asJsonObject.entrySet()) { if (!f) sb.append(','); f = false; AdrCodec.jsonStr(sb, k); sb.append(':'); json(sb, x) }; sb.append('}') }
        }
    }
    fun jsonNow(e: JsonElement?) = StringBuilder().also { json(it, e) }.toString()
    @Volatile private var opsFor: Any? = null; @Volatile private var opsCached: DynamicOps<JsonElement>? = null
    fun ops(): DynamicOps<JsonElement> { val ra = runCatching { (Minecraft.getInstance() as Minecraft?)?.connection?.registryAccess() }.getOrNull() ?: return JsonOps.INSTANCE; if (opsFor === ra) opsCached?.let { return it }; return (runCatching { ra.createSerializationContext(JsonOps.INSTANCE) }.getOrNull() ?: return JsonOps.INSTANCE).also { opsCached = it; opsFor = ra } }
    fun <T> encode(codec: Encoder<T>, v: T): Pair<JsonElement?, String?> {
        var err: String? = null; val first = ops(); try { val r = codec.encodeStart(first, v); r.result().orElse(null)?.let { return it to null }; err = r.error().map { it.message() }.orElse(null) } catch (t: Throwable) { err = t.toString() }
        if (first !== JsonOps.INSTANCE) try { codec.encodeStart(JsonOps.INSTANCE, v).result().orElse(null)?.let { return it to null } } catch (_: Throwable) {}; return null to err
    }
    internal inline fun member(sb: StringBuilder, key: String, body: () -> Boolean) { val m = sb.length; try { sb.append(",\"").append(key).append("\":"); if (!body()) sb.setLength(m) } catch (t: Throwable) { sb.setLength(m); sb.append(",\"").append(key).append("\":"); AdrCodec.appendError(sb, t) } }
}
object PacketJson {
    private const val SAFETY_DEPTH = 64; @Volatile var cookiePayloads = false
    private class ClassInfo(val fields: List<Field>, val inaccessible: Boolean)
    private val classes = ConcurrentHashMap<Class<*>, ClassInfo>(); private val notedEnums = ConcurrentHashMap.newKeySet<Class<*>>(); private val hasByteBuf = ConcurrentHashMap<Class<*>, Boolean>()
    fun type(p: Packet<*>): String = runCatching { p.type().id().toString() }.getOrElse { p.javaClass.simpleName }
    fun capture(p: Packet<*>): () -> String { val dec = try { PacketDecode.capture(p) } catch (t: Throwable) { PacketDecode.failed(t) }; return if (freezes(p)) body(p, dec).let { s -> Sized(2 * s.length) { s } } else ({ body(p, dec) }) }
    fun freezes(p: Any): Boolean = when (p) {
        is ClientboundContainerSetContentPacket, is ClientboundContainerSetSlotPacket, is ClientboundSetCursorItemPacket, is ClientboundSetPlayerInventoryPacket,
        is ClientboundSetEquipmentPacket, is ClientboundSetEntityDataPacket, is ClientboundMerchantOffersPacket, is ServerboundSetCreativeModeSlotPacket -> true
        else -> hasByteBuf.getOrPut(p.javaClass) { info(p.javaClass).fields.any { ByteBuf::class.java.isAssignableFrom(it.type) } }
    }
    private fun body(p: Any, dec: PacketDecode.Decoded?): String = StringBuilder(256).also { sb -> try { Writer(sb).obj(p, 0, dec) } catch (t: Throwable) { sb.setLength(0); error(sb, t) } }.toString()
    fun writeNow(v: Any?): String = StringBuilder().also { write(it, v, 0) }.toString()
    fun write(sb: StringBuilder, v: Any?, depth: Int) { val mark = sb.length; try { Writer(sb).value(v, depth) } catch (t: Throwable) { sb.setLength(mark); error(sb, t) } }
    private class Writer(val sb: StringBuilder) {
        private val path: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())
        fun value(v: Any?, depth: Int) {
            if (depth >= SAFETY_DEPTH && v != null && v !is String && v !is Number && v !is Boolean && v !is Enum<*> && v !is UUID && v !is Identifier) { sb.append("{\"@depth\":"); str(sb, runCatching { v.toString() }.getOrElse { it.toString() }); sb.append('}'); return }
            when (v) {
                null -> sb.append("null"); is String -> str(sb, v); is Boolean -> sb.append(v); is Char -> str(sb, v.toString()); is Number -> num(sb, v)
                is Enum<*> -> { v.declaringJavaClass.let { c -> if (notedEnums.add(c)) RecorderFiles.noteEnum(c) }; str(sb, v.name) }
                is Class<*> -> str(sb, v.name); is UUID, is Identifier -> str(sb, v.toString()); is Component -> RichJson.component(sb, v)
                is ItemStack -> RichJson.item(sb, v); is ItemStackTemplate -> RichJson.template(sb, v); is ParticleOptions -> RichJson.particle(sb, v)
                is BlockState -> str(sb, BlockStateParser.serialize(v)); is Vec3i -> sb.append('[').append(v.x).append(',').append(v.y).append(',').append(v.z).append(']')
                is Vec3 -> RichJson.nums(sb, v.x, v.y, v.z); is Vec2 -> RichJson.nums(sb, v.x, v.y); is ChunkPos -> sb.append('[').append(v.x).append(',').append(v.z).append(']')
                is ResourceKey<*> -> str(sb, v.identifier().toString()); is Holder<*> -> v.unwrapKey().let { k -> if (k.isPresent) str(sb, k.get().identifier().toString()) else value(v.value(), depth + 1) }
                is SynchedEntityData.DataValue<*> -> { sb.append('[').append(v.id()).append(',').append(EntityDataSerializers.getSerializedId(v.serializer())).append(','); element(v.value(), depth + 1); sb.append(']') }
                is GameProfile -> { sb.append("{\"id\":"); str(sb, v.id().toString()); sb.append(",\"name\":"); str(sb, v.name()); sb.append(",\"props\":["); v.properties().values().forEachIndexed { i, p -> if (i > 0) sb.append(','); sb.append("{\"name\":"); str(sb, p.name()); sb.append(",\"value\":"); str(sb, p.value()); sb.append(",\"sig\":"); RichJson.str(sb, p.signature()); sb.append('}') }; sb.append("]}") }
                is Tag -> { sb.append("{\"snbt\":"); str(sb, v.toString()); sb.append('}') }; is Optional<*> -> value(v.orElse(null), depth)
                is OptionalInt -> if (v.isPresent) sb.append(v.asInt) else sb.append("null"); is OptionalLong -> if (v.isPresent) num(sb, v.asLong) else sb.append("null"); is OptionalDouble -> if (v.isPresent) num(sb, v.asDouble) else sb.append("null")
                is ByteBuf -> RichJson.b64(sb, ByteBufUtil.getBytes(v, v.readerIndex(), v.readableBytes())); is ByteArray -> RichJson.b64(sb, v)
                is BitSet -> v.toLongArray().let { a -> sb.append("{\"bits\":"); primArr(a.size) { num(sb, a[it]) }; sb.append('}') }
                is IntArray -> primArr(v.size) { sb.append(v[it]) }; is LongArray -> primArr(v.size) { num(sb, v[it]) }; is ShortArray -> primArr(v.size) { sb.append(v[it].toInt()) }
                is FloatArray -> primArr(v.size) { num(sb, v[it]) }; is DoubleArray -> primArr(v.size) { num(sb, v[it]) }; is BooleanArray -> primArr(v.size) { sb.append(v[it]) }; is CharArray -> str(sb, String(v))
                is Array<*> -> nested(v) { list(v.asIterable(), depth) }; is Map<*, *> -> nested(v) { map(v, depth) }; is Multimap<*, *> -> nested(v) { map(v.asMap(), depth) }
                is com.mojang.datafixers.util.Pair<*, *> -> { sb.append('['); element(v.first, depth + 1); sb.append(','); element(v.second, depth + 1); sb.append(']') }
                is Iterable<*> -> nested(v) { list(v, depth) }; else -> RichJson.registryId(v)?.let { str(sb, it) } ?: obj(v, depth, null)
            }
        }
        private inline fun primArr(n: Int, emit: (Int) -> Unit) { sb.append('['); for (i in 0 until n) { if (i > 0) sb.append(','); emit(i) }; sb.append(']') }
        private inline fun nested(v: Any, body: () -> Unit) { if (!path.add(v)) { sb.append("{\"@cycle\":"); str(sb, simpleName(v.javaClass)); sb.append('}'); return }; try { body() } finally { path.remove(v) } }
        fun element(v: Any?, depth: Int) { val m = sb.length; try { value(v, depth) } catch (t: Throwable) { sb.setLength(m); error(sb, t) } }
        private fun list(items: Iterable<*>, depth: Int) { sb.append('['); var first = true; val it = items.iterator(); while (true) { val x = try { if (!it.hasNext()) break; it.next() } catch (t: Throwable) { if (!first) sb.append(','); error(sb, t); break }; if (!first) sb.append(','); first = false; element(x, depth + 1) }; sb.append(']') }
        private fun map(m: Map<*, *>, depth: Int) { sb.append('{'); var first = true; for ((k, x) in m) { if (!first) sb.append(','); first = false; val ks = when (k) { null -> "null"; is Holder<*> -> k.unwrapKey().map { it.identifier().toString() }.orElseGet { k.toString() }; is ResourceKey<*> -> k.identifier().toString(); is Enum<*> -> k.name; else -> RichJson.registryId(k) ?: k.toString() }; str(sb, ks); sb.append(':'); element(x, depth + 1) }; sb.append('}') }
        fun obj(v: Any, depth: Int, dec: PacketDecode.Decoded?) {
            val c = v.javaClass
            if (c.name.startsWith("com.mojang.serialization.") || c.isSynthetic || c.isHidden || v is Level || v is Minecraft || v is Entity) { sb.append("{\"@c\":"); str(sb, simpleName(c)); if (v is Entity) sb.append(",\"id\":").append(v.id); sb.append(",\"str\":"); str(sb, runCatching { v.toString() }.getOrElse { it.toString() }); sb.append('}'); return }
            val info = info(c)
            if (info.inaccessible) { sb.append("{\"@c\":"); str(sb, simpleName(c)); sb.append(",\"@inaccessible\":true,\"str\":"); str(sb, runCatching { v.toString() }.getOrElse { it.toString() }); if (v is java.security.Key) RichJson.member(sb, "b64") { v.encoded?.let { RichJson.b64(sb, it); true } ?: false }; sb.append('}'); return }
            nested(v) {
                sb.append("{\"@c\":"); str(sb, simpleName(c))
                for (f in info.fields) { if (dec != null && f.name in dec.skip) continue; sb.append(','); str(sb, f.name); sb.append(':'); val mark = sb.length; try { val x = f.get(v); if (!(x is ByteArray && special(v, x))) value(x, depth + 1) } catch (t: Throwable) { sb.setLength(mark); error(sb, t) } }
                if (dec != null) for ((k, w) in dec.members) { val mark = sb.length; try { sb.append(','); str(sb, k); sb.append(':'); val inner = sb.length; try { w(sb) } catch (t: Throwable) { sb.setLength(inner); error(sb, t) } } catch (_: Throwable) { sb.setLength(mark) } }
                sb.append('}')
            }
        }
        private fun special(owner: Any, b: ByteArray): Boolean = when (owner) {
            is ClientboundHelloPacket, is ServerboundKeyPacket -> { sb.append("{\"len\":").append(b.size).append(",\"withheld\":\"crypto\"}"); true }
            is ClientboundStoreCookiePacket, is ServerboundCookieResponsePacket -> if (cookiePayloads) false else { sb.append("{\"len\":").append(b.size).append(",\"sha256\":\"").append(sha256(b)).append("\"}"); true }
            else -> false
        }
    }
    private fun info(c: Class<*>): ClassInfo = classes.getOrPut(c) {
        val out = ArrayList<Field>(); val jdk = isJdk(c); var inaccessible = false; var k: Class<*>? = c
        while (k != null && k != Any::class.java && (jdk || !isJdk(k))) {
            for (f in k.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.isSynthetic) continue; val t = f.type.name
                if (t.contains("StreamCodec") || t.contains("serialization.Codec") || t.endsWith("PacketType")) continue
                if (!runCatching { f.trySetAccessible() }.getOrDefault(false)) { inaccessible = true; continue }; out += f
            }; k = k.superclass
        }
        if (!inaccessible) RecorderFiles.noteClass(c, out.map { it.name }); ClassInfo(out, inaccessible)
    }
    private fun isJdk(c: Class<*>) = c.name.let { it.startsWith("java.") || it.startsWith("javax.") || it.startsWith("jdk.") || it.startsWith("sun.") || it.startsWith("kotlin.") }
    fun simpleName(c: Class<*>): String = c.name.substringAfterLast('.')
    fun str(sb: StringBuilder, s: String) { AdrCodec.jsonStr(sb, s) }
    fun num(sb: StringBuilder, n: Number) = AdrCodec.appendNum(sb, n); fun num(sb: StringBuilder, d: Double) = AdrCodec.appendNum(sb, d)
    fun num(sb: StringBuilder, f: Float) = AdrCodec.appendNum(sb, f); fun num(sb: StringBuilder, l: Long) = AdrCodec.appendNum(sb, l)
    fun error(sb: StringBuilder, t: Throwable) = AdrCodec.appendError(sb, t)
    fun sha256(b: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b))
}
object PacketDecode {
    @Volatile var selfId = -1
    class Decoded(val skip: Set<String>, val members: List<Pair<String, (StringBuilder) -> Unit>>)
    fun failed(t: Throwable) = Decoded(emptySet(), listOf("@decodeError" to { sb -> PacketJson.str(sb, t.toString()) }))
    fun capture(p: Any): Decoded? = when (p) {
        is ClientboundSectionBlocksUpdatePacket -> Decoded(setOf("positions", "states"), listOf("changes" to { sb -> sectionChanges(sb, p) }))
        is ClientboundMapItemDataPacket -> p.colorPatch().orElse(null)?.let { patch ->
            Decoded(setOf("colorPatch"), listOf("colorPatch" to { sb -> val c = patch.mapColors(); sb.append("{\"x\":").append(patch.startX()).append(",\"y\":").append(patch.startY()).append(",\"w\":").append(patch.width()).append(",\"h\":").append(patch.height()); if (c.size == 128 * 128) sb.append(",\"full\":true"); sb.append(",\"len\":").append(c.size).append(",\"b64\":\"").append(Base64.getEncoder().encodeToString(c)).append("\"}") }))
        }
        is ClientboundLightUpdatePacket -> light(p.lightData); is ClientboundLevelChunkWithLightPacket -> light(p.lightData)
        is ClientboundAddEntityPacket -> addEntity(p)
        is ClientboundLevelEventPacket -> if (p.type == 2001) Decoded(emptySet(), listOf("state" to { sb -> PacketJson.str(sb, BlockStateParser.serialize(Block.stateById(p.data))) })) else null
        is ClientboundGameEventPacket -> Decoded(emptySet(), listOf("eventName" to { sb -> RichJson.str(sb, gameEventNames()[p.event]) }))
        is ClientboundBlockEntityDataPacket -> Decoded(setOf("tag"), listOf("snbt" to { sb -> PacketJson.str(sb, p.tag.toString()) }))
        is ClientboundUpdateTagsPacket -> Decoded(emptySet(), listOf("names" to { sb -> tagNames(sb, p) })); else -> null
    }
    private fun light(d: ClientboundLightUpdatePacketData): Decoded { val copy = RichJson.copyLight(d); val minSy = runCatching { (Minecraft.getInstance() as Minecraft?)?.level?.minSectionY }.getOrNull(); return Decoded(setOf("lightData"), listOf("light" to { sb -> RichJson.writeLight(sb, copy, minSy) })) }
    private fun sectionChanges(sb: StringBuilder, p: ClientboundSectionBlocksUpdatePacket) { sb.append('['); var first = true; p.runUpdates { pos, state -> if (!first) sb.append(','); first = false; sb.append('[').append(pos.x).append(',').append(pos.y).append(',').append(pos.z).append(','); PacketJson.str(sb, BlockStateParser.serialize(state)); sb.append(']') }; sb.append(']') }
    private fun addEntity(p: ClientboundAddEntityPacket): Decoded {
        val m = ArrayList<Pair<String, (StringBuilder) -> Unit>>(3); m += "etype" to { sb -> PacketJson.str(sb, BuiltInRegistries.ENTITY_TYPE.getKey(p.type).toString()) }; m += "deg" to { sb -> RichJson.nums(sb, p.xRot, p.yRot, p.yHeadRot) }
        when (p.type) { EntityTypes.FALLING_BLOCK -> m += "dataState" to { sb -> PacketJson.str(sb, BlockStateParser.serialize(Block.stateById(p.data))) }; EntityTypes.ITEM_FRAME, EntityTypes.GLOW_ITEM_FRAME, EntityTypes.PAINTING -> m += "facing" to { sb -> PacketJson.str(sb, Direction.from3DDataValue(p.data).serializedName) } }
        return Decoded(emptySet(), m)
    }
    @Volatile private var gameEvents: Map<Any, String>? = null
    private fun gameEventNames(): Map<Any, String> = gameEvents ?: synchronized(this) { gameEvents ?: IdentityHashMap<Any, String>().apply { for (f in ClientboundGameEventPacket::class.java.declaredFields) if (Modifier.isStatic(f.modifiers) && f.type == ClientboundGameEventPacket.Type::class.java) runCatching { f.isAccessible = true; f.get(null) }.getOrNull()?.let { put(it, f.name) }; gameEvents = this } }
    private val payloadTags: Field by lazy { Class.forName("net.minecraft.tags.TagNetworkSerialization\$NetworkPayload").getDeclaredField("tags").apply { isAccessible = true } }
    @Suppress("UNCHECKED_CAST") private fun tagNames(sb: StringBuilder, p: ClientboundUpdateTagsPacket) {
        sb.append('{'); var firstReg = true
        for ((regKey, payload) in p.tags) {
            val reg = (BuiltInRegistries.REGISTRY as Registry<Registry<Any>>).getValue(regKey.identifier()) ?: continue; val tags = runCatching { payloadTags.get(payload) as Map<Identifier, IntList> }.getOrNull() ?: continue
            if (!firstReg) sb.append(','); firstReg = false; PacketJson.str(sb, regKey.identifier().toString()); sb.append(":{"); var firstTag = true
            for ((tag, ids) in tags) { if (!firstTag) sb.append(','); firstTag = false; PacketJson.str(sb, tag.toString()); sb.append(":["); for (i in 0 until ids.size) { if (i > 0) sb.append(','); val rawId = ids.getInt(i); val key = reg.byId(rawId)?.let { reg.getKey(it) }; if (key == null) sb.append(rawId) else PacketJson.str(sb, key.toString()) }; sb.append(']') }
            sb.append('}')
        }; sb.append('}')
    }
    private val ENTITY_FIELDS: Map<Class<*>, List<String>> = buildMap {
        fun add(names: List<String>, vararg cs: Class<*>) = cs.forEach { put(it, names) }
        add(listOf("entityId"), ClientboundEntityEventPacket::class.java, ClientboundUpdateAttributesPacket::class.java, ClientboundUpdateMobEffectPacket::class.java, ClientboundRemoveMobEffectPacket::class.java, ClientboundMoveEntityPacket::class.java, ClientboundRotateHeadPacket::class.java, ClientboundMoveMinecartPacket::class.java, ClientboundDebugEntityValuePacket::class.java, ClientboundMountScreenOpenPacket::class.java, ServerboundInteractPacket::class.java, ServerboundAttackPacket::class.java, ServerboundEntityTagQueryPacket::class.java)
        add(listOf("id"), ClientboundAnimatePacket::class.java, ClientboundHurtAnimationPacket::class.java, ClientboundSoundEntityPacket::class.java, ClientboundSetEntityDataPacket::class.java, ClientboundEntityPositionSyncPacket::class.java, ClientboundTeleportEntityPacket::class.java, ClientboundSetEntityMotionPacket::class.java, ClientboundAddEntityPacket::class.java, ClientboundProjectilePowerPacket::class.java, ClientboundBlockDestructionPacket::class.java, ServerboundPickItemFromEntityPacket::class.java, ServerboundPlayerCommandPacket::class.java)
        add(listOf("entity"), ClientboundSetEquipmentPacket::class.java, ClientboundPlayerLookAtPacket::class.java); add(listOf("playerId"), ClientboundPlayerCombatKillPacket::class.java, ClientboundLoginPacket::class.java)
        put(ClientboundRemoveEntitiesPacket::class.java, listOf("entityIds")); put(ClientboundDamageEventPacket::class.java, listOf("entityId", "sourceCauseId", "sourceDirectId")); put(ClientboundTakeItemEntityPacket::class.java, listOf("itemId", "playerId"))
        put(ClientboundSetPassengersPacket::class.java, listOf("vehicle", "passengers")); put(ClientboundSetEntityLinkPacket::class.java, listOf("sourceId", "destId")); put(ClientboundSetCameraPacket::class.java, listOf("cameraId")); put(ServerboundSpectatorActionPacket::class.java, listOf("spectateEntityId"))
    }
    private val idFields = ConcurrentHashMap<Class<*>, List<Field>>(); private val lookAtField: Field? by lazy { findField(ClientboundPlayerLookAtPacket::class.java, "atEntity") }
    private fun idFieldsOf(c: Class<*>): List<Field> = idFields.getOrPut(c) { var k: Class<*>? = c; var names: List<String>? = null; while (k != null && names == null) { names = ENTITY_FIELDS[k]; k = k.superclass }; (names ?: listOf("entityId")).mapNotNull { n -> findField(c, n)?.takeIf { f -> names != null || f.type == Int::class.javaPrimitiveType } } }
    private fun findField(c: Class<*>, name: String): Field? { var k: Class<*>? = c; while (k != null && k != Any::class.java) { runCatching { k.getDeclaredField(name) }.getOrNull()?.let { f -> return if (!Modifier.isStatic(f.modifiers) && runCatching { f.trySetAccessible() }.getOrDefault(false)) f else null }; k = k.superclass }; return null }
    fun entityIds(p: Any): IntArray? {
        if (p is ClientboundPlayerLookAtPacket && runCatching { lookAtField?.getBoolean(p) }.getOrNull() == false) return null
        val fields = idFieldsOf(p.javaClass).ifEmpty { return null }; val out = IntArrayList(2)
        for (f in fields) when (val v = runCatching { f.get(p) }.getOrNull()) { is Int -> if (v >= 0) out.add(v); is IntArray -> v.forEach { if (it >= 0) out.add(it) }; is IntList -> for (i in 0 until v.size) v.getInt(i).let { if (it >= 0) out.add(it) }; is OptionalInt -> if (v.isPresent && v.asInt >= 0) out.add(v.asInt) }
        return if (out.isEmpty) null else out.toIntArray()
    }
    fun self(): Int = selfId.takeIf { it >= 0 } ?: (runCatching { (Minecraft.getInstance() as Minecraft?)?.player?.id }.getOrNull() ?: -1)
    fun entityMembers(p: Any): String { val ids = try { entityIds(p) } catch (_: Throwable) { null } ?: return ""; val sb = StringBuilder(16 + ids.size * 6).append(",\"e\":["); ids.forEachIndexed { i, id -> if (i > 0) sb.append(','); sb.append(id) }; sb.append(']'); if (self().let { it >= 0 && ids.contains(it) }) sb.append(",\"self\":true"); return sb.toString() }
    @JvmStatic fun commandsApplied(listener: ClientPacketListener) { if (!Rec.active) return; try { val d = listener.commands; Rec.emit("commands", "\"tree\":${RichJson.jsonNow(ArgumentUtils.serializeNodeToJson(d, d.root))}") } catch (t: Throwable) { Rec.emitError("commands", t) } }
}
