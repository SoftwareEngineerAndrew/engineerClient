package adm.line

import com.mojang.serialization.Codec
import com.mojang.serialization.JsonOps
import io.netty.buffer.Unpooled
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.RegistryAccess
import net.minecraft.core.component.DataComponentPatch
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.ProtocolInfo
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.ComponentSerialization
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData
import net.minecraft.network.protocol.game.GameProtocols
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.sounds.SoundEvent
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.state.BlockState
import org.joml.Quaternionfc
import org.joml.Vector3fc
import java.util.Optional

data class Text(val plain: String, val json: String) {
    override fun toString() = plain
}

data class Item(val id: String, val count: Int, val components: String) {
    override fun toString() = if (count == 1) id else "$count $id"
}

class Datum(val index: Int, val type: Int, val value: Any?)
class BlockEntity(val x: Int, val y: Int, val z: Int, val type: String, val nbt: String)
class Light(val sky: LongArray, val block: LongArray, val emptySky: LongArray, val emptyBlock: LongArray, val skyData: List<ByteArray>, val blockData: List<ByteArray>)
class Attribute(val id: String, val base: Double, val modifiers: List<String>)
class Member(val uuid: java.util.UUID, val role: String)

object Values {
    var registries: RegistryAccess? = null
        set(v) {
            if (field !== v) { field = v; boundReg = null; playIn = null; playOut = null }
        }
    private var boundReg: RegistryAccess? = null
    private var playIn: ProtocolInfo<*>? = null
    private var playOut: ProtocolInfo<*>? = null
    private val rawBuf = Unpooled.buffer(256)

    private fun bindProtocols(r: RegistryAccess) {
        if (boundReg === r) return
        boundReg = r
        playIn = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(r))
        playOut = GameProtocols.SERVERBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(r), object : GameProtocols.Context {
            override fun hasInfiniteMaterials() = false
            override fun canUseCommandBlocks() = false
        })
    }

    // Encodes an untemplated play packet with MC's own wire codec (0 = clientbound, 1 = serverbound).
    @Suppress("UNCHECKED_CAST")
    fun encodePacket(dir: Int, p: Packet<*>): ByteArray? {
        val r = registries ?: return null
        bindProtocols(r)
        val info = (if (dir == 0) playIn else playOut) ?: return null
        rawBuf.clear()
        val buf = RegistryFriendlyByteBuf(rawBuf, r)
        (info.codec() as StreamCodec<io.netty.buffer.ByteBuf, Packet<*>>).encode(buf, p)
        val out = ByteArray(rawBuf.readableBytes())
        rawBuf.readBytes(out)
        return out
    }

    fun decodePacket(dir: Int, data: ByteArray): Packet<*>? {
        val r = registries ?: return null
        bindProtocols(r)
        val info = (if (dir == 0) playIn else playOut) ?: return null
        val buf = RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(data), r)
        return info.codec().decode(buf)
    }

    private val ops get() = registries?.createSerializationContext(JsonOps.INSTANCE) ?: JsonOps.INSTANCE

    fun <T : Any> json(codec: Codec<T>, v: T): String = codec.encodeStart(ops, v).result().map { it.toString() }.orElse("?")

    @Suppress("UNCHECKED_CAST")
    fun bytes(codec: StreamCodec<in RegistryFriendlyByteBuf, *>, v: Any?): ByteArray {
        val r = registries ?: return ByteArray(0)
        val buf = RegistryFriendlyByteBuf(Unpooled.buffer(), r)
        (codec as StreamCodec<RegistryFriendlyByteBuf, Any>).encode(buf, v ?: return ByteArray(0))
        return ByteArray(buf.readableBytes()).also { buf.readBytes(it) }
    }

    // The same text or item comes again and again (a tag, a held sword): told apart by equality, made into JSON once.
    private val texts = HashMap<Component, Text>()
    private val items = HashMap<Stack, Item>()

    private class Stack(val s: ItemStack) {
        private val h = ItemStack.hashItemAndComponents(s) * 31 + s.count
        override fun hashCode() = h
        override fun equals(other: Any?) = other is Stack && ItemStack.matches(s, other.s)
    }

    fun text(c: Component): Text {
        texts[c]?.let { return it }
        if (texts.size > 8192) texts.clear()
        return Text(c.string, json(ComponentSerialization.CODEC, c)).also { texts[c] = it }
    }
    fun text(c: Optional<Component>) = c.map(::text).orElse(null)

    fun item(s: ItemStack): Item? {
        if (s.isEmpty) return null
        val k = Stack(s)
        items[k]?.let { return it }
        if (items.size > 8192) items.clear()
        val patch = s.componentsPatch
        return Item(BuiltInRegistries.ITEM.getKey(s.item).toString(), s.count, if (patch.isEmpty) "" else json(DataComponentPatch.CODEC, patch)).also { items[Stack(s.copy())] = it }
    }

    fun key(h: Holder<*>): String = h.registeredName
    fun xyz(v: net.minecraft.world.phys.Vec3) = doubleArrayOf(v.x, v.y, v.z)
    fun sound(h: Holder<SoundEvent>) = h.value().location().toString()
    fun state(s: BlockState) = net.minecraft.world.level.block.Block.getId(s)

    fun light(d: ClientboundLightUpdatePacketData) = Light(
        d.skyYMask.toLongArray(), d.blockYMask.toLongArray(), d.emptySkyYMask.toLongArray(), d.emptyBlockYMask.toLongArray(),
        d.skyUpdates.toList(), d.blockUpdates.toList(),
    )

    fun datum(v: SynchedEntityData.DataValue<*>) = Datum(v.id(), EntityDataSerializers.getSerializedId(v.serializer()), plain(v))

    private fun plain(v: SynchedEntityData.DataValue<*>): Any? = when (val x = v.value()) {
        is Byte, is Int, is Long, is Float, is Boolean, is String -> x
        is Component -> text(x)
        is ItemStack -> item(x)
        is BlockState -> state(x)
        is BlockPos -> intArrayOf(x.x, x.y, x.z)
        is Vector3fc -> floatArrayOf(x.x(), x.y(), x.z())
        is Quaternionfc -> floatArrayOf(x.x(), x.y(), x.z(), x.w())
        is Enum<*> -> x.name
        is Optional<*> -> when (val o = x.orElse(null)) {
            null -> null
            is Component -> text(o)
            is BlockState -> state(o)
            is BlockPos -> intArrayOf(o.x, o.y, o.z)
            else -> bytes(v.serializer().codec(), x)
        }
        else -> bytes(v.serializer().codec(), x)
    }
}
