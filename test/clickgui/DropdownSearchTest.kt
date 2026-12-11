package com.engineerclient.clickgui

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class DropdownSearchTest {
    @Test fun aDropdownsChildrenAreWhatOnlyShowsWhileItIsOpen() {
        val terminator = DropdownSetting("Terminator Dropdown", desc = "", label = "Terminator")
        val other = DropdownSetting("Storm", desc = "")
        val aim = BooleanSetting("Aim Target", true, desc = "").withDependency { terminator.value }
        val off = BooleanSetting("Off Child", false, desc = "")
        val nested = BooleanSetting("Nested", true, desc = "").withDependency { terminator.value && off.value }
        val storm = BooleanSetting("Storm Timer", true, desc = "").withDependency { other.value }
        val free = BooleanSetting("Combine", true, desc = "")
        val all = listOf(terminator, other, aim, off, nested, storm, free)
        assertEquals(listOf(aim), terminator.children(all))
        assertFalse(terminator.value, "probe left the dropdown untouched")
    }
}
