package com.devgineerclient.recorder

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.netty.buffer.Unpooled
import net.minecraft.SharedConstants
import net.minecraft.core.IdMapper
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.server.Bootstrap
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.PalettedContainer
import net.minecraft.world.level.chunk.PalettedContainerRO
import net.minecraft.world.level.chunk.Strategy
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Recorder bug: every chunk section with more than one block type was written as "rle":[4096,0] (raw sidecar fine). Root
// cause: Lithium (chunk.serialization) overwrites PalettedContainer.pack and returns PackedData(entries, storage), whose
// bitsPerEntry is UNKNOWN (-1); indices() read bits <= 0 as "no storage". Fixed by reading palette + indices straight from
// the container (ChunkCapture.direct), independent of whatever pack() returns.
// Fixture = real block containers from a devgineerclient recording (2026-10-12, 26.1.2 client; raw sidecar bytes of one
// level_chunk_with_light packet), with the expected palette order and run-length list decoded independently in Python
// straight from the wire bytes (first-occurrence palette order).
class ChunkCaptureTest {
    init {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
    }

    private val strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY)

    private fun fixture(): JsonObject {
        val text = javaClass.classLoader.getResourceAsStream("recorder/chunk-sections-26.1.2.json")!!.use { it.readBytes().toString(Charsets.UTF_8) }
        return JsonParser.parseString(text).asJsonObject
    }

    private fun read(b64: String): PalettedContainer<BlockState> {
        val c = PalettedContainer(Blocks.AIR.defaultBlockState(), strategy)
        val buf = FriendlyByteBuf(Unpooled.wrappedBuffer(Base64.getDecoder().decode(b64)))
        c.read(buf)
        assertEquals(0, buf.readableBytes(), "block container consumed exactly")
        return c
    }

    private fun id(s: BlockState) = Block.BLOCK_STATE_REGISTRY.getId(s).toString()

    private fun out(sb: StringBuilder) = JsonParser.parseString("{\"pal\":$sb}").asJsonObject

    @Test fun directDecodeMatchesTheWireBytes() {
        var multi = 0
        for (e in fixture().getAsJsonArray("sections")) {
            val s = e.asJsonObject
            val c = read(s.get("blocksB64").asString)
            val sb = StringBuilder()
            ChunkCapture.direct(sb, "rle", c, 16, ::id)
            val o = out(sb)
            // palette order (global ids, this game's registry) = the Python decode's first-occurrence order
            assertEquals(s.getAsJsonArray("globalIdsFirstOrder").map { it.asInt.toString() }, o.getAsJsonArray("pal").map { it.asString }, "section ${s.get("i")} palette")
            if (s.get("palSize").asInt <= 1) {
                assertTrue(!o.has("rle"), "single-entry section has no rle")
                continue
            }
            multi++
            assertEquals(s.getAsJsonArray("rle").map { it.asInt }, o.getAsJsonArray("rle").map { it.asInt }, "section ${s.get("i")} rle (was [4096, 0])")
        }
        assertEquals(3, multi)
    }

    @Test fun directEqualsVanillaPackPath() {
        for (e in fixture().getAsJsonArray("sections")) {
            val c = read(e.asJsonObject.get("blocksB64").asString)
            val a = StringBuilder().also { ChunkCapture.direct(it, "rle", c, 16, ::id) }
            val b = StringBuilder().also { ChunkCapture.container(it, "rle", c.pack(strategy), 4096, ::id) }
            assertEquals(b.toString(), a.toString())
        }
    }

    @Test fun lithiumShapedPackDataWasTheBug() {
        // Lithium's pack(): PackedData(entries, storage) -> bitsPerEntry UNKNOWN; the old path wrote all-0 indices
        val s = fixture().getAsJsonArray("sections").first { it.asJsonObject.get("palSize").asInt > 1 }.asJsonObject
        val c = read(s.get("blocksB64").asString)
        val vanilla = c.pack(strategy)
        val lithium = PalettedContainerRO.PackedData(vanilla.paletteEntries(), vanilla.storage())
        assertTrue(lithium.bitsPerEntry() <= 0)
        val before = ChunkCapture.packUnknownBits
        val sb = StringBuilder()
        ChunkCapture.container(sb, "rle", lithium, 4096, ::id)
        assertEquals(listOf(4096, 0), out(sb).getAsJsonArray("rle").map { it.asInt })
        assertEquals(before + 1, ChunkCapture.packUnknownBits, "tripwire counted")
        // direct never looks at PackedData
        val d = StringBuilder().also { ChunkCapture.direct(it, "rle", c, 16, ::id) }
        assertEquals(s.getAsJsonArray("rle").map { it.asInt }, out(d).getAsJsonArray("rle").map { it.asInt })
    }

    @Test fun directBiomeOrderIsYZX() {
        // 4x4x4 container of distinct values: index i must hold the value set at (x, y, z) = (i % 4, i / 16, (i / 4) % 4)
        val ids = IdMapper<String>()
        val values = Array(64) { "v$it" }
        for (v in values) ids.add(v)
        val c = PalettedContainer(values[0], Strategy.createForBiomes(ids))
        for (i in 0 until 64) c.set(i % 4, i / 16, (i / 4) % 4, values[63 - i])
        val sb = StringBuilder().also { ChunkCapture.direct(it, "bioRle", c, 4) { v -> v } }
        val o = out(sb)
        val pal = o.getAsJsonArray("pal").map { it.asString }
        assertEquals((0 until 64).map { "v${63 - it}" }, pal)
        val rle = o.getAsJsonArray("bioRle").map { it.asInt }
        assertEquals((0 until 64).flatMap { listOf(1, it) }, rle)
        // and matches the vanilla pack path
        val b = StringBuilder().also { ChunkCapture.container(it, "bioRle", c.pack(Strategy.createForBiomes(ids)), 64) { v -> v } }
        assertEquals(b.toString(), sb.toString())
    }
}
