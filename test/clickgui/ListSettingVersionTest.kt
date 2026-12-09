package com.engineerclient.clickgui

import com.adm.clickgui.settings.impl.ListSetting
import com.google.gson.Gson
import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

// G-B4: a same-size config reload (["a"] -> ["b"]) keeps size() and the collection's identity, so Item Protection's plan epoch
// keys on the setting's version, which read() bumps.
class ListSettingVersionTest {
    @Test fun sameSizeReloadBumpsVersion() {
        val s = ListSetting("Protected Items", mutableSetOf("a"))
        val before = s.version
        val identity = s.value
        s.read(JsonParser.parseString("[\"b\"]"), Gson())
        assertTrue(identity === s.value && s.value.size == 1, "in-place reload: size/identity can't detect it")
        assertNotEquals(before, s.version)
        val v = s.version
        s.markChanged()
        assertNotEquals(v, s.version)
    }

    @Test fun itemProtectionKeysOnVersionNotSize() {
        val src = Files.readString(Path.of("src/skyblock/ItemProtection.kt"))
        assertTrue(src.contains("protectedItemsSetting.version"))
        assertTrue(src.contains("lockedSlotsSetting.version"))
        assertFalse(src.contains("protectedItems.size"))
        assertFalse(src.contains("lockedSlots.size"))
    }
}
