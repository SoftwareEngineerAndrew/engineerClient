package com.adm.clickgui.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class WrapCodesTest {
    @Test
    fun colorCarries() = assertEquals("§c", carriedCodes("§cPre-Send Before"))

    @Test
    fun lastColorWins() = assertEquals("§a", carriedCodes("§cRed §aGreen"))

    @Test
    fun colorResetsStyles() = assertEquals("§e", carriedCodes("§l§nBold §eYellow"))

    @Test
    fun stylesStackAfterColor() = assertEquals("§c§l", carriedCodes("§c§lWarn"))

    @Test
    fun resetClears() = assertEquals("", carriedCodes("§cRed §rplain"))

    @Test
    fun plainHasNothing() = assertEquals("", carriedCodes("Pre-Send Before"))
}
