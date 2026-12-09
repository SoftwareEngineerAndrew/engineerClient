package com.engineerclient.culling

import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Culling hook targets pinned against Sodium 0.9.4 / MC 26.3 bytecode, and the order of the frame the mask relies on.
class CullHookPinTest {
    private fun node(name: String) = ClassNode().also {
        val bytes = javaClass.classLoader.getResourceAsStream(name.replace('.', '/') + ".class")!!.readBytes()
        ClassReader(bytes).accept(it, 0)
    }

    private fun ClassNode.method(name: String, desc: String): MethodNode =
        methods.firstOrNull { it.name == name && it.desc == desc } ?: error("${this.name}.$name$desc missing")

    private fun MethodNode.calls(owner: String, name: String) =
        instructions.toArray().withIndex().filter { (_, i) -> i is MethodInsnNode && i.owner == owner && i.name == name }.map { it.index }

    private val sodium = "net/caffeinemc/mods/sodium/client/render/chunk"

    @Test
    fun sodiumTargets() {
        val rsm = node("$sodium/RenderSectionManager")
        rsm.method("prepareFrame", "(Lorg/joml/Vector3dc;)V")
        rsm.method("isBoxVisible", "(DDDDDD)Z")
        assertTrue(rsm.fields.any { it.name == "needsGraphUpdate" && it.desc == "Z" })
        assertTrue(rsm.fields.any { it.name == "needsRenderListUpdate" && it.desc == "Z" })
        val visit = node("$sodium/lists/VisibleChunkCollector").method("visit", "(III)V")
        assertEquals(1, visit.calls("$sodium/lists/ChunkRenderList", "add").size)
        val oc = node("$sodium/occlusion/OcclusionCuller")
        assertTrue(oc.methods.any { it.name == "findVisible" })
        val sites = oc.methods.filter { it.name == "tryVisitNode" || it.name == "tryInitNode" }
            .sumOf { it.calls("$sodium/occlusion/OcclusionCuller", "visitNode").size }
        assertEquals(2, sites)
        // Sodium's terrain setup runs inside LevelExtractor.extract at consumeFrustumUpdate
        val lem = node("net.caffeinemc.mods.sodium.mixin.core.render.world.LevelExtractorMixin")
        assertTrue(lem.methods.any { it.name == "cullTerrain" })
    }

    @Test
    fun everyMaskReaderRunsInsideExtractAfterTheCamera() {
        val le = node("net.minecraft.client.renderer.extract.LevelExtractor")
            .method("extract", "(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V")
        val terrain = le.calls("net/minecraft/client/renderer/SectionOcclusionGraph", "consumeFrustumUpdate").single()
        val player = le.calls("net/minecraft/client/renderer/extract/LevelExtractor", "extractPlayerState").single()
        val entities = le.calls("net/minecraft/client/renderer/extract/LevelExtractor", "extractVisibleEntities").single()
        val particles = le.calls("net/minecraft/client/particle/ParticleEngine", "extract").single()
        assertTrue(player < terrain && terrain < entities && entities < particles)
        node("net.minecraft.client.Camera").method("getCapturedFrustum", "()Lnet/minecraft/client/renderer/culling/Frustum;")
        val gr = node("net.minecraft.client.renderer.GameRenderer").method("extract", "(Lnet/minecraft/client/DeltaTracker;Z)V")
        val camera = gr.calls("net/minecraft/client/renderer/GameRenderer", "extractCamera").single()
        val level = gr.calls("net/minecraft/client/renderer/extract/LevelExtractor", "extract").single()
        assertTrue(camera < level)
    }

    // CullView mirrors GameRenderer.renderLevel: projection x bobHurt x bobView x nausea warp, then the view rotation
    @Test
    fun renderLevelMatrixOrder() {
        val gr = node("net.minecraft.client.renderer.GameRenderer")
        val rl = gr.method("renderLevel", "()V")
        val owner = "net/minecraft/client/renderer/GameRenderer"
        val hurt = rl.calls(owner, "bobHurt").single()
        val view = rl.calls(owner, "bobView").single()
        val rotate = rl.calls("org/joml/Matrix4f", "rotate")
        val scale = rl.calls("org/joml/Matrix4f", "scale").single()
        assertTrue(hurt < view && view < rotate[0] && rotate[0] < scale && scale < rotate[1])
        val fields = rl.instructions.toArray().filterIsInstance<FieldInsnNode>().map { it.name }.toSet()
        for (f in listOf("projectionMatrix", "bobView", "screenEffectScale", "portalEffectIntensity", "nauseaEffectIntensity", "spinningEffectAngle"))
            assertTrue(f in fields, f)
        val hurtFields = gr.method("bobHurt", "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;)V")
            .instructions.toArray().filterIsInstance<FieldInsnNode>().map { it.name }.toSet()
        for (f in listOf("isLiving", "isDeadOrDying", "deathTime", "hurtTime", "hurtDuration", "hurtDir", "damageTiltStrength"))
            assertTrue(f in hurtFields, f)
    }

    // ParticleEvent listeners (GyroWand's cast detection) see a particle before the legacy spawn cull can drop it
    @Test
    fun particleEventPostsBeforeTheSpawnCull() {
        val m = node("com.adm.mixin.mixins.ClientLevelMixin").methods.single { it.name == "adm\$allowParticle" }
        val post = m.calls("com/adm/events/ParticleEvent", "postAndCatch").single()
        val cull = m.calls("com/engineerclient/culling/ParticleCulling", "cullsSpawn").single()
        assertTrue(post < cull)
    }

    @Test
    fun frameClockHooksExtract() {
        val clock = node("com.engineerclient.mixin.CullFrameClockMixin")
        assertTrue(clock.methods.any { it.name == "ec\$cullFrameBegin" } && clock.methods.any { it.name == "ec\$cullFrameEnd" })
    }
}
