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

// Chunk packets decoded per section to palette + RLE so readers need no Minecraft. Line: {"k":"in","p":"minecraft:level_chunk_with_light",...,"f":{x,z,minSy,s:[{i,y,n,fl,pal,rle?,bio,bioRle?}],be:[[x,y,z,type,snbt]],hm:{type:[256 heights]},light:{..}}}; raw frame also in raw sidecar.
// Threads: capture() on network thread copies only what the game keeps using (light, heightmaps, BE tags; packet byte[] never mutated). Decoding later on writer thread over private LevelChunkSections -> their thread checks never fire.
object ChunkCapture {

    // Chunk Data setting; off = coords only (pushed by DungeonRecorder).
    @Volatile var enabled = true

    @Volatile private var factoryFor: RegistryAccess? = null
    @Volatile private var factoryCached: PalettedContainerFactory? = null

    // Per-registry-access palette factory (blocks + server biomes); registry access frozen -> safe off game thread.
    fun factory(): PalettedContainerFactory? {
        val ra = runCatching { DevgineerClient.mc.connection?.registryAccess() }.getOrNull() ?: return null
        if (factoryFor === ra) factoryCached?.let { return it }
        val f = runCatching { PalettedContainerFactory.create(ra) }.getOrNull() ?: return null
        factoryCached = f; factoryFor = ra
        return f
    }

    private class Dim(val minY: Int, val height: Int, val session: RecorderSession?)
    @Volatile private var dim: Dim? = null

    // Login/respawn (net thread): dim minY/height. Chunks for a new dim reach net thread before game switches level -> packet's values beat client level's.
    fun observe(p: Packet<*>) {
        val info: CommonPlayerSpawnInfo = when (p) {
            is ClientboundLoginPacket -> p.commonPlayerSpawnInfo()
            is ClientboundRespawnPacket -> p.commonPlayerSpawnInfo()
            else -> return
        }
        runCatching { info.dimensionType().value() }.getOrNull()?.let { dim = Dim(it.minY(), it.height(), Rec.session) }
    }

    // (minY, height): this session's login/respawn packet, else client level.
    fun worldHeight(): Pair<Int, Int>? {
        dim?.takeIf { it.session === Rec.session }?.let { return it.minY to it.height }
        val level = runCatching { DevgineerClient.mc.level }.getOrNull() ?: return null
        return level.minY to level.height
    }

    private class BeRow(val x: Int, val y: Int, val z: Int, val type: String, val tag: CompoundTag?)

    // Returns writer-thread builder. Never throws: anything untakeable -> generic PacketJson (base64 bytes).
    fun capture(p: ClientboundLevelChunkWithLightPacket): () -> String {
        val x = p.x; val z = p.z
        try { WorldCapture.chunkPacket(x, z) } catch (_: Throwable) {}
        if (!enabled) return { "{\"x\":$x,\"z\":$z,\"off\":true}" }
        return try {
            val factory = factory() ?: return PacketJson.capture(p)
            val (minY, height) = worldHeight() ?: return PacketJson.capture(p)
            val data = p.chunkData
            // game hands these to the chunk (heightmaps copied, tags read); copying is cheap
            val hm = data.heightmaps.entries.map { it.key to it.value.clone() }
            val bes = ArrayList<BeRow>()
            data.forEachBlockEntityTag(x, z, ClientboundLevelChunkPacketData.BlockEntityTagOutput { pos, type, tag ->
                // pos = one reused mutable pos: read now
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

    // All sections bottom-up. Non-air + fluid counts peeked first: section consumes them privately.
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
                // Unparseable section makes rest unreadable -> keep raw.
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

    // ,"pal","rle","bio","bioRle" of a private section.
    fun section(sb: StringBuilder, sec: LevelChunkSection, factory: PalettedContainerFactory) {
        RichJson.member(sb, "pal") { states(sb, sec, factory); true }
        RichJson.member(sb, "bio") { biomes(sb, sec.biomes, factory); true }
    }

    private fun states(sb: StringBuilder, sec: LevelChunkSection, factory: PalettedContainerFactory) {
        if (directDecode) direct(sb, "rle", sec.states, 16) { BlockStateParser.serialize(it) }
        else container(sb, "rle", sec.states.pack(factory.blockStatesStrategy()), 4096) { BlockStateParser.serialize(it) }
    }

    private fun biomes(sb: StringBuilder, c: PalettedContainerRO<Holder<Biome>>, factory: PalettedContainerFactory) {
        if (directDecode) direct(sb, "bioRle", c, 4, ::biomeId)
        else container(sb, "bioRle", c.pack(factory.biomeStrategy()), 64, ::biomeId)
    }

    // A/B (Dungeon Recorder > Direct Chunk Decode; off = old pack() path). Direct: palette (first-occurrence order) and indices
    // read through the container's own get(x, y, z), never through pack()'s PackedData: Lithium's chunk.serialization overwrites
    // PalettedContainer.pack and returns PackedData(entries, storage) with bitsPerEntry left UNKNOWN (-1), which the old path
    // read as "no storage" and wrote every multi-entry section as [4096, 0] (biomes [64, 0]). Counters in the manifest.
    @Volatile var directDecode = true
    @JvmField @Volatile var directContainers = 0L
    @JvmField @Volatile var packContainers = 0L
    // old path: multi-entry palette whose PackedData had no usable bit count (= the bug; logged once per 1000)
    @JvmField @Volatile var packUnknownBits = 0L

    fun statsJson(): String =
        "{\"direct\":$directDecode,\"directContainers\":$directContainers,\"packContainers\":$packContainers,\"packUnknownBits\":$packUnknownBits}"

    // Same output shape as container(): palette [names] (after open "key":) + if >1 entry ,"<rleKey>":[count, paletteIdx, ...];
    // index order y, z, x (x fastest), axis = 16 (blocks) or 4 (biomes).
    fun <T : Any> direct(sb: StringBuilder, rleKey: String, c: PalettedContainerRO<T>, axis: Int, name: (T) -> String) {
        directContainers++
        val size = axis * axis * axis
        val pal = ArrayList<T>(4)
        val ids = java.util.IdentityHashMap<T, Int>()
        val idx = IntArray(size)
        var last: T? = null
        var lastId = -1
        for (i in 0 until size) {
            val v = c.get(i % axis, i / (axis * axis), (i / axis) % axis)
            if (v !== last) {
                last = v
                lastId = ids.getOrPut(v) { pal.add(v); pal.size - 1 }
            }
            idx[i] = lastId
        }
        sb.append('[')
        pal.forEachIndexed { i, e -> if (i > 0) sb.append(','); PacketJson.str(sb, name(e)) }
        sb.append(']')
        if (pal.size <= 1) return
        sb.append(",\"").append(rleKey).append("\":")
        writeRle(sb, idx)
    }

    fun biomeId(h: Holder<Biome>): String = h.unwrapKey().map { it.identifier().toString() }.orElse("@unregistered")

    // Writes palette [names] (after open "key":) + if >1 entry ,"<rleKey>":[count, paletteIdx, ...] over size entries; index order y,z,x (x fastest); 16/axis blocks, 4 biomes.
    fun <T : Any> container(sb: StringBuilder, rleKey: String, packed: PalettedContainerRO.PackedData<T>, size: Int, name: (T) -> String) {
        packContainers++
        val pal = packed.paletteEntries()
        sb.append('[')
        pal.forEachIndexed { i, e -> if (i > 0) sb.append(','); PacketJson.str(sb, name(e)) }
        sb.append(']')
        if (pal.size <= 1) return
        sb.append(",\"").append(rleKey).append("\":")
        writeRle(sb, indices(packed, size))
    }

    // All 0 when no storage (single entry).
    fun <T : Any> indices(packed: PalettedContainerRO.PackedData<T>, size: Int): IntArray {
        val bits = packed.bitsPerEntry()
        val longs = packed.storage().map { it.toArray() }.orElse(null)
        if (longs == null || bits <= 0) {
            if (packed.paletteEntries().size > 1 && packUnknownBits++ % 1000L == 0L) DevgineerClient.logger.error(
                "[Recorder][ChunkDecode][Tripwire] kind=unknownBits bits={} storage={} palette={} n={} -> indices written as all 0 (old pack path; Direct Chunk Decode fixes it)",
                bits, longs != null, packed.paletteEntries().size, packUnknownBits,
            )
            return IntArray(size)
        }
        val storage = SimpleBitStorage(bits, size, longs)
        return IntArray(size) { storage.get(it) }
    }

    // [count, value, ...] runs.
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

    // {"<type>":[256]} index x+16z, value = absolute y of first free block above top (stored + minY). Array not fitting world height -> raw longs.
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

    // Biome-only update: {"chunks":[{x,z,minSy,s:[{i,y,bio,bioRle?}]}]}.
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
                            RichJson.member(sb, "bio") { biomes(sb, sec.biomes, factory); true }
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

    // For keyframes; BlockState immutable -> any thread.
    fun stateName(s: BlockState): String = BlockStateParser.serialize(s)
}
