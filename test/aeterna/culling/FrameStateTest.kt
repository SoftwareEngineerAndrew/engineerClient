package io.github.aeterna.culling

import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.Test
import kotlin.test.assertTrue

class FrameStateTest {
    private val cache = "io/github/aeterna/culling/SpatialVisibilityCache"

    /** Clearing the caches resets the frame's fields too: after they're set, the frame would draw with nulls. */
    @Test fun cachesAreClearedBeforeTheFrameIsSet() {
        val node = ClassNode()
        javaClass.classLoader.getResourceAsStream("$cache.class")!!.use { ClassReader(it).accept(node, 0) }
        fun code(name: String) = node.methods.first { it.name == name }.instructions.toArray().toList()
        fun sets(name: String) = code(name).withIndex().filter { (_, i) -> i is FieldInsnNode && i.opcode == Opcodes.PUTSTATIC && i.owner == cache }
        val reset = sets("reset").map { (it.value as FieldInsnNode).name }.toSet()
        val cleared = code("beginExtract").indexOfLast { it is MethodInsnNode && it.name == "clearAllCaches" }
        val early = sets("beginExtract").filter { it.index < cleared }.map { (it.value as FieldInsnNode).name }.filter { it in reset }
        assertTrue(cleared >= 0 && "frameDispatcher" in reset)
        assertTrue(early.isEmpty(), "set, then reset: $early")
    }
}
