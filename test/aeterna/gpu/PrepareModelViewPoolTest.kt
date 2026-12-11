package io.github.aeterna.gpu

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.TypeInsnNode

// P39: the pooled copy is exact only while vanilla's copy = new Matrix4f(modelViewStack) and prepare hands it straight to
// writeDynamicTransforms (nothing else keeps it)
class PrepareModelViewPoolTest {
    private fun node(c: String) = ClassNode().also { n -> javaClass.classLoader.getResourceAsStream("$c.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) } }

    @Test
    fun vanillaCopyGoesStraightIntoWriteDynamicTransforms() {
        val rs = node("com/mojang/blaze3d/systems/RenderSystem").methods.single { it.name == "getModelViewMatrixCopy" }
        val rsCalls = rs.instructions.filterIsInstance<MethodInsnNode>().map { it.name }
        assertEquals(listOf("assertOnRenderThread", "<init>"), rsCalls)
        assertTrue(rs.instructions.any { it.opcode == Opcodes.GETSTATIC && (it as org.objectweb.asm.tree.FieldInsnNode).name == "modelViewStack" })
        val prepare = node("net/minecraft/client/renderer/rendertype/RenderType").methods.single { it.name == "prepare" }
        val calls = prepare.instructions.filterIsInstance<MethodInsnNode>()
        val i = calls.indexOfFirst { it.name == "getModelViewMatrixCopy" }
        assertEquals(1, calls.count { it.name == "getModelViewMatrixCopy" })
        assertEquals("writeDynamicTransforms", calls[i + 1].name, "the copy is writeDynamicTransforms' argument and nothing else")
        assertTrue(prepare.instructions.filterIsInstance<TypeInsnNode>().none { it.desc == "org/joml/Matrix4f" })
        val src = Files.readString(Path.of("src/aeterna/mixin/RenderTypePrepareMixin.java"))
        assertTrue("FrameMatrixPool.copy(RenderSystem.getModelViewStack())" in src)
    }
}
