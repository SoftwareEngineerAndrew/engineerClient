package io.github.aeterna

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode

// P19: the call-site Redirects cover every prepare only while each prepare method is private with exactly one caller
class PrepareRedirectTest {
    private fun node(c: String) = ClassNode().also { n -> javaClass.classLoader.getResourceAsStream("$c.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) } }

    @Test
    fun eachPrepareIsPrivateWithOneCaller() {
        for ((cls, method, caller) in listOf(
            Triple("net/minecraft/client/renderer/feature/ModelFeatureRenderer", "prepareModel", "buildGroup"),
            Triple("net/minecraft/client/renderer/feature/ItemFeatureRenderer", "prepareMainSubmit", "prepareSubmit"),
        )) {
            val n = node(cls)
            assertTrue(n.methods.single { it.name == method }.access and Opcodes.ACC_PRIVATE != 0, "$method private")
            val callers = n.methods.flatMap { m -> m.instructions.filterIsInstance<MethodInsnNode>().filter { it.name == method && it.owner == cls }.map { m.name } }
            assertEquals(listOf(caller), callers, "$method callers")
        }
        for (f in listOf("ModelFeatureRendererMixin", "ItemFeatureRendererMixin")) {
            val s = Files.readString(Path.of("src/aeterna/mixin/$f.java"))
            assertTrue("@WrapMethod" !in s && "import com.llamalad7" !in s, "$f allocation-free")
        }
    }
}
