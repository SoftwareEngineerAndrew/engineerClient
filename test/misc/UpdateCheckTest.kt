package com.engineerclient.misc

import com.engineerclient.misc.UpdateCheck.Level
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** UpdateCheck's reading of update.json and how hard each older version is told. */
class UpdateCheckTest {
    private fun u(v: String, hard: String = "", now: String = "") = UpdateCheck.Update(v, "", hard, now)

    @Test fun versionsCompareAsNumbers() {
        assertEquals(-1, UpdateCheck.compare("1.0.9", "1.0.13"))
        assertEquals(1, UpdateCheck.compare("1.1", "1.0.13"))
        assertEquals(0, UpdateCheck.compare("1.0", "1.0.0"))
    }

    @Test fun levels() {
        assertEquals(Level.NONE, UpdateCheck.level("1.0.13", u("1.0.13")))
        assertEquals(Level.NONE, UpdateCheck.level("1.0.14", u("1.0.13", hard = "1.0.13", now = "1.0.13")))
        assertEquals(Level.SOFT, UpdateCheck.level("1.0.12", u("1.0.13")))
        // hard and now hold for every version below them, whatever the newest release's own level.
        assertEquals(Level.SOFT, UpdateCheck.level("1.0.13", u("1.0.15", hard = "1.0.13")))
        assertEquals(Level.HARD, UpdateCheck.level("1.0.12", u("1.0.15", hard = "1.0.13")))
        assertEquals(Level.NOW, UpdateCheck.level("1.0.11", u("1.0.15", hard = "1.0.13", now = "1.0.12")))
        assertEquals(Level.HARD, UpdateCheck.level("1.0.12", u("1.0.15", hard = "1.0.13", now = "1.0.12")))
    }

    @Test fun parse() {
        val p = UpdateCheck.parse("""{"version":"1.0.14","note":"§cneeds ADM 0.4.0","hard":"1.0.14","now":""}""")!!
        assertEquals("1.0.14", p.version); assertEquals("needs ADM 0.4.0", p.note); assertEquals("1.0.14", p.hard); assertEquals("", p.now)
        assertNull(UpdateCheck.parse("""{"version":"latest"}"""))
        assertNull(UpdateCheck.parse("""{"version":"1.0.14","hard":"x"}"""))
        assertNull(UpdateCheck.parse("not json"))
    }

    @Test fun engineerBuildsParse() = assertEquals("2026.12.5+f1042d6", UpdateCheck.parse("""{"version":"2026.12.5+f1042d6"}""")?.version)

    @Test fun engineerBuilds() {
        assertEquals(Level.NONE, UpdateCheck.level("2026.12.5+f1042d6", u("2026.12.5+f1042d6")))
        assertEquals(Level.HARD, UpdateCheck.level("2026.12.4+aaaaaaa", u("2026.12.5+f1042d6")))
        // Same day, another push: the release is always the newest main.
        assertEquals(Level.HARD, UpdateCheck.level("2026.12.5+3dc123d", u("2026.12.5+f1042d6")))
        // A release older than what you have (the check raced a push) says nothing.
        assertEquals(Level.NONE, UpdateCheck.level("2026.12.6+bbbbbbb", u("2026.12.5+f1042d6")))
    }

    @Test fun blockLines() {
        val lines = UpdateCheck.block("2026.12.4+aaaaaaa", u("2026.12.5+f1042d6"))
        assertEquals(true, lines.any { "out of date" in it })
        assertEquals(true, lines.any { "2026.12.4+aaaaaaa" in it && "2026.12.5+f1042d6" in it })
    }
}
