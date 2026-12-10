package io.github.aeterna

import net.minecraft.client.renderer.entity.state.BatRenderState
import net.minecraft.client.renderer.entity.state.EnderDragonRenderState
import net.minecraft.client.renderer.entity.state.EntityRenderState
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// StateVerifier.diffPaths (the /aeterna verify check and the pose shadow's promotion input) compares each field the way its
// StateOwnership mode says: owned values by content. Before, an owned value without equals (AnimationState: the bat
// flyAnimationState / restAnimationState verify mismatches) compared by identity, so every reused/fresh pair "differed".
class StateVerifierOwnershipTest {
    @Test
    fun batAnimationStatesCompareByContent() {
        StateOwnershipTest.boot()
        val a = BatRenderState()
        val b = BatRenderState()
        assertEquals(emptyList(), StateVerifier.diffPaths(a, b), "two equal bat states")
        a.flyAnimationState.start(40)
        b.flyAnimationState.start(40)
        assertEquals(emptyList(), StateVerifier.diffPaths(a, b), "same start tick, different AnimationState objects")
        b.restAnimationState.start(7)
        assertEquals(listOf(".restAnimationState.startTick"), StateVerifier.diffPaths(a, b), "a real difference is still found")
        assertEquals(RenderStateCache.STEP_EQUIPMENT, RenderStateCache.stepOfField(".restAnimationState.startTick"))
    }

    @Test
    fun ownedFlightHistoryComparesByContent() {
        StateOwnershipTest.boot()
        assertEquals(emptyList(), StateVerifier.diffPaths(EnderDragonRenderState(), EnderDragonRenderState()))
    }

    // Every entity render state of the jar: two freshly constructed states are equal. An owned type without equals that the
    // walk compared by identity (the bug class) fails here for its state, whatever the type.
    @Test
    fun freshlyConstructedStatesNeverDiffer() {
        StateOwnershipTest.boot()
        val built = sortedSetOf<String>()
        val failures = sortedMapOf<String, List<String>>()
        val skipped = sortedMapOf<String, String>()
        for (name in LightBytecode.names) {
            if (!name.startsWith("net/minecraft/client/renderer/")) continue
            val type = runCatching { Class.forName(name.replace('/', '.'), false, javaClass.classLoader) }.getOrNull() ?: continue
            if (!EntityRenderState::class.java.isAssignableFrom(type) || Modifier.isAbstract(type.modifiers)) continue
            val ctor = runCatching { type.getDeclaredConstructor().also { it.isAccessible = true } }.getOrNull() ?: continue
            val pair = runCatching { (ctor.newInstance() as EntityRenderState) to (ctor.newInstance() as EntityRenderState) }
            val built2 = pair.getOrNull()
            if (built2 == null) {
                skipped[type.simpleName] = pair.exceptionOrNull().toString()
                continue
            }
            val (a, b) = built2
            built.add(type.simpleName)
            val diffs = StateVerifier.diffPaths(a, b)
            if (diffs.isNotEmpty()) failures[type.simpleName] = diffs
        }
        println("[StateVerifierOwnershipTest] built=${built.size} skipped=$skipped")
        assertTrue(built.containsAll(listOf("BatRenderState", "EnderDragonRenderState", "WitherSkullRenderState", "ArmorStandRenderState", "AvatarRenderState")), "built: $built")
        assertEquals(emptyMap(), failures)
    }
}
