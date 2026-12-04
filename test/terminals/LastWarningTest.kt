package com.engineerclient.terminals

import com.engineerclient.p3sim.Station
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals

class LastWarningTest {
    @Test fun names() {
        assertEquals("S2 T4", LastWarning.name(2, null, listOf("T4")))
        assertEquals("S1 SS device", LastWarning.name(1, "SS", emptyList()))
        assertEquals("S3 T1 or T4", LastWarning.name(3, null, listOf("T1", "T4")))
        assertEquals("S3 terminal", LastWarning.name(3, null, emptyList()))
    }

    /** 1 is nearest the section's entrance; of two as far in (a block apart at most) the lower one is first. */
    @Test fun numberedFromTheEntrance() {
        val into = mapOf<Int, (Station) -> Double>(1 to { it.at.z }, 2 to { -it.at.x }, 3 to { -it.at.z }, 4 to { it.at.x })
        for ((section, far) in into) {
            val terminals = Station.all().filter { it.kind == Station.Kind.TERMINAL && it.section == section }
            val ordered = terminals.sortedWith { a, b -> if (abs(far(a) - far(b)) <= 1) a.at.y.compareTo(b.at.y) else far(a).compareTo(far(b)) }
            assertEquals(terminals.indices.map { "T${it + 1}" }, ordered.map { it.label }, "section $section")
        }
    }
}
