package io.github.aeterna

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode

class AtlasSweepSkipTest {
    private fun node(name: String) = ClassNode().also { n ->
        javaClass.classLoader.getResourceAsStream("$name.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) }
    }

    private val alloc = node("net/minecraft/client/gui/render/DynamicAtlasAllocator")

    @Test
    fun onlyGetOrAllocateCanSetTheDiscardMark() {
        // every PUTFIELD of discardAfterFrame: getOrAllocate's OR (hit) and store (new slot) take the discard argument; the sweep's
        // own lambda stores constant false. Anything else setting it true would make the skip inexact.
        val writes = alloc.methods.flatMap { m ->
            m.instructions.toArray().filterIsInstance<FieldInsnNode>()
                .filter { it.opcode == Opcodes.PUTFIELD && it.name == "discardAfterFrame" }
                .map { m.name to (it.previous?.opcode ?: -1) }
        }
        assertEquals(listOf("getOrAllocate", "getOrAllocate", "lambda\$freeSlotIf\$0"), writes.map { it.first }.sorted(), writes.toString())
        assertEquals(Opcodes.ICONST_0, writes.single { it.first.startsWith("lambda") }.second)
        assertEquals(Opcodes.IOR, writes.filter { it.first == "getOrAllocate" }.map { it.second }.first { it != Opcodes.ILOAD })
    }

    @Test
    fun endFrameIsOneSweepOfTheMark() {
        val end = alloc.methods.single { it.name == "endFrame" }
        val calls = end.instructions.toArray().filterIsInstance<MethodInsnNode>().map { it.name }
        assertEquals(listOf("freeSlotIf"), calls)
        val pred = alloc.methods.single { it.name == "lambda\$endFrame\$0" }
        val reads = pred.instructions.toArray().filterIsInstance<FieldInsnNode>().map { it.name }
        assertEquals(listOf("discardAfterFrame"), reads)
    }

    @Test
    fun otherSlotFieldsAreNotWrittenOutsideTheAllocator() {
        // Slot is a nested class; its discard mark must not be written by GuiItemAtlas either
        val atlas = node("net/minecraft/client/gui/render/GuiItemAtlas")
        assertTrue(atlas.methods.none { m -> m.instructions.toArray().any { it is FieldInsnNode && it.name == "discardAfterFrame" } })
    }
}
