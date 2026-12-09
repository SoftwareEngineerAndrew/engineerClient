package com.engineerclient.performance

import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.dungeon.map.tile.MapCheckmark
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.utils.IVec2
import com.adm.utils.render.BoxBatch
import com.engineerclient.adr.RunRecorder
import io.github.aeterna.prof.AeternaProfiler
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.world.phys.AABB
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

// The event coverage arguments the tick wave relies on, pinned against the game jar, plus formats that must not drift.
class TickWaveCoverageTest {
    init {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
    }

    private fun cls(name: String): Class<*> = Class.forName(name, false, javaClass.classLoader)
    private fun declares(c: String, method: String) = cls(c).declaredMethods.any { it.name == method }

    // ADR changed-only diff: non-player equipment only changes through LivingEntity.setItemSlot (EntityEvent.SetItemSlot
    // hooks its TAIL). An override that skipped super would hide changes.
    @Test fun setItemSlotHasNoOverrides() {
        assertTrue(declares("net.minecraft.world.entity.LivingEntity", "setItemSlot"))
        for (c in listOf("net.minecraft.world.entity.Mob", "net.minecraft.world.entity.PathfinderMob", "net.minecraft.world.entity.monster.Monster",
            "net.minecraft.world.entity.decoration.ArmorStand", "net.minecraft.world.entity.player.Player", "net.minecraft.world.entity.monster.zombie.Zombie",
            "net.minecraft.world.entity.monster.skeleton.AbstractSkeleton", "net.minecraft.world.entity.boss.wither.WitherBoss"))
            if (runCatching { cls(c) }.isSuccess) assertTrue(!declares(c, "setItemSlot"), "$c overrides setItemSlot")
    }

    // Hooks the event-driven paths stand on: SetData (assignValues), BlockUpdateEvent / trapped chest BE (LevelChunk),
    // ADR sidebar/tab versions (TickWaveHudVersionMixin targets).
    @Test fun hookTargetsExist() {
        assertTrue(declares("net.minecraft.network.syncher.SynchedEntityData", "assignValues"))
        assertTrue(declares("net.minecraft.world.level.chunk.LevelChunk", "setBlockState"))
        assertTrue(declares("net.minecraft.world.level.chunk.LevelChunk", "setBlockEntity"))
        for (m in listOf("handleSetScore", "handleResetScore", "handleAddObjective", "handleSetDisplayObjective", "handleSetPlayerTeamPacket",
            "handlePlayerInfoUpdate", "handlePlayerInfoRemove"))
            assertTrue(declares("net.minecraft.client.multiplayer.ClientPacketListener", m), m)
    }

    // ADR "e" line built on the writer thread: exact old format (1/100 block, trailing zeros dropped, head yaw only if living).
    @Test fun movesLineFormat() {
        val m = RunRecorder.Moves(7, intArrayOf(1, 22, 3), doubleArrayOf(12.0, 12.5, -0.05), doubleArrayOf(70.0, 3.14159, -12.25), doubleArrayOf(-1.005, 0.1, 100.0),
            intArrayOf(90, -180, 0), intArrayOf(45, Int.MIN_VALUE, -3))
        val sb = StringBuilder()
        m.format(sb)
        assertEquals("""{"k":"e","t":7,"d":[[1,12,70,-1,90,45],[22,12.5,3.14,0.1,-180],[3,-0.05,-12.25,100,0,-3]]}""", sb.toString())
    }

    @Test fun roomVersionBumpsOnEveryKeyedWrite() {
        val r = DungeonRoom(RoomType.NORMAL, IVec2(0, 0))
        var v = DungeonRoom.version
        r.checkmark = MapCheckmark.WHITE; assertNotEquals(v, DungeonRoom.version); v = DungeonRoom.version
        r.checkmark = MapCheckmark.WHITE; assertEquals(v, DungeonRoom.version, "same value: no bump")
        r.walkedInto = true; assertNotEquals(v, DungeonRoom.version); v = DungeonRoom.version
        r.type = RoomType.PUZZLE; assertNotEquals(v, DungeonRoom.version); v = DungeonRoom.version
        r.playerWalkedInto = true; assertNotEquals(v, DungeonRoom.version); v = DungeonRoom.version
        r.clayPos = net.minecraft.core.BlockPos(1, 2, 3); assertNotEquals(v, DungeonRoom.version)
    }

    @Test fun boxBatchRawEqualsAabbAndClearBumpsGen() {
        val a = BoxBatch()
        val b = BoxBatch()
        a.filled(AABB(1.0, 2.0, 3.0, 4.0, 5.0, 6.0), 0x7f00ff00, depth = true)
        b.filled(1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 0x7f00ff00, depth = true)
        a.outline(AABB(-1.0, 0.0, 0.5, 1.0, 2.5, 3.0), -1, 2f, depth = false)
        b.outline(-1.0, 0.0, 0.5, 1.0, 2.5, 3.0, -1, 2f, depth = false)
        assertEquals(a.bounds.copyOf(a.size * 6).toList(), b.bounds.copyOf(b.size * 6).toList())
        assertEquals(a.colors.copyOf(a.size).toList(), b.colors.copyOf(b.size).toList())
        assertEquals(a.kinds.copyOf(a.size).toList(), b.kinds.copyOf(b.size).toList())
        val g = a.gen
        a.clear()
        assertEquals(g + 1, a.gen)
    }

    @Test fun profilerModuleSlotIsStablePerSubscriber() {
        val s1 = AeternaProfiler.moduleSlot(TickWaveCoverageTest::class.java)
        assertSame(s1, AeternaProfiler.moduleSlot(TickWaveCoverageTest::class.java))
        AeternaProfiler.addModuleNs(s1, 1000, AeternaProfiler.MODULE_BUCKET_TICK)
        if (!AeternaProfiler.active) assertEquals(0L, s1[0], "inactive profiler records nothing")
    }
}
