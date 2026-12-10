package com.adm.utils.render

import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.renderpearl.api.pipeline.*
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.oit.OitPipelineSet
import net.minecraft.resources.Identifier
import java.util.*

object CustomRenderPipelines {
    private val NO_DEPTH = Optional.empty<DepthStencilState>()
    private val DEPTH_WRITE = DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true)
    private val TRANSLUCENT = ColorTargetState(BlendFunction.TRANSLUCENT)

    // Pipeline state builders (no location): shared by the per-frame pipelines below and their retained-overlay twins
    // (com.engineerclient.render.overlay.OverlayPipelines: same state + the overlay vertex shader), so the two cannot drift.
    internal fun linesTranslucentDepthBuilder(): RenderPipeline.Builder = RenderPipeline.builder(RenderPipelines.LINES_SNIPPET)
        .withDepthStencilState(DEPTH_WRITE)
        .withColorTargetState(TRANSLUCENT)

    internal fun linesEspBuilder(): RenderPipeline.Builder = RenderPipeline.builder(RenderPipelines.LINES_SNIPPET)
        .withDepthStencilState(NO_DEPTH)
        .withColorTargetState(ColorTargetState.DEFAULT)

    internal fun linesTranslucentEspBuilder(): RenderPipeline.Builder = RenderPipeline.builder(RenderPipelines.LINES_SNIPPET)
        .withDepthStencilState(NO_DEPTH)
        .withColorTargetState(TRANSLUCENT)

    // = vanilla RenderPipelines.LINES (RenderTypes.LINES: depth-tested opaque lines). Vanilla's builder can't be shared: pinned by OverlayEngineTest.
    internal fun linesVanillaBuilder(): RenderPipeline.Builder = RenderPipeline.builder(RenderPipelines.LINES_SNIPPET)
        .withColorTargetState(ColorTargetState.DEFAULT)

    // Depth-tested boxes whose colour is fully opaque (the only ones BoxBatch / resolveQuadRenderType route here): no blending. The
    // vanilla DEBUG_FILLED_SNIPPET it starts from is translucent; overriding the colour target makes it a solid-phase type
    // (GpuPassPhase.SOLID), like vanilla's opaque LINES. Same pixels as before (alpha 255 over translucent blending = replace).
    internal fun quadsOpaqueBuilder(): RenderPipeline.Builder = RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
        .withDepthStencilState(DEPTH_WRITE)
        .withColorTargetState(ColorTargetState.DEFAULT)
        .withCull(false)

    // ESP quads are only used for fully opaque colours (resolveQuadRenderType): no blending needed, matching QUADS_OPAQUE.
    internal fun quadsEspBuilder(): RenderPipeline.Builder = RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
        .withDepthStencilState(NO_DEPTH)
        .withColorTargetState(ColorTargetState.DEFAULT)
        .withCull(false)

    internal fun quadsTranslucentBuilder(): RenderPipeline.Builder = RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
        .withDepthStencilState(DEPTH_WRITE)
        .withColorTargetState(TRANSLUCENT)
        .withCull(false)
        .withVertexBinding(0, DefaultVertexFormat.POSITION_COLOR)
        .withPrimitiveTopology(PrimitiveTopology.QUADS)

    internal fun quadsTranslucentEspBuilder(): RenderPipeline.Builder = RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
        .withDepthStencilState(NO_DEPTH)
        .withColorTargetState(TRANSLUCENT)
        .withCull(false)

    val LINES_TRANSLUCENT_DEPTH: RenderPipeline = RenderPipelines.register(
        linesTranslucentDepthBuilder().withLocation("engineerclient/lines_translucent_depth").build()
    )

    val LINES_ESP: RenderPipeline = RenderPipelines.register(
        linesEspBuilder().withLocation("engineerclient/lines_esp").build()
    )

    val LINES_TRANSLUCENT_ESP: RenderPipeline = RenderPipelines.register(
        linesTranslucentEspBuilder().withLocation("engineerclient/lines_translucent_esp").build()
    )

    val QUADS_OPAQUE: RenderPipeline = RenderPipelines.register(
        quadsOpaqueBuilder().withLocation("engineerclient/quads_opaque").build()
    )

    val QUADS_ESP: RenderPipeline = RenderPipelines.register(
        quadsEspBuilder().withLocation("engineerclient/quads_esp").build()
    )

    val QUADS_TRANSLUCENT: RenderPipeline = RenderPipelines.register(
        quadsTranslucentBuilder().withLocation("engineerclient/quads_translucent").build()
    )

    val QUADS_TRANSLUCENT_ESP: RenderPipeline = RenderPipelines.register(
        quadsTranslucentEspBuilder().withLocation("engineerclient/quads_translucent_esp").build()
    )

    val OIT_LINES_ESP: OitPipelineSet = RenderPipelines.register(
        OitPipelineSet.builder("core_lines_esp", RenderPipeline.builder(RenderPipelines.OIT_LINES_SNIPPET))
            .withoutDepthTest()
            .build()
    )

    val OIT_QUADS_ESP: OitPipelineSet = RenderPipelines.register(
        OitPipelineSet.builder("core_quads_esp", RenderPipeline.builder(RenderPipelines.OIT_DEBUG_FILLED_SNIPPET))
            .withoutDepthTest()
            .build()
    )

    val PIPELINE_ROUND_RECT: RenderPipeline = roundRect("round_rect", RenderPipelines.GUI_SNIPPET)
    val PIPELINE_ROUND_RECT_TEXTURED: RenderPipeline = roundRect("round_rect_textured", RenderPipelines.GUI_TEXTURED_SNIPPET)
    val PIPELINE_ROUND_RECT_SHADOW: RenderPipeline = roundRect("round_rect_shadow", RenderPipelines.GUI_SNIPPET)

    private fun roundRect(name: String, snippet: RenderPipeline.Snippet): RenderPipeline = RenderPipelines.register(
        RenderPipeline.builder(snippet)
            .withLocation(Identifier.fromNamespaceAndPath("engineerclient", "pipeline/$name"))
            .withFragmentShader(Identifier.fromNamespaceAndPath("engineerclient", "core/$name"))
            .withVertexShader(Identifier.fromNamespaceAndPath("engineerclient", "core/round_rect"))
            .withVertexBinding(0, RoundedRectRenderer.FORMAT)
            .build()
    )
}
