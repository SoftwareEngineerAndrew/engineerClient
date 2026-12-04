package com.engineerclient.terminals

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TermWindowTest {
    private val window = TermWindow().apply { opened(7) }

    @Test fun closedWithALineIsDone() {
        assertFalse(window.closed(7, 100))
        assertTrue(window.line(100))
        assertFalse(window.line(101))
    }

    @Test fun theLineCanComeFirst() {
        assertFalse(window.line(100))
        assertTrue(window.closed(7, 101))
    }

    @Test fun aLineAloneIsAnotherTerminal() {
        assertFalse(window.line(100))
        assertFalse(window.closed(7, 140))
        assertFalse(window.line(150))
    }

    @Test fun anotherWindowClosingIsNothing() {
        assertFalse(window.closed(0, 100))
        assertFalse(window.line(100))
    }
}
