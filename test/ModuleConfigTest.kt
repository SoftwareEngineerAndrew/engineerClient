package com.engineerclient

import com.adm.config.ModuleConfig
import com.engineerclient.misc.DiskWrites
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ModuleConfigTest {
    private fun array(s: String) = JsonParser.parseString(s) as JsonArray
    private fun entry(s: String) = JsonParser.parseString(s) as JsonObject

    @Test fun keepsWhatIsNotRegistered() {
        val file = array("""[{"name":"Other","enabled":true,"settings":{"a":1}},{"name":"splits","enabled":false,"settings":{"old":2,"b":3}}]""")
        val out = ModuleConfig.merge(file, listOf(entry("""{"name":"Splits","enabled":true,"settings":{"b":4}}"""), entry("""{"name":"New","enabled":true,"settings":{}}""")))
        assertEquals(array("""[{"name":"Other","enabled":true,"settings":{"a":1}},{"name":"Splits","enabled":true,"settings":{"old":2,"b":4}},{"name":"New","enabled":true,"settings":{}}]"""), out)
    }

    @Test fun entryWithoutSettings() {
        val out = ModuleConfig.merge(array("""[3,{"enabled":true},{"name":"A"}]"""), listOf(entry("""{"name":"A","enabled":true,"settings":{"b":4}}""")))
        assertEquals(array("""[3,{"enabled":true},{"name":"A","enabled":true,"settings":{"b":4}}]"""), out)
    }

    /** A slow disk holds up the writer, not the caller; reading the config again waits for the write. */
    @Test fun savingDoesNotWaitForTheDisk() {
        val file = createTempDirectory().resolve("modules.json").toFile()
        file.writeText("""[{"name":"Other","enabled":true,"settings":{}}]""")
        val config = ModuleConfig(file)
        val disk = CountDownLatch(1)
        DiskWrites.write { disk.await(10, TimeUnit.SECONDS) }
        val before = file.lastModified().also { file.setLastModified(1_000_000L) }
        config.save()
        assertEquals(1_000_000L, file.lastModified())
        disk.countDown()
        config.load()
        assertTrue(file.lastModified() >= before)
        assertEquals("Other", array(file.readText())[0].asJsonObject["name"].asString)
    }
}
