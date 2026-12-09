package com.engineerclient.render

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PackDisablerTest {
    @Test
    fun terminatorsOnly() {
        assertTrue(PackDisabler.swaps("TERMINATOR"))
        assertTrue(PackDisabler.swaps("STARRED_TERMINATOR"))
        for (id in listOf("", "STARRED_LAST_BREATH", "PESTERMINATOR;1", "TERMINATOR_SKIN", "STARRED_")) assertFalse(PackDisabler.swaps(id), id)
    }
}
