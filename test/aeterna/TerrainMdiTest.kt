package io.github.aeterna.terrain

import io.github.aeterna.Tunables
import net.caffeinemc.mods.sodium.client.gpu.device.batch.MultiDrawBatch
import net.caffeinemc.mods.sodium.client.gpu.device.batch.VKIndirectDrawBatch
import net.caffeinemc.mods.sodium.client.gpu.device.batch.VKMultiDrawBatch
import org.lwjgl.system.MemoryUtil
import org.lwjgl.vulkan.VkDrawIndexedIndirectCommand
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Terrain MDI (project K): mixin targets pinned against Sodium 0.9.4 / MC 26.3 bytecode, the command encoding checked against Sodium's
 * real batch classes, and the draw plan checked to issue every command of every region in exactly Sodium's order.
 */
class TerrainMdiTest {
    private fun node(name: String) = ClassNode().also {
        val bytes = javaClass.classLoader.getResourceAsStream(name.replace('.', '/') + ".class")!!.readBytes()
        ClassReader(bytes).accept(it, 0)
    }

    private fun ClassNode.method(name: String, desc: String): MethodNode =
        methods.firstOrNull { it.name == name && it.desc == desc } ?: error("${this.name}.$name$desc missing")

    private val DCR = "net/caffeinemc/mods/sodium/client/render/chunk/DefaultChunkRenderer"
    private val RENDER_DESC = "(Lnet/caffeinemc/mods/sodium/client/render/chunk/ChunkRenderMatrices;Lnet/caffeinemc/mods/sodium/client/render/chunk/lists/ChunkRenderListIterable;" +
        "Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;Lnet/caffeinemc/mods/sodium/client/render/viewport/CameraTransform;" +
        "Lnet/caffeinemc/mods/sodium/client/util/FogParameters;ZLcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;" +
        "Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lcom/mojang/renderpearl/api/buffers/GpuBuffer;Lnet/minecraft/client/renderer/oit/OitStage;)V"

    // SodiumTerrainMdiMixin: render(), its single shouldDraw read (before any pass call), MultiDrawBatch.draw, DrawContext.endDraw;
    // rotate() -> DrawContext.rotate; the sharedIndexBuffer field; ShaderChunkRenderer begin/end/activeProgram
    @Test
    fun sodiumRendererTargetsArePinned() {
        val dcr = node(DCR.replace('/', '.'))
        val render = dcr.method("render", RENDER_DESC).instructions.toArray()
        val shouldDrawReads = render.withIndex().filter { (_, i) -> i is FieldInsnNode && i.opcode == Opcodes.GETFIELD && i.owner == DCR && i.name == "shouldDraw" && i.desc == "[Z" }
        assertEquals(1, shouldDrawReads.size, "render reads shouldDraw once")
        val firstPassCall = render.indexOfFirst { it is MethodInsnNode && it.owner == "com/mojang/renderpearl/api/commands/RenderPass" }
        assertTrue(shouldDrawReads[0].index < firstPassCall, "shouldDraw is read before any RenderPass call")
        val begin = render.indexOfFirst { it is MethodInsnNode && it.name == "begin" }
        assertTrue(shouldDrawReads[0].index < begin, "shouldDraw is read before begin()")
        assertEquals(1, render.count { it is MethodInsnNode && it.owner == "net/caffeinemc/mods/sodium/client/gpu/device/batch/MultiDrawBatch" && it.name == "draw" && it.desc == "(Lnet/caffeinemc/mods/sodium/client/gpu/device/context/DrawContext;)V" })
        assertEquals(1, render.count { it is MethodInsnNode && it.owner == "net/caffeinemc/mods/sodium/client/gpu/device/context/DrawContext" && it.name == "endDraw" && it.desc == "()V" })
        val rotate = dcr.method("rotate", "()V").instructions.toArray()
        assertEquals(1, rotate.count { it is MethodInsnNode && it.owner == "net/caffeinemc/mods/sodium/client/gpu/device/context/DrawContext" && it.name == "rotate" && it.desc == "()V" })
        assertTrue(dcr.fields.any { it.name == "sharedIndexBuffer" && it.desc == "Lnet/caffeinemc/mods/sodium/client/render/chunk/SharedQuadIndexBuffer;" })
        assertTrue(dcr.fields.any { it.name == "shouldDraw" && it.desc == "[Z" })
        val scr = node("net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer")
        scr.method("begin", "(Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;Lnet/minecraft/client/renderer/oit/OitStage;)V")
        scr.method("end", "()V")
        assertTrue(scr.fields.any { it.name == "activeProgram" && it.desc == "Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;" && it.access and Opcodes.ACC_PROTECTED != 0 })
        // the per-region loop TerrainMdiRenderer replaces: the batch fetch, buffers and origin/time/id it reads
        val calls = render.filterIsInstance<MethodInsnNode>().map { it.name }.toSet()
        for (c in listOf("iterator", "getRegion", "getStorage", "getResources", "getCachedBatch", "isEmpty", "getGeometryBuffer", "getIndexBuffer", "getOriginX", "getCreationTime", "getId", "pushConstants", "setVertexBuffer"))
            assertTrue(c in calls, "render calls $c")
    }

    @Test
    fun accessorAndReloadTargetsArePinned() {
        for (c in listOf("net.caffeinemc.mods.sodium.client.gpu.device.batch.VKMultiDrawBatch", "net.caffeinemc.mods.sodium.client.gpu.device.batch.VKIndirectDrawBatch"))
            assertTrue(node(c).fields.any { it.name == "pCommands" && it.desc == "J" }, "$c.pCommands")
        assertTrue(node("com.mojang.blaze3d.pipeline.PipelineCache").fields.any { it.name == "shaderSource" && it.desc == "Lcom/mojang/renderpearl/api/pipeline/ShaderSource;" })
        node("com.mojang.blaze3d.systems.RenderSystem").method("setCurrentPipelineCache", "(Lcom/mojang/blaze3d/pipeline/PipelineCache;)Lcom/mojang/blaze3d/pipeline/PipelineCache;")
        // the MDI ring needs indirect + uniform usage on a mapped buffer; drawIndexedIndirect exists on RenderPass
        node("com.mojang.renderpearl.api.commands.RenderPass").method("drawIndexedIndirect", "(Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;I)V")
        node("com.mojang.renderpearl.api.device.GpuDevice").method("compilePipeline",
            "(Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;Lcom/mojang/renderpearl/api/pipeline/ShaderSource;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;")
    }

    private fun pCommands(b: MultiDrawBatch): Long {
        val f = b.javaClass.getDeclaredField("pCommands")
        f.isAccessible = true
        return f.getLong(b)
    }

    // the commands Sodium's real batches hold (put = what fillCommandBuffer writes) become identical indirect records
    @Test
    fun encodingMatchesSodiumsBatchesForBothVulkanBackends() {
        val rnd = Random(7)
        for (format in listOf(TerrainMdiEncoding.FORMAT_MULTIDRAW_EXT, TerrainMdiEncoding.FORMAT_INDIRECT)) {
            val n = 1793 // ModelQuadFacing.COUNT * 256 + 1 = RenderRegion's batch capacity
            val batch: MultiDrawBatch = if (format == TerrainMdiEncoding.FORMAT_MULTIDRAW_EXT) VKMultiDrawBatch(n) else VKIndirectDrawBatch(n)
            val expected = Array(n) { intArrayOf(rnd.nextInt(1 shl 20) * 6, rnd.nextInt(), rnd.nextInt(1 shl 28)) }
            for (i in 0 until n) batch.put(i, expected[i][0], expected[i][1], expected[i][2].toLong())
            batch.size = n
            val src = pCommands(batch)
            val dst = MemoryUtil.nmemAlloc(n.toLong() * TerrainMdiEncoding.CMD_BYTES)
            try {
                MemoryUtil.memSet(dst, 0xAB, n.toLong() * TerrainMdiEncoding.CMD_BYTES)
                TerrainMdiEncoding.writeCommands(src, format, n, dst, 77)
                for (i in 0 until n) {
                    val c = dst + i.toLong() * TerrainMdiEncoding.CMD_BYTES
                    assertEquals(expected[i][0], TerrainMdiEncoding.cmdIndexCount(c), "fmt $format cmd $i indexCount")
                    assertEquals(expected[i][1], TerrainMdiEncoding.cmdVertexOffset(c), "fmt $format cmd $i vertexOffset")
                    assertEquals(expected[i][2], TerrainMdiEncoding.cmdFirstIndex(c), "fmt $format cmd $i firstIndex")
                    assertEquals(1, TerrainMdiEncoding.cmdInstanceCount(c))
                    assertEquals(77, TerrainMdiEncoding.cmdFirstInstance(c))
                    // decoding Sodium's own layout (shadow verifier) agrees
                    assertEquals(expected[i][0], TerrainMdiEncoding.srcIndexCount(src, format, i))
                    assertEquals(expected[i][1], TerrainMdiEncoding.srcVertexOffset(src, format, i))
                    assertEquals(expected[i][2], TerrainMdiEncoding.srcFirstIndex(src, format, i))
                }
            } finally {
                MemoryUtil.nmemFree(dst)
                batch.delete()
            }
        }
        assertEquals(20, VkDrawIndexedIndirectCommand.SIZEOF)
        assertEquals(TerrainMdiEncoding.CMD_BYTES, com.mojang.renderpearl.api.commands.RenderPass.INDIRECT_INDEXED_DRAW_SIZE)
    }

    @Test
    fun slotHoldsSodiumsPushConstantBytes() {
        val page = MemoryUtil.nmemCalloc(1, TerrainMdiEncoding.PAGE_BYTES.toLong())
        try {
            // DefaultChunkRenderer: memPutFloat(x), (y), (z), memPutInt(time), memPutInt(regionId) at 0/4/8/12/16
            val x = (-1024 - 37).toFloat()
            TerrainMdiEncoding.writeSlot(page, 511, x, 64f, 1e7f, 123456, 4242)
            val a = page + 511L * TerrainMdiEncoding.SLOT_BYTES
            assertEquals(x, MemoryUtil.memGetFloat(a))
            assertEquals(64f, MemoryUtil.memGetFloat(a + 4))
            assertEquals(1e7f, MemoryUtil.memGetFloat(a + 8))
            assertEquals(123456, MemoryUtil.memGetInt(a + 12))
            assertEquals(4242, MemoryUtil.memGetInt(a + 16))
            assertEquals(TerrainMdiEncoding.PAGE_BYTES.toLong(), 512L * TerrainMdiEncoding.SLOT_BYTES)
            assertEquals(512, TerrainMdiEncoding.SLOTS_PER_PAGE)
        } finally {
            MemoryUtil.nmemFree(page)
        }
    }

    // = new path output == old path output: Sodium issues, per region in list order, its commands with that region's buffers and
    // push constants. The plan must issue the same (region, buffers, command) sequence: groups only merge consecutive regions.
    @Test
    fun planIssuesEveryCommandInSodiumsOrder() {
        val rnd = Random(11)
        repeat(400) { round ->
            val regions = 1 + rnd.nextInt(if (round % 10 == 0) 1500 else 60)
            val arenas = Array(1 + rnd.nextInt(3)) { Any() }
            val idxArenas = Array(1 + rnd.nextInt(3)) { Any() }
            val indexed = rnd.nextBoolean()
            val geoms = Array(regions) { arenas[if (rnd.nextInt(10) == 0) rnd.nextInt(arenas.size) else 0] }
            val indexes: Array<Any?> = Array(regions) { if (indexed) idxArenas[rnd.nextInt(idxArenas.size)] else null }
            val counts = IntArray(regions) { 1 + rnd.nextInt(if (rnd.nextInt(50) == 0) 1793 else 40) }
            val total = counts.sum()
            val maxDraws = if (round % 7 == 0) 1 + rnd.nextInt(300) else 65535
            val cap = TerrainMdiEncoding.maxGroups(regions, total, maxDraws)
            val gs = IntArray(cap); val gc = IntArray(cap); val gp = IntArray(cap); val gg = arrayOfNulls<Any>(cap); val gi = arrayOfNulls<Any>(cap)
            val splits = LongArray(TerrainDrawStats.SPLITS)
            @Suppress("UNCHECKED_CAST")
            val groups = TerrainMdiEncoding.plan(regions, geoms as Array<Any>, indexes, counts, maxDraws, gs, gc, gp, gg as Array<Any>, gi, splits)
            assertEquals(groups - 1L, splits.sum(), "every group after the first has one cause")
            // replay: walk groups in order, each command maps back to (region, k) in Sodium's order with the same buffers and page
            var region = 0
            var k = 0
            var cmd = 0
            for (g in 0 until groups) {
                assertEquals(cmd, gs[g], "groups are contiguous")
                assertTrue(gc[g] in 1..maxDraws, "group size within the device limit")
                for (j in 0 until gc[g]) {
                    while (k >= counts[region]) { region++; k = 0 }
                    assertTrue(gg[g] === geoms[region] && gi[g] === indexes[region], "round $round group $g: region $region drawn with its own buffers")
                    assertEquals(region / TerrainMdiEncoding.SLOTS_PER_PAGE, gp[g], "region page")
                    k++; cmd++
                }
            }
            assertEquals(total, cmd, "every command issued once")
            // minimality: a group never starts where nothing changed
            for (g in 1 until groups) {
                val same = gg[g] === gg[g - 1] && gi[g] === gi[g - 1] && gp[g] == gp[g - 1]
                if (same) assertEquals(maxDraws, gc[g - 1], "split only at the draw limit")
            }
        }
        // one arena, shared index, < 512 regions: one draw per pass (the dungeon case)
        val one = TerrainMdiEncoding.plan(36, Array(36) { "arena" }, arrayOfNulls(36), IntArray(36) { 5 }, 65535, IntArray(37), IntArray(37), IntArray(37), arrayOfNulls<Any>(37) as Array<Any>, arrayOfNulls(37), LongArray(TerrainDrawStats.SPLITS))
        assertEquals(1, one)
    }

    // ---------------------------------------------------------------------------------------------------------------- audit P1

    // The direct encoding's mixin targets: prepare()'s single MultiDrawBatch.prepare call with exactly one RenderRegion local (the
    // @Local capture), delete(), the drawContext field; VKIndirectDrawBatch's pCommands / offset; VKIndirectContext.mappedView public.
    @Test
    fun directEncodingTargetsArePinned() {
        val dcr = node(DCR.replace('/', '.'))
        val prepare = dcr.method("prepare", "(Lnet/caffeinemc/mods/sodium/client/render/chunk/lists/ChunkRenderListIterable;Lnet/caffeinemc/mods/sodium/client/render/viewport/CameraTransform;Z)V")
        assertEquals(1, prepare.instructions.toArray().count { it is MethodInsnNode && it.owner == "net/caffeinemc/mods/sodium/client/gpu/device/batch/MultiDrawBatch" && it.name == "prepare" && it.desc == "(Lnet/caffeinemc/mods/sodium/client/gpu/device/context/DrawContext;)V" })
        assertEquals(1, prepare.localVariables.count { it.desc == "Lnet/caffeinemc/mods/sodium/client/render/chunk/region/RenderRegion;" }, "one RenderRegion local for @Local")
        dcr.method("delete", "()V")
        assertTrue(dcr.fields.any { it.name == "drawContext" && it.desc == "Lnet/caffeinemc/mods/sodium/client/gpu/device/context/DrawContext;" && it.access and Opcodes.ACC_FINAL != 0 })
        val batch = node("net.caffeinemc.mods.sodium.client.gpu.device.batch.VKIndirectDrawBatch")
        assertTrue(batch.fields.any { it.name == "pCommands" && it.desc == "J" })
        assertTrue(batch.fields.any { it.name == "offset" && it.desc == "J" })
        // put() writes indexCount / vertexOffset / firstIndex only, so a stamped firstInstance survives refills
        val put = batch.method("put", "(IIIJ)V").instructions.toArray()
        assertTrue(put.none { it is FieldInsnNode && it.name == "FIRSTINSTANCE" }, "VKIndirectDrawBatch.put never writes firstInstance")
        // prepare() copies the whole 20-byte records (firstInstance included) into Sodium's ring at `offset`
        val prep = batch.method("prepare", "(Lnet/caffeinemc/mods/sodium/client/gpu/device/context/DrawContext;)V").instructions.toArray()
        assertTrue(prep.any { it is MethodInsnNode && it.name == "memCopy" })
        assertTrue(prep.any { it is FieldInsnNode && it.opcode == Opcodes.PUTFIELD && it.name == "offset" })
        val ctx = node("net.caffeinemc.mods.sodium.client.gpu.device.context.VKIndirectContext")
        assertTrue(ctx.fields.any { it.name == "mappedView" && it.access and Opcodes.ACC_PUBLIC != 0 && it.desc == "Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice\$MappedView;" })
        // region ids: pooled, kept for the region's life (getOrAcquireId assigns once), lowest free first
        val region = node("net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion")
        region.method("getId", "()I")
        region.method("getOrAcquireId", "(Lnet/caffeinemc/mods/sodium/client/render/chunk/IntPool;)I")
        assertTrue(region.fields.any { it.name == "creationTime" && it.desc == "J" && it.access and Opcodes.ACC_FINAL != 0 })
        for (f in listOf("x", "y", "z")) assertTrue(region.fields.any { it.name == f && it.desc == "I" && it.access and Opcodes.ACC_FINAL != 0 }, "region origin $f is final")
        val pool = net.caffeinemc.mods.sodium.client.render.chunk.IntPool()
        assertEquals(listOf(0, 1, 2), List(3) { pool.acquire() })
        pool.release(1)
        assertEquals(1, pool.acquire(), "ids are compact: lowest free first")
        // DrawBackend has the three backends the probe distinguishes (bytecode: its static init needs a device)
        val backends = node("net.caffeinemc.mods.sodium.client.gpu.device.backend.DrawBackend").fields.filter { it.access and Opcodes.ACC_ENUM != 0 }.map { it.name }.toSet()
        assertEquals(setOf("OPENGL", "VK_MULTIDRAW", "VK_INDIRECT"), backends)
    }

    // A stamped firstInstance survives Sodium's put() refills and clear(), exactly what the direct encoding relies on
    @Test
    fun stampSurvivesSodiumsBatchRefills() {
        val n = 1793
        val batch = VKIndirectDrawBatch(n)
        try {
            val p = pCommands(batch)
            for (i in 0 until n) assertEquals(0, TerrainMdiEncoding.cmdFirstInstance(p + i * 20L), "Sodium's constructor: firstInstance 0")
            TerrainMdiEncoding.stampFirstInstance(p, 0, 40, 4242)
            batch.put(3, 600, 77, 1234L)
            batch.size = 40
            batch.clear()
            batch.put(0, 6, 1, 2L)
            for (i in 0 until 40) assertEquals(4242, TerrainMdiEncoding.cmdFirstInstance(p + i * 20L), "cmd $i")
            assertEquals(0, TerrainMdiEncoding.cmdFirstInstance(p + 40 * 20L))
            assertEquals(1, TerrainMdiEncoding.cmdInstanceCount(p))
        } finally {
            batch.delete()
        }
    }

    private class FakeBatch(capacity: Int) : TerrainIndirectBatch {
        val mem: Long = MemoryUtil.nmemCalloc(capacity.toLong(), 20L)
        var stampV = 0
        var count = 0
        var epoch = -1L
        override fun `aeterna$commands`() = mem
        override fun `aeterna$ringOffset`() = 0L
        override fun `aeterna$stamp`() = stampV
        override fun `aeterna$stampedCount`() = count
        override fun `aeterna$setStamp`(stamp: Int, stampedCount: Int) { stampV = stamp; count = stampedCount }
        override fun `aeterna$preparedEpoch`() = epoch
        override fun `aeterna$setPreparedEpoch`(epoch: Long) { this.epoch = epoch }
        fun fi(i: Int) = TerrainMdiEncoding.cmdFirstInstance(mem + i * 20L)
    }

    // TerrainMdiRenderer.stamp: only new commands written while the id stays, everything restamped when it changes, back to Sodium's
    // 0 (whole stamped range) when the direct encoding is off, so the old paths read Sodium's exact bytes again
    @Test
    fun stampRuleWritesOnlyWhatChanged() {
        val b = FakeBatch(1793)
        try {
            val w0 = TerrainDrawStats.stampWrites
            TerrainMdiRenderer.stamp(b, 0, 30)
            assertEquals(w0, TerrainDrawStats.stampWrites, "Sodium's 0 everywhere: nothing to write")
            TerrainMdiRenderer.stamp(b, 9, 30)
            assertEquals(30, b.count); assertEquals(9, b.stampV)
            assertEquals(w0 + 30, TerrainDrawStats.stampWrites)
            TerrainMdiRenderer.stamp(b, 9, 30)
            assertEquals(w0 + 30, TerrainDrawStats.stampWrites, "same id, same size: no write")
            TerrainMdiRenderer.stamp(b, 9, 50)
            assertEquals(w0 + 50, TerrainDrawStats.stampWrites, "only the 20 new commands")
            for (i in 0 until 50) assertEquals(9, b.fi(i))
            assertEquals(0, b.fi(50))
            TerrainMdiRenderer.stamp(b, 0, 10)
            for (i in 0 until 60) assertEquals(0, b.fi(i), "restored to Sodium's bytes")
            assertEquals(0, b.count); assertEquals(0, b.stampV)
        } finally {
            MemoryUtil.nmemFree(b.mem)
        }
    }

    // = new path output == old path output for the direct encoding: every command of every region is read from exactly the ring
    // address Sodium's prepare() copied it to, in Sodium's order, with the region's own buffers; groups merge only consecutive regions
    // whose ring slices touch.
    @Test
    fun directPlanReadsEveryCommandFromSodiumsRingInOrder() {
        val rnd = Random(23)
        repeat(400) { round ->
            val regions = 1 + rnd.nextInt(if (round % 10 == 0) 1500 else 60)
            val arenas = Array(1 + rnd.nextInt(3)) { Any() }
            val idxArenas = Array(1 + rnd.nextInt(3)) { Any() }
            val indexed = rnd.nextBoolean()
            val geoms = Array(regions) { arenas[if (rnd.nextInt(10) == 0) rnd.nextInt(arenas.size) else 0] }
            val indexes: Array<Any?> = Array(regions) { if (indexed) idxArenas[rnd.nextInt(idxArenas.size)] else null }
            val counts = IntArray(regions) { 1 + rnd.nextInt(if (rnd.nextInt(50) == 0) 1793 else 40) }
            // Sodium's ring: prepare() appends in list order; a gap now and then (another pass's commands, ring regrowth)
            val offs = LongArray(regions)
            var at = 20L * rnd.nextInt(100)
            for (i in 0 until regions) { if (rnd.nextInt(15) == 0) at += 20L * (1 + rnd.nextInt(50)); offs[i] = at; at += counts[i] * 20L }
            val total = counts.sum()
            val maxDraws = if (round % 7 == 0) 1 + rnd.nextInt(300) else 65535
            val cap = TerrainMdiEncoding.maxGroups(regions, total, maxDraws)
            val go = LongArray(cap); val gc = IntArray(cap); val gf = IntArray(cap); val gg = arrayOfNulls<Any>(cap); val gi = arrayOfNulls<Any>(cap)
            val splits = LongArray(TerrainDrawStats.SPLITS)
            @Suppress("UNCHECKED_CAST")
            val groups = TerrainMdiEncoding.planDirect(regions, geoms as Array<Any>, indexes, counts, offs, maxDraws, go, gc, gf, gg as Array<Any>, gi, splits)
            assertEquals(groups - 1L, splits.sum(), "every group after the first has one cause")
            assertEquals(0L, splits[TerrainDrawStats.S_PAGE], "no region pages in the direct encoding")
            var region = 0; var k = 0; var cmd = 0
            for (g in 0 until groups) {
                assertEquals(cmd, gf[g], "groups are contiguous in pass order")
                assertTrue(gc[g] in 1..maxDraws)
                for (j in 0 until gc[g]) {
                    while (k >= counts[region]) { region++; k = 0 }
                    assertEquals(offs[region] + k * 20L, go[g] + j * 20L, "round $round group $g cmd $j: read where Sodium copied it")
                    assertTrue(gg[g] === geoms[region] && gi[g] === indexes[region], "region $region drawn with its own buffers")
                    k++; cmd++
                }
            }
            assertEquals(total, cmd, "every command issued once")
            for (g in 1 until groups) {
                val touching = go[g - 1] + gc[g - 1] * 20L == go[g]
                if (gg[g] === gg[g - 1] && gi[g] === gi[g - 1] && touching) assertEquals(maxDraws, gc[g - 1], "split only at the draw limit")
            }
        }
        // dungeon case: one arena, shared index, Sodium's ring contiguous -> one draw per pass
        val n = 36
        val one = TerrainMdiEncoding.planDirect(n, Array(n) { "arena" }, arrayOfNulls(n), IntArray(n) { 5 }, LongArray(n) { it * 100L }, 65535,
            LongArray(n + 1), IntArray(n + 1), IntArray(n + 1), arrayOfNulls<Any>(n + 1) as Array<Any>, arrayOfNulls(n + 1), LongArray(TerrainDrawStats.SPLITS))
        assertEquals(1, one)
    }

    // The shader's u_RegionOffset (table origin - camera int, then int -> float) and u_CurrentTime (now - creation, both relative to
    // the table base) equal the bytes Sodium pushes (getCameraTranslation; toIntExact(now - creationTime)).
    @Test
    fun directRegionDataEqualsSodiumsPushConstants() {
        val rnd = Random(5)
        repeat(200_000) {
            val cam = rnd.nextInt(60_000_000) - 30_000_000
            val origin = cam + (rnd.nextInt(2 * 4096) - 4096) * 16 // within any render distance (+ region size)
            assertEquals(TerrainMdiEncoding.sodiumOffsetBits(origin, cam), TerrainMdiEncoding.directOffsetBits(origin, cam))
            val d = origin - cam
            // |d| < 2^24: the int -> float conversion is exact, so the GPU's OpConvertSToF gives Sodium's float whatever its rounding mode
            assertTrue(kotlin.math.abs(d) < (1 shl 24) && d.toFloat().toInt() == d)
        }
        val base = 1_765_000_000_000L
        repeat(100_000) {
            val creation = base - 86_400_000L + (rnd.nextLong() and Long.MAX_VALUE) % (3L * 86_400_000L)
            val now = creation + (rnd.nextLong() and Long.MAX_VALUE) % (10L * 86_400_000L)
            val nowRel = TerrainMdiEncoding.relMillis(now, base)
            val cRel = TerrainMdiEncoding.relMillis(creation, base)
            assertTrue(nowRel != Long.MIN_VALUE && cRel != Long.MIN_VALUE)
            assertEquals(Math.toIntExact(now - creation), TerrainMdiEncoding.directTime(nowRel.toInt(), cRel.toInt()))
        }
        assertEquals(Long.MIN_VALUE, TerrainMdiEncoding.relMillis(base + (1L shl 31), base), "beyond int: the table must rebase")
        assertEquals(Int.MAX_VALUE.toLong(), TerrainMdiEncoding.relMillis(base + Int.MAX_VALUE, base))
        // table entry / push layout = the shader's ivec4 reads
        val mem = MemoryUtil.nmemAlloc(32)
        try {
            TerrainMdiEncoding.writeTableEntry(mem, -1024, 64, 7_000_000, -5)
            TerrainMdiEncoding.writePush(mem + 16, -33, 70, 6_999_999, 123)
            assertEquals(listOf(-1024, 64, 7_000_000, -5, -33, 70, 6_999_999, 123), List(8) { MemoryUtil.memGetInt(mem + it * 4L) })
        } finally {
            MemoryUtil.nmemFree(mem)
        }
        assertEquals(16, TerrainMdiEncoding.TABLE_ENTRY_BYTES)
        assertEquals(16, TerrainMdiEncoding.PUSH_BYTES)
        assertEquals(65536, TerrainMdiEncoding.TABLE_MAX_ENTRIES)
    }

    // ---------------------------------------------------------------------------------------------------------------- audit B2 / B3

    @Test
    fun midPassResumePointsAtTheFirstUndrawnRegion() {
        val counts = intArrayOf(3, 5, 1, 4)
        assertEquals(0 shl 1, TerrainMdiEncoding.resumePoint(0, counts, 4))
        assertEquals(1 shl 1, TerrainMdiEncoding.resumePoint(3, counts, 4))
        assertEquals((1 shl 1) or 1, TerrainMdiEncoding.resumePoint(5, counts, 4), "group split inside region 1: partial")
        assertEquals(2 shl 1, TerrainMdiEncoding.resumePoint(8, counts, 4))
        assertEquals(3 shl 1, TerrainMdiEncoding.resumePoint(9, counts, 4))
        assertEquals(4 shl 1, TerrainMdiEncoding.resumePoint(13, counts, 4), "past the end")
    }

    private class FakeBuf(val sz: Long, val us: Int, var closed: Boolean = false) : com.mojang.renderpearl.api.buffers.GpuBuffer {
        override fun size() = sz
        override fun usage() = us
        override fun isClosed() = closed
        override fun map(offset: Long, length: Long, read: Boolean, write: Boolean): com.mojang.renderpearl.api.buffers.GpuBufferSlice.MappedView = throw UnsupportedOperationException()
        override fun close() { closed = true }
    }

    private class FakeView(var closed: Boolean = false) : com.mojang.renderpearl.api.textures.GpuTextureView {
        override fun isClosed() = closed
        override fun texture(): com.mojang.renderpearl.api.textures.GpuTexture = throw UnsupportedOperationException()
        override fun baseMipLevel() = 0
        override fun mipLevels() = 1
        override fun getWidth(mip: Int) = 16
        override fun getHeight(mip: Int) = 16
        override fun close() { closed = true }
    }

    // Everything a pass binds is checked before its first draw: the conditions RenderPearl would otherwise fail on mid-pass
    @Test
    fun preDrawValidationCatchesWhatWouldFailMidPass() {
        val U = com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_UNIFORM
        val T = com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER
        val I = com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_INDEX
        val V = com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_VERTEX
        val IND = com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_INDIRECT_PARAMETERS
        val ok = FakeBuf(1 shl 20, U)
        val time = FakeBuf(1 shl 20, 282) // = Sodium's section time info usage
        val shared = FakeBuf(1 shl 20, I)
        assertEquals(-1, TerrainMdiValidation.passBindings(ok, time, false, shared, FakeView(), FakeView()))
        assertEquals(-1, TerrainMdiValidation.passBindings(ok, time, true, null, FakeView(), FakeView()), "indexed: no shared index needed")
        assertEquals(TerrainDrawStats.R_NO_SHARED_INDEX, TerrainMdiValidation.passBindings(ok, time, false, null, FakeView(), FakeView()))
        assertEquals(TerrainDrawStats.R_INVALID_BINDING, TerrainMdiValidation.passBindings(FakeBuf(16, U, closed = true), time, true, null, FakeView(), FakeView()))
        assertEquals(TerrainDrawStats.R_INVALID_BINDING, TerrainMdiValidation.passBindings(ok, FakeBuf(16, U), true, null, FakeView(), FakeView()), "time info must be a texel buffer")
        assertEquals(TerrainDrawStats.R_INVALID_BINDING, TerrainMdiValidation.passBindings(ok, time, true, null, FakeView(closed = true), FakeView()))
        assertEquals(TerrainDrawStats.R_INVALID_BINDING, TerrainMdiValidation.passBindings(ok, time, true, null, FakeView(), null))
        assertEquals(TerrainDrawStats.R_INVALID_BINDING, TerrainMdiValidation.passBindings(ok, time, false, FakeBuf(16, V), FakeView(), FakeView()), "shared index needs USAGE_INDEX")
        // B3: an indexed region without its index buffer is an explicit, counted fallback (it was silently never bound)
        assertEquals(TerrainDrawStats.R_NO_REGION_INDEX, TerrainMdiValidation.regionIndex(null))
        assertEquals(TerrainDrawStats.R_INVALID_BINDING, TerrainMdiValidation.regionIndex(FakeBuf(16, I, closed = true)))
        assertEquals(-1, TerrainMdiValidation.regionIndex(FakeBuf(16, I)))
        assertEquals(TerrainDrawStats.R_INVALID_BINDING, TerrainMdiValidation.geometry(null))
        assertEquals(TerrainDrawStats.R_INVALID_BINDING, TerrainMdiValidation.geometry(FakeBuf(16, I)))
        assertEquals(-1, TerrainMdiValidation.geometry(FakeBuf(16, V)))
        // indirect slices: FrontendRenderPass rules (usage, 4-byte alignment, in range)
        val ring = FakeBuf(1000, IND or 2)
        assertEquals(-1, TerrainMdiValidation.indirectSlice(ring, 0, 50, 99))
        assertEquals(99, TerrainMdiValidation.indirectSlice(ring, 0, 51, 99))
        assertEquals(99, TerrainMdiValidation.indirectSlice(ring, 2, 1, 99))
        assertEquals(99, TerrainMdiValidation.indirectSlice(FakeBuf(1000, U), 0, 1, 99))
        assertEquals(99, TerrainMdiValidation.indirectSlice(null, 0, 1, 99))
        assertEquals(-1, TerrainMdiValidation.table(FakeBuf(16L * 10, T or 8), 9))
        assertEquals(TerrainDrawStats.R_DIRECT_TABLE, TerrainMdiValidation.table(FakeBuf(16L * 10, T or 8), 10))
        assertEquals(TerrainDrawStats.R_DIRECT_TABLE, TerrainMdiValidation.table(null, 0))
        val pipe = object : com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline {
            var c = false
            override fun isClosed() = c
            override fun close() { c = true }
        }
        assertEquals(-1, TerrainMdiValidation.pipeline(pipe))
        pipe.close()
        assertEquals(TerrainDrawStats.R_INVALID_BINDING, TerrainMdiValidation.pipeline(pipe))
        assertEquals(TerrainDrawStats.R_INVALID_BINDING, TerrainMdiValidation.pipeline(null))
    }

    // ---------------------------------------------------------------------------------------------------------------- audit P3

    @Test
    fun gpuTimerAccumulatesFinishedPairsOnly() {
        val ns = Array(TerrainDrawStats.MODES) { LongArray(TerrainDrawStats.PASSES) }
        val samples = Array(TerrainDrawStats.MODES) { LongArray(TerrainDrawStats.PASSES) }
        val v = arrayOf(java.util.OptionalLong.of(100), java.util.OptionalLong.of(350), java.util.OptionalLong.of(400), java.util.OptionalLong.empty(),
            java.util.OptionalLong.of(1000), java.util.OptionalLong.of(1100), java.util.OptionalLong.of(5), java.util.OptionalLong.of(1))
        val dropped = TerrainGpuTimer.accumulate(v, intArrayOf(TerrainDrawStats.M_DIRECT, 0, TerrainDrawStats.M_DIRECT, 0), intArrayOf(0, 2, 0, 1), 4, 2.0, ns, samples)
        assertEquals(2, dropped, "unfinished and backwards pairs are dropped")
        assertEquals((250 + 100) * 2L, ns[TerrainDrawStats.M_DIRECT][0])
        assertEquals(2L, samples[TerrainDrawStats.M_DIRECT][0])
        assertEquals(0L, samples[TerrainDrawStats.M_SODIUM].sum())
        assertEquals(350.0 / 1000.0, TerrainDrawStats.gpuUs(700, 2))
        assertEquals(TerrainDrawStats.MODES, TerrainDrawStats.MODE_NAMES.size)
        assertEquals(4, TerrainGpuTimer.SLOTS)
    }

    @Test
    fun ringSizingCoversAlignedPagesAndCommands() {
        for (align in listOf(4, 16, 64, 256)) for (regions in listOf(1, 36, 511, 512, 513, 1500)) {
            val cmds = regions * 7
            val pages = TerrainMdiEncoding.pages(regions)
            assertEquals((regions + 511) / 512, pages)
            val stride = TerrainMdiEncoding.alignUp(TerrainMdiEncoding.PAGE_BYTES.toLong(), align.toLong())
            // worst-case start misalignment (align - 1) + pages + commands fits in passBytes
            for (cursor in listOf(0L, 1L, align - 1L, 1000L)) {
                val start = TerrainMdiEncoding.alignUp(cursor, align.toLong())
                val end = start + pages * stride + cmds.toLong() * TerrainMdiEncoding.CMD_BYTES
                assertTrue(end - cursor <= TerrainMdiEncoding.passBytes(regions, cmds, align), "align $align regions $regions cursor $cursor")
            }
        }
    }

    @Test
    fun tunableDefaultsArePinned() {
        assertEquals(256, Tunables.DEF_TERRAIN_MDI_RING_INITIAL_KB)
        assertEquals(2.0, Tunables.DEF_TERRAIN_MDI_RING_GROW_FACTOR)
        assertEquals(30, Tunables.DEF_TERRAIN_SHADOW_EVERY_FRAMES)
        assertEquals(20, Tunables.DEF_TERRAIN_LOG_LINES_PER_SECOND)
        assertEquals(16, Tunables.DEF_TERRAIN_GPU_TIMER_PAIRS)
        assertEquals(TerrainDrawStats.REASONS, TerrainDrawStats.REASON_NAMES.size)
        assertEquals(TerrainDrawStats.SPLITS, TerrainDrawStats.SPLIT_NAMES.size)
        assertEquals(5, TerrainDrawStats.SPLITS)
        assertEquals(TerrainMdiEncoding.SPLIT_RING_GAP, TerrainDrawStats.S_RING_GAP)
        assertEquals(3, TerrainDrawStats.PASSES)
        assertEquals(TerrainDrawStats.counterNames().size, TerrainDrawStats.counterValues().size)
        // A/B defaults: new paths on
        assertTrue(TerrainDrawStats.mdiEnabled && TerrainDrawStats.directEnabled && TerrainDrawStats.gpuTimingEnabled)
    }
}
