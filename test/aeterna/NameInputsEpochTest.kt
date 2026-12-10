package io.github.aeterna

import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

// Name-tag team and distance attributes are read once per (client tick, packets handled), not every frame.
class NameInputsEpochTest {
    private fun node(name: String) = ClassNode().also {
        ClassReader(javaClass.classLoader.getResourceAsStream(name.replace('.', '/') + ".class")!!.readBytes()).accept(it, 0)
    }

    private fun MethodNode.callNames() = instructions.toArray().filterIsInstance<MethodInsnNode>().map { it.name }

    @Test
    fun perFrameNamePathsReadTheEpochInputs() {
        val rsc = node("io.github.aeterna.RenderStateCache")
        for (name in listOf("nameTagsDue", "poseNameTagsDue")) {
            val calls = rsc.methods.first { it.name == name }.callNames()
            assertTrue("getTeam" !in calls && "getAttributeValue" !in calls, "$name: $calls")
        }
        assertTrue("readNameInputs" in rsc.methods.first { it.name == "poseNameTagsDue" }.callNames())
        assertTrue("readNameInputs" in rsc.methods.first { it.name == "nameTagsDue" }.callNames())
        val read = rsc.methods.first { it.name == "readNameInputs" }
        assertTrue("now" in read.callNames())
        assertTrue(read.instructions.toArray().any { it is FieldInsnNode && it.owner == "io/github/aeterna/gui/HudVersions" && it.name == "packets" })
    }

    @Test
    fun keyMovesWithTickOrPacket() {
        val k = RenderStateCache.nameInputsKey(10L, 5)
        assertEquals(k, RenderStateCache.nameInputsKey(10L, 5))
        assertNotEquals(k, RenderStateCache.nameInputsKey(11L, 5))
        assertNotEquals(k, RenderStateCache.nameInputsKey(10L, 6))
        assertNotEquals(RenderStateCache.nameInputsKey(0L, -1), RenderStateCache.nameInputsKey(1L, 0))
        assertNotEquals(Long.MIN_VALUE, RenderStateCache.nameInputsKey(0L, 0))
    }
}
