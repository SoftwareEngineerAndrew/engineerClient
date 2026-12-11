package com.engineerclient.hud

import io.github.aeterna.gui.HudVersions
import io.github.aeterna.gui.HudWaveStats
import net.minecraft.client.gui.Gui
import net.minecraft.client.resources.SkinManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import java.nio.file.Files
import java.nio.file.Path

// L01 (tab skin completion epoch), L17 (Gui.setScreen re-check), L18 (Melody websocket version edge)
class LatencyEpochTest {
    private fun readNode(internalName: String): ClassNode {
        val bytes = javaClass.classLoader.getResourceAsStream("$internalName.class")!!.use { it.readBytes() }
        return ClassNode().also { ClassReader(bytes).accept(it, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES) }
    }

    @Test
    fun skinManagerAndGuiSetScreenMixinTargetsExistIn26_3() {
        val skin = readNode("net/minecraft/client/resources/SkinManager")
        assertTrue(
            skin.methods.any { it.name == "get" && it.desc == "(Lcom/mojang/authlib/GameProfile;)Ljava/util/concurrent/CompletableFuture;" },
            "SkinManager.get(GameProfile) descriptor must exist for L01",
        )
        val gui = readNode("net/minecraft/client/gui/Gui")
        assertTrue(
            gui.methods.any { it.name == "setScreen" && it.desc == "(Lnet/minecraft/client/gui/screens/Screen;)V" },
            "Gui.setScreen(Screen) descriptor must exist for L17",
        )

        val before = HudVersions.tabSkin
        HudVersions.bumpTabSkin()
        assertEquals(before + 1, HudVersions.tabSkin)

        val cacheSrc = Files.readString(Path.of("src/aeterna/gui/RetainedHudCache.java")).replace("\r\n", "\n")
        val tabFp = cacheSrc.substringAfter("private static long tabFingerprint(").substringBefore("\n   private static ")
        assertTrue("HudVersions.tabSkin" in tabFp, "tabFingerprint must key directly on HudVersions.tabSkin")
        assertFalse("getListedOnlinePlayers" in tabFp, "tabFingerprint must not poll listed players per tick")
        assertTrue(HudWaveStats.NAMES.contains("tabSkinEpochBumps"))
    }

    @Test
    fun screenChangeReEvaluatesOverlaysAndOncePerTickImmediatelyMidTick() {
        val saved = HudWaveStats.eventOverlays
        HudWaveStats.eventOverlays = true
        try {
            var active = false
            var overlayEvals = 0
            EngineerHudCache.overlay("l17 screen probe", { overlayEvals++; if (active) 1L else 0L }) {}

            var tickEvals = 0
            val opt = EngineerHudCache.oncePerTick { (++tickEvals).toLong() }

            val baseTick = 3_000_000
            opt.hash()
            EngineerHudCache.overlayActiveAt(baseTick)
            val tickBefore = tickEvals
            val ovBefore = overlayEvals

            active = true
            assertFalse(EngineerHudCache.overlayActiveAt(baseTick))
            assertEquals(tickBefore, opt.hash().toInt(), "same tick/packets/screen: cached")

            // Closing a screen (Gui.setScreen) fires outside ticks and packets -> both must re-evaluate immediately
            HudVersions.screenChanged()
            assertTrue(EngineerHudCache.overlayActiveAt(baseTick), "screen change must re-evaluate overlay activity immediately")
            assertEquals(ovBefore + 1, overlayEvals)
            opt.hash()
            assertEquals(tickBefore + 1, tickEvals, "screen change must re-evaluate OncePerTick immediately")

            active = false
            HudVersions.screenChanged()
            assertFalse(EngineerHudCache.overlayActiveAt(baseTick))
        } finally {
            HudWaveStats.eventOverlays = saved
        }
    }

    @Test
    fun melodyProgressUsesStateVersionInsteadOfOncePerTick() {
        val melodySrc = Files.readString(Path.of("src/adm/features/impl/boss/MelodyMessage.kt")).replace("\r\n", "\n")
        assertFalse("withStateHash(EngineerHudCache.oncePerTick" in melodySrc, "melodyGui must not stall behind oncePerTick")
        // websocket rows are applied on the client thread (no race with the HUD) and announce themselves to the HUD epoch
        val socket = melodySrc.substringAfter("onMessage { message ->").substringBefore("private fun applySocket")
        assertTrue("mc.execute { applySocket(update) }" in socket, "websocket messages are handed to the client thread")
        assertFalse("melodies" in socket || "stateVersion" in socket, "no row state touched on the websocket thread")
        assertFalse("stateVersion++" in melodySrc.substringAfter("private var offThreadLogged"), "every mutation goes through changed()")
        val gate = Files.readString(Path.of("src/hud/EngineerHudCache.kt")).replace("\r\n", "\n")
            .substringAfter("fun computeFingerprint(").substringBefore("val epochMoved")
        assertTrue("HudVersions.data" in gate, "the epoch includes HudVersions.data")
        assertTrue(".withStateHash { guiHash() }" in melodySrc)
        // Confirm Skins / Gui types stay on test classpath cleanly
        assertEquals("net.minecraft.client.resources.SkinManager", SkinManager::class.java.name)
        assertEquals("net.minecraft.client.gui.Gui", Gui::class.java.name)
    }

    // L18 was a no-op: the websocket bumped a version the epoch gate never read, so a reused frame kept the old rows. The gate
    // must move on a data change alone, once, and stay quiet otherwise.
    @Test
    fun dataChangeAloneMovesTheHudEpochOnce() {
        HudEpochGate.moved(1, 2, 3, HudVersions.data, 640, 360)
        assertFalse(HudEpochGate.moved(1, 2, 3, HudVersions.data, 640, 360), "nothing moved")
        val bumps = HudWaveStats.C[HudWaveStats.DATA_EPOCH_BUMPS]
        HudVersions.dataChanged()
        assertEquals(bumps + 1, HudWaveStats.C[HudWaveStats.DATA_EPOCH_BUMPS])
        assertTrue(HudEpochGate.moved(1, 2, 3, HudVersions.data, 640, 360), "a data change alone moves the epoch")
        assertFalse(HudEpochGate.moved(1, 2, 3, HudVersions.data, 640, 360), "once")
        assertTrue(HudEpochGate.moved(1, 2, 3, HudVersions.data, 641, 360), "a gui resize moves it")
        assertTrue(HudWaveStats.NAMES.size == HudWaveStats.COUNT && HudWaveStats.NAMES.contains("melodySocketApplied"))
    }
}
