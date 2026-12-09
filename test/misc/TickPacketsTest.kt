package com.engineerclient.misc

import com.adm.events.core.GateState
import com.engineerclient.adr.AdrStats
import com.engineerclient.misc.HookWaveTest.Companion.calls
import com.engineerclient.misc.HookWaveTest.Companion.injectors
import com.engineerclient.misc.HookWaveTest.Companion.method
import com.engineerclient.misc.HookWaveTest.Companion.node
import io.github.aeterna.LevelSwapCoalescer
import org.objectweb.asm.tree.FieldNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TickPacketsTest {
    private val extractor = "net/minecraft/client/renderer/extract/LevelExtractor"

    // M2: FrameClock reads renderFrame's first Util.getNanos, the frame start, taken before the level is rendered
    @Test fun frameClockReadsTheFrameStart() {
        val m = method(node("net/minecraft/client/Minecraft"), "renderFrame", "(Z)V")
        val insns = m.instructions.toArray()
        val first = insns.indexOfFirst { it is MethodInsnNode && it.owner == "net/minecraft/util/Util" && it.name == "getNanos" }
        val render = insns.indexOfFirst { it is MethodInsnNode && it.owner == "net/minecraft/client/renderer/GameRenderer" && it.name == "render" }
        assertTrue(first in 0 until render, "first getNanos $first, GameRenderer.render $render")
        assertTrue("Lcom/llamalad7/mixinextras/injector/ModifyExpressionValue;" in injectors("io/github/aeterna/mixin/MinecraftLatencyMixin"))
    }

    // M4: every extractor dirty call a packet batch can reach inline is wrapped, zero-alloc
    @Test fun levelSwapDirtyCallSitesExist() {
        val level = node("net/minecraft/client/multiplayer/ClientLevel")
        assertEquals(1, calls(method(level, "sendBlockUpdated", "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;I)V"), extractor, "blockChanged", "(Lnet/minecraft/core/BlockPos;I)V"))
        assertEquals(1, calls(method(level, "setBlocksDirty", "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;)V"), extractor, "setBlockDirty", "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;)V"))
        assertEquals(1, calls(method(level, "setSectionDirtyWithNeighbors", "(III)V"), extractor, "setSectionDirtyWithNeighbors", "(III)V"))
        assertEquals(1, calls(method(level, "setSectionRangeDirty", "(IIIIII)V"), extractor, "setSectionRangeDirty", "(IIIIII)V"))
        assertEquals(1, calls(method(node("net/minecraft/client/multiplayer/ClientPacketListener"), "handleChunksBiomes", "(Lnet/minecraft/network/protocol/game/ClientboundChunksBiomesPacket;)V"), extractor, "setSectionDirty", "(III)V"))
        assertEquals(1, calls(method(node("net/minecraft/client/multiplayer/ClientChunkCache"), "onLightUpdate", "(Lnet/minecraft/world/level/LightLayer;Lnet/minecraft/core/SectionPos;)V"), extractor, "setSectionDirty", "(III)V"))
        val wrap = "Lcom/llamalad7/mixinextras/injector/v2/WrapWithCondition;"
        assertTrue(wrap in injectors("io/github/aeterna/mixin/ClientChunkCacheLevelSwapMixin"))
        assertTrue(LevelSwapCoalescer.keepDirty(), "no swap pending: dirty marks pass")
    }

    // #6 / #5: the client connection is told apart by its flow; the server tick marker uses the client's packet queue
    @Test fun connectionAndPacketQueueShapes() {
        val conn = node("net/minecraft/network/Connection")
        assertTrue(conn.fields.any { f: FieldNode -> f.name == "receiving" && f.desc == "Lnet/minecraft/network/protocol/PacketFlow;" })
        method(node("net/minecraft/network/PacketProcessor"), "scheduleIfPossible", "(Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/protocol/Packet;)V")
        method(node("net/minecraft/client/Minecraft"), "packetProcessor", "()Lnet/minecraft/network/PacketProcessor;")
        val tick = method(node("net/minecraft/client/multiplayer/ClientPacketListener"), "tick", "()V")
        assertEquals(1, calls(tick, "net/minecraft/client/gui/components/DebugScreenOverlay", "showNetworkCharts", "()Z"))
        assertFalse(HookWaveTest::class.java.classLoader.getResource("com/engineerclient/mixin/core/BlockUpdateServerThreadMixin.class") != null)
        assertFalse(HookWaveTest::class.java.classLoader.getResource("com/engineerclient/mixin/core/SecretItemChimeMixin.class") != null)
    }

    // P1: each clean entity exactly once in any `every` consecutive ticks
    @Test fun adrShadowSampleIsRoundRobin() {
        for (every in listOf(1, 2, 7, 16)) for (id in 0 until 50) {
            var hits = 0
            for (tick in 100 until 100 + every) if (AdrStats.sampled(id, tick, every)) hits++
            assertEquals(1, hits, "id=$id every=$every")
        }
    }

    // M3 / L1: truth notifications follow the computed bits whether gating is on or off
    @Test fun truthChangesFireWithGatesOff() {
        var bits = GateState.SKYBLOCK
        GateState.install({ bits }, { 0L })
        var opened = 0
        GateState.onOpened(GateState.CLEAR) { opened++ }
        try {
            GateState.setEnabled(false)
            bits = GateState.SKYBLOCK or GateState.DUNGEON or GateState.CLEAR
            GateState.refresh()
            assertEquals(1, opened)
            assertEquals(GateState.ALL, GateState.mask)
            bits = GateState.SKYBLOCK or GateState.DUNGEON or GateState.BOSS
            GateState.refresh()
            bits = GateState.SKYBLOCK or GateState.DUNGEON or GateState.CLEAR
            GateState.refresh()
            assertEquals(2, opened)
        } finally {
            GateState.setEnabled(true)
            bits = 0L
            GateState.refresh()
        }
    }
}
