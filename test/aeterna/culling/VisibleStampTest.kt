package io.github.aeterna.culling

import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TypeInsnNode
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// A prefilter survivor found visible by the exact predicate skips LevelExtractor's re-test only when that answer is
// vanilla's: exact predicate, EC shouldRender hooks decided, no foreign mixin on the chain.
class VisibleStampTest {
    private fun node(name: String) = ClassNode().also {
        ClassReader(javaClass.classLoader.getResourceAsStream(name.replace('.', '/') + ".class")!!.readBytes()).accept(it, 0)
    }

    private fun MethodNode.calls(name: String) = instructions.toArray().filterIsInstance<MethodInsnNode>().filter { it.name == name }

    private fun mixin(method: String, vararg selectors: String) = ClassNode().also { c ->
        c.methods.add(MethodNode(Opcodes.ACC_PRIVATE, method, "()V", null, null).also { m ->
            if (selectors.isNotEmpty()) m.visibleAnnotations = mutableListOf(AnnotationNode("Lorg/spongepowered/asm/mixin/injection/Inject;").also {
                it.values = mutableListOf<Any>("method", selectors.toList())
            })
        })
    }

    @Test
    fun foreignChainHooksDetected() {
        assertTrue(VisibleStampGate.touchesChain(mixin("other\$hook", "shouldRender")))
        assertTrue(VisibleStampGate.touchesChain(mixin("other\$hook", "Lnet/minecraft/client/renderer/extract/LevelExtractor;isEntityVisible(Lnet/minecraft/world/entity/Entity;)Z")))
        assertTrue(VisibleStampGate.touchesChain(mixin("other\$hook", "render", "getBoundingBoxForCulling(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/world/phys/AABB;")))
        assertTrue(VisibleStampGate.touchesChain(mixin("shouldRender")))
        assertFalse(VisibleStampGate.touchesChain(mixin("other\$hook", "shouldRenderBlockOutline", "extractEntity")))
        assertFalse(VisibleStampGate.touchesChain(mixin("other\$hook")))
        assertTrue(VisibleStampGate.replicated("net.caffeinemc.mods.sodium.mixin.features.render.entity.cull.EntityRendererMixin"))
        assertTrue(VisibleStampGate.replicated("com.engineerclient.mixin.OwnArrowsHideMixin"))
        assertFalse(VisibleStampGate.replicated("dev.tr7zw.entityculling.mixin.EntityRenderDispatcherMixin"))
        assertFalse(VisibleStampGate.replicated("org.polyfrost.polydium.mixin.client.perf.MixinSomethingElse"))
    }

    @Test
    fun redirectTargetsVanillasOnlyReTest() {
        val extract = node("net.minecraft.client.renderer.extract.LevelExtractor").methods.first { it.name == "extractVisibleEntities" }
        val call = extract.calls("isEntityVisible").single()
        val src = Files.readString(Path.of("src/aeterna/mixin/LevelExtractorCullingMixin.java"))
        assertTrue(src.contains("@Redirect(") && src.contains("L${call.owner};${call.name}${call.desc}"))
    }

    @Test
    fun stampOnlyWhereVanillaWouldAgree() {
        val svc = node("io.github.aeterna.culling.SpatialVisibilityCache")
        val stampable = svc.methods.first { it.name == "stampable" }
        for (m in listOf("lastVisibleExact", "bypassesHideCache", "hideCached", "allowed")) assertEquals(1, stampable.calls(m).size, m)
        assertTrue(stampable.instructions.toArray().any { it is TypeInsnNode && it.desc == "net/minecraft/world/entity/decoration/Mannequin" })
        val dynamic = svc.methods.first { it.name == "exactDynamicCull" }
        assertTrue(dynamic.calls("wallRaysHide").single().let { rays -> dynamic.instructions.indexOf(rays) < dynamic.instructions.indexOf(dynamic.calls("aeterna\$setVisibleStamp").single()) })
        val ecp = node("io.github.aeterna.culling.EntityCullPredicate")
        for (m in listOf("sodiumBoxVisible", "sectionReady", "evaluate")) {
            assertTrue(ecp.methods.first { it.name == m }.instructions.toArray().any { it is FieldInsnNode && it.name == "inexact" && it.opcode == Opcodes.PUTSTATIC }, m)
        }
        // stamps are per frame: the frame counter moves every extract
        val begin = svc.methods.first { it.name == "beginExtract" }
        assertTrue(begin.instructions.toArray().any { it is FieldInsnNode && it.name == "frameId" && it.opcode == Opcodes.PUTSTATIC })
    }

    // N20: the scan covers renderer and entity SUBCLASSES (they override shouldRender / getBoundingBoxForCulling)
    @Test
    fun chainIncludesSubclassesOfTheChainClasses() {
        val superOf = java.util.function.Function<String, String?> { n ->
            javaClass.classLoader.getResourceAsStream("$n.class")?.use { ClassReader(it.readBytes()).superName }
        }
        assertTrue(VisibleStampGate.inChain("net/minecraft/client/renderer/entity/LivingEntityRenderer", superOf), "Polydium's head-culling target")
        assertTrue(VisibleStampGate.inChain("net/minecraft/client/renderer/entity/GuardianRenderer", superOf))
        assertTrue(VisibleStampGate.inChain("net/minecraft/world/entity/boss/enderdragon/EnderDragon", superOf))
        assertTrue(VisibleStampGate.inChain("net/minecraft/client/renderer/entity/EntityRenderer", superOf))
        assertFalse(VisibleStampGate.inChain("net/minecraft/client/gui/Gui", superOf))
        assertFalse(VisibleStampGate.inChain("net/minecraft/client/renderer/GameRenderer", superOf))
    }
}
