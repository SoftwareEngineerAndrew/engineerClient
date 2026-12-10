package com.engineerclient.render

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.minecraft.nbt.CompoundTag
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PackConverterTest {
    private fun json(s: String) = JsonParser.parseString(s).asJsonObject
    private fun item(s: String, base: String? = null, stats: PackConverter.Stats = PackConverter.Stats()) =
        PackConverter.item(json(s), stats, emptyMap()) { base?.let(JsonParser::parseString) }?.get("model")?.toString()

    private val plain = """{"type":"minecraft:model","model":"a:item/x"}"""

    @Test
    fun redirectAndGlintUnwrap() {
        assertEquals(json(plain).toString(), item("""{"model":{"type":"catharsis:redirect","slot":"head","model":{"type":"catharsis:glint","glint":true,"model":$plain}}}"""))
    }

    @Test
    fun fallthroughCaseRemoved() {
        val out = item("""{"model":{"type":"minecraft:select","property":"minecraft:display_context","cases":[
            {"when":"gui","model":{"type":"catharsis:fallthrough"}},{"when":"head","model":$plain}],"fallback":$plain}}""")!!
        val o = json(out)
        assertEquals(1, o.getAsJsonArray("cases").size())
        assertEquals("head", o.getAsJsonArray("cases")[0].asJsonObject.get("when").asString)
    }

    @Test
    fun wholeFallthroughDropsFile() {
        assertNull(item("""{"model":{"type":"catharsis:fallthrough"}}"""))
        assertNull(item("""{"model":{"type":"catharsis:something_new"}}"""))
    }

    @Test
    fun fallthroughFallbackUsesBaseOrDrops() {
        val src = """{"model":{"type":"select","property":"minecraft:display_context","cases":[{"when":"gui","model":$plain}],"fallback":{"type":"catharsis:fallthrough"}}}"""
        assertNull(item(src))
        val base = """{"type":"minecraft:model","model":"minecraft:item/bow"}"""
        assertEquals(json(base), json(item(src, base)!!).get("fallback"))
    }

    @Test
    fun catharsisPropertiesTakeDefaultBranch() {
        val stats = PackConverter.Stats()
        assertEquals(json(plain).toString(), item("""{"model":{"type":"minecraft:select","property":"catharsis:island","cases":[{"when":"hub","model":{"type":"minecraft:empty"}}],"fallback":$plain}}""", stats = stats))
        assertEquals("""{"type":"minecraft:empty"}""", item("""{"model":{"type":"minecraft:select","property":"catharsis:island","cases":[{"when":"hub","model":{"type":"minecraft:empty"}}]}}""", stats = stats))
        assertEquals(json(plain).toString(), item("""{"model":{"type":"minecraft:condition","property":"catharsis:in_area","on_true":{"type":"minecraft:empty"},"on_false":$plain}}""", stats = stats))
        assertEquals(json(plain).toString(), item("""{"model":{"type":"minecraft:range_dispatch","property":"catharsis:pet_level","entries":[{"threshold":1,"model":{"type":"minecraft:empty"}}],"fallback":$plain}}""", stats = stats))
        assertEquals(4, stats.conditions)
    }

    @Test
    fun nestedAndComposite() {
        val stats = PackConverter.Stats()
        val out = json(item("""{"model":{"type":"minecraft:composite","models":[{"type":"catharsis:fallthrough"},
            {"type":"minecraft:condition","property":"minecraft:using_item","on_true":{"type":"catharsis:redirect","slot":"head","model":$plain},"on_false":$plain}]}}""", stats = stats)!!)
        val models = out.getAsJsonArray("models")
        assertEquals(1, models.size())
        assertEquals(json(plain), models[0].asJsonObject.get("on_true"))
        assertEquals(2, stats.nodes)
    }

    @Test
    fun catharsisTints() {
        val out = json(PackConverter.item(json("""{"model":{"type":"minecraft:model","model":"a:b","tints":[{"type":"catharsis:config","pack":"p","id":"c"},
            {"type":"catharsis:redirect","slot":"head","source":{"type":"minecraft:dye","default":5}},{"type":"minecraft:constant","value":3}]}}"""),
            PackConverter.Stats(), mapOf("c" to 123))!!.get("model").toString())
        val tints = out.getAsJsonArray("tints")
        assertEquals(123, tints[0].asJsonObject.get("value").asInt)
        assertEquals("minecraft:dye", tints[1].asJsonObject.get("type").asString)
        assertEquals(3, tints[2].asJsonObject.get("value").asInt)
    }

    private fun meta(extra: String) = """{"pack":{"pack_format":64,"description":"x"},"catharsis:pack/v1":{"id":"p","version":"1",
        "config":[{"type":"boolean","id":"on","default":true},{"type":"boolean","id":"off"},
        {"type":"tab","title":"t","options":[{"type":"dropdown","id":"dd","options":[{"value":"a"},{"value":"b","default":true}]}]}]}$extra}"""

    @Test
    fun convertsWholePack() {
        val overlays = ""","fabric:overlays":{"entries":[
            {"directory":"on","condition":{"condition":"catharsis:config","pack":"p","id":"on"}},
            {"directory":"off","condition":{"condition":"catharsis:config","pack":"p","id":"off"}},
            {"directory":"dd_b","condition":{"condition":"fabric:and","values":[{"condition":"catharsis:config","pack":"p","id":"dd","value":"b"},{"condition":"catharsis:skyblock"}]}},
            {"directory":"mod","condition":{"condition":"fabric:all_mods_loaded","values":["x"]}}]}"""
        val input = linkedMapOf(
            "pack.mcmeta" to meta(overlays).toByteArray(),
            "pack.png" to byteArrayOf(1, 2),
            "assets/skyblock/items/hyperion.json" to """{"model":{"type":"catharsis:glint","glint":true,"model":$plain}}""".toByteArray(),
            "assets/skyblock/items/plain.json" to """{"model": $plain}""".toByteArray(),
            "assets/skyblock/items/gone.json" to """{"model":{"type":"catharsis:fallthrough"}}""".toByteArray(),
            "assets/skyblock/catharsis/armors/x.json" to "{}".toByteArray(),
            "assets/catharsis/misc_items.json" to "{}".toByteArray(),
            "assets/catharsis/models/item/keep.json" to "{}".toByteArray(),
            "config.catharsis.json" to """[{"type":"boolean","id":"on","default":true},{"type":"dropdown","id":"dd","options":[{"value":"b","default":true}]}]""".toByteArray(),
            "on/assets/skyblock/items/plain.json" to """{"model":{"type":"minecraft:empty"}}""".toByteArray(),
            "off/assets/skyblock/items/hyperion.json" to "{}".toByteArray(),
            "dd_b/assets/a/textures/t.png" to byteArrayOf(3),
            "mod/assets/a/textures/m.png" to byteArrayOf(4),
        )
        val res = PackConverter.convert(input)
        val files = res.files
        assertEquals(json(plain), json(String(files["assets/skyblock/items/hyperion.json"]!!)).get("model"))
        assertEquals("""{"model":{"type":"minecraft:empty"}}""", String(files["assets/skyblock/items/plain.json"]!!))
        assertFalse("assets/skyblock/items/gone.json" in files)
        assertFalse("assets/skyblock/catharsis/armors/x.json" in files)
        assertFalse("assets/catharsis/misc_items.json" in files)
        assertTrue("assets/catharsis/models/item/keep.json" in files)
        assertFalse("config.catharsis.json" in files)
        assertTrue("assets/a/textures/t.png" in files)
        assertTrue("mod/assets/a/textures/m.png" in files)
        assertFalse(files.keys.any { it.startsWith("on/") || it.startsWith("off/") || it.startsWith("dd_b/") })
        val meta = json(String(files["pack.mcmeta"]!!))
        assertFalse(meta.has("catharsis:pack/v1"))
        assertEquals(1, meta.getAsJsonObject("fabric:overlays").getAsJsonArray("entries").size())
        assertEquals(1, res.stats.items)
        assertEquals(1, res.stats.dropped)
        assertEquals(2, res.stats.overlays)
    }

    @Test
    fun configDefaults() {
        val d = PackConverter.defaults(json(meta("")).getAsJsonObject("catharsis:pack/v1").getAsJsonArray("config"))
        assertEquals(true, d["on"]!!.asBoolean)
        assertEquals(false, d["off"]!!.asBoolean)
        assertEquals("b", d["dd"]!!.asString)
    }

    @Test
    fun outName() {
        assertEquals("Pack (EC)", PackConverter.outName("Pack.cats.zip"))
        assertEquals("Pack (EC)", PackConverter.outName("Pack.zip"))
        assertEquals("Pack (EC)", PackConverter.outName("Pack.cats"))
        assertEquals("Pack (EC)", PackConverter.outName("Pack"))
    }

    private fun catsFile(): ByteArray {
        val data = ByteArrayOutputStream()
        val a = "hello".toByteArray()
        val b = ByteArrayOutputStream().also { GZIPOutputStream(it).use { g -> g.write("world".toByteArray()) } }.toByteArray()
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).run {
            writeInt(0x43415453); writeByte(1)
            writeShort(2)
            writeByte(0); writeByte(1); writeBytes("a"); writeInt(0); writeInt(a.size); writeByte(0xFF)
            writeByte(1); writeByte(3); writeBytes("dir")
            writeShort(1)
            writeByte(0); writeByte(5); writeBytes("b.txt"); writeInt(a.size); writeInt(b.size); writeByte(0xFE)
        }
        data.write(a); data.write(b)
        bytes.write(data.toByteArray())
        return bytes.toByteArray()
    }

    @Test
    fun readsCats() {
        val files = PackConverter.cats(catsFile())
        assertEquals("hello", String(files["a"]!!))
        assertEquals("world", String(files["dir/b.txt"]!!))
    }

    @Test
    fun ids() {
        assertEquals("double_plant.4", CustomTextures.base("DOUBLE_PLANT:4"))
        assertEquals("hyperion", CustomTextures.base("HYPERION"))
        val pet = CompoundTag().apply { putString("petInfo", """{"type":"GOLDEN_DRAGON","tier":"LEGENDARY"}""") }
        assertEquals("pets/golden_dragon", CustomTextures.sub(pet, "PET"))
        val book = CompoundTag().apply { put("enchantments", CompoundTag().apply { putInt("ultimate_wise", 5) }) }
        assertEquals("enchantments/ultimate_wise", CustomTextures.sub(book, "ENCHANTED_BOOK"))
        book.getCompoundOrEmpty("enchantments").putInt("sharpness", 5)
        assertNull(CustomTextures.sub(book, "ENCHANTED_BOOK"))
        val rune = CompoundTag().apply { put("runes", CompoundTag().apply { putInt("BLOOD_2", 3) }) }
        assertEquals("runes/blood_2", CustomTextures.sub(rune, "RUNE"))
        assertEquals("potions/water", CustomTextures.sub(CompoundTag(), "POTION"))
        assertEquals("potions/speed", CustomTextures.sub(CompoundTag().apply { putString("potion_type", "POTION"); putString("potion", "speed") }, "POTION"))
        assertNull(CustomTextures.sub(CompoundTag(), "HYPERION"))
    }
}
