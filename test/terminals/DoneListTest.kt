package com.engineerclient.terminals

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DoneListTest {
    private val told = ArrayList<Pair<Int, String>>()
    private val done = DoneList(17) { i, name -> told += i to name }

    @Test fun theNameCanComeAfter() {
        done.mark(3)
        assertTrue(done[3])
        assertTrue(told.isEmpty())
        done.mark(3, "Player")
        assertEquals(listOf(3 to "Player"), told)
    }

    @Test fun toldOnce() {
        done.mark(3, "Player")
        done.mark(3, "Player")
        done.mark(3)
        assertEquals(1, told.size)
    }

    @Test fun noTerminalIsNothing() {
        done.mark(-1, "Player")
        assertTrue(told.isEmpty())
    }

    @Test fun clearedForTheNextRun() {
        done.mark(3, "Player")
        done.clear()
        assertFalse(done[3])
        done.mark(3, "Player")
        assertEquals(2, told.size)
    }
}
