package io.github.aeterna.latency

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode

// L04: the item name popup starts on the frame of the switch. Pins vanilla Hud.tick's highlight step and the frame decision.
class ItemNamePopupTest {
    @Test
    fun vanillaTickHighlightStepIsTheOneMirrored() {
        val n = ClassNode()
        javaClass.classLoader.getResourceAsStream("net/minecraft/client/gui/Hud.class")!!.use { ClassReader(it.readBytes()).accept(n, ClassReader.SKIP_FRAMES) }
        val calls = n.methods.single { it.name == "tick" && it.desc == "()V" }.instructions.filterIsInstance<MethodInsnNode>()
            .map { "${it.owner.substringAfterLast('/')}.${it.name}" }
        val from = calls.indexOf("Inventory.getSelectedItem")
        assertEquals(listOf("Inventory.getSelectedItem", "ItemStack.isEmpty", "ItemStack.isEmpty", "ItemStack.getItem", "ItemStack.is",
            "ItemStack.getHoverName", "ItemStack.getHoverName", "Component.equals", "Options.notificationDisplayTime", "OptionInstance.get",
            "Double.doubleValue"), calls.subList(from, from + 11))
    }

    @Test
    fun frameDecisionMatchesVanillaMinusTheCountdown() {
        assertEquals(ItemNamePopup.NOTHING, ItemNamePopup.decide(true, false, false, 30, true))
        assertEquals(ItemNamePopup.START, ItemNamePopup.decide(false, false, false, 30, false))
        assertEquals(ItemNamePopup.START, ItemNamePopup.decide(false, false, true, 0, false))
        assertEquals(ItemNamePopup.NOTHING, ItemNamePopup.decide(false, false, false, 30, true))
        assertEquals(ItemNamePopup.CLEAR, ItemNamePopup.decide(false, true, false, 12, false))
        assertEquals(ItemNamePopup.NOTHING, ItemNamePopup.decide(false, true, true, 0, false))
    }

    @Test
    fun runsBeforeTheRetainedHudKeys() {
        val m = Files.readString(Path.of("src/aeterna/mixin/HudRetainedCacheMixin.java"))
        assertTrue(m.indexOf("ItemNamePopup.beforeHud") in 0 until m.indexOf("RetainedHudCache.beginMainHudFrame"))
        assertEquals(ItemNamePopup.COUNTERS.size, ItemNamePopup.counters().size)
    }
}
