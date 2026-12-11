package com.engineerclient.gui

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// Player suggestion: Ctrl+A in Click GUI text settings (custom sound ids). Players get AdmClickGui (ClickGuiSwapMixin),
// whose GuiKit.TextField ignored Ctrl+A; select-all now marks the whole text, and the next edit replaces it.
class TextFieldSelectAllTest {
    private val ctrlA = KeyEvent(InputConstants.KEY_A, 'a'.code, InputConstants.MOD_CONTROL)
    private val backspace = KeyEvent(InputConstants.KEY_BACKSPACE, 8, 0)

    @Test
    fun typingAfterSelectAllReplacesTheText() {
        assertTrue(ctrlA.isSelectAll, "precondition: the event is vanilla's select-all")
        val changes = ArrayList<String>()
        val f = TextField(64) { changes += it }
        f.set("entity.experience_orb.pickup")
        assertTrue(f.key(ctrlA))
        assertTrue(f.allSelected)
        f.char(CharacterEvent('x'.code))
        assertEquals("x", f.text)
        assertFalse(f.allSelected)
        f.char(CharacterEvent('y'.code))
        assertEquals("xy", f.text, "only the selected text is replaced, once")
        assertEquals(listOf("x", "xy"), changes)
    }

    @Test
    fun backspaceAfterSelectAllClearsAndEmptyTextSelectsNothing() {
        val f = TextField(64)
        f.set("block.note_block.pling")
        f.key(ctrlA)
        f.key(backspace)
        assertEquals("", f.text)
        f.key(ctrlA)
        assertFalse(f.allSelected, "nothing to select")
        f.set("abc"); f.key(ctrlA); f.deselect()
        f.key(backspace)
        assertEquals("ab", f.text, "a dropped selection edits normally")
    }
}
