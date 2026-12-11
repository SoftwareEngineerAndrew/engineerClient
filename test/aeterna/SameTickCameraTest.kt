package io.github.aeterna

import io.github.aeterna.latency.SameTickCamera
import net.minecraft.client.Camera
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode

// L20: vanilla steps the camera's eye height before the player's pose updates in the same tick, so every sneak shows 50 ms late.
// SameTickCamera defers GameRenderer.tick's Camera.tick to right after ClientLevel.tickEntities. These pin the vanilla order that
// makes the move safe (nothing but profiler labels runs between the two calls) and the defer / run / miss bookkeeping.
class SameTickCameraTest {
    private fun node(name: String) = ClassNode().also { n ->
        javaClass.classLoader.getResourceAsStream("$name.class")!!.use { ClassReader(it.readBytes()).accept(n, ClassReader.SKIP_FRAMES) }
    }

    private fun calls(cls: String, method: String) = node(cls).methods.single { it.name == method && it.desc == "()V" }
        .instructions.filterIsInstance<MethodInsnNode>().map { "${it.owner}.${it.name}" }

    @Test
    fun vanillaRunsTickEntitiesRightAfterGameRendererTick() {
        val tick = calls("net/minecraft/client/Minecraft", "tick")
        val gr = tick.indexOf("net/minecraft/client/renderer/GameRenderer.tick")
        val ents = tick.indexOf("net/minecraft/client/multiplayer/ClientLevel.tickEntities")
        assertTrue(gr in 0 until ents, "GameRenderer.tick before tickEntities: $gr, $ents")
        val between = tick.subList(gr + 1, ents).filterNot { it.startsWith("net/minecraft/util/profiling/ProfilerFiller.") }
        assertEquals(emptyList<String>(), between, "only profiler labels between them")
        assertEquals(1, calls("net/minecraft/client/renderer/GameRenderer", "tick").count { it == "net/minecraft/client/Camera.tick" })
        // the label the deferred step now runs under is "entities" (where the pose changes)
        val labels = node("net/minecraft/client/Minecraft").methods.single { it.name == "tick" && it.desc == "()V" }
            .instructions.filterIsInstance<LdcInsnNode>().map { it.cst }
        assertTrue("gameRenderer" in labels && "entities" in labels)
    }

    @Test
    fun defersRunsAfterEntitiesAndRecoversAMiss() {
        val was = SameTickCamera.enabled
        val runs = ArrayList<Camera>()
        val runner = SameTickCamera::class.java.getDeclaredField("runner").apply { isAccessible = true }
        val oldRunner = runner.get(null)
        runner.set(null, java.util.function.Consumer<Camera> { runs += it })
        try {
            val cam = Camera()
            SameTickCamera.enabled = false
            assertFalse(SameTickCamera.defer(cam, 1.62f), "off: vanilla calls it")
            SameTickCamera.enabled = true
            val d = SameTickCamera.deferred; val ran = SameTickCamera.ranAfterEntities; val missed = SameTickCamera.missed
            assertTrue(SameTickCamera.defer(cam, 1.62f))
            SameTickCamera.afterEntities()
            assertEquals(d + 1, SameTickCamera.deferred)
            assertEquals(ran + 1, SameTickCamera.ranAfterEntities)
            SameTickCamera.afterEntities()
            assertEquals(ran + 1, SameTickCamera.ranAfterEntities, "nothing pending: no second step")
            assertEquals(1, runs.size, "stepped once")
            assertTrue(SameTickCamera.defer(cam, 1.62f))
            assertTrue(SameTickCamera.defer(cam, 1.62f), "no tickEntities came: the old one runs late, the new one is deferred")
            assertEquals(missed + 1, SameTickCamera.missed)
            SameTickCamera.afterEntities()
            assertEquals(3, runs.size, "every deferred step ran exactly once")
            assertEquals(SameTickCamera.COUNTERS.size, SameTickCamera.counters().size)
            assertEquals(SameTickCamera.missed, SameTickCamera.counters()[SameTickCamera.COUNTERS.indexOf("missed")])
        } finally {
            SameTickCamera.enabled = was
            runner.set(null, oldRunner)
        }
    }
}
