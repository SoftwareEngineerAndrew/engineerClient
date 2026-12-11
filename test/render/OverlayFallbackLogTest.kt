package com.engineerclient.render

import io.github.aeterna.gpu.OverlayGpuBatchManager
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.IntInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// 2c: Sorted Translucent switched off is a switch (sortOff), not the classicSort inability; [Overlay][Fallback] is one line per
// cause, not per frame. Bytecode checks so WorldOverlays (a Module) is never initialised headlessly.
class OverlayFallbackLogTest {
    private fun node(internal: String): ClassNode {
        val n = ClassNode()
        javaClass.classLoader.getResourceAsStream("$internal.class")!!.use { ClassReader(it).accept(n, ClassReader.SKIP_FRAMES) }
        return n
    }

    private fun method(c: ClassNode, name: String): MethodNode = c.methods.single { it.name == name }

    private fun calls(m: MethodNode): Set<String> = m.instructions.toArray().filterIsInstance<MethodInsnNode>().map { it.name }.toSet()

    @Test
    fun refusalTableHasSortOff() {
        assertEquals(OverlayGpuBatchManager.REASON_COUNT, OverlayGpuBatchManager.REFUSAL_NAMES.size)
        assertEquals("sortOff", OverlayGpuBatchManager.REFUSAL_NAMES[OverlayGpuBatchManager.R_SORT_OFF])
        assertEquals("classicSort", OverlayGpuBatchManager.REFUSAL_NAMES[OverlayGpuBatchManager.R_CLASSIC_SORT])
        // WorldOverlays' per-layer bitmask holds every fallback code: REASON_COUNT + 8 own codes must fit a Long
        assertTrue(OverlayGpuBatchManager.REASON_COUNT + 8 <= 64)
    }

    @Test
    fun switchedOffSortIsNotClassicSort() {
        // resolveVariants: the !sortedTranslucent arm stores R_SORT_OFF and returns before any R_CLASSIC_SORT store
        val resolve = method(node("io/github/aeterna/gpu/OverlayGpuBatchManager"), "resolveVariants")
        val insns = resolve.instructions.toArray().filter { it.opcode >= 0 }
        val sortedRead = insns.indexOfFirst { it is FieldInsnNode && it.name == "sortedTranslucent" }
        assertTrue(sortedRead >= 0)
        val store = (sortedRead until insns.size).first { (insns[it] as? FieldInsnNode)?.let { f -> f.opcode == Opcodes.PUTFIELD } == true }
        assertEquals("staticRefusal", (insns[store] as FieldInsnNode).name)
        assertEquals(OverlayGpuBatchManager.R_SORT_OFF, (insns[store - 1] as IntInsnNode).operand, "switched off -> sortOff")
        assertTrue(calls(resolve).contains("classicSortTrip"), "structural classicSort is a tripwire")
    }

    @Test
    fun fallbackLogIsOncePerCause() {
        val wo = node("com/engineerclient/render/overlay/WorldOverlays")
        for (name in listOf("noteCpu", "noteInstanceCpu")) {
            val c = calls(method(wo, name))
            assertTrue("firstOfCause" in c && "logFallback" in c, "$name gates its log on the per-cause bitmask: $c")
            assertTrue("logAllowed" !in c, "$name no longer logs per frame under the per-second budget")
        }
    }
}
