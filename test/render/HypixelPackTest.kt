package com.engineerclient.render

import com.engineerclient.render.HypixelPack.Push
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HypixelPackTest {
    private val hash = "b6489496d6566c7dd14a4eb5afe6b996347f7aee"
    private val url = "https://resourcepacks.hypixel.net/SkyBlock/7eb928fa-e9ce-4b23-a5d4-cdeceb32c694/97.zip"
    private val dir = Files.createTempDirectory("hypixelpack")

    @Test
    fun interceptsOnlyHypixelSkyBlockWhileActiveWithALocalPack() {
        val loaded = dir.resolve(HypixelPack.file(hash))
        val older = dir.resolve("2558b7f16803df2cdb00ab6174fbbc618ff41862.zip")
        assertEquals(Push.LOADED, HypixelPack.decide(url, hash, true, loaded))
        assertEquals(Push.LOADED, HypixelPack.decide(url, hash.uppercase(), true, loaded))
        assertEquals(Push.RELOAD, HypixelPack.decide(url, hash, true, older))
        assertEquals(Push.VANILLA, HypixelPack.decide(url, hash, false, loaded))
        assertEquals(Push.VANILLA, HypixelPack.decide(url, hash, true, null))
        assertEquals(Push.VANILLA, HypixelPack.decide("https://resourcepacks.hypixel.net/Bedwars/x/97.zip", hash, true, loaded))
        assertEquals(Push.VANILLA, HypixelPack.decide("https://example.com/hypixel.net/SkyBlock/97.zip", hash, true, loaded))
        assertEquals(Push.VANILLA, HypixelPack.decide("https://hypixel.net.example.com/SkyBlock/97.zip", hash, true, loaded))
        assertEquals(Push.VANILLA, HypixelPack.decide(url, "", true, loaded))
        assertEquals(Push.VANILLA, HypixelPack.decide(url, "../../mods/x", true, loaded))
    }

    @Test
    fun urlAndHashChecks() {
        assertTrue(HypixelPack.skyblockUrl(url))
        assertTrue(HypixelPack.skyblockUrl("https://hypixel.net/SkyBlock/a.zip"))
        assertFalse(HypixelPack.skyblockUrl("not a url"))
        assertTrue(HypixelPack.validHash(hash))
        assertFalse(HypixelPack.validHash(hash.dropLast(1)))
        assertFalse(HypixelPack.validHash(hash.dropLast(1) + "g"))
        assertEquals("$hash.zip", HypixelPack.file(hash.uppercase()))
    }

    private val api = """{"success":true,"packs":[
        {"id":"Bedwars","versions":[{"packFormat":97,"hash":"0000000000000000000000000000000000000000","url":"https://x.hypixel.net/b.zip"}]},
        {"id":"SkyBlock","versions":[
            {"packFormat":84,"hash":"2558b7f16803df2cdb00ab6174fbbc618ff41862","url":"https://resourcepacks.hypixel.net/SkyBlock/d/84.zip"},
            {"packFormat":97,"hash":"B6489496D6566C7DD14A4EB5AFE6B996347F7AEE","url":"$url"}]}]}"""

    @Test
    fun picksTheSkyBlockPackForOurFormat() {
        assertEquals(url to hash, HypixelPack.info(api))
        assertEquals("https://resourcepacks.hypixel.net/SkyBlock/d/84.zip", HypixelPack.info(api, "84").first)
        assertFailsWith<IllegalStateException> { HypixelPack.info(api, "104") }
        assertFailsWith<NoSuchElementException> { HypixelPack.info("""{"packs":[]}""") }
    }

    @Test
    fun cacheKeepsTheNewestZip() {
        assertNull(HypixelPack.cleanup(dir))
        val old = Files.createFile(dir.resolve("a.zip")).also { Files.setLastModifiedTime(it, FileTime.fromMillis(1000)) }
        val new = Files.createFile(dir.resolve("b.zip")).also { Files.setLastModifiedTime(it, FileTime.fromMillis(2000)) }
        val tmp = Files.createFile(dir.resolve("c.zip.tmp"))
        val other = Files.createFile(dir.resolve("notes.txt"))
        assertEquals("b.zip", HypixelPack.cleanup(dir)?.name)
        assertTrue(new.exists())
        assertFalse(old.exists())
        assertFalse(tmp.exists())
        assertTrue(other.exists())
    }
}
