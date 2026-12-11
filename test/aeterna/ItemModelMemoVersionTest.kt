package io.github.aeterna

import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * ItemModelMemo's identity fast path ("same stack object + same count") must also require an unchanged component version: a
 * stack whose components are edited in place (same object) has to go through the full ItemStack.matches comparison, else the
 * memo keeps a stale leaf.
 */
class ItemModelMemoVersionTest {
    @Test
    fun identityHitNeedsSameObjectCountAndComponentVersion() {
        assertTrue(ItemModelMemo.identityHit(true, 3, 3, 7, 7))
        assertFalse(ItemModelMemo.identityHit(true, 3, 3, 8, 7), "in-place component edit")
        assertFalse(ItemModelMemo.identityHit(true, 2, 3, 7, 7), "count changed")
        assertFalse(ItemModelMemo.identityHit(false, 3, 3, 7, 7), "other stack object")
        assertFalse(ItemModelMemo.identityHit(true, 3, 3, -1, -1), "unknown version never takes the fast path")
    }

    private fun node(internal: String): ClassNode = ClassNode().also {
        val bytes = javaClass.classLoader.getResourceAsStream("$internal.class")
        assertNotNull(bytes, "$internal not on the test classpath")
        ClassReader(bytes.readBytes()).accept(it, ClassReader.SKIP_FRAMES)
    }

    @Test
    fun updateUsesTheVersionedIdentityCheck() {
        val memo = node("io/github/aeterna/ItemModelMemo")
        fun called(name: String) = memo.methods.filter { it.name == name }.flatMap { m -> m.instructions.toArray().filterIsInstance<MethodInsnNode>().filter { it.owner == "io/github/aeterna/ItemModelMemo" || it.owner == "io/github/aeterna/ItemRoots" }.map { it.name } }
        assertTrue("componentVersion" in called("resolve") && "sameStack" in called("resolve"), "resolve() must compare stacks with the versioned check")
        assertTrue("identityHit" in called("sameStack"), "sameStack() must gate the identity fast path on the component version")
    }

    @Test
    fun everyComponentMutatorBumpsTheVersion() {
        // PatchedDataComponentMapMixin bumps at ensureMapOwnership HEAD; every public mutator must call it (26.3 bytecode)
        val map = node("net/minecraft/core/component/PatchedDataComponentMap")
        for (name in listOf("set", "remove", "applyPatch", "restorePatch", "clearPatch", "setAll")) {
            val ms = map.methods.filter { it.name == name && (it.access and org.objectweb.asm.Opcodes.ACC_SYNTHETIC) == 0 }
            assertTrue(ms.isNotEmpty(), "PatchedDataComponentMap.$name missing")
            for (m in ms) {
                val direct = m.instructions.toArray().filterIsInstance<MethodInsnNode>().any { it.name == "ensureMapOwnership" || it.name == "applyPatch" || it.name == "set" || it.name == "remove" ||
                    (it.owner == "net/minecraft/core/component/TypedDataComponent" && it.name == "applyTo") } // applyTo = map.set
                assertTrue(direct, "PatchedDataComponentMap.$name${m.desc} no longer reaches ensureMapOwnership")
            }
        }
    }
}
