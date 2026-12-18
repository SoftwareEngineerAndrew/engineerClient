package com.adm.features.impl.skyblock

import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RagnarockTest {
    @Test
    fun matchesWolfHowlVariantsAtCastPitch() {
        for (path in listOf("entity.wolf.howl2", "entity.wolf.howl", "entity.wolf.howl_2", "mob.wolf.howl2")) {
            assertTrue(matchesRagnarockCastSound(path, RAGNAROCK_CAST_PITCH, isWolfDeath = false, castTicks = -1L))
            assertTrue(matchesRagnarockCastSound(path, 1.5f, isWolfDeath = false, castTicks = 60L))
        }
    }

    @Test
    fun matchesWolfHowlAtOtherPitchOnceChannelNearsCompletion() {
        assertTrue(matchesRagnarockCastSound("entity.wolf.howl2", 1.0f, isWolfDeath = false, castTicks = 50L))
        assertTrue(matchesRagnarockCastSound("entity.wolf.howl2", 1.0f, isWolfDeath = false, castTicks = 60L))
        assertFalse(matchesRagnarockCastSound("entity.wolf.howl2", 1.0f, isWolfDeath = false, castTicks = 5L))
        assertFalse(matchesRagnarockCastSound("entity.wolf.howl2", 1.0f, isWolfDeath = false, castTicks = -1L))
    }

    @Test
    fun keepsLegacyWolfDeathSupportAndRejectsUnrelatedSounds() {
        assertTrue(matchesRagnarockCastSound("entity.wolf.death", RAGNAROCK_CAST_PITCH, isWolfDeath = true, castTicks = 60L))
        assertTrue(matchesRagnarockCastSound("entity.wolf.death", 1.5f, isWolfDeath = true, castTicks = -1L))
        assertFalse(matchesRagnarockCastSound("entity.wolf.death", 1.0f, isWolfDeath = true, castTicks = 60L))

        assertFalse(matchesRagnarockCastSound("block.lever.click", RAGNAROCK_CAST_PITCH, isWolfDeath = false, castTicks = 60L))
        assertFalse(matchesRagnarockCastSound("entity.wolf.ambient", RAGNAROCK_CAST_PITCH, isWolfDeath = false, castTicks = 60L))
    }
}
