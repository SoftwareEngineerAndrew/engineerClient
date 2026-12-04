package com.engineerclient.pov

import com.adm.features.impl.dungeon.LeapMenu
import com.adm.utils.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LeapMenuOpacityTest {
    @Test
    fun capsOpaqueLeapBackgroundTo75PercentWhenPovBackgroundIsOn() {
        val opaqueClassColor = Color(85, 255, 85, 1.0f)
        val rgbaWithPov = LeapMenu.boxFillRgba(opaqueClassColor, povBackgroundOn = true)
        assertEquals((0.75f * 255).toInt(), (rgbaWithPov ushr 24) and 0xFF)
        assertEquals(opaqueClassColor.rgba and 0x00FFFFFF, rgbaWithPov and 0x00FFFFFF)

        // When POV background is off, full opacity is preserved.
        val rgbaWithoutPov = LeapMenu.boxFillRgba(opaqueClassColor, povBackgroundOn = false)
        assertEquals(255, (rgbaWithoutPov ushr 24) and 0xFF)
    }

    @Test
    fun preservesAlreadyMoreTransparentBackgroundWhenPovBackgroundIsOn() {
        val translucent = Color(38, 38, 38, 0.40f)
        val rgba = LeapMenu.boxFillRgba(translucent, povBackgroundOn = true)
        assertEquals(translucent.rgba, rgba)
    }
}
