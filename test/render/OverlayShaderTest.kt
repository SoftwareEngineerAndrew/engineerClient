package com.engineerclient.render.overlay

import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.oit.OitStage
import com.engineerclient.render.ShaderHarness.validate
import kotlin.test.Test

/**
 * The overlay shaders were never run in game: compile every overlay pipeline's shaders exactly as RenderPearl's GlslCompiler does
 * (shaderc, Vulkan 1.2, pipeline defines, minecraft:/engineerclient: includes) and replay PipelineBuilder's device-independent
 * checks on the SPIR-V reflection: every vertex input has a vertex-buffer element of a compatible type, every fragment input has a
 * matching vertex output, every uniform is declared by the pipeline's bind groups. Vanilla's own line/quad pipelines go through
 * the same harness first, so a harness bug fails loudly instead of passing everything.
 */
class OverlayShaderTest {
    @Test
    fun harnessAcceptsVanillaLineAndQuadPipelines() {
        validate(RenderPipelines.LINES)
        validate(RenderPipelines.DEBUG_QUADS)
        for (stage in OitStage.entries) {
            validate(RenderPipelines.OIT_LINES_TRANSLUCENT.getPipeline(stage))
            validate(RenderPipelines.OIT_DEBUG_FILLED_BOX.getPipeline(stage))
        }
    }

    @Test
    fun everyOverlayPipelineCompilesAndLinksLikeInGame() {
        for (v in OverlayPipelines.variants) {
            validate(v.retained)
            validate(v.instanced)
            for (set in listOfNotNull(v.retainedOit, v.instancedOit)) for (stage in OitStage.entries) validate(set.getPipeline(stage))
        }
    }
}
