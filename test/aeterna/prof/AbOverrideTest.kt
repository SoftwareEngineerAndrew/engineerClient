package io.github.aeterna.prof

import com.adm.clickgui.settings.impl.BooleanSetting
import com.google.gson.Gson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// The A/B override reaches every game-side read but never the saved config, so a crash mid-run changes nothing on disk.
class AbOverrideTest {
    @Test
    fun overrideIsSeenByGameReadsButNeverSaved() {
        val s = BooleanSetting("Test Toggle", true, "d")
        assertTrue(s.value)
        s.abOverride = 0
        assertFalse(s.value, "game-side read sees the forced value")
        assertFalse(s.enabled)
        assertEquals("true", s.write(Gson()).toString(), "config keeps the user's value")
        assertTrue(s.raw, "user value untouched")
        s.abOverride = 1
        assertTrue(s.value)
        s.abOverride = BooleanSetting.AB_NONE
        assertTrue(s.value)
    }

    @Test
    fun userEditDuringARunLandsOnTheUserValue() {
        val s = BooleanSetting("Test Toggle", false, "d")
        s.abOverride = 1
        // what the GUI switch does on click: flip the user's own value, not the forced one
        s.enabled = !s.raw
        assertTrue(s.raw)
        s.abOverride = BooleanSetting.AB_NONE
        assertTrue(s.value, "the user's edit survives the end of the run")
        assertEquals("true", s.write(Gson()).toString())
    }
}
