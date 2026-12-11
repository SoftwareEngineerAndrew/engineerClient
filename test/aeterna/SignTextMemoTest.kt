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

// P26: SignText's lines can't change under a memo (final fields, written only in the constructor); the language can, so every
// resource reload bumps the epoch; the MoreCulling hook is gated to MoreCulling being present
class SignTextMemoTest {
    @Test
    fun signTextLinesAreFinalAndWrittenOnlyInTheConstructor() {
        val n = ClassNode()
        javaClass.classLoader.getResourceAsStream("net/minecraft/world/level/block/entity/SignText.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) }
        for (f in listOf("messages", "filteredMessages")) {
            assertTrue(n.fields.single { it.name == f }.access and Opcodes.ACC_FINAL != 0, f)
            val writers = n.methods.filter { m -> m.instructions.any { it is FieldInsnNode && it.opcode == Opcodes.PUTFIELD && it.name == f } }.map { it.name }
            assertEquals(listOf("<init>"), writers, f)
        }
    }

    @Test
    fun reloadBumpsTheEpochAndTheHookIsGated() {
        val e = SignTextMemo.epoch()
        SignTextMemo.invalidate()
        assertEquals(e + 1, SignTextMemo.epoch())
        assertTrue(e >= 1, "0 is reserved for 'unknown' on a fresh SignText")
        assertTrue("SignTextMemo.invalidate()" in Files.readString(Path.of("src/aeterna/mixin/LanguageInjectSignMemoMixin.java")))
        // inject is the language's only setter, so the epoch can't lag a language change (audit 2: ModelManager apply could)
        val lang = org.objectweb.asm.tree.ClassNode().also { n -> javaClass.classLoader.getResourceAsStream("net/minecraft/locale/Language.class")!!.use { org.objectweb.asm.ClassReader(it.readBytes()).accept(n, 0) } }
        val writers = lang.methods.filter { m -> m.instructions.any { it is org.objectweb.asm.tree.FieldInsnNode && it.opcode == org.objectweb.asm.Opcodes.PUTSTATIC && it.name == "instance" } }.map { it.name }.sorted()
        assertEquals(listOf("<clinit>", "inject"), writers)
        val plugin = Files.readString(Path.of("src/aeterna/mixin/AeternaMixinPlugin.java"))
        assertTrue("\"io.github.aeterna.mixin.MoreCullingSignEmptyMixin\".equals(mixinClassName)" in plugin && "return MORECULLING_SIGN_EMPTY;" in plugin)
        val mixins = Files.readString(Path.of("src/resources/aeterna.mixins.json"))
        assertTrue("\"SignTextEmptyMemoMixin\"" in mixins && "\"MoreCullingSignEmptyMixin\"" in mixins)
    }
}
