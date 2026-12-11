package io.github.aeterna

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import java.io.File

// Packet fidelity: Mouse Late-Latch previews the newest mouse turn on the player from GameRenderer.update to after
// GameRenderer.extract. Minecraft.pick (the crosshair target the next tick's attack / use / destroy act on) runs inside that window,
// so MinecraftLatencyMixin puts the real rotation back around that call. Pins the vanilla order and both hooks.
class MouseLateLatchPickTest {
    private fun renderFrameCalls(): List<String> {
        val n = ClassNode()
        javaClass.classLoader.getResourceAsStream("net/minecraft/client/Minecraft.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) }
        val m = n.methods.single { it.name == "renderFrame" && it.desc == "(Z)V" }
        return m.instructions.toArray().filterIsInstance<MethodInsnNode>().map { "${it.owner.substringAfterLast('/')}.${it.name}" }
    }

    @Test
    fun pickRunsInsideThePreviewWindow() {
        val calls = renderFrameCalls()
        val update = calls.indexOf("GameRenderer.update")
        val pick = calls.indexOf("Minecraft.pick")
        val extract = calls.indexOf("GameRenderer.extract")
        assertTrue(update in 0 until pick && pick < extract, "renderFrame order changed: update=$update pick=$pick extract=$extract")
        assertTrue(calls.count { it == "Minecraft.pick" } == 1, "renderFrame calls pick more than once")
    }

    @Test
    fun mixinRestoresRealRotationAroundPick() {
        val src = File("src/aeterna/mixin/MinecraftLatencyMixin.java").readText()
        val pickTarget = "target = \"Lnet/minecraft/client/Minecraft;pick(F)V\""
        assertTrue(src.contains("@At(value = \"INVOKE\", $pickTarget))") && src.contains("MouseLateLatch.suspendForPick()"), "no suspend before pick")
        assertTrue(src.contains("$pickTarget, shift = At.Shift.AFTER)") && src.contains("MouseLateLatch.resumeAfterPick()"), "no resume after pick")
    }
}
