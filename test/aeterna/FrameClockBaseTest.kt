package io.github.aeterna

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// 1210 SwingTrace: Util.getNanos() is the render backend's clock on 26.3 (Minecraft installs RenderSystem.initBackendSystem()'s
// time source), ~133,037 s off System.nanoTime. FrameClock's frame start is the EC event base (System.nanoTime); vanilla's value is
// kept apart. Mixing them froze every SwingClock swing at 0 and kept Render Time glides from running.
class FrameClockBaseTest {
    @Test
    fun frameStartIsOnTheEventBase() {
        val before = System.nanoTime()
        FrameClock.frameStarted(42L)
        val after = System.nanoTime()
        assertTrue(FrameClock.frameStartNs() in before..after)
        assertEquals(42L, FrameClock.gameFrameStartNs())
    }

    @Test
    fun vanillaInstallsTheBackendClockAsUtilsTimeSource() {
        val mc = org.objectweb.asm.tree.ClassNode().also { n ->
            javaClass.classLoader.getResourceAsStream("net/minecraft/client/Minecraft.class")!!.use { org.objectweb.asm.ClassReader(it.readBytes()).accept(n, 0) }
        }
        val calls = mc.methods.single { it.name == "<init>" }.instructions.toArray().filterIsInstance<org.objectweb.asm.tree.MethodInsnNode>().map { it.owner + "." + it.name }
        val i = calls.indexOf("net/minecraft/util/Util.setTimeSource")
        assertTrue(i > 0 && calls[i - 1] == "com/mojang/blaze3d/systems/RenderSystem.initBackendSystem", calls.toString())
    }

    @Test
    fun everyEventRelativeConsumerStampsWithNanoTime() {
        // the event stamps compared with FrameClock.frameStartNs must be System.nanoTime, never Util.getNanos
        for (f in listOf("src/aeterna/latency/SwingClock.java", "src/aeterna/latency/SwingTrace.java", "src/aeterna/MobInterpolation.java",
            "src/aeterna/mixin/SwingStateClockMixin.java", "src/render/ItemAnimations.kt",
            "src/aeterna/latency/DeathClock.java", "src/aeterna/mixin/LivingEntityDeathClockMixin.java",
            "src/aeterna/mixin/AbstractInterpolationHandlerMixin.java", "src/adm/features/impl/render/ZoomEase.kt")) {
            assertTrue("Util.getNanos" !in Files.readString(Path.of(f)), f)
        }
    }
}
