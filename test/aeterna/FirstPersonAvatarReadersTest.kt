package io.github.aeterna

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode

// Q06: FirstPersonAvatar fills only the AvatarRenderState fields first-person rendering reads. Pins that set against 26.3's bytecode:
// a reader gaining a field (an MC update, or a new consumer) fails here instead of drawing a default value.
class FirstPersonAvatarReadersTest {
    private val filled = setOf(
        "skin", "entityType", "isInvisible", "lightCoords", "mainArm", "currentSwing", "swingAnimation", "isUsingItem", "useItemHand", "xRot",
        "showLeftSleeve", "showRightSleeve", "isSpectator", "isAutoSpinAttack", "ticksSinceKineticHitFeedback",
    )
    private val stateClasses = setOf(
        "net/minecraft/client/renderer/entity/state/AvatarRenderState",
        "net/minecraft/client/renderer/entity/state/HumanoidRenderState",
        "net/minecraft/client/renderer/entity/state/ArmedEntityRenderState",
        "net/minecraft/client/renderer/entity/state/LivingEntityRenderState",
        "net/minecraft/client/renderer/entity/state/EntityRenderState",
    )

    private fun node(name: String) = ClassNode().also { n ->
        javaClass.classLoader.getResourceAsStream("$name.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) }
    }

    private fun reads(cls: String, method: String? = null): Set<String> = node(cls).methods
        .filter { method == null || it.name == method }
        .flatMap { m -> m.instructions.toArray().filterIsInstance<FieldInsnNode>() }
        .filter { it.opcode == Opcodes.GETFIELD && it.owner in stateClasses }
        .map { it.name }
        .toSet()

    @Test
    fun firstPersonReadersReadOnlyFilledFields() {
        val hands = reads("net/minecraft/client/renderer/FirstPersonHandsAndItemsRenderer")
        val screen = reads("net/minecraft/client/renderer/ScreenEffectRenderer")
        val dispatcher = reads("net/minecraft/client/renderer/entity/EntityRenderDispatcher", "getRenderer")
        val all = hands + screen + dispatcher
        assertTrue(filled.containsAll(all), "unfilled fields read in first person: ${all - filled}")
        // every filled field is read by someone, so a field dropped by a reader shows up here too
        assertEquals(filled, all, "filled but never read: ${filled - all}")
    }

    @Test
    fun levelExtractorItselfNeverReadsTheAvatarState() {
        val le = node("net/minecraft/client/renderer/extract/LevelExtractor")
        val readers = le.methods.filter { m ->
            m.instructions.toArray().any { it is FieldInsnNode && it.opcode == Opcodes.GETFIELD && it.name == "avatarRenderState" }
        }
        assertTrue(readers.isEmpty(), "LevelExtractor reads avatarRenderState in ${readers.map { it.name }}")
    }
}
