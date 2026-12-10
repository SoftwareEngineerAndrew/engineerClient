package com.engineerclient.clickgui

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.clickgui.settings.impl.KeybindSetting
import com.adm.clickgui.settings.impl.ListSetting
import com.adm.clickgui.settings.impl.MapSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.clickgui.settings.impl.StringSetting
import com.adm.utils.Color
import io.github.aeterna.gui.HudVersions
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// R4: every setting type bumps HudVersions.settings exactly once per real change and never on an equal write, so the
// Engineer HUD layer key can carry the settings version instead of re-keying every frame while the Click GUI is open.
class SettingVersionTest {
    private enum class Mode { A, B }

    private fun bumps(write: () -> Unit): Int {
        val before = HudVersions.settings
        write()
        return HudVersions.settings - before
    }

    @Test fun valueSettingsBumpOncePerRealChangeAndNeverOnEqualWrites() {
        val color = ColorSetting("c", Color(0xFF112233.toInt()), desc = "")
        assertEquals(1, bumps { color.value = Color(0xFF445566.toInt()) })
        assertEquals(0, bumps { color.value = Color(0xFF445566.toInt()) }, "equal colour (same rgba)")

        val sel = SelectorSetting("s", Mode.A, desc = "")
        assertEquals(1, bumps { sel.value = Mode.B })
        assertEquals(0, bumps { sel.value = Mode.B })

        val str = StringSetting("t", "x", 4, desc = "", placeholder = "")
        assertEquals(1, bumps { str.value = "yz" })
        assertEquals(0, bumps { str.value = "yz" })
        assertEquals(0, bumps { str.value = "too long" }, "rejected by the length cap: nothing changed")

        val key = KeybindSetting("k", 65, "")
        assertEquals(1, bumps { key.value = com.mojang.blaze3d.platform.InputConstants.UNKNOWN })
        assertEquals(0, bumps { key.value = com.mojang.blaze3d.platform.InputConstants.UNKNOWN })

        val bool = BooleanSetting("b", false, desc = "")
        assertEquals(1, bumps { bool.value = true })
        assertEquals(0, bumps { bool.value = true })

        val num = NumberSetting("n", 5, 0..10, 1, desc = "")
        assertEquals(1, bumps { num.value = 7 })
        assertEquals(0, bumps { num.value = 7 })
    }

    @Test fun collectionSettingsBumpOnSetReadAndMarkChanged() {
        val list = ListSetting("l", mutableListOf("a"))
        assertEquals(1, bumps { list.markChanged() })
        assertEquals(1, bumps { list.read(com.google.gson.JsonParser.parseString("[\"b\"]"), com.google.gson.Gson()) })
        val map = MapSetting("m", mutableMapOf<String, Float>())
        val v = map.version
        assertEquals(1, bumps { map.markChanged() })
        assertEquals(1, bumps { map.read(com.google.gson.JsonParser.parseString("{\"x\": 1.0}"), com.google.gson.Gson()) })
        assertEquals(v + 2, map.version)
        assertEquals(1f, map.value["x"])
    }

    @Test fun hudLayerKeyCarriesTheSettingsVersionNotAFrameCounter() {
        val src = Files.readString(Path.of("src/hud/EngineerHudCache.kt"))
        assertFalse(src.contains("frameSerial"), "the Click GUI per-frame re-key is back")
        assertFalse(src.contains("is AdmClickGui"))
        assertTrue(src.contains("base = mix(base, settingsVersion)"))
        assertTrue(src.contains("settingsVersion != lastSettingsVersion"), "a settings change must count as structural")
    }
}
