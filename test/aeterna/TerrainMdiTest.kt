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
            val splits = LongArray(4)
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
        val one = TerrainMdiEncoding.plan(36, Array(36) { "arena" }, arrayOfNulls(36), IntArray(36) { 5 }, 65535, IntArray(37), IntArray(37), IntArray(37), arrayOfNulls<Any>(37) as Array<Any>, arrayOfNulls(37), LongArray(4))
        assertEquals(1, one)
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
        assertEquals(TerrainDrawStats.REASONS, TerrainDrawStats.REASON_NAMES.size)
        assertEquals(TerrainDrawStats.SPLITS, TerrainDrawStats.SPLIT_NAMES.size)
        assertEquals(3, TerrainDrawStats.PASSES)
    }
}
