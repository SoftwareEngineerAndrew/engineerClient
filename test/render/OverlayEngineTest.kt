package com.engineerclient.render.overlay

import com.adm.utils.render.BoxBatch
import com.adm.utils.render.CustomRenderPipelines
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.pipeline.RenderPipeline
import com.mojang.renderpearl.api.pipeline.ShaderType
import io.github.aeterna.gpu.OverlayGpuBatchManager
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.oit.OitPipelineSet
import net.minecraft.client.renderer.oit.OitStage
import net.minecraft.client.renderer.rendertype.RenderSetup
import net.minecraft.client.renderer.rendertype.RenderType
import org.joml.Vector3f
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

// Retained world overlays (project D): CPU tessellation == old path vertex for vertex, origin-relative precision, rebuild-on-key
// semantics, retained pipelines mirror their per-frame twins, every overlay hook target in the 26.3 bytecode.
class OverlayEngineTest {

    // -- old path reference: what BoxBatch.render wrote into the frame's BufferBuilder (camera-relative pose, as drawBoxes)

    private class Mesh(val bytes: ByteBuffer, val vertices: Int)

    private fun oldPath(batch: BoxBatch, variant: Int, cx: Double, cy: Double, cz: Double): Mesh? {
        val line = variant and OverlayGpuBatchManager.V_LINE != 0
        val format = if (line) DefaultVertexFormat.POSITION_COLOR_NORMAL_LINE_WIDTH else DefaultVertexFormat.POSITION_COLOR
        val bb = ByteBufferBuilder(1 shl 16)
        try {
            val builder = BufferBuilder(bb, if (line) PrimitiveTopology.LINES else PrimitiveTopology.QUADS, format)
            val ps = PoseStack()
            ps.pushPose()
            ps.translate(0.0 - cx, 0.0 - cy, 0.0 - cz)
            var any = false
            for (i in 0 until batch.count) {
                val k = batch.kinds[i].toInt()
                if (k and BoxBatch.VARIANT_MASK != variant || k and BoxBatch.KIND_TRACER != 0) continue
                BoxBatch.render(ps.last(), builder, k, batch.bounds, batch.colors[i], batch.colors2[i], batch.widths[i], i, 0.0, 0.0, 0.0)
                any = true
            }
            if (!any) return null
            val mesh = builder.build() ?: return null
            val src = mesh.vertexBuffer()
            val copy = ByteBuffer.allocate(src.remaining()).order(ByteOrder.nativeOrder())
            copy.put(src.duplicate()).flip()
            val n = mesh.drawState().vertexCount()
            mesh.close()
            return Mesh(copy, n)
        } finally {
            bb.close()
        }
    }

    private fun sampleBatch(): BoxBatch {
        val b = BoxBatch()
        b.filled(-120.0, 69.0, -150.0, -117.0, 73.0, -147.0, 0x80FF0000.toInt(), depth = false)          // quad esp translucent
        b.outline(-120.0, 69.0, -150.0, -117.0, 73.0, -147.0, 0xFFFF0000.toInt(), 3f, depth = false)      // line esp opaque
        b.filled(-100.25, 70.5, -140.75, -99.5, 71.125, -139.0, 0xFF00FF00.toInt(), depth = true)          // quad depth opaque
        b.outline(-100.25, 70.5, -140.75, -99.5, 71.125, -139.0, 0x8000FF00.toInt(), 2.5f, depth = true)   // line depth translucent
        b.outline(-90.0, 68.0, -130.0, -89.5, 68.4, -129.6, 0xFFFFFFFF.toInt(), 4f, depth = true)          // short edges: normals not clamped to 1
        b.segment(-95.5, 70.25, -135.5, -80.0, 75.0, -120.0, 0xFF00FFFF.toInt(), 0xFFFF00FF.toInt(), 2f, depth = true) // long diagonal: clamped normal
        b.segment(-95.5, 70.25, -135.5, -95.2, 70.3, -135.4, 0x40FFFFFF, 0x40FFFFFF, 3f, depth = false)  // short translucent esp segment
        b.filled(-101.0, 69.0, -141.0, -100.0, 70.0, -140.0, 0x80123456.toInt(), depth = true)            // quad depth translucent
        return b
    }

    private fun tessellatedVariant(res: OverlayTessellator.Result, v: Int): ByteBuffer {
        val stride = OverlayTessellator.strideOf(v)
        val out = ByteBuffer.allocate(res.counts[v] * stride).order(ByteOrder.nativeOrder())
        val buf = OverlayTessellator.buffer
        for (i in 0 until res.counts[v] * stride) out.put(i, buf.get(res.offsets[v] + i))
        return out
    }

    @Test
    fun retainedVerticesMatchTheOldPathVertexForVertex() {
        val batch = sampleBatch()
        val cx = -105.3; val cy = 71.62; val cz = -138.9
        val res = OverlayTessellator.tessellate(batch)
        for (v in 0 until OverlayGpuBatchManager.VARIANTS) {
            val old = oldPath(batch, v, cx, cy, cz)
            if (old == null) { assertEquals(0, res.counts[v], "variant $v: retained has vertices the old path didn't draw"); continue }
            assertEquals(old.vertices, res.counts[v], "variant $v vertex count")
            val ret = tessellatedVariant(res, v)
            val line = v and OverlayGpuBatchManager.V_LINE != 0
            val stride = OverlayTessellator.strideOf(v)
            val format = if (line) DefaultVertexFormat.POSITION_COLOR_NORMAL_LINE_WIDTH else DefaultVertexFormat.POSITION_COLOR
            val pos = format.getElement("Position")!!.offset()
            val col = format.getElement("Color")!!.offset()
            // ModelOffset the shader adds: origin - camera
            val ox = (res.originX - cx).toFloat(); val oy = (res.originY - cy).toFloat(); val oz = (res.originZ - cz).toFloat()
            for (j in 0 until old.vertices) {
                val o = j * stride
                for (a in 0 until 3) {
                    val oldP = old.bytes.getFloat(o + pos + a * 4)
                    val newP = ret.getFloat(o + pos + a * 4) + floatArrayOf(ox, oy, oz)[a]
                    assertTrue(abs(oldP - newP) < 2e-4f, "variant $v vertex $j axis $a: old $oldP retained $newP")
                }
                for (c in 0 until 4) assertEquals(old.bytes.get(o + col + c), ret.get(o + col + c), "variant $v vertex $j colour byte $c")
                if (line) {
                    val nrm = format.getElement("Normal")!!.offset()
                    val wid = format.getElement("LineWidth")!!.offset()
                    for (c in 0 until 3) assertEquals(old.bytes.get(o + nrm + c), ret.get(o + nrm + c), "variant $v vertex $j normal byte $c")
                    assertEquals(old.bytes.getFloat(o + wid), ret.getFloat(o + wid), "variant $v vertex $j width")
                }
            }
        }
    }

    @Test
    fun drawOrderOfVariantsIsFirstAppearance() {
        val res = OverlayTessellator.tessellate(sampleBatch())
        val order = (0 until res.orderLen).map { res.order[it].toInt() }
        assertEquals(listOf(0, 5, 6, 3, 7, 1, 2), order)
    }

    @Test
    fun seeThroughItemsKeepTheirItemOrderAsRuns() {
        // FILLED_OUTLINE through walls, two boxes: the old NoDepthSubmit drew fill, outline, fill, outline (new draw per type switch)
        val b = BoxBatch()
        val c = com.adm.utils.Color(255, 0, 0, 0.8f)
        b.styled(0.0, 64.0, 0.0, 1.0, 65.0, 1.0, c, com.adm.utils.render.BoxStyle.FILLED_OUTLINE, false)
        b.styled(3.0, 64.0, 0.0, 4.0, 65.0, 1.0, c, com.adm.utils.render.BoxStyle.FILLED_OUTLINE, false)
        b.filled(5.0, 64.0, 0.0, 6.0, 65.0, 1.0, 0x80FFFFFF.toInt(), depth = true) // depth item: not a run
        val res = OverlayTessellator.tessellate(b)
        val runs = (0 until res.runLen).map { Triple(res.runVariant[it], res.runStart[it], res.runCount[it]) }
        assertEquals(listOf(Triple(0, 0, 24), Triple(1, 0, 48), Triple(0, 24, 24), Triple(1, 48, 48)), runs)
        // consecutive same-variant items merge into one run
        val m = BoxBatch()
        m.outline(0.0, 0.0, 0.0, 1.0, 1.0, 1.0, -1, 3f, false)
        m.outline(2.0, 0.0, 0.0, 3.0, 1.0, 1.0, -1, 3f, false)
        val r2 = OverlayTessellator.tessellate(m)
        assertEquals(1, r2.runLen)
        assertEquals(96, r2.runCount[0])
    }

    @Test
    fun tracerVerticesCarryTargetAndCameraEndFlags() {
        val b = BoxBatch()
        b.tracer(-110.5, 71.0, -140.5, 0xFF00FF00.toInt(), 3f, depth = false)
        val res = OverlayTessellator.tessellate(b)
        assertTrue(res.hasTracer)
        val v = 1 or 4 // line, esp, opaque
        assertEquals(4, res.counts[v])
        val f = DefaultVertexFormat.POSITION_COLOR_NORMAL_LINE_WIDTH
        val buf = tessellatedVariant(res, v)
        for (j in 0 until 4) {
            val o = j * OverlayTessellator.LINE_STRIDE
            assertEquals(-110.5f, buf.getFloat(o) + res.originX, "x"); assertEquals(71.0f, buf.getFloat(o + 4) + res.originY, "y"); assertEquals(-140.5f, buf.getFloat(o + 8) + res.originZ, "z")
            assertEquals(if (j < 2) 127.toByte() else (-127).toByte(), buf.get(o + f.getElement("Normal")!!.offset()), "start flag on the first two vertices")
            assertEquals(-3f, buf.getFloat(o + f.getElement("LineWidth")!!.offset()), "tracer width negated")
        }
    }

    @Test
    fun originRelativeCoordinatesStayPreciseFarFromWorldOrigin() {
        val b = BoxBatch()
        val x0 = 29_999_000.3; val z0 = -29_999_000.7
        b.outline(x0, 64.0, z0, x0 + 1.25, 65.5, z0 + 0.75, -1, 3f, true)
        b.filled(x0, 64.0, z0, x0 + 1.25, 65.5, z0 + 0.75, -1, true)
        val res = OverlayTessellator.tessellate(b)
        val q = tessellatedVariant(res, 4 or 2)
        // first quad vertex = (minX, minY, minZ)
        val rx = res.originX + q.getFloat(0).toDouble()
        val rz = res.originZ + q.getFloat(8).toDouble()
        assertTrue(abs(rx - x0) < 1e-5, "retained x error ${abs(rx - x0)}")
        assertTrue(abs(rz - z0) < 1e-5, "retained z error ${abs(rz - z0)}")
        // the old path's float world coordinate is off by most of a block out there (the debt this removes)
        assertTrue(abs(x0.toFloat().toDouble() - x0) > 0.1, "float world coordinates should be imprecise at 3e7")
        // and stays relative: local magnitudes bounded by the layer size, not the world position
        for (j in 0 until res.counts[6]) assertTrue(abs(q.getFloat(j * 16)) < 2f && abs(q.getFloat(j * 16 + 8)) < 2f)
    }

    @Test
    fun boxBatchVariantBitsAreTheManagersVariantBits() {
        assertEquals(OverlayGpuBatchManager.V_LINE, BoxBatch.KIND_OUTLINE)
        assertEquals(OverlayGpuBatchManager.V_DEPTH, BoxBatch.KIND_DEPTH)
        assertEquals(OverlayGpuBatchManager.V_OPAQUE, BoxBatch.KIND_OPAQUE)
        assertEquals(OverlayGpuBatchManager.VARIANTS - 1, BoxBatch.VARIANT_MASK)
        assertEquals(OverlayTessellator.LINE_STRIDE, DefaultVertexFormat.POSITION_COLOR_NORMAL_LINE_WIDTH.vertexSize)
        assertEquals(24, OverlayTessellator.LINE_STRIDE)
        assertEquals(16, OverlayTessellator.QUAD_STRIDE)
        assertEquals(32, OverlayGpuBatchManager.INSTANCE_FORMAT.vertexSize)
        assertEquals(OverlayGpuBatchManager.INSTANCE_STRIDE, OverlayGpuBatchManager.INSTANCE_FORMAT.vertexSize)
        assertEquals(1, OverlayGpuBatchManager.INSTANCE_FORMAT.stepRate)
    }

    @Test
    fun levelPoseNormalsAreTrustedSoTheOldPathClampsInsteadOfNormalizing() {
        // the tessellator and overlay shaders replicate this: (b - a) clamped per component, never normalized
        val ps = PoseStack()
        ps.translate(-100.0, -70.0, -100.0)
        val n = ps.last().transformNormal(2.5f, 0.5f, 0f, Vector3f())
        assertEquals(Vector3f(2.5f, 0.5f, 0f), n)
    }

    @Test
    fun unitCubesMatchTheBoxesTheyInstance() {
        val cubes = OverlayTessellator.unitCubes()
        val b = BoxBatch()
        b.outline(0.0, 0.0, 0.0, 1.0, 1.0, 1.0, -1, 1f, true)
        b.filled(0.0, 0.0, 0.0, 1.0, 1.0, 1.0, -1, true)
        val res = OverlayTessellator.tessellate(b)
        assertEquals(0, res.originX); assertEquals(0, res.originY); assertEquals(0, res.originZ)
        val lines = tessellatedVariant(res, 7)
        val quads = tessellatedVariant(res, 6)
        assertEquals(cubes.lineVertices * OverlayTessellator.LINE_STRIDE, lines.capacity())
        assertEquals(cubes.quadVertices * OverlayTessellator.QUAD_STRIDE, quads.capacity())
        for (i in 0 until lines.capacity()) assertEquals(lines.get(i), cubes.lines.get(i), "line cube byte $i")
        for (i in 0 until quads.capacity()) assertEquals(quads.get(i), cubes.quads.get(i), "quad cube byte $i")
    }

    // -- rebuild semantics

    @Test
    fun keyChangeRebuildsAndSameKeyReusesWithoutRunningTheOwner() {
        val rb = RetainedBatch()
        var runs = 0
        fun draw(key: Long, shadow: BoxBatch? = null, x: Double = 0.0) = rb.update(key, shadow) { runs++; it.filled(x, 0.0, 0.0, x + 1, 1.0, 1.0, -1) }
        assertEquals(RetainedBatch.RB_FIRST, draw(1L)); assertEquals(1, runs)
        repeat(100) { assertEquals(RetainedBatch.NONE, draw(1L)) }
        assertEquals(1, runs, "same key: owner code never ran again")
        assertEquals(RetainedBatch.RB_KEY, draw(2L)); assertEquals(2, runs)
        assertEquals(RetainedBatch.NONE, draw(2L))
        rb.invalidate()
        assertEquals(RetainedBatch.RB_KEY, draw(2L)); assertEquals(3, runs)
        assertEquals(3L, rb.builds)
    }

    @Test
    fun shadowVerifyCatchesAnInputTheKeyMisses() {
        val rb = RetainedBatch()
        val scratch = BoxBatch()
        var hidden = 0.0 // an input the key does not include
        fun draw(shadow: Boolean) = rb.update(7L, if (shadow) scratch else null) { it.filled(hidden, 0.0, 0.0, hidden + 1, 1.0, 1.0, -1) }
        draw(false)
        assertEquals(RetainedBatch.SHADOW_OK, draw(true))
        hidden = 5.0
        assertEquals(RetainedBatch.NONE, draw(false), "key unchanged: stale until verified")
        assertEquals(RetainedBatch.RB_SHADOW, draw(true))
        assertEquals(1L, rb.shadowMismatches)
        assertEquals(5.0, rb.batch.bounds[0], "shadow mismatch replaces the stale content")
        assertEquals(RetainedBatch.SHADOW_OK, draw(true))
    }

    // every owner key: each input changes it, same inputs give the same key; with a RetainedBatch that is rebuild / no rebuild
    private fun assertEveryInputMatters(name: String, base: List<Any>, alt: List<Any>, key: (List<Any>) -> Long) {
        val rb = RetainedBatch()
        val k0 = key(base)
        assertEquals(k0, key(base.toList()), "$name: same inputs, same key")
        rb.update(k0, null) {}
        assertEquals(RetainedBatch.NONE, rb.update(key(base), null) {}, "$name: no change -> no rebuild")
        for (i in base.indices) {
            val changed = base.toMutableList().also { it[i] = alt[i] }
            val k = key(changed)
            assertNotEquals(k0, k, "$name: input #$i does not change the key")
            assertEquals(RetainedBatch.RB_KEY, rb.update(k, null) {}, "$name: input #$i change -> rebuild")
            rb.update(k0, null) {}
        }
    }

    @Test
    fun everyOwnerKeyDependsOnEachOfItsInputs() {
        assertEveryInputMatters("doors", listOf(1, false, false, true, 2, 0x7F0000, 0x007F00, 5), listOf(2, true, true, false, 0, 0x7F0001, 0x007F01, 6)) { a ->
            OverlayKeys.doors(a[0] as Int, a[1] as Boolean, a[2] as Boolean, a[3] as Boolean, a[4] as Int, a[5] as Int, a[6] as Int, a[7] as Int)
        }
        assertEveryInputMatters("exits", listOf(123L, 4, false, -1), listOf(124L, 5, true, 0)) { a -> OverlayKeys.exits(a[0] as Long, a[1] as Int, a[2] as Boolean, a[3] as Int) }
        assertEveryInputMatters("blockOverlay", listOf(1, 99L, 2, 3, 4, 2.5, false), listOf(2, 100L, 1, 5, 6, 2.6, true)) { a ->
            OverlayKeys.blockOverlay(a[0] as Int, a[1] as Long, a[2] as Int, a[3] as Int, a[4] as Int, a[5] as Double, a[6] as Boolean)
        }
        assertEveryInputMatters("etherwarp", listOf(5L, true, false, 9L, -1, 2, 50, 100, 3f, false), listOf(6L, false, true, 10L, 0, 1, 55, 95, 3.5f, true)) { a ->
            OverlayKeys.etherwarp(a[0] as Long, a[1] as Boolean, a[2] as Boolean, a[3] as Long, a[4] as Int, a[5] as Int, a[6] as Int, a[7] as Int, a[8] as Float, a[9] as Boolean)
        }
        val ids = listOf(
            OverlayKeys.L_SECRETS, OverlayKeys.L_MIMIC, OverlayKeys.L_ROOM_WAYPOINTS, OverlayKeys.L_WAYPOINT_CURSOR, OverlayKeys.L_TEAM_TP_MAZE,
            OverlayKeys.L_BR_SHAPES, OverlayKeys.L_BR_MARKERS, OverlayKeys.L_DRAGONS, OverlayKeys.L_MAGE_BEAM, OverlayKeys.L_BEAMS,
            OverlayKeys.L_TP_MAZE_SOLVER, OverlayKeys.L_ICE_PATH, OverlayKeys.L_ICE_FILL, OverlayKeys.L_WEIRDOS, OverlayKeys.L_BOULDER,
            OverlayKeys.L_QUIZ, OverlayKeys.L_BLAZE, OverlayKeys.L_BLAZE_SPOT, OverlayKeys.L_SECRET_WAYPOINTS, OverlayKeys.L_BOSS_WAYPOINTS,
            OverlayKeys.L_CHAT_WAYPOINTS,
        )
        assertEquals(ids.size, ids.toSet().size, "layer ids unique")
        for (id in ids) assertEveryInputMatters("versioned#$id", listOf(1L, 2L, 3L, 4L, 5L), listOf(2L, 3L, 4L, 5L, 6L)) { a ->
            OverlayKeys.versioned(id, a[0] as Long, a[1] as Long, a[2] as Long, a[3] as Long, a[4] as Long)
        }
        // different layers never share a key for the same content version
        assertEquals(ids.size, ids.map { OverlayKeys.versioned(it, 1L) }.toSet().size)
        assertNotEquals(OverlayKeys.pack(1, 2), OverlayKeys.pack(2, 1))
        assertEquals(15L, OverlayKeys.bits(true, true, true, true))
    }

    @Test
    fun contentHashSeesEveryField() {
        val a = sampleBatch()
        val h = a.contentHash()
        assertEquals(h, sampleBatch().contentHash())
        val mutations = listOf<(BoxBatch) -> Unit>(
            { it.bounds[3] += 1e-9 }, { it.colors[2] = it.colors[2] xor 1 }, { it.colors2[5] = it.colors2[5] xor 1 },
            { it.widths[3] = 2.6f }, { it.kinds[0] = (it.kinds[0].toInt() xor BoxBatch.KIND_DEPTH).toByte() },
        )
        for ((i, m) in mutations.withIndex()) { val b = sampleBatch(); m(b); assertNotEquals(h, b.contentHash(), "mutation $i") }
    }

    @Test
    fun oldPathTintMatchesShaderModulator() {
        assertEquals(0x80FF0000.toInt(), BoxBatch.tintArgb(0xFFFF0000.toInt(), 0x80FFFFFF.toInt()))
        assertEquals(0x12345678, BoxBatch.tintArgb(0x12345678, -1))
        val b = BoxBatch(); b.outline(0.0, 0.0, 0.0, 1.0, 1.0, 1.0, -1, 3f, true)
        val t = BoxBatch(); t.addAll(b, 0x80FFFFFF.toInt())
        assertEquals(0, t.kinds[0].toInt() and BoxBatch.KIND_OPAQUE, "translucent tint drops the opaque render type on the old path")
    }

    // -- pipelines: retained twins = per-frame state + overlay vertex shader

    private fun oitOf(type: RenderType): OitPipelineSet? {
        val stateField = RenderType::class.java.getDeclaredField("state").also { it.isAccessible = true }
        val setup = stateField.get(type) as RenderSetup
        val oit = RenderSetup::class.java.getDeclaredField("oitPipelineSet").also { it.isAccessible = true }
        return oit.get(setup) as OitPipelineSet?
    }

    private fun assertSameState(what: String, expect: RenderPipeline, actual: RenderPipeline, vertexShader: String?) {
        assertEquals(expect.depthStencilState, actual.depthStencilState, "$what depth")
        assertEquals(expect.colorTargetStates, actual.colorTargetStates, "$what colour targets")
        assertEquals(expect.isCull, actual.isCull, "$what cull")
        assertEquals(expect.polygonMode, actual.polygonMode, "$what polygon mode")
        assertEquals(expect.primitiveTopology, actual.primitiveTopology, "$what topology")
        assertEquals(expect.getVertexFormatBinding(0), actual.getVertexFormatBinding(0), "$what vertex format")
        assertEquals(expect.bindGroupLayouts.toSet(), actual.bindGroupLayouts.toSet(), "$what bind groups")
        assertEquals(expect.shaderDefines, actual.shaderDefines, "$what defines")
        assertEquals(expect.shaders[ShaderType.FRAGMENT], actual.shaders[ShaderType.FRAGMENT], "$what fragment shader")
        if (vertexShader != null) assertEquals(vertexShader, actual.shaders[ShaderType.VERTEX].toString(), "$what vertex shader")
    }

    @Test
    fun retainedPipelinesMirrorTheirPerFramePipelines() {
        val perFrame = listOf(
            CustomRenderPipelines.QUADS_TRANSLUCENT_ESP, CustomRenderPipelines.LINES_TRANSLUCENT_ESP, CustomRenderPipelines.QUADS_TRANSLUCENT,
            CustomRenderPipelines.LINES_TRANSLUCENT_DEPTH, CustomRenderPipelines.QUADS_ESP, CustomRenderPipelines.LINES_ESP,
            CustomRenderPipelines.QUADS_OPAQUE, RenderPipelines.LINES,
        )
        for (v in OverlayPipelines.variants) {
            val line = v.index and OverlayGpuBatchManager.V_LINE != 0
            assertSame(perFrame[v.index], v.source.pipeline(), "variant ${v.name}: old render type")
            assertSame(BoxBatch.renderType(v.index), v.source)
            assertSameState("retained ${v.name}", perFrame[v.index], v.retained, if (line) "engineerclient:core/overlay_lines" else "engineerclient:core/overlay_position_color")
            assertSameState("instanced ${v.name}", perFrame[v.index], v.instanced, if (line) "engineerclient:core/overlay_box_lines" else "engineerclient:core/overlay_box_quads")
            assertNull(v.retained.getVertexFormatBinding(1))
            assertEquals(OverlayGpuBatchManager.INSTANCE_FORMAT, v.instanced.getVertexFormatBinding(1))
            assertEquals(v.index and OverlayGpuBatchManager.V_DEPTH == 0, v.seeThrough)
            val sourceOit = oitOf(v.source)
            if (!v.seeThrough) {
                assertEquals(sourceOit != null, v.retainedOit != null, "${v.name}: OIT set iff the old render type has one")
                assertEquals(sourceOit != null, v.instancedOit != null)
                if (sourceOit != null) for (stage in OitStage.entries) {
                    assertSameState("oit ${v.name} $stage", sourceOit.getPipeline(stage), v.retainedOit!!.getPipeline(stage), if (line) "engineerclient:core/overlay_lines" else "engineerclient:core/overlay_position_color")
                    assertSameState("oit box ${v.name} $stage", sourceOit.getPipeline(stage), v.instancedOit!!.getPipeline(stage), if (line) "engineerclient:core/overlay_box_lines" else "engineerclient:core/overlay_box_quads")
                    assertEquals(OverlayGpuBatchManager.INSTANCE_FORMAT, v.instancedOit.getPipeline(stage).getVertexFormatBinding(1))
                }
            } else {
                assertNull(v.retainedOit, "see-through variants never draw in OIT")
            }
        }
        // per-frame pipelines still built from the shared builders (refactor kept their state)
        assertSameState("lines_translucent_depth", CustomRenderPipelines.linesTranslucentDepthBuilder().withLocation("t/a").build(), CustomRenderPipelines.LINES_TRANSLUCENT_DEPTH, null)
        assertSameState("quads_translucent", CustomRenderPipelines.quadsTranslucentBuilder().withLocation("t/b").build(), CustomRenderPipelines.QUADS_TRANSLUCENT, null)
    }

    @Test
    fun overlayPipelinesAreOptionalNeverBlockingResourceLoad() {
        val optional = RenderPipelines.optionalPipelines().toSet()
        val required = RenderPipelines.requiredPipelines().toSet()
        for (v in OverlayPipelines.variants) {
            assertTrue(v.retained in optional && v.instanced in optional, "${v.name} optional")
            assertTrue(v.retained !in required && v.instanced !in required)
            for (set in listOfNotNull(v.retainedOit, v.instancedOit)) for (stage in OitStage.entries) assertTrue(set.getPipeline(stage) in optional)
        }
        val locations = OverlayPipelines.variants.flatMap { v -> listOf(v.retained, v.instanced) + listOfNotNull(v.retainedOit, v.instancedOit).flatMap { s -> OitStage.entries.map { s.getPipeline(it) } } }.map { it.location }
        assertEquals(locations.size, locations.toSet().size, "unique pipeline locations")
    }

    // -- 26.3 bytecode: every hook target the overlay engine relies on

    private fun node(name: String): ClassNode {
        val bytes = javaClass.classLoader.getResourceAsStream("$name.class").use { assertNotNull(it, "$name not on the test classpath").readBytes() }
        return ClassNode().also { ClassReader(bytes).accept(it, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES) }
    }

    private fun method(c: ClassNode, name: String, desc: String): MethodNode =
        c.methods.firstOrNull { it.name == name && it.desc == desc } ?: throw AssertionError("${c.name}.$name$desc missing in 26.3 bytecode")

    private fun calls(m: MethodNode, owner: String, name: String) = m.instructions.count { it is MethodInsnNode && it.owner == owner && it.name == name }

    @Test
    fun everyOverlayHookTargetExistsIn26_3Bytecode() {
        val pass = "Lcom/mojang/renderpearl/api/commands/RenderPass;"
        val frame = node("net/minecraft/client/renderer/feature/FeatureRenderDispatcher\$PreparedFrame")
        method(frame, "executeSolid", "($pass)V")
        method(frame, "executeTranslucent", "($pass)V")
        method(frame, "executeOit", "(Lnet/minecraft/client/renderer/oit/OitStage;$pass)V")
        method(frame, "executeSeeThrough", "($pass)V")
        method(frame, "hasAnySeeThrough", "()Z")
        method(frame, "isEmpty", "()Z")
        assertTrue(frame.fields.any { it.name == "submitNodeStorage" && it.desc == "Lnet/minecraft/client/renderer/SubmitNodeStorage;" })
        // see-through pass only runs when hasAnySeeThrough() says so: the overlay hook must answer for retained see-through layers
        val lr = node("net/minecraft/client/renderer/LevelRenderer")
        val frameOwner = "net/minecraft/client/renderer/feature/FeatureRenderDispatcher\$PreparedFrame"
        assertTrue(lr.methods.any { calls(it, frameOwner, "hasAnySeeThrough") == 1 && calls(it, "net/minecraft/client/renderer/LevelRenderer", "executeSeeThrough") == 1 },
            "LevelRenderer no longer gates executeSeeThrough on hasAnySeeThrough in one method")
        assertEquals(1, calls(method(lr, "executeSeeThrough", "(L$frameOwner;Lcom/mojang/blaze3d/pipeline/RenderTarget;)V"), frameOwner, "executeSeeThrough"))
        val rs = node("com/mojang/blaze3d/systems/RenderSystem")
        method(rs, "setCurrentPipelineCache", "(Lcom/mojang/blaze3d/pipeline/PipelineCache;)Lcom/mojang/blaze3d/pipeline/PipelineCache;")
        method(rs, "getCompiledPipelineNullable", "(Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;)Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline;")
        val frd = node("net/minecraft/client/renderer/feature/FeatureRenderDispatcher")
        method(frd, "prepareFrameWithContext", "(Lnet/minecraft/client/renderer/feature/FeatureFrameContext;Lnet/minecraft/client/renderer/SubmitNodeStorage;)L$frameOwner;")
        // DynamicTransforms record written as the overlay shaders read it: ModelViewMat, TextureMat, ColorModulator, ModelOffset
        val t = node("net/minecraft/client/renderer/DynamicGpuData\$Transform")
        method(t, "<init>", "(Lorg/joml/Matrix4fc;Lorg/joml/Vector4fc;Lorg/joml/Vector3fc;Lorg/joml/Matrix4fc;)V")
        val write = method(t, "write", "(Ljava/nio/ByteBuffer;)V")
        val puts = write.instructions.filterIsInstance<MethodInsnNode>().filter { it.name.startsWith("put") }.map { it.name }
        assertEquals(listOf("putMat4f", "putMat4f", "putVec4", "putVec3"), puts)
        val block = javaClass.classLoader.getResource("assets/minecraft/shaders/include/dynamictransforms.glsl")!!.readText()
        val members = Regex("""(mat4|vec4|vec3)\s+(\w+);""").findAll(block).map { it.groupValues[2] }.toList()
        assertEquals(listOf("ModelViewMat", "TextureMat", "ColorModulator", "ModelOffset"), members)
        // render type modifiers the retained path re-applies
        val rt = node("net/minecraft/client/renderer/rendertype/RenderType")
        assertEquals(1, calls(method(rt, "writeDynamicTransforms", "(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"),
            "net/minecraft/client/renderer/rendertype/LayeringTransform", "getModifier"))
        val setup = node("net/minecraft/client/renderer/rendertype/RenderSetup")
        assertTrue(setup.fields.any { it.name == "layeringTransform" } && setup.fields.any { it.name == "oitPipelineSet" })
    }

    @Test
    fun seeThroughTextBelongsInTheSeeThroughPass() {
        // HologramGpuBatchManager routes depth-less text to GpuPassPhase.SEE_THROUGH: its rule is "no depth state"
        assertNull(RenderPipelines.TEXT_SEE_THROUGH.depthStencilState)
        assertNull(RenderPipelines.TEXT_GRAYSCALE_SEE_THROUGH.depthStencilState)
        assertNotNull(RenderPipelines.TEXT.depthStencilState)
        assertNotNull(RenderPipelines.TEXT_POLYGON_OFFSET.depthStencilState)
        // why the old TRANSLUCENT routing lost it with improved transparency: executeTranslucent only runs in classic transparency
        val lr = node("net/minecraft/client/renderer/LevelRenderer")
        val frameOwner = "net/minecraft/client/renderer/feature/FeatureRenderDispatcher\$PreparedFrame"
        val callers = lr.methods.filter { calls(it, frameOwner, "executeTranslucent") > 0 }.map { it.name }
        assertEquals(listOf("executeClassicTransparency"), callers)
        assertTrue(lr.methods.any { it.name == "executeOit" && calls(it, frameOwner, "executeOit") == 1 })
    }
}
