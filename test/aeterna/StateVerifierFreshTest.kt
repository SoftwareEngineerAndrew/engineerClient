package io.github.aeterna

import com.engineerclient.misc.HookWaveTest.Companion.calls
import com.engineerclient.misc.HookWaveTest.Companion.method
import com.engineerclient.misc.HookWaveTest.Companion.node
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.Test
import kotlin.test.assertEquals

// Cleanup wave item 5: Polydium's MixinEntityStateReuse @Redirects the createRenderState() call inside
// EntityRenderer.createRenderState(Entity, float) to the state it keeps on the entity, which is our cached state. The verifier
// used dispatcher.extractEntity (-> that method), so under Polydium it compared our state with itself and re-extracted our
// cache. StateVerifier.fresh now builds the fresh state itself: renderer.createRenderState() (not redirected) + extract + finalize.
class StateVerifierFreshTest {
    private val er = "net/minecraft/client/renderer/entity/EntityRenderer"
    private val ers = "Lnet/minecraft/client/renderer/entity/state/EntityRenderState;"
    private val ent = "Lnet/minecraft/world/entity/Entity;"

    @Test fun vanillaCreateRenderStateIsConstructExtractFinalize() {
        // = the sequence StateVerifier.fresh replays (minus the call Polydium redirects)
        val m = method(node(er), "createRenderState", "(${ent}F)$ers")
        val seq = m.instructions.filterIsInstance<MethodInsnNode>().map { it.owner + "." + it.name + it.desc }
        assertEquals(listOf(
            "$er.createRenderState()$ers",
            "$er.extractRenderState($ent${ers}F)V",
            "$er.finalizeRenderState($ent$ers)V",
        ), seq)
        // the polydium redirect's target (MixinEntityStateReuse: createRenderState(Entity;F) @ INVOKE createRenderState()) exists
        assertEquals(1, calls(m, er, "createRenderState", "()$ers"))
    }

    @Test fun verifierFreshPathNeverGoesThroughTheRedirectedMethod() {
        val sv = node("io/github/aeterna/StateVerifier")
        val fresh = method(sv, "fresh", "(Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;${ent}F)$ers")
        assertEquals(1, calls(fresh, er, "createRenderState", "()$ers"))
        assertEquals(0, calls(fresh, er, "createRenderState", "(${ent}F)$ers"))
        assertEquals(1, calls(fresh, "io/github/aeterna/mixin/EntityRendererInvoker", "aeterna\$extractRenderState", "($ent${ers}F)V"))
        assertEquals(1, calls(fresh, "io/github/aeterna/mixin/EntityRendererInvoker", "aeterna\$finalizeRenderState", "($ent$ers)V"))
        // the old path (switch off) is the dispatcher call, exactly once
        assertEquals(1, calls(fresh, "net/minecraft/client/renderer/entity/EntityRenderDispatcher", "extractEntity", "(${ent}F)$ers"))
    }

    @Test fun bothVerifySitesUseTheFreshState() {
        val rsc = node("io/github/aeterna/RenderStateCache")
        val viaDispatcher = rsc.methods.sumOf { calls(it, "net/minecraft/client/renderer/entity/EntityRenderDispatcher", "extractEntity", "(${ent}F)$ers") }
        assertEquals(0, viaDispatcher, "RenderStateCache must not extract the verifier's fresh state through the dispatcher")
        val viaFresh = rsc.methods.sumOf { calls(it, "io/github/aeterna/StateVerifier", "fresh", "(Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;${ent}F)$ers") }
        // live + static verify sites, and the pose-only refresh shadow (project J)
        assertEquals(3, viaFresh)
    }

    @Test fun switchDefaultsToFreshStates() {
        assertEquals(true, StateVerifier.freshConstruct)
    }
}
