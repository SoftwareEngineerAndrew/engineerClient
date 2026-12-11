package io.github.aeterna.latency

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode

// L02: the swing read from its start event is vanilla's displayed curve, earlier by the dead tick.
class SwingClockTest {
    // vanilla LivingEntity$SwingState (javap 26.3), one swing of d ticks
    private class Vanilla(val d: Int) {
        var swing = false; var ticks = 0; var old = 0f; var anim = 0f
        fun startFresh() { swing = true; old = 0f; anim = 0f; ticks = 0 }
        fun tick() {
            old = anim
            if (swing) {
                anim = minOf(ticks.toFloat() / d, 1f)
                if (++ticks > d) { swing = false; anim = 0f }
            } else anim = 0f
        }
        fun display(pt: Float) = if (anim >= old) old + pt * (anim - old) else old + pt * (anim + 1f - old)
    }

    @Test
    fun freshSwingIsVanillasCurveOneTickEarlier() {
        for (d in listOf(6, 4, 9)) {
            val v = Vanilla(d)
            // your own swing starts in the tick, before your entity ticks (handleKeybinds @174, tickEntities @237)
            v.startFresh(); v.tick()
            val shown = ArrayList<Float>()
            for (t in 0 until d + 1) { for (s in 0 until 10) shown += v.display(s / 10f); v.tick() }
            // vanilla holds 0 for the first tick (the dead tick), then rises; the clock rises from the start
            for (i in 0 until 10) assertEquals(0f, shown[i], 1e-6f, "dead tick")
            for (i in 10 until shown.size) {
                val p = (i - 10) / 10.0
                assertEquals(shown[i], SwingClock.value(p, d.toDouble(), -1f), 1e-5f, "d=$d i=$i")
            }
            assertEquals(0f, SwingClock.value(d.toDouble(), d.toDouble(), -1f), "rest after the swing")
        }
    }

    @Test
    fun restartWrapsTheCarryToOneThenRises() {
        assertEquals(0.5f, SwingClock.value(0.0, 6.0, 0.5f), 1e-6f)
        assertEquals(0.75f, SwingClock.value(0.5, 6.0, 0.5f), 1e-6f)
        assertEquals(0f, SwingClock.value(1.0, 6.0, 0.5f), 1e-6f)
        assertEquals(0.5f, SwingClock.value(4.0, 6.0, 0.5f), 1e-6f)
        assertEquals(0f, SwingClock.value(7.0, 6.0, 0.5f), 1e-6f)
        // a restart at rest (finished or not started) is fresh: no full swing squeezed into one tick
        assertEquals(-1f, SwingClock.carryAt(6.5, 6.0, -1f))
        assertEquals(-1f, SwingClock.carryAt(0.0, 6.0, -1f))
    }

    @Test
    fun vanillaSwingStateStillHasTheFieldsTheClockReads() {
        val n = ClassNode()
        javaClass.classLoader.getResourceAsStream("net/minecraft/world/entity/LivingEntity\$SwingState.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) }
        val tick = n.methods.single { it.name == "tick" }.instructions.filterIsInstance<FieldInsnNode>().map { it.name }
        assertTrue(tick.containsAll(listOf("animation", "oldAnimation", "ticks", "currentSwing", "durationTicks")))
        assertTrue(n.methods.any { it.name == "start" && it.desc.endsWith("I)V") })
        val json = Files.readString(Path.of("src/resources/aeterna.mixins.json"))
        assertTrue("\"SwingStateClockMixin\"" in json)
        assertTrue("SwingClock.value" in Files.readString(Path.of("src/render/ItemAnimations.kt")))
        assertEquals(SwingClock.COUNTERS.size, SwingClock.counters().size)
    }
}
