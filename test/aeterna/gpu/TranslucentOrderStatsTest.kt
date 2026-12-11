package io.github.aeterna.gpu

import java.nio.ByteBuffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode

class TranslucentOrderStatsTest {
    private fun rgba(vararg alphas: Int): ByteBuffer {
        val b = ByteBuffer.allocate(alphas.size * 4)
        for ((i, a) in alphas.withIndex()) { b.put(i * 4, 10); b.put(i * 4 + 1, 20); b.put(i * 4 + 2, 30); b.put(i * 4 + 3, a.toByte()) }
        return b
    }

    @Test
    fun measuresTheLargestNonOpaqueAlpha() {
        assertEquals(TextureAlpha.OPAQUE, TextureAlpha.maxBelowOpaque(rgba(255, 255, 255), 4, 3))
        assertEquals(0, TextureAlpha.maxBelowOpaque(rgba(255, 0, 255, 0), 4, 3))
        assertEquals(128, TextureAlpha.maxBelowOpaque(rgba(255, 0, 128, 25), 4, 3))
        assertEquals(254, TextureAlpha.maxBelowOpaque(rgba(254, 1), 4, 3))
    }

    // entity.fsh: discard if color.a < ALPHA_CUTOUT; RenderPipelines' cutout is 0.1 -> alpha 25 discarded, 26 kept (partial)
    @Test
    fun cutoutBoundaryFollowsTheShader() {
        assertTrue(TextureAlpha.allNonOpaqueDiscarded(TextureAlpha.OPAQUE, 0.1f))
        assertTrue(TextureAlpha.allNonOpaqueDiscarded(25, 0.1f))
        assertFalse(TextureAlpha.allNonOpaqueDiscarded(26, 0.1f))
        assertFalse(TextureAlpha.allNonOpaqueDiscarded(TextureAlpha.UNKNOWN, 0.1f))
        val fsh = javaClass.classLoader.getResourceAsStream("assets/minecraft/shaders/core/entity.fsh")!!.use { String(it.readBytes()) }
        assertTrue("if (color.a < ALPHA_CUTOUT)" in fsh)
    }

    private fun node(c: String) = ClassNode().also { n -> javaClass.classLoader.getResourceAsStream("$c.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) } }

    @Test
    fun accessedVanillaShapes() {
        assertEquals(setOf("location", "sampler"), node("net/minecraft/client/renderer/rendertype/RenderSetup\$TextureBinding").fields.map { it.name }.toSet())
        assertTrue(node("net/minecraft/client/renderer/rendertype/RenderSetup").fields.any { it.name == "textures" && it.desc == "Ljava/util/Map;" })
        assertTrue(node("net/minecraft/client/renderer/texture/TextureManager").fields.any { it.name == "byPath" })
        assertTrue(node("net/minecraft/client/renderer/texture/DynamicTexture").fields.any { it.name == "pixels" })
        assertTrue(node("net/minecraft/client/renderer/texture/ReloadableTexture").methods.any { it.name == "doLoad" && it.desc == "(Lcom/mojang/blaze3d/platform/NativeImage;)V" })
        assertEquals(TranslucentOrderStats.CLASSES.size + 1, TranslucentOrderStats.COUNTERS.size)
        assertEquals(TranslucentOrderStats.COUNTERS.size, TranslucentOrderStats.counters().size)
    }

    // audit 4: the 2-argument withTexture binds a null sampler supplier; prepareTextures then uses the texture's own sampler
    // (mcmeta blur / clamp). Every write of AbstractTexture.sampler after construction, and every byPath writer, bumps the epoch.
    @Test
    fun samplerResolvesLikePrepareTexturesAndEveryWriterBumps() {
        val src = java.nio.file.Files.readString(java.nio.file.Path.of("src/aeterna/gpu/TranslucentOrderStats.java"))
        assertTrue("sampler(b, tex) instanceof" in src && "t.getSampler()" in src)
        fun writers(c: String) = node(c).methods.filter { m ->
            m.instructions.toArray().any { it is org.objectweb.asm.tree.FieldInsnNode && it.opcode == org.objectweb.asm.Opcodes.PUTFIELD && it.name == "sampler" }
        }.map { it.name }.toSet()
        assertEquals(setOf("setSampler"), writers("net/minecraft/client/renderer/texture/ReloadableTexture"))
        assertEquals(setOf("upload"), writers("net/minecraft/client/renderer/texture/TextureAtlas"))
        val mutators = node("net/minecraft/client/renderer/texture/TextureManager").methods.filter { m ->
            m.instructions.toArray().any { it is org.objectweb.asm.tree.MethodInsnNode && it.owner == "java/util/Map" && it.name in setOf("put", "remove", "clear", "compute", "computeIfAbsent", "putIfAbsent") }
        }.map { it.name }.toSet()
        assertEquals(setOf("register", "release", "close"), mutators)
        val reg = java.nio.file.Files.readString(java.nio.file.Path.of("src/aeterna/mixin/TextureRegistryEpochMixin.java"))
        assertTrue("{\"register\", \"release\", \"close\"}" in reg)
        val json = java.nio.file.Files.readString(java.nio.file.Path.of("src/resources/aeterna.mixins.json"))
        for (m in listOf("TextureSamplerEpochMixin", "TextureAtlasSamplerEpochMixin", "TextureRegistryEpochMixin")) assertTrue("\"$m\"" in json, m)
    }
}
