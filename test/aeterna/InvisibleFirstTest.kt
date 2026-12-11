package io.github.aeterna

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.MethodInsnNode

// P10: the short circuit is exact only while every return of isInvisibleTo except the last is a constant false and the last is
// isInvisible(); and only while nothing overrides isInvisibleTo and the two renderer call sites are the only ones
class InvisibleFirstTest {
    private fun node(c: String) = ClassNode().also { n -> javaClass.classLoader.getResourceAsStream("$c.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) } }

    @Test
    fun everyEarlyReturnIsFalseAndTheLastIsIsInvisible() {
        val m = node("net/minecraft/world/entity/Entity").methods.single { it.name == "isInvisibleTo" }
        val insns = m.instructions.toArray().filter { it.opcode >= 0 }
        val returns = insns.indices.filter { insns[it].opcode == Opcodes.IRETURN }
        assertEquals(3, returns.size)
        for (r in returns.dropLast(1)) assertEquals(Opcodes.ICONST_0, insns[r - 1].opcode, "early return pushes false")
        assertEquals("isInvisible", (insns[returns.last() - 1] as MethodInsnNode).name)
        val calls = m.instructions.filterIsInstance<MethodInsnNode>().map { it.name }
        assertEquals(listOf("isSpectator", "getTeam", "getTeam", "canSeeFriendlyInvisibles", "isInvisible"), calls)
    }

    @Test
    fun callSitesAndNoOverrides() {
        val ler = node("net/minecraft/client/renderer/entity/LivingEntityRenderer")
        val sites = ler.methods.flatMap { m -> m.instructions.filterIsInstance<MethodInsnNode>().filter { it.name == "isInvisibleTo" }.map { m.name + m.desc } }.sorted()
        assertEquals(listOf("extractRenderState(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V",
            "shouldShowName(Lnet/minecraft/world/entity/LivingEntity;D)Z"), sites)
        val jar = java.util.zip.ZipFile(javaClass.classLoader.getResource("net/minecraft/world/entity/Entity.class")!!.path.substringAfter("file:").substringBefore("!").let { java.net.URLDecoder.decode(it, "UTF-8") })
        val overriders = jar.entries().asSequence().filter { it.name.startsWith("net/minecraft/") && it.name.endsWith(".class") && it.name != "net/minecraft/world/entity/Entity.class" }
            .filter { e -> jar.getInputStream(e).use { s -> val n = ClassNode(); ClassReader(s.readBytes()).accept(n, ClassReader.SKIP_CODE); n.methods.any { it.name == "isInvisibleTo" } } }.map { it.name }.toList()
        assertTrue(overriders.isEmpty(), overriders.toString())
    }
}
