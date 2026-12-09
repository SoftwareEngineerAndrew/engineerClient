package com.adm.events.core

import com.adm.utils.skyblock.allSplitRegexes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Keys derived from regexes must be a necessary condition: every line the regex accepts matches a key. Covers every split
// regex SplitsManager can hold, with real Hypixel lines.
class RegexKeysTest {
    private val samples = listOf(
        "[NPC] Mort: Here, I found this map when I first entered the dungeon.",
        "[NPC] Mort: Right-click the Orb for spells, and Left-click (or Drop) to use your Ultimate!",
        "[BOSS] The Watcher: Congratulations, you made it through the Entrance.",
        "[BOSS] The Watcher: Ah, we meet again...",
        "[BOSS] The Watcher: Things feel a little more roomy now, eh?",
        "The BLOOD DOOR has been opened!",
        "[BOSS] The Watcher: You have proven yourself. You may pass.",
        "                     ☠ Defeated Maxor, Storm, Goldor, and Necron in 05m 12s",
        "☠ Defeated The Watcher in 02m 01s (NEW RECORD!)",
        "[BOSS] Bonzo: Gratz for making it this far, but I'm basically unbeatable.",
        "[BOSS] Bonzo: Oh I'm dead!",
        "[BOSS] Scarf: This is where the journey ends for you, Adventurers.",
        "[BOSS] Scarf: Did you forget? I was taught by the best! Let's dance.",
        "[BOSS] The Professor: I was burdened with terrible news recently...",
        "[BOSS] The Professor: Oh? You found my Guardians' one weakness?",
        "[BOSS] The Professor: What?! My Guardian power is unbeatable!",
        "[BOSS] Thorn: Welcome Adventurers! I am Thorn, the Spirit! And host of the Vegan Trials!",
        "[BOSS] Livid: Welcome, you've arrived right on time. I am Livid, the Master of Shadows.",
        "[BOSS] Sadan: So you made it all the way here... Now you wish to defy me? Sadan?!",
        "[BOSS] Sadan: ENOUGH!",
        "[BOSS] Sadan: You did it. I understand now, you have earned my respect.",
        "[BOSS] Maxor: WELL! WELL! WELL! LOOK WHO'S HERE!",
        "[BOSS] Storm: Pathetic Maxor, just like expected.",
        "[BOSS] Goldor: Who dares trespass into my domain?",
        "The Core entrance is opening!",
        "[BOSS] Necron: You went further than any human before, congratulations.",
        "[BOSS] Wither King: You... again?",
        "[NPC] Elle: Okay adventurers, I will go and fish up Kuudra!",
        "[NPC] Elle: OMG! Great work collecting my supplies!",
        "[NPC] Elle: Phew! The Ballista is finally ready! It should be strong enough to tank Kuudra's blows now!",
        "Steve has been eaten by Kuudra!",
        "Steve destroyed one of Kuudra's pods!",
        "[NPC] Elle: POW! SURELY THAT'S IT! I don't think he has any more in him!",
        "[NPC] Elle: Good job everyone. A hard fought battle come to an end. Let's get out of here before we run into any more trouble!",
    )

    @Test
    fun everySplitRegexIsKeyableAndCoveredBySamples() {
        val regexes = allSplitRegexes()
        for (r in regexes) {
            assertNotNull(RegexKeys.of(r, fullMatch = true), "unkeyable: ${r.pattern}")
            assertTrue(samples.any { r.matches(it) }, "no sample line for ${r.pattern}")
        }
    }

    @Test
    fun derivedKeysAcceptEveryLineTheRegexesAccept() {
        val regexes = allSplitRegexes()
        val keys = RegexKeys.ofAll(regexes, fullMatch = true)!!
        for (line in samples) {
            if (regexes.any { it.matches(line) }) assertTrue(keys.matches(line), "keys skip a split line: $line")
        }
        // and they actually filter
        assertFalse(keys.matches("Party > [MVP+] Someone: hello"))
        assertFalse(keys.matches("You have 3 unclaimed rewards."))
    }

    @Test
    fun keyKinds() {
        assertEquals(listOf("The Core entrance is opening!"), RegexKeys.of(Regex("The Core entrance is opening!"), true)!!.exact)
        assertEquals(listOf("[BOSS] The Watcher: "), RegexKeys.of(Regex("^\\[BOSS] The Watcher: (a|b)$"), true)!!.prefix)
        assertEquals(listOf(" has been eaten by Kuudra!"), RegexKeys.of(Regex("^(?!x$)(.{1,16}) has been eaten by Kuudra!$"), true)!!.suffix)
        assertEquals(listOf("☠ Defeated "), RegexKeys.of(Regex("^\\s*☠ Defeated (.+) in 0?([\\dhms ]+?)\\s*(\\(NEW RECORD!\\))?$"), true)!!.contains)
        // not anchored + no fullMatch: only a substring key is sound
        assertEquals(listOf("abc"), RegexKeys.of(Regex("abc"), false)!!.contains)
        // optional char breaks the literal
        assertEquals(listOf("colo"), RegexKeys.of(Regex("colou?r!"), false)!!.contains.take(1))
        assertNull(RegexKeys.of(Regex(".*"), true))
        assertNull(RegexKeys.of(Regex("a|.*"), true))
    }

    // L3: constructs the parser does not model exactly -> unkeyable, never an unsound key
    @Test
    fun unmodelledConstructsAreUnkeyable() {
        assertNull(RegexKeys.of(Regex("abc", RegexOption.IGNORE_CASE), true))
        assertNull(RegexKeys.of(Regex("abc", RegexOption.COMMENTS), false))
        assertNull(RegexKeys.of(Regex("abc", RegexOption.LITERAL), true))
        assertNull(RegexKeys.of(Regex("(?i)abc"), true))
        assertNull(RegexKeys.of(Regex("x(?i:abc)"), false))
        assertNull(RegexKeys.of(Regex("(?-i)abc"), true))
        assertNull(RegexKeys.of(Regex("abc(?x) d"), true))
        assertNull(RegexKeys.of(Regex("\\u0041bc"), true))
        assertNull(RegexKeys.of(Regex("\\x41bc"), true))
        assertNull(RegexKeys.of(Regex("\\0101bc"), true))
        assertNull(RegexKeys.of(Regex("\\cAbc"), true))
        assertNull(RegexKeys.of(Regex("a\\c|b"), true))
        assertNull(RegexKeys.of(Regex("\\Qa|b\\E"), true))
        assertNull(RegexKeys.of(Regex("\\p{L}bc"), true))
        assertNull(RegexKeys.of(Regex("(a)\\1bc"), true))
        assertNull(RegexKeys.of(Regex("[a[|]]bc|d"), true))
        assertNull(RegexKeys.of(Regex("[a-z&&[^b]]cd"), true))
        // still keyable: lookarounds, non-capturing and named groups are not flags
        assertNotNull(RegexKeys.of(Regex("(?:x)abc(?=d)(?<n>e)"), true))
    }

    @Test
    fun anchorsAndEscapesAreExact() {
        // find(): $ also matches before a final line terminator -> no suffix key (was suffix "abc": "xabc\n" missed)
        val k = RegexKeys.of(Regex("abc$"), false)!!
        assertTrue(k.suffix.isEmpty()); assertEquals(listOf("abc"), k.contains)
        assertTrue(Regex("abc$").containsMatchIn("xabc\n") && k.matches("xabc\n"))
        // fullMatch: $ is strict
        assertEquals(listOf("abc"), RegexKeys.of(Regex("abc$"), true)!!.exact)
        // escaped backslash then anchor
        assertEquals(listOf("ab\\"), RegexKeys.of(Regex("^ab\\\\$"), true)!!.exact)
        // escaped dollar is literal
        assertEquals(listOf("5$"), RegexKeys.of(Regex("^5\\$"), true)!!.exact)
        // mid-alternative ^ / $ are zero-width, never literals
        assertTrue(RegexKeys.of(Regex("ab^cd"), false)!!.contains.none { '^' in it })
        assertTrue(RegexKeys.of(Regex("ab\$cd"), false)!!.contains.none { '$' in it })
        // control escapes are their characters
        assertEquals(listOf("a\tb"), RegexKeys.of(Regex("a\\tb"), true)!!.exact)
        // leading ] in a class is literal and does not end it (no false split on the '|')
        assertEquals(listOf("xy"), RegexKeys.of(Regex("[]|]xy"), false)!!.contains)
    }

    // Soundness sweep: every sample the regex accepts matches the derived keys
    @Test
    fun derivedKeysAreSoundOnSamples() {
        val cases = listOf(
            "abc$" to listOf("abc", "xabc", "xabc\n"),
            "^\\[A] (.+)$" to listOf("[A] x", "[A] yy"),
            "[]|]xy|zz" to listOf("]xy", "|xy", "zz"),
            "a\\tb|c\\.d" to listOf("a\tb", "c.d"),
        )
        for ((pat, lines) in cases) for (full in listOf(true, false)) {
            val r = Regex(pat)
            val keys = RegexKeys.of(r, full) ?: continue
            for (l in lines) {
                val accepted = if (full) r.matches(l) else r.containsMatchIn(l)
                if (accepted) assertTrue(keys.matches(l), "pattern=$pat full=$full line=$l")
            }
        }
    }
}
