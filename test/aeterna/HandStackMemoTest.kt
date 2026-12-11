package io.github.aeterna

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.FieldNode
import org.objectweb.asm.tree.MethodInsnNode

// P64: Player.tick's hand-swap ItemStack.matches answered from the last compare when (both objects, counts, component versions)
// are unchanged. These pins are the proof that those three inputs are the whole answer.
class HandStackMemoTest {
    private fun node(name: String) = ClassNode().also { n ->
        javaClass.classLoader.getResourceAsStream("$name.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) }
    }

    @Test
    fun playerTickHasExactlyOneMatchesCall() {
        val tick = node("net/minecraft/world/entity/player/Player").methods.single { it.name == "tick" && it.desc == "()V" }
        val calls = tick.instructions.toArray().filterIsInstance<MethodInsnNode>().filter { it.owner == "net/minecraft/world/item/ItemStack" && it.name == "matches" }
        assertEquals(1, calls.size)
    }

    @Test
    fun itemStackInputsAreFinalOrWrittenOnlyBySetCount() {
        val stack = node("net/minecraft/world/item/ItemStack")
        fun field(n: String): FieldNode = stack.fields.single { it.name == n }
        assertTrue(field("item").access and Opcodes.ACC_FINAL != 0)
        assertTrue(field("components").access and Opcodes.ACC_FINAL != 0)
        val writers = stack.methods.filter { m -> m.instructions.toArray().any { it is FieldInsnNode && it.opcode == Opcodes.PUTFIELD && it.name == "count" } }.map { it.name }.toSet()
        assertEquals(setOf("<init>", "setCount"), writers)
    }

    @Test
    fun everyPatchMapWriteFollowsEnsureMapOwnership() {
        val map = node("net/minecraft/core/component/PatchedDataComponentMap")
        val writes = setOf("put", "remove", "clear", "putAll", "removeIf")
        fun writesPatch(m: org.objectweb.asm.tree.MethodNode) = m.instructions.toArray().any {
            it is MethodInsnNode && it.owner.startsWith("it/unimi/dsi/fastutil/objects/Reference2Object") && it.name in writes
        }
        fun callsOwnership(m: org.objectweb.asm.tree.MethodNode) = m.instructions.toArray().any { it is MethodInsnNode && it.name == "ensureMapOwnership" }
        for (m in map.methods.filter { writesPatch(it) && it.name != "ensureMapOwnership" }) {
            if (callsOwnership(m)) continue
            // a private helper is fine only if every caller in the class takes ownership first
            assertTrue(m.access and Opcodes.ACC_PRIVATE != 0, "${m.name}${m.desc} writes the patch map without ensureMapOwnership")
            val callers = map.methods.filter { c -> c.instructions.toArray().any { it is MethodInsnNode && it.owner == map.name && it.name == m.name && it.desc == m.desc } }
            assertTrue(callers.isNotEmpty() && callers.all { callsOwnership(it) }, "${m.name}${m.desc} reached without ensureMapOwnership")
        }
        // every map starts copy-on-write, so a shared patch is copied before any write
        for (m in map.methods.filter { it.name == "<init>" || it.name == "fromPatch" }) {
            val ok = m.instructions.toArray().none { it is FieldInsnNode && it.opcode == Opcodes.PUTFIELD && it.name == "patch" } ||
                m.instructions.toArray().any { it is FieldInsnNode && it.name == "copyOnWrite" }
            assertTrue(ok, "${m.name}${m.desc}")
        }
    }

    @Test
    fun wiredThroughTheSharedVersionAndRegistered() {
        val mixin = Files.readString(Path.of("src/aeterna/mixin/PlayerHandStackMemoMixin.java"))
        assertTrue("ItemRoots.componentVersion(last)" in mixin && "ItemRoots.componentVersion(hand)" in mixin)
        assertTrue("@WrapOperation" in mixin)
        assertTrue("\"PlayerHandStackMemoMixin\"" in Files.readString(Path.of("src/resources/aeterna.mixins.json")))
        // one helper for a stack's component version (5 private copies folded into ItemRoots, 1210)
        val copies = Files.walk(Path.of("src")).use { s -> s.filter { it.toString().endsWith(".java") || it.toString().endsWith(".kt") }
            .filter { "aeterna\$componentVersion()" in Files.readString(it) || "`aeterna\$componentVersion`()" in Files.readString(it) }
            .map { it.fileName.toString() }.toList().sorted() }
        assertEquals(listOf("ComponentVersionHolder.java", "GuiItemCache.java", "ItemRoots.java", "PatchedDataComponentMapMixin.java"), copies)
    }
}
