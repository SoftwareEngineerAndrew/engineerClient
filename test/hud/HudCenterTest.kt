package com.engineerclient.hud

import com.adm.clickgui.settings.impl.HudElement
import kotlin.test.Test
import kotlin.test.assertEquals

class HudCenterTest {
    @Test fun unmeasuredSitsOnBox() = assertEquals(0, HudElement.centered(59, 0))
    @Test fun sameWidthNoShift() = assertEquals(0, HudElement.centered(59, 59))
    @Test fun narrowerCentres() = assertEquals(10, HudElement.centered(59, 39))
    @Test fun widerCentres() = assertEquals(-10, HudElement.centered(39, 59))
}
