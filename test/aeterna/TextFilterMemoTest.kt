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
import org.objectweb.asm.tree.MethodInsnNode

// P25: the memo is exact only while userPropertiesFuture is final, assigned once, and userProperties() is a join of it
class TextFilterMemoTest {
    @Test
    fun userPropertiesIsAJoinOfAFinalFutureAssignedOnce() {
        val n = ClassNode()
        javaClass.classLoader.getResourceAsStream("net/minecraft/client/Minecraft.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) }
        val f = n.fields.single { it.name == "userPropertiesFuture" }
        assertTrue(f.access and Opcodes.ACC_FINAL != 0)
        val writers = n.methods.filter { m -> m.instructions.any { it is FieldInsnNode && it.opcode == Opcodes.PUTFIELD && it.name == "userPropertiesFuture" } }.map { it.name }
        assertEquals(listOf("<init>"), writers)
        val up = n.methods.single { it.name == "userProperties" }
        assertTrue(up.instructions.any { it is MethodInsnNode && it.name == "join" }, "userProperties joins the future")
        val tf = n.methods.single { it.name == "isTextFilteringEnabled" }
        assertEquals(1, tf.instructions.count { it is MethodInsnNode && it.name == "userProperties" }, "the redirect's single target")
    }

    @Test
    fun wired() {
        assertTrue("\"MinecraftTextFilterMemoMixin\"" in Files.readString(Path.of("src/resources/aeterna.mixins.json")))
        assertTrue("BooleanSetting(\"Head Skin Memo\", true" in Files.readString(Path.of("src/performance/AeternaModule.kt")))
    }
}
