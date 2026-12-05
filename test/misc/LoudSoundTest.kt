package com.engineerclient.misc

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LoudSoundTest {
    @Test fun oneIsNotLoud() = assertFalse(LoudSound.isLoud(1f))
    @Test fun belowOneIsNotLoud() = assertFalse(LoudSound.isLoud(0.5f))
    @Test fun aboveOneIsLoud() = assertTrue(LoudSound.isLoud(1.01f))

    @Test fun soundManagerBoostKept() = kotlin.test.assertEquals(2f, LoudSound.gain(null, 2f))
    @Test fun othersBelowCapUnchanged() = kotlin.test.assertEquals(0.4f, LoudSound.gain(null, 0.4f))
    @Test fun loudScales() = kotlin.test.assertEquals(1.5f, LoudSound.gain(3f, 0.5f))
}
