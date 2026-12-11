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
        assertTrue(read.instructions.toArray().any { it is FieldInsnNode && it.owner == "io/github/aeterna/NameInputEpochs" && it.name == "team" })
        assertTrue(read.instructions.toArray().none { it is FieldInsnNode && it.owner == "io/github/aeterna/gui/HudVersions" }, "no packet-count key")
    }

    // P11: the epochs are exact only while these are the only writers of what getTeam / getAttributeValue read
    @Test
    fun epochsCoverEveryWriter() {
        val sb = node("net.minecraft.world.scores.Scoreboard")
        val writers = sb.methods.filter { m -> m.instructions.toArray().any { it is FieldInsnNode && it.name == "teamsByPlayer" } && m.callNames().any { it == "put" || it == "remove" } }.map { it.name }.sorted()
        assertEquals(listOf("addPlayerToTeam", "removePlayerFromTeam", "removePlayerTeam"), writers.distinct())
        val get = node("net.minecraft.world.entity.Entity").methods.single { it.name == "getTeam" }.callNames()
        assertEquals(listOf("level", "getScoreboard", "getScoreboardName", "getPlayersTeam"), get)
        val ai = node("net.minecraft.world.entity.ai.attributes.AttributeInstance")
        for (m in ai.methods) {
            val writesValue = m.instructions.toArray().any { it is FieldInsnNode && it.opcode == org.objectweb.asm.Opcodes.PUTFIELD && it.name == "baseValue" }
            val mutatesModifiers = m.callNames().any { it == "put" || it == "remove" || it == "clear" } && m.name != "<init>"
            if (m.name == "<init>" || m.name == "setDirty" || m.name == "getValue") continue
            if (writesValue || mutatesModifiers) assertTrue("setDirty" in m.callNames() || m.callNames().any { it == "addModifier" || it == "removeModifier" }, "${m.name} changes a value without setDirty")
        }
    }

    // audit 4: TamableAnimal.getTeam follows the root owner being loaded, which no scoreboard writer signals: an overriding
    // getTeam is read live, Entity's own is keyed by the team epoch
    @Test
    fun overridingGetTeamIsNotKeyedByTheScoreboardEpoch() {
        val loader = javaClass.classLoader
        fun cls(n: String) = Class.forName(n, false, loader)
        assertTrue(!NameInputEpochs.teamIsScoreboardOnly(cls("net.minecraft.world.entity.TamableAnimal")))
        assertTrue(NameInputEpochs.teamIsScoreboardOnly(cls("net.minecraft.world.entity.Entity")))
        assertTrue(NameInputEpochs.teamIsScoreboardOnly(cls("net.minecraft.world.entity.LivingEntity")))
        val src = java.nio.file.Files.readString(java.nio.file.Path.of("src/aeterna/RenderStateCache.java"))
        val body = src.substringAfter("static void readNameInputs(").substringBefore("\n   }")
        assertTrue("teamIsScoreboardOnly(entity.getClass())" in body && "if (!scoreboardTeam)" in body, body)
    }
}
