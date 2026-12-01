package com.engineerclient.terminals

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class P3ProgressTest {
    @Test fun parsesTasks() {
        val t = P3Progress.parse("Player_1 activated a terminal! (3/7)")!!
        assertEquals("Player_1", t.name)
        assertEquals(P3Progress.Kind.Terminal, t.kind)
        assertTrue(t.activated)
        assertEquals(3, t.done)
        assertEquals(7, t.total)

        val d = P3Progress.parse("x completed a device! (8/8)")!!
        assertEquals(P3Progress.Kind.Device, d.kind)
        assertTrue(d.last)
        assertEquals("completed", d.action)

        assertEquals(P3Progress.Kind.Lever, P3Progress.parse("Someone activated a lever! (10/12)")!!.kind)
    }

    @Test fun rejectsOthers() {
        assertNull(P3Progress.parse("The gate has been destroyed!"))
        assertNull(P3Progress.parse("Player activated a terminal! (3/)"))
        assertNull(P3Progress.parse("Player activated a chest! (3/7)"))
        assertNull(P3Progress.parse("[MVP+] Player activated a terminal! (3/7)"))
        assertNull(P3Progress.parse("ThisNameIsTooLong1 activated a terminal! (3/7)"))
        assertNull(P3Progress.parse("Party > Player: Player activated a terminal! (3/7)"))
    }
}
