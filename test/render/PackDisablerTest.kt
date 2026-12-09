package com.engineerclient.render

import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PackDisablerTest {
    private val table = PackDisabler.parse(
        GZIPInputStream(javaClass.getResourceAsStream("/assets/engineerclient/packdisabler/items.tsv.gz")!!).bufferedReader().readText()
    )

    private fun model(id: String) = PackDisabler.look(table, id)?.model?.toString()

    @Test
    fun bundledTable() {
        assertEquals(8411, table.size)
        assertEquals("minecraft:bow", model("TERMINATOR"))
        assertEquals("minecraft:player_head", model("BONE_NECKLACE"))
        assertEquals("1a361a67b63d045a0a63b525c1a70128f6909ef1ac7bcc6e4631eb895f07502d", PackDisabler.look(table, "BONE_NECKLACE")!!.skin)
        assertEquals("", PackDisabler.look(table, "TERMINATOR")!!.skin)
    }

    @Test
    fun fraggedFallsBackToBase() {
        assertEquals("minecraft:bow", model("STARRED_TERMINATOR"))
        assertEquals("minecraft:blaze_rod", model("STARRED_BONZO_STAFF"))
        assertNull(model("STARRED_"))
        assertNull(model("NOT_AN_ITEM"))
    }
}
