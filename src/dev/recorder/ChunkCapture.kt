package com.devgineerclient.recorder

import com.devgineerclient.DevgineerClient
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.core.Holder
import net.minecraft.core.RegistryAccess
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundChunksBiomesPacket
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket
import net.minecraft.network.protocol.game.ClientboundLoginPacket
import net.minecraft.network.protocol.game.ClientboundRespawnPacket
import net.minecraft.network.protocol.game.CommonPlayerSpawnInfo
import net.minecraft.util.Mth
import net.minecraft.util.SimpleBitStorage
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.level.chunk.PalettedContainerFactory
import net.minecraft.world.level.chunk.PalettedContainerRO
import net.minecraft.world.level.levelgen.Heightmap

// Chunk packets decoded to a palette and run-length list per section, so a reader needs no Minecraft to decode them.
// [capture] copies only what the game goes on to use; decoding runs later on the writer thread over private
// sections nothing else sees, so their thread checks never fire.
object ChunkCapture {

    @Volatile var enabled = true

    @Volatile private var factoryFor: RegistryAccess? = null
    @Volatile private var factoryCached: PalettedContainerFactory? = null

    // The registry access is frozen, so reading it off the game thread is safe.
    fun factory(): PalettedContainerFactory? {
        val ra = runCatching { DevgineerClient.mc.connection?.registryAccess() }.getOrNull() ?: return null
        if (factoryFor === ra) factoryCached?.let { return it }
        val f = runCatching { PalettedContainerFactory.create(ra) }.getOrNull() ?: return null
        factoryCached = f; factoryFor = ra
        return f
    }

    private class Dim(val minY: Int, val height: Int, val session: RecorderSession?)
    @Volatile private var dim: Dim? = null

    // Chunk packets for a new dimension reach the network thread before the game switches levels, so trust the
    // login or respawn packet's bottom and height over the level the client holds.
    fun observe(p: Packet<*>) {
        val info: CommonPlayerSpawnInfo = when (p) {
            is ClientboundLoginPacket -> p.commonPlayerSpawnInfo()
            is ClientboundRespawnPacket -> p.commonPlayerSpawnInfo()
            else -> return
        }
        runCatching { info.dimensionType().value() }.getOrNull()?.let { dim = Dim(it.minY(), it.height(), Rec.session) }
    }

    fun worldHeight(): Pair<Int, Int>? {
        dim?.takeIf { it.session === Rec.session }?.let { return it.minY to it.height }
        val level = runCatching { DevgineerClient.mc.level }.getOrNull() ?: return null
        return level.minY to level.height
    }

    private class BeRow(val x: Int, val y: Int, val z: Int, val type: String, val tag: CompoundTag?)

    // Never throws: anything that can't be taken falls back to the generic packet writer.
    fun capture(p: ClientboundLevelChunkWithLightPacket): () -> String {
        val x = p.x; val z = p.z
        try { WorldCapture.chunkPacket(x, z) } catch (_: Throwable) {}
        if (!enabled) return { "{\"x\":$x,\"z\":$z,\"off\":true}" }
        return try {
            val factory = factory() ?: return PacketJson.capture(p)
            val (minY, height) = worldHeight() ?: return PacketJson.capture(p)
            val data = p.chunkData
            // The game hands these to the chunk (heightmaps copied, tags read), but copying is cheap.
            val hm = data.heightmaps.entries.map { it.key to it.value.clone() }
            val bes = ArrayList<BeRow>()
            data.forEachBlockEntityTag(x, z, ClientboundLevelChunkPacketData.BlockEntityTagOutput { pos, type, tag ->
                // pos is one mutable position reused for every entry: read it now.
                bes += BeRow(pos.x, pos.y, pos.z, BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type)?.toString() ?: type.toString(), tag?.copy())
            })
            val light = RichJson.copyLight(p.lightData)
            val minSy = minY shr 4
            val est = 2L * runCatching { data.readBuffer.readableBytes() }.getOrDefault(0) + light.bytes + 256L * bes.size +
                hm.sumOf { 8L * it.second.size } + 1024
            Sized(est.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) { chunkBody(x, z, minY, height, minSy, factory, data, hm, bes, light) }
        } catch (t: Throwable) {
            val msg = t.toString()
            ({ "{\"x\":$x,\"z\":$z,\"@error\":${RecorderFiles.q(msg)}}" })
        }
    }

    private fun chunkBody(
        x: Int, z: Int, minY: Int, height: Int, minSy: Int, factory: PalettedContainerFactory,
        data: ClientboundLevelChunkPacketData, hm: List<Pair<Heightmap.Types, LongArray>>, bes: List<BeRow>, light: RichJson.LightCopy,
    ): String {
        val sb = StringBuilder(16384)
        sb.append("{\"x\":").append(x).append(",\"z\":").append(z).append(",\"minSy\":").append(minSy)
        RichJson.member(sb, "s") { sections(sb, data.readBuffer, minSy, factory); true }
        RichJson.member(sb, "be") {
            sb.append('[')
            bes.forEachIndexed { i, b ->
                if (i > 0) sb.append(',')
                sb.append('[').append(b.x).append(',').append(b.y).append(',').append(b.z).append(',')
                PacketJson.str(sb, b.type); sb.append(',')
                if (b.tag == null) sb.append("null") else PacketJson.str(sb, b.tag.toString())
                sb.append(']')
            }
            sb.append(']'); true
        }
        RichJson.member(sb, "hm") { heightmaps(sb, hm, minY, height); true }
        RichJson.member(sb, "light") { RichJson.writeLight(sb, light, minSy); true }
        sb.append('}')
        return sb.toString()
    }

    // The non-air and fluid counts are read before the section consumes them, since it keeps them private.
    private fun sections(sb: StringBuilder, buf: FriendlyByteBuf, minSy: Int, factory: PalettedContainerFactory) {
        sb.append('[')
        var i = 0
        while (buf.readableBytes() > 0) {
            if (i > 0) sb.append(',')
            val at = buf.readerIndex()
            val nonEmpty = if (buf.readableBytes() >= 4) buf.getShort(at).toInt() else -1
            val fluid = if (buf.readableBytes() >= 4) buf.getShort(at + 2).toInt() else -1
            val sec = LevelChunkSection(factory)
            try {
                sec.read(buf)
            } catch (t: Throwable) {
                // A section that does not parse leaves the rest of the buffer unreadable; keep it raw.
                buf.readerIndex(at)
                val rest = ByteArray(buf.readableBytes()).also { buf.readBytes(it) }
                sb.append("{\"i\":").append(i).append(",\"y\":").append(minSy + i).append(",\"@error\":")
                PacketJson.str(sb, t.toString()); sb.append(",\"rest\":"); RichJson.b64(sb, rest); sb.append('}')
                break
            }
            sb.append("{\"i\":").append(i).append(",\"y\":").append(minSy + i)
                .append(",\"n\":").append(nonEmpty).append(",\"fl\":").append(fluid)
            section(sb, sec, factory)
            sb.append('}')
            i++
        }
        sb.append(']')
    }

    fun section(sb: StringBuilder, sec: LevelChunkSection, factory: PalettedContainerFactory) {
        RichJson.member(sb, "pal") { container(sb, "rle", sec.states.pack(factory.blockStatesStrategy()), 4096) { BlockStateParser.serialize(it) }; true }
        RichJson.member(sb, "bio") { container(sb, "bioRle", sec.biomes.pack(factory.biomeStrategy()), 64, ::biomeId); true }
    }

    fun biomeId(h: Holder<Biome>): String = h.unwrapKey().map { it.identifier().toString() }.orElse("@unregistered")

    // Index order y, then z, then x fastest; 16 per axis for blocks, 4 for biomes.
    fun <T : Any> container(sb: StringBuilder, rleKey: String, packed: PalettedContainerRO.PackedData<T>, size: Int, name: (T) -> String) {
        val pal = packed.paletteEntries()
        sb.append('[')
        pal.forEachIndexed { i, e -> if (i > 0) sb.append(','); PacketJson.str(sb, name(e)) }
        sb.append(']')
        if (pal.size <= 1) return
        sb.append(",\"").append(rleKey).append("\":")
        writeRle(sb, indices(packed, size))
    }

    fun <T : Any> indices(packed: PalettedContainerRO.PackedData<T>, size: Int): IntArray {
        val bits = packed.bitsPerEntry()
        val longs = packed.storage().map { it.toArray() }.orElse(null)
        if (longs == null || bits <= 0) return IntArray(size)
        val storage = SimpleBitStorage(bits, size, longs)
        return IntArray(size) { storage.get(it) }
    }

    fun rle(values: IntArray): IntArray {
        if (values.isEmpty()) return IntArray(0)
        val out = ArrayList<Int>()
        var cur = values[0]; var n = 1
        for (i in 1 until values.size) {
            if (values[i] == cur) n++ else { out += n; out += cur; cur = values[i]; n = 1 }
        }
        out += n; out += cur
        return out.toIntArray()
    }

    fun writeRle(sb: StringBuilder, values: IntArray) {
        val r = rle(values)
        sb.append('[')
        r.forEachIndexed { i, v -> if (i > 0) sb.append(','); sb.append(v) }
        sb.append(']')
    }

    // Index x + 16z, each the absolute y above the top block; one that doesn't fit the world height stays raw longs.
    private fun heightmaps(sb: StringBuilder, hm: List<Pair<Heightmap.Types, LongArray>>, minY: Int, height: Int) {
        sb.append('{')
        hm.forEachIndexed { i, (type, longs) ->
            if (i > 0) sb.append(',')
            PacketJson.str(sb, type.serializationKey); sb.append(':')
            val heights = try { heights(longs, minY, height) } catch (_: Throwable) { null }
            if (heights == null) {
                sb.append("{\"raw\":["); longs.forEachIndexed { j, l -> if (j > 0) sb.append(','); PacketJson.num(sb, l) }; sb.append("]}")
            } else {
                sb.append('['); heights.forEachIndexed { j, h -> if (j > 0) sb.append(','); sb.append(h) }; sb.append(']')
            }
        }
        sb.append('}')
    }

    fun heights(longs: LongArray, minY: Int, height: Int): IntArray {
        val storage = SimpleBitStorage(Mth.ceillog2(height + 1), 256, longs)
        return IntArray(256) { storage.get(it) + minY }
    }

    fun biomes(p: ClientboundChunksBiomesPacket): () -> String {
        if (!enabled) return PacketJson.capture(p)
        return try {
            val factory = factory() ?: return PacketJson.capture(p)
            val (minY, _) = worldHeight() ?: return PacketJson.capture(p)
            val list = p.chunkBiomeData()
            val minSy = minY shr 4
            ({
                val sb = StringBuilder(1024)
                sb.append("{\"chunks\":[")
                list.forEachIndexed { k, d ->
                    if (k > 0) sb.append(',')
                    sb.append("{\"x\":").append(d.pos().x).append(",\"z\":").append(d.pos().z).append(",\"minSy\":").append(minSy)
                    RichJson.member(sb, "s") {
                        val buf = d.readBuffer
                        sb.append('[')
                        var i = 0
                        while (buf.readableBytes() > 0) {
                            if (i > 0) sb.append(',')
                            val sec = LevelChunkSection(factory)
                            sec.readBiomes(buf)
                            sb.append("{\"i\":").append(i).append(",\"y\":").append(minSy + i)
                            RichJson.member(sb, "bio") { container(sb, "bioRle", sec.biomes.pack(factory.biomeStrategy()), 64, ::biomeId); true }
                            sb.append('}')
                            i++
                        }
                        sb.append(']'); true
                    }
                    sb.append('}')
                }
                sb.append("]}")
                sb.toString()
            })
        } catch (t: Throwable) {
            PacketJson.capture(p)
        }
    }

    // Block states are immutable, so any thread.
    fun stateName(s: BlockState): String = BlockStateParser.serialize(s)
}
