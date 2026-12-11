package io.github.aeterna

import io.github.aeterna.gui.HudWaveStats
import io.github.aeterna.latency.FramePerspective
import java.nio.file.Files
import java.nio.file.Path
import net.minecraft.client.CameraType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode

// L16: F5 applied at the frame start runs vanilla's handleKeybinds step. These pin that step, the shared cycle (No Front Camera
// inside it) and the camera-overlay plan's re-key on first-person-ness.
class FramePerspectiveTest {
    private fun calls(cls: String, method: String): List<String> {
        val n = ClassNode()
        javaClass.classLoader.getResourceAsStream("$cls.class")!!.use { ClassReader(it.readBytes()).accept(n, ClassReader.SKIP_FRAMES) }
        return n.methods.single { it.name == method && it.desc == "()V" }.instructions.filterIsInstance<MethodInsnNode>().map { "${it.owner.substringAfterLast('/')}.${it.name}" }
    }

    @Test
    fun vanillaHandleKeybindsStartsWithThePerspectiveStepFramePerspectiveCopies() {
        val hk = calls("net/minecraft/client/Minecraft", "handleKeybinds")
        val firstSmooth = hk.indexOf("KeyMapping.consumeClick").let { first -> hk.subList(first + 1, hk.size).indexOf("KeyMapping.consumeClick") + first + 1 }
        assertEquals(
            listOf("KeyMapping.consumeClick", "Options.getCameraType", "Options.getCameraType", "CameraType.cycle", "Options.setCameraType",
                "CameraType.isFirstPerson", "Options.getCameraType", "CameraType.isFirstPerson", "Options.getCameraType", "CameraType.isFirstPerson",
                "Minecraft.getCameraEntity", "GameRenderer.checkEntityPostEffect"),
            hk.subList(0, firstSmooth))
        assertEquals(1, hk.count { it == "CameraType.cycle" }, "one cycle site (the WrapOperation target)")
    }

    @Test
    fun cycleSkipsTheFrontViewOnlyWhenAsked() {
        val was = FramePerspective.skipFront
        try {
            FramePerspective.skipFront = java.util.function.BooleanSupplier { false }
            assertEquals(CameraType.THIRD_PERSON_FRONT, FramePerspective.cycle(CameraType.THIRD_PERSON_BACK.cycle()))
            FramePerspective.skipFront = java.util.function.BooleanSupplier { true }
            val skipped = FramePerspective.frontSkipped
            assertEquals(CameraType.FIRST_PERSON, FramePerspective.cycle(CameraType.THIRD_PERSON_BACK.cycle()))
            assertEquals(CameraType.THIRD_PERSON_BACK, FramePerspective.cycle(CameraType.FIRST_PERSON.cycle()))
            assertEquals(skipped + 1, FramePerspective.frontSkipped)
        } finally {
            FramePerspective.skipFront = was
        }
    }

    @Test
    fun wiringAndPlanReKey() {
        assertEquals(HudWaveStats.COUNT, HudWaveStats.NAMES.size)
        assertEquals("cameraTypeReplans", HudWaveStats.NAMES[HudWaveStats.CAMERA_TYPE_REPLANS])
        val hud = Files.readString(Path.of("src/aeterna/gui/RetainedHudCache.java"))
        assertTrue("firstPerson != lastPlanFirstPerson" in hud)
        val mixin = Files.readString(Path.of("src/aeterna/mixin/MinecraftLatencyMixin.java"))
        assertTrue("FramePerspective.beforeFrame" in mixin && "FramePerspective.cycle(original.call(type))" in mixin)
        assertTrue("FramePerspective.skipFront" in Files.readString(Path.of("src/adm/features/impl/render/Camera.kt")))
        assertEquals(FramePerspective.COUNTERS.size, FramePerspective.counters().size)
    }
}
