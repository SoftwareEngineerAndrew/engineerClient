package io.github.aeterna

import net.minecraft.network.chat.Component
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

// Replay audit B4: a cached name-tag width never outlives an in-place edit of the component it was measured from.
class TextWidthMutationTest {
    @Test fun anObservedEditMeasuresEveryCachedWidthAgain() {
        val name = Component.literal("Wither Skeleton")
        TextLayoutCache.putWidth(name, 84)
        assertEquals(84, TextLayoutCache.slotWidth(name))
        val misses = TextLayoutCache.widthEpochMisses
        TextLayoutCache.observedComponentMutated()
        assertEquals(-1, TextLayoutCache.slotWidth(name), "edited since measured: measure again")
        assertEquals(misses + 1, TextLayoutCache.widthEpochMisses)
        TextLayoutCache.putWidth(name, 90)
        assertEquals(90, TextLayoutCache.slotWidth(name))
    }

    // the mixin side: both in-place mutators report an edit, only for observed components (one field read otherwise)
    @Test fun bothMutatorsReportEditsOfObservedComponents() {
        val node = ClassNode().also {
            val bytes = javaClass.classLoader.getResourceAsStream("io/github/aeterna/mixin/MutableComponentMixin.class")
            assertNotNull(bytes)
            ClassReader(bytes.readBytes()).accept(it, ClassReader.SKIP_FRAMES)
        }
        val targets = mutableSetOf<String>()
        for (m in node.methods) {
            val ann = m.visibleAnnotations.orEmpty().firstOrNull { it.desc == "Lorg/spongepowered/asm/mixin/injection/ModifyVariable;" } ?: continue
            @Suppress("UNCHECKED_CAST")
            val method = (ann.values[ann.values.indexOf("method") + 1] as List<String>).single()
            assertTrue(m.instructions.toArray().filterIsInstance<MethodInsnNode>().any { it.name == "observedComponentMutated" }, method)
            assertTrue(m.instructions.toArray().any { it is org.objectweb.asm.tree.FieldInsnNode && it.name == "aeterna\$observed" }, "$method: gated on observed")
            targets += method
        }
        assertEquals(setOf("setStyle", "append(Lnet/minecraft/network/chat/Component;)Lnet/minecraft/network/chat/MutableComponent;"), targets)
    }
}
