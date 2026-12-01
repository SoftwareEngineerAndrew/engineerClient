package com.engineerclient.render

import net.minecraft.network.chat.Style
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class TextScanTest {
    private val serverId = Regex("""(\d{2}/\d{2}/\d{2}) ([Mm]\d{1,4}[A-Z]{0,4})""")
    private val froms = arrayOf("Steve_12", "www.hypixel.net")
    private val fails = Array(froms.size) { failTable(froms[it]) }
    private val pieces = listOf("0", "1", "9", "/", " ", "m", "M", "A", "§7", "Steve_1", "Steve_12", "2", "www.hypixel.ne", "t", "S", "😀", "x")

    private fun old(s: String, sid: Boolean) = froms.any { s.contains(it) } || (sid && serverId.containsMatchIn(s))

    private fun random(r: Random) = buildString { repeat(r.nextInt(0, 30)) { append(pieces[r.nextInt(pieces.size)]) } }

    @Test
    fun sameAsTheOldTest() {
        val r = Random(7)
        val fixed = listOf("12/01/26 m12AB", "Server: mini123", "x 01/02/03 M9 y", "1/02/03 m1", "01/02/03 mA", "Steve_1Steve_12", "www.hypixel.net")
        val scan = TextScan()
        for (s in fixed + List(200_000) { random(r) }) for (sid in listOf(true, false)) {
            scan.reset(froms, fails, sid)
            scan.accept(s)
            assertEquals(old(s, sid), scan.hit, "chunk: $s")
            scan.reset(froms, fails, sid)
            var i = 0
            while (i < s.length && !scan.hit) { val cp = s.codePointAt(i); scan.accept(i, Style.EMPTY, cp); i += Character.charCount(cp) }
            assertEquals(old(s, sid), scan.hit, "sink: $s")
            if (sid) assertEquals(serverId.containsMatchIn(s), hasServerId(s), "string: $s")
        }
    }
}
