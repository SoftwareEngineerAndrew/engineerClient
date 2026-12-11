package io.github.aeterna.latency

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode

// L06: the death tilt from the health sync. Pins vanilla's drawn deathTime (deathTime + partial when > 0; red tint on deathTime > 0).
class DeathClockTest {
    @Test
    fun vanillaDrawsDeathTimePlusPartialAndTintsOnIt() {
        val n = ClassNode()
        javaClass.classLoader.getResourceAsStream("net/minecraft/client/renderer/entity/LivingEntityRenderer.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) }
        val ex = n.methods.filter { it.name == "extractRenderState" }.flatMap { m -> m.instructions.filterIsInstance<FieldInsnNode>().map { it.name } }
        assertTrue("deathTime" in ex && "hasRedOverlay" in ex)
    }

    @Test
    fun drawnDeathTimeIsTheSameCurveEarlier() {
        // before vanilla's first death tick: vanilla 0, the clock 1 + elapsed (the tilt formula is 0 at 1)
        assertEquals(1.0f, DeathClock.deathTime(0f, 0.0), 1e-6f)
        assertEquals(1.6f, DeathClock.deathTime(0f, 0.6), 1e-6f)
        // after it: vanilla's deathTime + partial trails the clock by the anchor's phase; never drawn behind vanilla
        assertEquals(2.6f, DeathClock.deathTime(2.2f, 1.6), 1e-6f)
        assertEquals(5.0f, DeathClock.deathTime(5.0f, 1.0), 1e-6f)
    }

    @Test
    fun wired() {
        val ex = Files.readString(Path.of("src/aeterna/mixin/LevelExtractorMixin.java"))
        assertEquals(2, Regex("DeathClock.onAfterExtract").findAll(ex).count(), "fresh and reused states")
        assertTrue("\"LivingEntityDeathClockMixin\"" in Files.readString(Path.of("src/resources/aeterna.mixins.json")))
        assertEquals(DeathClock.COUNTERS.size, DeathClock.counters().size)
    }
}
