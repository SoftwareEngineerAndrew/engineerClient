package io.github.aeterna.latency

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.LdcInsnNode

// L13: pins vanilla's 100 ms ease in getProgress and keeps Instant Boss Bar opt-in
class InstantBossBarTest {
    @Test
    fun vanillaEasesOverOneHundredMsAndInstantIsOptIn() {
        val n = ClassNode()
        javaClass.classLoader.getResourceAsStream("net/minecraft/client/gui/components/LerpingBossEvent.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) }
        val ldc = n.methods.single { it.name == "getProgress" }.instructions.filterIsInstance<LdcInsnNode>().map { it.cst }
        assertEquals(listOf<Any>(100.0f), ldc)
        assertFalse(InstantBossBar.enabled, "default off: the ease is visible")
        assertTrue("BooleanSetting(\"Instant Boss Bar\", false" in Files.readString(Path.of("src/performance/AeternaModule.kt")))
        assertTrue("\"LerpingBossEventInstantMixin\"" in Files.readString(Path.of("src/resources/aeterna.mixins.json")))
    }
}
