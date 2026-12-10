package com.engineerclient.terminals

import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Owner decision: Open GUI Instantly keeps releasing keys early by default; "Hold Keys Until Server Opens" (off) keeps them held until
// Hypixel's own window opens, as vanilla.
class InstantGuiHoldKeysTest {
    @Test fun setScreenReleasesKeysExactlyOnce() {
        val bytes = javaClass.classLoader.getResourceAsStream("net/minecraft/client/gui/Gui.class")!!.use { it.readBytes() }
        val node = ClassNode().also { ClassReader(bytes).accept(it, 0) }
        val set = node.methods.single { it.name == "setScreen" && it.desc == "(Lnet/minecraft/client/gui/screens/Screen;)V" }
        val calls = set.instructions.filterIsInstance<MethodInsnNode>().count { it.owner == "net/minecraft/client/KeyMapping" && it.name == "releaseAll" }
        assertEquals(1, calls, "InstantGuiHoldKeysMixin wraps setScreen's one releaseAll call")
    }

    @Test fun theWaitScreenKeepsTheHeldStateInStepWithTheKeys() {
        val mixin = Files.readString(Path.of("src/mixin/InstantGuiHoldKeysMixin.java"))
        assertTrue("KeyMapping;releaseAll()V" in mixin && "InstantGui.holdsKeys(screen)" in mixin)
        assertTrue("\"InstantGuiHoldKeysMixin\"" in Files.readString(Path.of("src/resources/engineerclient.mixins.json")))
        val gui = Files.readString(Path.of("src/terminals/InstantGui.kt"))
        for (s in listOf("KeyMapping.set(InputConstants.getKey(event), true)", "KeyMapping.set(InputConstants.getKey(event), false)",
            "KeyMapping.set(InputConstants.Type.MOUSE.getOrCreate(event.button()), true)",
            "KeyMapping.set(InputConstants.Type.MOUSE.getOrCreate(event.button()), false)")) {
            assertTrue(s in gui, "missing: $s")
        }
        assertTrue("WaitScreen(Terminals.instantHoldKeys)" in gui, "read once when the screen opens")
        val t = Files.readString(Path.of("src/terminals/Terminals.kt"))
        assertTrue(Regex("""BooleanSetting\("Hold Keys Until Server Opens", false""").containsMatchIn(t), "default: early release")
    }
}
