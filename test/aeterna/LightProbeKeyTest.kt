package io.github.aeterna

import net.minecraft.client.renderer.entity.EntityRenderer
import net.minecraft.client.renderer.entity.LivingEntityRenderer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.decoration.ArmorStand
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import java.io.File
import java.util.jar.JarFile

// §2a bytecode derivation & probe key tests:
// - EntityRenderer.getPackedLightCoords reads Entity.getLightProbePosition, getBlockLightLevel, getSkyLightLevel
// - Every EntityRenderer subclass in 26.3 overriding getBlockLightLevel/getSkyLightLevel is listed in REVIEWED_LIGHT_LEVELS
// - EntityRenderer.extractNameTags only writes the fields mapped in RenderStateCache.stepOfField
class LightProbeKeyTest {
    private fun minecraftJar(): File {
        val url = EntityRenderer::class.java.protectionDomain.codeSource.location
        val f = File(url.toURI())
        assertTrue(f.exists(), "Minecraft jar missing at $f")
        return f
    }

    @Test
    fun allLightLevelOverridesIn26_3JarAreReviewed() {
        val jarFile = minecraftJar()
        val superMap = HashMap<String, String?>()
        val decls = HashSet<String>()
        JarFile(jarFile).use { jar ->
            val entries = jar.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                if (!e.name.startsWith("net/minecraft/client/renderer/entity/") || !e.name.endsWith(".class") || '$' in e.name) continue
                val cn = ClassNode()
                jar.getInputStream(e).use { ClassReader(it.readBytes()).accept(cn, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES) }
                superMap[cn.name] = cn.superName
                if (cn.methods.any { it.name == "getBlockLightLevel" || it.name == "getSkyLightLevel" }) decls += cn.name
            }
        }
        fun isLivingRenderer(name: String): Boolean {
            var cur: String? = name
            while (cur != null && cur != "java/lang/Object") {
                if (cur == "net/minecraft/client/renderer/entity/LivingEntityRenderer") return true
                cur = superMap[cur]
            }
            return false
        }
        val found = decls.filter { it != "net/minecraft/client/renderer/entity/EntityRenderer" && isLivingRenderer(it) }
            .map { it.replace('/', '.') }
            .toSet()
        assertEquals(LightProbeKey.REVIEWED_LIGHT_LEVELS, found, "Reviewed living light-level renderers drifted from 26.3 jar")
    }

    @Test
    fun entityRendererGetPackedLightAndExtractNameTagsMatchDerivedContract() {
        val erBytes = EntityRenderer::class.java.classLoader
            .getResourceAsStream("net/minecraft/client/renderer/entity/EntityRenderer.class")!!.use { it.readBytes() }
        val cn = ClassNode().also { ClassReader(erBytes).accept(it, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES) }

        val packed = cn.methods.first { it.name == "getPackedLightCoords" }
        val calls = packed.instructions.filterIsInstance<MethodInsnNode>().map { it.name }
        assertTrue("getLightProbePosition" in calls && "getBlockLightLevel" in calls && "getSkyLightLevel" in calls)

        val nameTagWrites = cn.methods
            .filter { it.name == "extractNameTags" }
            .flatMap { it.instructions.toArray().toList() }
            .filterIsInstance<FieldInsnNode>()
            .filter { it.opcode == 181 } // PUTFIELD
            .map { it.name }
            .toSet()
        assertFalse(nameTagWrites.isEmpty())
        for (field in nameTagWrites) {
            assertEquals(RenderStateCache.STEP_NAME, RenderStateCache.stepOfField(".$field"), "extractNameTags write '$field' must map to STEP_NAME")
        }
    }

    @Test
    fun allLightProbePositionOverridesIn26_3AreRecognized() {
        val jarFile = minecraftJar()
        val overrides = HashSet<String>()
        JarFile(jarFile).use { jar ->
            val entries = jar.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                if (!e.name.startsWith("net/minecraft/world/entity/") || !e.name.endsWith(".class") || '$' in e.name) continue
                val cn = ClassNode()
                jar.getInputStream(e).use { ClassReader(it.readBytes()).accept(cn, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES) }
                if (cn.name == "net/minecraft/world/entity/Entity") continue
                if (cn.methods.any { it.name == "getLightProbePosition" && it.desc == "(F)Lnet/minecraft/world/phys/Vec3;" }) {
                    overrides += cn.name
                }
            }
        }
        assertEquals(setOf("net/minecraft/world/entity/decoration/ArmorStand"), overrides, "Unexpected Entity.getLightProbePosition overrides in 26.3 jar")
        assertEquals(ArmorStand::class.java, ArmorStand::class.java.getMethod("getLightProbePosition", Float::class.javaPrimitiveType).declaringClass)
        assertEquals(Entity::class.java, Entity::class.java.getMethod("getLightProbePosition", Float::class.javaPrimitiveType).declaringClass)
    }
}
