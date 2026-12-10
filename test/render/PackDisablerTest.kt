package com.engineerclient.render

import com.google.gson.JsonParser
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

    private fun json(path: String) = JsonParser.parseString(javaClass.classLoader.getResource(path)!!.readText()).asJsonObject

    // gui_light along the parent chain; unset = side (block light)
    private fun guiLight(model: String): String {
        var id: String? = model
        while (id != null) {
            val path = id.removePrefix("minecraft:")
            val m = json("assets/minecraft/models/$path.json")
            m.get("gui_light")?.let { return it.asString }
            id = m.get("parent")?.asString
        }
        return "side"
    }

    // Superboom TNT (enchant glint) looks like vanilla TNT here: a block-lit model, whose glint Polydium does not bake into a
    // static atlas cell, so vanilla redraws it into the GUI item atlas every frame (prof guiWave atlasAnimated). Hypixel's own
    // look is item/generated (flat, front light), whose glint Polydium bakes.
    @Test
    fun superboomLooksLikeBlockLitVanillaTnt() {
        assertEquals("minecraft:tnt", model("SUPERBOOM_TNT"))
        assertEquals("minecraft:tnt", model("INFINITE_SUPERBOOM_TNT"))
        val root = json("assets/minecraft/items/tnt.json").getAsJsonObject("model")
        assertEquals("minecraft:block/tnt", root.get("model").asString)
        assertEquals("side", guiLight("minecraft:block/tnt"))
        assertEquals("front", guiLight("minecraft:item/generated"))
    }
}
