package com.adm

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// Render listeners whose guard provably implies a gate bit (1210 gate survey) stay gated: idle ones then cost nothing per frame.
class RenderGateTest {
    private fun src(p: String) = Files.readString(Path.of(p))

    @Test
    fun m4ListenersAreBossGated() {
        for (f in listOf("M4Highlight", "M4Waypoints", "Rabbits", "StunTimer")) {
            assertTrue("on<RenderExtractEvent>(gate = com.adm.events.core.GateState.BOSS)" in src("src/adm/features/impl/m4/$f.kt"), f)
        }
        // the gate's premise: M4.active is set only in enterBoss, which SubscribeWhile runs only while inBoss() holds
        val m4 = src("src/adm/features/impl/m4/M4.kt")
        assertTrue("fun inBoss() = DungeonUtils.floor?.floorNumber == 4 && DungeonUtils.inBoss" in m4)
        assertTrue(Regex("active = true").findAll(m4).count() == 1)
        assertTrue("SubscribeWhile.add(BossEvents, ::enterBoss, ::clearEntities) { inBoss()" in m4)
    }

    @Test
    fun p3DeviceArrowsAreP3Gated() {
        for (f in listOf("DevArrowAlign", "DevArrows")) {
            assertTrue("on<RenderExtractEvent>(gate = com.adm.events.core.GateState.F7_P3)" in src("src/devices/$f.kt"), f)
        }
    }
}
