package com.engineerclient.render.overlay

import com.adm.utils.render.BoxBatch
import com.adm.utils.render.CustomRenderPipelines
import com.mojang.renderpearl.api.pipeline.RenderPipeline
import io.github.aeterna.gpu.OverlayGpuBatchManager
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.oit.OitPipelineSet
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.resources.Identifier

/**
 * Retained-overlay twins of the 8 per-frame overlay pipelines (BoxBatch.renderType(variant)): identical state (shared builders in
 * CustomRenderPipelines), vertex shader swapped for the origin-relative one, plus instanced-box versions (binding 1 = per-box
 * record). Registered optional: a shader that fails to compile only sends that variant back to the CPU path (logged), never
 * blocks resource loading. Must be built at client init, before the first resource reload, so they are precompiled.
 */
object OverlayPipelines {
    private val LINES_VSH = Identifier.fromNamespaceAndPath("engineerclient", "core/overlay_lines")
    private val QUADS_VSH = Identifier.fromNamespaceAndPath("engineerclient", "core/overlay_position_color")
    private val BOX_LINES_VSH = Identifier.fromNamespaceAndPath("engineerclient", "core/overlay_box_lines")
    private val BOX_QUADS_VSH = Identifier.fromNamespaceAndPath("engineerclient", "core/overlay_box_quads")

    class Variant(
        val index: Int,
        val name: String,
        val source: RenderType,
        val retained: RenderPipeline,
        val retainedOit: OitPipelineSet?,
        val instanced: RenderPipeline,
        val instancedOit: OitPipelineSet?,
        val seeThrough: Boolean,
    )

    // v = V_LINE | V_DEPTH | V_OPAQUE (BoxBatch kind and 7)
    internal fun stateBuilder(v: Int): RenderPipeline.Builder = when (v) {
        0 -> CustomRenderPipelines.quadsTranslucentEspBuilder()
        1 -> CustomRenderPipelines.linesTranslucentEspBuilder()
        2 -> CustomRenderPipelines.quadsTranslucentBuilder()
        3 -> CustomRenderPipelines.linesTranslucentDepthBuilder()
        4 -> CustomRenderPipelines.quadsEspBuilder()
        5 -> CustomRenderPipelines.linesEspBuilder()
        6 -> CustomRenderPipelines.quadsOpaqueBuilder()
        7 -> CustomRenderPipelines.linesVanillaBuilder()
        else -> error("variant $v")
    }

    // OIT base of the source type's OitPipelineSet (vanilla OIT_DEBUG_FILLED_BOX / OIT_LINES_TRANSLUCENT); ESP types draw in the
    // see-through pass, which never uses OIT, and the opaque depth-tested types (6, 7) are solid. Pinned against the source types'
    // sets by OverlayEngineTest.
    private fun oitBuilder(v: Int): RenderPipeline.Builder? = when (v) {
        2 -> RenderPipeline.builder(RenderPipelines.OIT_DEBUG_FILLED_SNIPPET)
        3 -> RenderPipeline.builder(RenderPipelines.OIT_LINES_SNIPPET)
        else -> null
    }

    private fun id(path: String) = Identifier.fromNamespaceAndPath("engineerclient", "pipeline/$path")

    private fun optional(p: RenderPipeline): RenderPipeline = RenderPipelines.registerOptional(p)

    private fun optional(set: OitPipelineSet): OitPipelineSet {
        RenderPipelines.registerOptional(set.depthBoundsPipeline())
        RenderPipelines.registerOptional(set.transmittancePipeline())
        RenderPipelines.registerOptional(set.accumulatePipeline())
        return set
    }

    val variants: List<Variant> = (0 until OverlayGpuBatchManager.VARIANTS).map { v ->
        val line = v and OverlayGpuBatchManager.V_LINE != 0
        val name = OverlayGpuBatchManager.variantName(v).replace('+', '_')
        val vsh = if (line) LINES_VSH else QUADS_VSH
        val boxVsh = if (line) BOX_LINES_VSH else BOX_QUADS_VSH
        val retained = optional(stateBuilder(v).withLocation(id("overlay_$name")).withVertexShader(vsh).build())
        val instanced = optional(
            stateBuilder(v).withLocation(id("overlay_box_$name")).withVertexShader(boxVsh)
                .withVertexBinding(1, OverlayGpuBatchManager.INSTANCE_FORMAT).build()
        )
        val retainedOit = oitBuilder(v)?.let { optional(OitPipelineSet.builder("ec_overlay_$name", it.withVertexShader(vsh)).build()) }
        val instancedOit = oitBuilder(v)?.let {
            optional(OitPipelineSet.builder("ec_overlay_box_$name", it.withVertexShader(boxVsh).withVertexBinding(1, OverlayGpuBatchManager.INSTANCE_FORMAT)).build())
        }
        Variant(v, name, BoxBatch.renderType(v), retained, retainedOit, instanced, instancedOit, seeThrough = v and OverlayGpuBatchManager.V_DEPTH == 0)
    }

    private var installed = false

    fun install() {
        if (installed) return
        installed = true
        for (v in variants) OverlayGpuBatchManager.registerVariant(v.index, v.source, v.retained, v.retainedOit, v.instanced, v.instancedOit, v.seeThrough)
        val cubes = OverlayTessellator.unitCubes()
        OverlayGpuBatchManager.setUnitCubes(cubes.lines, cubes.lineVertices, cubes.quads, cubes.quadVertices)
    }
}
