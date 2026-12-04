package com.engineerclient.pov

import com.adm.features.impl.dungeon.LeapMenu
import com.adm.utils.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LeapMenuOpacityTest {
    private val solid = Color(85, 255, 85, 1.0f)
    private val faint = Color(38, 38, 38, 0.40f)

    private fun alpha(rgba: Int) = rgba ushr 24

    @Test
    fun theSliderSetsTheOpacityOverTheViews() {
        for (fill in listOf(solid, faint)) {
            assertEquals(0, alpha(LeapMenu.boxFillRgba(fill, 0)))
            assertEquals(191, alpha(LeapMenu.boxFillRgba(fill, 75)))
            assertEquals(255, alpha(LeapMenu.boxFillRgba(fill, 100)))
            assertEquals(fill.rgba and 0xFFFFFF, LeapMenu.boxFillRgba(fill, 75) and 0xFFFFFF)
        }
    }

    @Test
    fun theColorsOwnOpacityWithoutThem() {
        assertEquals(solid.rgba, LeapMenu.boxFillRgba(solid, null))
        assertEquals(faint.rgba, LeapMenu.boxFillRgba(faint, null))
    }
}
