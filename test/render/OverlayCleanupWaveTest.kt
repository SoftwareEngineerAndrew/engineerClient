package com.engineerclient.render.overlay

import com.adm.utils.render.BoxBatch
import com.adm.utils.render.CustomRenderPipelines
import com.adm.utils.render.CustomRenderType
import com.adm.utils.render.NoDepthSubmits
import com.adm.utils.render.PrimitiveRenderer
import com.adm.utils.render.cylinderSegments
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import io.github.aeterna.Tunables
import net.minecraft.client.renderer.oit.OitPipelineSet
import net.minecraft.client.renderer.rendertype.RenderSetup
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.renderer.rendertype.RenderTypes
import java.nio.ByteBuffer
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

// Cleanup wave: content-keyed layers + volatile routing, cylinder equivalence, truly opaque QUADS_OPAQUE, pooled see-through
// submits, World Overlays tunables.
class OverlayCleanupWaveTest {

    // -- content-keyed layers (OverlayLayer.drawContent -> RetainedBatch.updateContent)

    @Test
    fun contentKeyedLayerRebuildsExactlyWhenTheGeometryChanges() {
        val rb = RetainedBatch()
        val scratch = BoxBatch()
        var x = 0.0
        var rgba = -1
        fun draw() = rb.updateContent(scratch) { it.filled(x, 0.0, 0.0, x + 1, 1.0, 1.0, rgba, depth = true); it.outline(x, 0.0, 0.0, x + 1, 1.0, 1.0, rgba, 2f, true) }
        assertEquals(RetainedBatch.RB_FIRST, draw())
        repeat(50) { assertEquals(RetainedBatch.NONE, draw(), "same geometry every frame: no rebuild") }
        x = 0.5
        assertEquals(RetainedBatch.RB_KEY, draw(), "moved: rebuild")
        assertEquals(RetainedBatch.NONE, draw())
        rgba = 0x80FFFFFF.toInt()
        assertEquals(RetainedBatch.RB_KEY, draw(), "recoloured: rebuild")
        assertEquals(scratch.contentHash(), rb.batch.contentHash(), "the retained batch is exactly what the fill drew")
        assertEquals(2, rb.batch.count)
        assertEquals(0L, rb.shadowMismatches, "content keys never need shadow verify")
    }

    @Test
    fun emptyContentIsStableAndReportsNoItems() {
        val rb = RetainedBatch()
        val scratch = BoxBatch()
        assertEquals(RetainedBatch.RB_FIRST, rb.updateContent(scratch) {})
        assertEquals(RetainedBatch.NONE, rb.updateContent(scratch) {})
        assertEquals(0, rb.batch.count)
    }

    @Test
    fun volatileStreakRoutesPerFrameContentAndReleasesItWhenItHoldsStill() {
        val limit = Tunables.DEF_OVERLAY_VOLATILE_STREAK
        var streak = 0
        // changed on `limit` consecutive draws -> volatile
        for (i in 1 until limit) { streak = RetainedBatch.nextStreak(streak, RetainedBatch.RB_KEY); assertFalse(RetainedBatch.isVolatile(limit, streak), "draw $i") }
        streak = RetainedBatch.nextStreak(streak, RetainedBatch.RB_KEY)
        assertTrue(RetainedBatch.isVolatile(limit, streak))
        streak = RetainedBatch.nextStreak(streak, RetainedBatch.RB_SHADOW)
        assertTrue(RetainedBatch.isVolatile(limit, streak), "a shadow rebuild is a content change too")
        // one unchanged draw -> back on the GPU path (uploaded once)
        streak = RetainedBatch.nextStreak(streak, RetainedBatch.NONE)
        assertEquals(0, streak)
        assertFalse(RetainedBatch.isVolatile(limit, streak))
        assertEquals(0, RetainedBatch.nextStreak(5, RetainedBatch.SHADOW_OK))
        // 0 = rule off
        assertFalse(RetainedBatch.isVolatile(0, 1000))
    }

    @Test
    fun worldOverlayTunablesKeepTheirShippedValues() {
        assertEquals(30, Tunables.DEF_OVERLAY_SHADOW_FRAMES)
        assertEquals(20, Tunables.DEF_OVERLAY_COLD_DRAWS)
        assertEquals(3, Tunables.DEF_OVERLAY_AUTO_OFF_FRAMES)
        assertEquals(20, Tunables.DEF_OVERLAY_LOG_PER_SECOND)
        assertEquals(3, Tunables.DEF_OVERLAY_VOLATILE_STREAK)
        assertTrue(Tunables.overlaysJson().contains("\"overlayVolatileStreak\": 3"))
        assertTrue(Tunables.describeOverlays().contains("volatile 3f"))
    }

    @Test
    fun everyNewOwnerHasItsOwnSwitchRow() {
        val names = OverlayOwner.entries.map { it.name }
        assertEquals(names.size, names.toSet().size)
        for (n in listOf("M4", "LIVID", "RELICS", "TERMINAL_HITBOXES", "WATER_BOARD", "DEV_ARROWS", "DEV_SIMON_SAYS", "GYRO_WAND", "SPRING_BOOTS",
            "MAP_INFO", "CRIT_HIGHLIGHTS", "POSITIONAL_MESSAGES", "TIC_TAC_TOE", "ITEM_HIGHLIGHT", "EE_HIGHLIGHT", "SS_PRACTICE", "ARROW_HITBOXES",
            "STORM_CRUSH", "TERM_STATUS")) assertTrue(n in names, n)
        val labels = OverlayOwner.entries.map { it.label }
        assertEquals(labels.size, labels.toSet().size, "switch labels unique (config keys)")
        // owners whose boxes follow entities every frame are flagged instanced
        for (o in listOf(OverlayOwner.LIVID, OverlayOwner.SPRING_BOOTS, OverlayOwner.CRIT_HIGHLIGHTS, OverlayOwner.ARROW_HITBOXES)) assertTrue(o.instanced, o.name)
    }

    // -- cylinder: BoxBatch.cylinder == drawCylinder (the pre-refactor loop), vertex for vertex on the old path

    private fun referenceCylinder(cx: Double, cy: Double, cz: Double, radius: Float, height: Float, segments: Int): List<DoubleArray> {
        // drawCylinder's loop before it was shared (copied verbatim)
        val out = ArrayList<DoubleArray>()
        val angleStep = 2.0 * Math.PI / segments
        val top = cy + height.toDouble()
        val bottom = cy + 0.0
        var x1 = cx + (radius * cos(0 * angleStep)).toFloat().toDouble()
        var z1 = cz + (radius * sin(0 * angleStep)).toFloat().toDouble()
        for (i in 0 until segments) {
            val angle2 = (i + 1) * angleStep
            val x2 = cx + (radius * cos(angle2)).toFloat().toDouble()
            val z2 = cz + (radius * sin(angle2)).toFloat().toDouble()
            out += doubleArrayOf(x1, top, z1, x2, top, z2)
            out += doubleArrayOf(x1, bottom, z1, x2, bottom, z2)
            out += doubleArrayOf(x1, bottom, z1, x1, top, z1)
            x1 = x2
            z1 = z2
        }
        return out
    }

    private fun linesMesh(draw: (PoseStack.Pose, BufferBuilder) -> Unit): ByteBuffer {
        val bb = ByteBufferBuilder(1 shl 18)
        try {
            val builder = BufferBuilder(bb, PrimitiveTopology.LINES, DefaultVertexFormat.POSITION_COLOR_NORMAL_LINE_WIDTH)
            val ps = PoseStack()
            ps.translate(-30.25, -70.5, -12.75)
            draw(ps.last(), builder)
            val mesh = builder.build()!!
            val src = mesh.vertexBuffer()
            val copy = ByteBuffer.allocate(src.remaining())
            copy.put(src.duplicate()).flip()
            mesh.close()
            return copy
        } finally {
            bb.close()
        }
    }

    @Test
    fun retainedCylinderDrawsExactlyWhatDrawCylinderDrew() {
        val cx = -27.5; val cy = 71.0; val cz = -10.5
        val shared = ArrayList<DoubleArray>()
        cylinderSegments(cx, cy, cz, 10f, 0.3f, 64) { ax, ay, az, bx, by, bz -> shared += doubleArrayOf(ax, ay, az, bx, by, bz) }
        val ref = referenceCylinder(cx, cy, cz, 10f, 0.3f, 64)
        assertEquals(ref.size, shared.size)
        for (i in ref.indices) assertTrue(ref[i].contentEquals(shared[i]), "segment $i")
        // through BoxBatch + its old-path renderer: same vertices as drawCylinder's renderSegment calls
        val rgba = 0x807F00FF.toInt()
        val batch = BoxBatch()
        batch.cylinder(cx, cy, cz, 10f, 0.3f, rgba, 64, 5f, depth = true)
        assertEquals(64 * 3, batch.count)
        val old = linesMesh { pose, buf -> for (s in ref) PrimitiveRenderer.renderSegment(pose, buf, s[0], s[1], s[2], s[3], s[4], s[5], rgba, rgba, 5f) }
        val new = linesMesh { pose, buf ->
            for (i in 0 until batch.count) BoxBatch.render(pose, buf, batch.kinds[i].toInt(), batch.bounds, batch.colors[i], batch.colors2[i], batch.widths[i], i, 0.0, 0.0, 0.0)
        }
        assertEquals(old.remaining(), new.remaining())
        // every attribute byte (Normal is 3 bytes + 1 uninitialised padding byte, skipped)
        val format = DefaultVertexFormat.POSITION_COLOR_NORMAL_LINE_WIDTH
        val stride = format.vertexSize
        val pad = format.getElement("Normal")!!.offset() + 3
        for (i in 0 until old.remaining()) if (i % stride != pad) assertEquals(old.get(i), new.get(i), "byte $i (vertex ${i / stride})")
        // one render type, the one drawCylinder resolved (translucent, depth-tested lines)
        assertEquals(1, Integer.bitCount(batch.variantMask()))
        assertSame(CustomRenderType.LINES_TRANSLUCENT_DEPTH, BoxBatch.renderType(batch.kinds[0].toInt()))
    }

    // -- QUADS_OPAQUE is truly opaque (only fully opaque colours are routed to it)

    private fun oitOf(type: RenderType): OitPipelineSet? {
        val stateField = RenderType::class.java.getDeclaredField("state").also { it.isAccessible = true }
        val setup = stateField.get(type) as RenderSetup
        val oit = RenderSetup::class.java.getDeclaredField("oitPipelineSet").also { it.isAccessible = true }
        return oit.get(setup) as OitPipelineSet?
    }

    @Test
    fun quadsOpaqueIsOpaqueLikeVanillaLines() {
        val t = CustomRenderType.QUADS_OPAQUE
        assertFalse(t.sortOnUpload(), "opaque quads are never sorted")
        assertNull(oitOf(t), "opaque quads never draw in OIT")
        assertFalse(t.hasBlending(), "no blending: solid phase")
        // same colour target as the opaque ESP lines (ColorTargetState.DEFAULT), not the debug-filled snippet's translucent one
        assertEquals(CustomRenderPipelines.LINES_ESP.colorTargetStates, CustomRenderPipelines.QUADS_OPAQUE.colorTargetStates)
        assertFalse(CustomRenderPipelines.QUADS_TRANSLUCENT.colorTargetStates == CustomRenderPipelines.QUADS_OPAQUE.colorTargetStates)
        assertEquals(CustomRenderPipelines.QUADS_TRANSLUCENT.depthStencilState, CustomRenderPipelines.QUADS_OPAQUE.depthStencilState, "same depth test + write as before")
        // vanilla's opaque lines: the same shape of render setup
        assertFalse(RenderTypes.LINES.sortOnUpload()); assertNull(oitOf(RenderTypes.LINES))
        // the only route into it is a fully opaque, depth-tested quad
        val b = BoxBatch()
        b.filled(0.0, 0.0, 0.0, 1.0, 1.0, 1.0, 0xFF102030.toInt(), depth = true)
        b.filled(0.0, 0.0, 0.0, 1.0, 1.0, 1.0, 0xFE102030.toInt(), depth = true)
        assertSame(CustomRenderType.QUADS_OPAQUE, BoxBatch.renderType(b.kinds[0].toInt()))
        assertSame(CustomRenderType.QUADS_TRANSLUCENT, BoxBatch.renderType(b.kinds[1].toInt()))
        val tinted = BoxBatch(); tinted.addAll(b, 0x80FFFFFF.toInt())
        assertSame(CustomRenderType.QUADS_TRANSLUCENT, BoxBatch.renderType(tinted.kinds[0].toInt()), "a translucent tint leaves the opaque type")
    }

    // -- pooled see-through submits

    @Test
    fun seeThroughSubmitsAreReusedOnlyOnceDrawnAndCopyThePose() {
        val wasPooled = NoDepthSubmits.pooled
        try {
            NoDepthSubmits.pooled = true
            val ps = PoseStack()
            ps.translate(1.0, 2.0, 3.0)
            NoDepthSubmits.beginFrame()
            val a = NoDepthSubmits.obtain(ps.last()) { _, _ -> }
            val b = NoDepthSubmits.obtain(ps.last()) { _, _ -> }
            assertNotSame(a, b)
            ps.translate(10.0, 0.0, 0.0)
            assertEquals(1f, a.pose.pose().m30(), "pose copied at submit time, later stack changes don't leak in")
            // drawn -> reusable next frame, zero allocation
            a.consumed = true; b.consumed = true
            val created = NoDepthSubmits.created
            NoDepthSubmits.beginFrame()
            val a2 = NoDepthSubmits.obtain(ps.last()) { _, _ -> }
            assertSame(a, a2)
            assertEquals(11f, a2.pose.pose().m30())
            assertEquals(created, NoDepthSubmits.created)
            // never built (frame collected, storage dropped without prepareFrame): recycled next frame, counted, NOT leaked.
            // Was: skipped forever, so the pool grew by one slot per dropped submit.
            val skips = NoDepthSubmits.unconsumedSkips
            NoDepthSubmits.beginFrame()
            assertEquals(skips + 1, NoDepthSubmits.unconsumedSkips, "a2 was obtained last frame and never built")
            val c = NoDepthSubmits.obtain(ps.last()) { _, _ -> }
            assertSame(a2, c, "undrawn entry recycled")
            val size = NoDepthSubmits.poolSize
            repeat(1000) {
                NoDepthSubmits.beginFrame()
                NoDepthSubmits.obtain(ps.last()) { _, _ -> }
                NoDepthSubmits.obtain(ps.last()) { _, _ -> } // never built: the old leak path
            }
            NoDepthSubmits.beginFrame()
            assertEquals(size, NoDepthSubmits.poolSize, "1000 frames of undrawn submits: pool bounded by the peak per-frame use")
            assertEquals(0L, NoDepthSubmits.tripPoolExceedsPeak)
            // A/B off: a fresh submit every call (old behaviour)
            NoDepthSubmits.pooled = false
            NoDepthSubmits.beginFrame()
            val before = NoDepthSubmits.created
            NoDepthSubmits.obtain(ps.last()) { _, _ -> }
            NoDepthSubmits.obtain(ps.last()) { _, _ -> }
            assertEquals(before + 2, NoDepthSubmits.created)
        } finally {
            NoDepthSubmits.pooled = wasPooled
        }
    }

    @Test
    fun quadsEspIsOpaqueAndDoesNotSortOrUseOit() {
        assertFalse(CustomRenderType.QUADS_ESP.sortOnUpload(), "opaque ESP quads never sort on upload")
        assertNull(oitOf(CustomRenderType.QUADS_ESP), "opaque ESP quads never draw in OIT")
        assertEquals(CustomRenderPipelines.LINES_ESP.colorTargetStates, CustomRenderPipelines.QUADS_ESP.colorTargetStates)
    }

    @Test
    fun fallbackWarningLogsOncePerOwnerAndReason() {
        val gate = com.engineerclient.render.overlay.FallbackLogGate(com.engineerclient.render.overlay.OverlayOwner.entries.size)
        val mimic = com.engineerclient.render.overlay.OverlayOwner.MIMIC.ordinal
        val door = com.engineerclient.render.overlay.OverlayOwner.DOOR_HIGHLIGHT.ordinal
        assertTrue(gate.tryAcquire(mimic, io.github.aeterna.gpu.OverlayGpuBatchManager.R_CLASSIC_SORT))
        assertFalse(gate.tryAcquire(mimic, io.github.aeterna.gpu.OverlayGpuBatchManager.R_CLASSIC_SORT))
        // a different cause for the same owner still logs once
        assertTrue(gate.tryAcquire(mimic, io.github.aeterna.gpu.OverlayGpuBatchManager.R_PIPELINE))
        // a different owner still logs once
        assertTrue(gate.tryAcquire(door, io.github.aeterna.gpu.OverlayGpuBatchManager.R_CLASSIC_SORT))
        gate.reset()
        assertTrue(gate.tryAcquire(mimic, io.github.aeterna.gpu.OverlayGpuBatchManager.R_CLASSIC_SORT))
    }
}
