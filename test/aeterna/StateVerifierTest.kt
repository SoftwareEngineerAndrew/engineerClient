package io.github.aeterna

import net.minecraft.client.renderer.entity.state.BatRenderState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// §2a: StateVerifier must compare AnimationState by its ticks/started value rather than Object identity, so reused BatRenderStates
// with copied AnimationStates pass while differing animation ticks are caught.
class StateVerifierTest {
    @Test
    fun batAnimationStatesCompareByValueNotObjectIdentity() {
        val cached = BatRenderState()
        val fresh = BatRenderState()
        assertEquals(emptyList<String>(), StateVerifier.diffPaths(cached, fresh), "default stopped AnimationStates match")

        cached.flyAnimationState.start(42)
        fresh.flyAnimationState.copyFrom(cached.flyAnimationState)
        cached.restAnimationState.start(100)
        fresh.restAnimationState.copyFrom(cached.restAnimationState)
        assertEquals(emptyList<String>(), StateVerifier.diffPaths(cached, fresh), "copied AnimationStates match across instances")

        fresh.flyAnimationState.start(43)
        val flyDiff = StateVerifier.diffPaths(cached, fresh)
        assertTrue(flyDiff.any { "flyAnimationState" in it }, "diverging flyAnimationState is caught: $flyDiff")

        fresh.flyAnimationState.copyFrom(cached.flyAnimationState)
        fresh.restAnimationState.stop()
        val restDiff = StateVerifier.diffPaths(cached, fresh)
        assertTrue(restDiff.any { "restAnimationState" in it }, "diverging restAnimationState is caught: $restDiff")
    }
}
