package com.engineerclient.dungeon

import net.minecraft.client.multiplayer.ClientPacketListener
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import java.nio.file.Files
import java.nio.file.Path

// L08: features read packets where they are APPLIED (client thread), not on the network thread or at the next tick's end.
// Arrows marked the poison count dirty on netty before the content packet landed (a tick between counted the old inventory
// and cleared the flag); CritHighlights queued item ids on netty and resolved them a tick later.
class PacketAppliedEventsTest {
    private fun src(p: String) = Files.readString(Path.of(p)).replace("\r\n", "\n")

    @Test
    fun containerContentEventFiresOnlyAfterTheItemsAreApplied() {
        val n = ClassNode()
        ClientPacketListener::class.java.classLoader.getResourceAsStream("net/minecraft/client/multiplayer/ClientPacketListener.class")!!
            .use { ClassReader(it.readBytes()).accept(n, ClassReader.SKIP_FRAMES) }
        val m = n.methods.single { it.name == "handleContainerContent" }
        val insns = m.instructions.toArray()
        val ensure = insns.indexOfFirst { it is MethodInsnNode && it.name == "ensureRunningOnSameThread" }
        val fill = insns.indexOfFirst { it is MethodInsnNode && it.name == "initializeContents" }
        assertTrue(ensure in 0 until fill, "the thread hand-off comes before the menu is filled")
        // no RETURN between the hand-off and the first fill: a RETURN hook never fires before any item is applied
        assertFalse(insns.slice(ensure until fill).any { it.opcode == Opcodes.RETURN })
        val mixin = src("src/adm/mixin/mixins/ClientPacketListenerMixin.java")
        assertTrue("@Inject(method = \"handleContainerContent\", at = @At(\"RETURN\"))" in mixin)
        assertTrue("new com.adm.events.ContainerContentEvent(" in mixin)
    }

    @Test
    fun arrowsCountsPoisonFromTheAppliedInventory() {
        val s = src("src/skyblock/Arrows.kt")
        assertFalse("onReceive<ClientboundContainerSetContentPacket>" in s, "no network-thread inventory hook")
        assertTrue("on<ContainerContentEvent>" in s)
        assertEquals(2, Regex("poisonChanged\\(\\)").findAll(s.substringAfter("init {")).count(), "set-slot and content recount at once")
    }

    @Test
    fun critHighlightsResolvesIceWhenTheItemArrives() {
        val s = src("src/dungeon/CritHighlights.kt")
        assertFalse("ConcurrentLinkedQueue" in s || "ClientboundAddEntityPacket" in s, "no netty queue")
        assertTrue("on<EntityEvent.Add>(gate = GateState.DUNGEON)" in s && "on<EntityEvent.SetData>(gate = GateState.DUNGEON)" in s)
        assertTrue("if (now == iceHandledAt) return" in s, "one freeze per server tick")
    }
}
