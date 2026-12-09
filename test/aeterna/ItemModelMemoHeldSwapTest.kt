package io.github.aeterna

import net.minecraft.SharedConstants
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.data.registries.VanillaRegistries
import net.minecraft.network.chat.Component
import net.minecraft.server.Bootstrap
import net.minecraft.world.item.ItemDisplayContext
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A teammate swapping Terminator -> blade -> Terminator: the blade is stack-only, so vanilla resolves it into the same render
 * state and the memo's Terminator record must be forgotten; otherwise the Terminator matches the stale record and the state,
 * still holding the blade, is reused.
 */
class ItemModelMemoHeldSwapTest {
    @BeforeTest fun boot() {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(VanillaRegistries.createWorldLookup()).forEach { it.apply() }
    }

    private val select = Any()
    private val bowLeaf = Any()
    private val ctx = ItemDisplayContext.THIRD_PERSON_RIGHT_HAND

    private fun terminator() = ItemStack(Items.BOW).also { it.set(DataComponents.CUSTOM_NAME, Component.literal("Terminator")) }

    @Test fun swapBackToTheMemoItemIsResolvedAgain() {
        val path = arrayOf<Any?>(select, bowLeaf)
        val rec = ItemModelMemo.Record()
        val term = terminator()
        ItemModelMemo.remember(rec, path, 2, term, false, -1, ctx)
        assertTrue(ItemModelMemo.matches(rec, path, 2, ctx, ctx, terminator(), -1), "the same Terminator reuses the memo")

        // blade: not a memo tree, vanilla resolves it into the state -> the update path that returned false forgets the record
        rec.forget()
        assertFalse(ItemModelMemo.matches(rec, path, 2, ctx, ctx, terminator(), -1), "Terminator after the blade must be resolved, not reused")
        assertFalse(ItemModelMemo.matches(rec, path, 2, ctx, ctx, term, -1), "not even the same stack object")
    }

    private fun node(internal: String): ClassNode = ClassNode().also {
        val bytes = javaClass.classLoader.getResourceAsStream("$internal.class")
        assertNotNull(bytes, internal)
        ClassReader(bytes.readBytes()).accept(it, ClassReader.SKIP_FRAMES)
    }

    private fun calls(c: ClassNode, method: String) =
        c.methods.filter { it.name.contains(method) }.flatMap { m -> m.instructions.toArray().filterIsInstance<MethodInsnNode>().map { it.owner.substringAfterLast('/') + "." + it.name } }

    @Test fun everyNonMemoPathForgetsTheRecord() {
        assertTrue("ItemModelMemo.forget" in calls(node("io/github/aeterna/ItemModelMemo"), "update"), "update() returning false must forget the record")
        for (mixin in listOf("ArmedItemModelCacheMixin", "LivingItemModelCacheMixin")) {
            val called = calls(node("io/github/aeterna/mixin/$mixin"), "aeterna\$")
            assertTrue("ItemModelMemo.bypass" in called, "$mixin: caching off must forget the memo before vanilla resolves")
        }
    }
}
