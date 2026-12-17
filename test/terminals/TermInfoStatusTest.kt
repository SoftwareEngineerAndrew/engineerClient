package com.engineerclient.terminals

import com.engineerclient.practice.TermInfo
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TermInfoStatusTest {
    @BeforeEach
    fun setUp() {
        TermInfo.simStart(0)
        P3Progress.reset()
    }

    @AfterEach
    fun tearDown() {
        TermInfo.simStart(0)
        P3Progress.reset()
    }

    @Test
    fun idleReturnsNullAndZeroHashes() {
        assertFalse(TermInfo.isActive())
        assertNull(TermInfo.sectionInfo())
        assertEquals(0L, TermInfo.infoHash())
        assertEquals(0L, TermInfo.progressHash(true))
        assertEquals(0L, TermStatus.infoHash(true))
        assertEquals(0L, TermStatus.sectionHash(true))
        assertEquals(0L, TermStatus.progressHash(enabled = true, colorProgress = true))
    }

    @Test
    fun activeSectionProvidesInfoAndNonZeroHashes() {
        P3Progress.Start.postAndCatch()

        assertTrue(TermInfo.isActive())
        val info = assertNotNull(TermInfo.sectionInfo())
        assertEquals(1, info.section)
        assertEquals(0, info.levers)
        assertEquals(0, info.terminals)
        assertEquals(4, info.terminalsNeeded)
        assertFalse(info.device)
        assertFalse(info.gate)

        assertNotEquals(0L, TermInfo.infoHash())
        assertNotEquals(0L, TermStatus.infoHash(true))
        assertEquals(1L, TermStatus.sectionHash(true))
        assertNotEquals(0L, TermStatus.progressHash(enabled = true, colorProgress = true))
    }

    @Test
    fun taskGateSectionTransitionsAndCoreUpdateInfoAndHashes() {
        P3Progress.Start.postAndCatch()
        val s1StartInfoHash = TermStatus.infoHash(true)
        val s1StartProgressHash = TermStatus.progressHash(enabled = true, colorProgress = true)

        val termTask = P3Progress.parse("Player_1 activated a terminal! (1/7)")!!
        P3Progress.Done(termTask).postAndCatch()
        val afterTerm = assertNotNull(TermInfo.sectionInfo())
        assertEquals(1, afterTerm.terminals)
        assertEquals(0, afterTerm.levers)
        assertFalse(afterTerm.device)
        assertNotEquals(s1StartInfoHash, TermStatus.infoHash(true))
        assertNotEquals(s1StartProgressHash, TermStatus.progressHash(enabled = true, colorProgress = true))

        val leverTask = P3Progress.parse("Player_1 activated a lever! (2/7)")!!
        P3Progress.Done(leverTask).postAndCatch()
        val deviceTask = P3Progress.parse("Player_1 completed a device! (3/7)")!!
        P3Progress.Done(deviceTask).postAndCatch()
        val beforeGate = assertNotNull(TermInfo.sectionInfo())
        assertEquals(1, beforeGate.terminals)
        assertEquals(1, beforeGate.levers)
        assertTrue(beforeGate.device)
        assertFalse(beforeGate.gate)

        val beforeGateHash = TermStatus.infoHash(true)
        P3Progress.Gate.postAndCatch()
        val afterGate = assertNotNull(TermInfo.sectionInfo())
        assertTrue(afterGate.gate)
        assertNotEquals(beforeGateHash, TermStatus.infoHash(true))

        // Section 2 needs 5 terminals and gate starts down=false again.
        P3Progress.simStart(2)
        P3Progress.SectionEnd(1).postAndCatch()
        val s2 = assertNotNull(TermInfo.sectionInfo())
        assertEquals(2, s2.section)
        assertEquals(5, s2.terminalsNeeded)
        assertEquals(0, s2.terminals)
        assertEquals(0, s2.levers)
        assertFalse(s2.device)
        assertFalse(s2.gate)
        assertEquals(2L, TermStatus.sectionHash(true))

        // Section 4 has gate already down (gate == true).
        TermInfo.simStart(4)
        val s4 = assertNotNull(TermInfo.sectionInfo())
        assertEquals(4, s4.section)
        assertEquals(4, s4.terminalsNeeded)
        assertTrue(s4.gate)
        assertEquals(4L, TermStatus.sectionHash(true))
        assertNotEquals(0L, TermStatus.infoHash(true))

        // Core open ends active section and zeroes hashes.
        P3Progress.Core.postAndCatch()
        assertFalse(TermInfo.isActive())
        assertNull(TermInfo.sectionInfo())
        assertEquals(0L, TermInfo.infoHash())
        assertEquals(0L, TermStatus.infoHash(true))
        assertEquals(0L, TermStatus.sectionHash(true))
        assertEquals(0L, TermStatus.progressHash(enabled = true, colorProgress = true))
    }

    @Test
    fun moduleDisabledReturnsZeroHashes() {
        P3Progress.Start.postAndCatch()
        assertNotEquals(0L, TermStatus.infoHash(true))
        assertNotEquals(0L, TermStatus.sectionHash(true))
        assertNotEquals(0L, TermStatus.progressHash(enabled = true, colorProgress = true))

        assertEquals(0L, TermStatus.infoHash(false))
        assertEquals(0L, TermStatus.sectionHash(false))
        assertEquals(0L, TermStatus.progressHash(enabled = false, colorProgress = true))
    }

    @Test
    fun simStartPopulatesAndResetsTermStatus() {
        TermInfo.simStart(2)
        assertTrue(TermInfo.isActive())
        val info = assertNotNull(TermInfo.sectionInfo())
        assertEquals(2, info.section)
        assertEquals(5, info.terminalsNeeded)
        assertNotEquals(0L, TermStatus.infoHash(true))
        assertEquals(2L, TermStatus.sectionHash(true))
        assertNotEquals(0L, TermStatus.progressHash(enabled = true, colorProgress = true))

        TermInfo.simStart(0)
        assertFalse(TermInfo.isActive())
        assertNull(TermInfo.sectionInfo())
        assertEquals(0L, TermStatus.infoHash(true))
    }

    @Test
    fun statusHudsDoNotGateOnEnableStatusOrInBossFlag() {
        val termStatusBytes = loadClass("com/engineerclient/terminals/TermStatus.class")
        val node = ClassNode().also { ClassReader(termStatusBytes).accept(it, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES) }
        val hudMethods = setOf("drawInfo", "drawSection", "drawProgress", "infoHash", "sectionHash", "progressHash")
        for (m in node.methods) {
            if (m.name !in hudMethods) continue
            val calls = m.instructions.filterIsInstance<MethodInsnNode>().map { "${it.owner}.${it.name}" }
            assertFalse(
                "com/engineerclient/terminals/TerminalSection.getStatusOn" in calls,
                "${m.name} must not gate on Enable Status (statusOn)",
            )
            assertFalse(
                "com/adm/utils/skyblock/dungeon/DungeonUtils.getInBoss" in calls,
                "${m.name} must not gate on DungeonUtils.inBoss (breaks P3 Sim & late joins)",
            )
        }

        // Public 0-arg hashes must delegate using TerminalSection.enabled, not statusOn.
        for (name in listOf("infoHash", "sectionHash", "progressHash")) {
            val zeroArg = node.methods.first { it.name == name && it.desc == "()J" }
            val calls = zeroArg.instructions.filterIsInstance<MethodInsnNode>().map { "${it.owner}.${it.name}" }
            assertTrue(
                "com/engineerclient/terminals/TerminalSection.getEnabled" in calls,
                "$name() must read TerminalSection.enabled",
            )
        }
    }

    @Test
    fun phaseGuardsAllowP3SimAndF7BossPhase() {
        val p3ProgressNode = ClassNode().also {
            ClassReader(loadClass("com/engineerclient/terminals/P3Progress.class")).accept(it, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        }
        val lineCalls = p3ProgressNode.methods.first { it.name == "line" }
            .instructions.filterIsInstance<MethodInsnNode>().map { "${it.owner}.${it.name}" }
        assertTrue("com/engineerclient/p3sim/P3Sim.getInSim" in lineCalls, "P3Progress.line must allow P3Sim.inSim")
        assertTrue("com/engineerclient/dungeon/F7Boss.getPhase" in lineCalls, "P3Progress.line must check F7Boss.phase")

        val sectionNode = ClassNode().also {
            ClassReader(loadClass("com/engineerclient/terminals/TerminalSection.class")).accept(it, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        }
        val inBossCalls = sectionNode.methods.first { it.name == "inBossOrSim" }
            .instructions.filterIsInstance<MethodInsnNode>().map { "${it.owner}.${it.name}" }
        assertTrue("com/engineerclient/dungeon/F7Boss.getPhase" in inBossCalls, "inBossOrSim must check F7Boss.phase")
        assertTrue("com/engineerclient/practice/TermInfo.isActive" in inBossCalls, "inBossOrSim must check TermInfo.isActive()")
    }

    private fun loadClass(relPath: String): ByteArray {
        val dirs = System.getProperty("java.class.path").split(File.pathSeparator).map(::File).filter { it.isDirectory }
        return dirs.asSequence().map { File(it, relPath) }.first { it.isFile }.readBytes()
    }

    companion object {
        private var origLocalSim: (() -> Boolean)? = null
        private var origInSim: (() -> Boolean)? = null

        @JvmStatic
        @BeforeAll
        fun initTermInfo() {
            origLocalSim = TermInfo.localSimProvider
            origInSim = TermInfo.inSimProvider
            TermInfo.localSimProvider = { false }
            TermInfo.inSimProvider = { false }
            TermInfo.init()
        }

        @JvmStatic
        @AfterAll
        fun restoreProviders() {
            origLocalSim?.let { TermInfo.localSimProvider = it }
            origInSim?.let { TermInfo.inSimProvider = it }
        }
    }
}
