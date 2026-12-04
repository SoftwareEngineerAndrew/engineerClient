package com.engineerclient

import com.adm.utils.skyblock.dungeon.M7Phases
import com.engineerclient.dungeon.abilityHit
import com.engineerclient.dungeon.aimedAt
import com.engineerclient.dungeon.takesDamage
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MaskWarningTest {
    @Test fun maxorAndStormOnlyWithTheShieldDown() {
        for (p in listOf(M7Phases.P1, M7Phases.P2)) {
            assertTrue(takesDamage(p, shield = false, coreOpen = false))
            assertFalse(takesDamage(p, shield = true, coreOpen = false))
        }
    }

    @Test fun goldorOnlyAfterTerminals() {
        for (shield in listOf(true, false)) {
            assertFalse(takesDamage(M7Phases.P3, shield, coreOpen = false))
            assertTrue(takesDamage(M7Phases.P3, shield, coreOpen = true))
        }
    }

    @Test fun necronsShieldNeverDrops() {
        assertTrue(takesDamage(M7Phases.P4, shield = true, coreOpen = true))
        assertFalse(takesDamage(M7Phases.P5, shield = false, coreOpen = true))
    }

    @Test fun yourOwnDamageLines() {
        assertTrue(abilityHit("Your Implosion hit 1 enemy for 32,710,591.3 damage."))
        assertTrue(abilityHit("Your Explosive Shot hit 3 enemies for 784.6 damage."))
        assertFalse(abilityHit("Your Guided Sheep hit 1 enemy for 0 damage."))
        assertFalse(abilityHit("Your Witherborn hit 1 enemy for 1,000 damage."))
        assertFalse(abilityHit("Your Spirit Mask saved your life!"))
    }

    @Test fun aim() {
        val box = AABB(-0.5, 0.0, 20.0, 0.5, 3.5, 21.0)
        val eye = Vec3(0.0, 1.6, 0.0)
        val off = Vec3(0.15, 0.0, 1.0).normalize()
        assertTrue(aimedAt(eye, Vec3(0.0, 0.0, 1.0), box, 40.0, 0.0))
        assertFalse(aimedAt(eye, Vec3(0.0, 0.0, 1.0), box, 10.0, 0.0))
        assertFalse(aimedAt(eye, off, box, 40.0, 0.0))
        assertTrue(aimedAt(eye, off, box, 40.0, 0.2))
        assertFalse(aimedAt(eye, Vec3(0.0, 0.0, -1.0), box, 40.0, 0.2))
    }
}
