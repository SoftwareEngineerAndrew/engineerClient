package io.github.aeterna.prof

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Owner decision (tech-debt flag "prof registry"): engines register their /aeterna prof sections in one line each.
class ProfSectionsTest {
    @AfterTest fun clear() = ProfSections.resetForTest()

    // T02 step 1: each window fragment's render-thread cost is measured and reported as valid JSON, and the flush parts too
    @Test fun windowFragmentsAndFlushPartsAreTimed() {
        ProfSections.resetForTest()
        ProfSections.resetWindowTiming()
        ProfSections.register("slow", { "{}" }, null, "ws", { Thread.sleep(2); "{\"w\": 1}" })
        ProfSections.windowFragments()
        ProfSections.windowFragments()
        val o = com.google.gson.JsonParser.parseString(ProfSections.windowTimingJson(2)).asJsonObject.getAsJsonObject("ws")
        assertTrue(o.get("avgUs").asDouble >= 1500.0 && o.get("maxUs").asDouble >= o.get("avgUs").asDouble * 0.5, o.toString())
        val parts = com.google.gson.JsonParser.parseString(AeternaProfiler.flushPartsJson(0)).asJsonObject
        assertEquals(AeternaProfiler.FLUSH_PARTS.toList(), parts.keySet().toList())
    }

    @Test fun summariesWindowsAndStartsComeFromTheRegistry() {
        ProfSections.resetForTest()
        var started = 0
        ProfSections.register("a", { "{\"x\": 1}" }, { started++ }, "wa", { "{\"w\": 2}" })
        ProfSections.register("b", { throw IllegalStateException("boom \"q\"") }, { throw IllegalStateException("start") })
        ProfSections.register("c", { "{}" }, { started++ })
        ProfSections.startAll()
        assertEquals(2, started, "a failing start hook does not stop the others")
        val sb = StringBuilder()
        ProfSections.appendSummaries(sb)
        val out = sb.toString()
        assertTrue("  \"a\": {\"x\": 1},\n" in out && "  \"c\": {},\n" in out)
        assertTrue("\"b\": {\"error\": \"java.lang.IllegalStateException: boom \\\"q\\\"\"}" in out, out)
        assertEquals(",\"wa\":{\"w\": 2}", ProfSections.windowFragments())
        ProfSections.register("a", { "{\"x\": 9}" })
        assertEquals(3, ProfSections.size(), "re-registering replaces")
        assertEquals("", ProfSections.windowFragments(), "the replacement has no window")
    }

    @Test fun noEngineFieldsAreLeft() {
        val prof = Files.readString(Path.of("src/aeterna/prof/AeternaProfiler.java"))
        assertFalse(Regex("""public static volatile java\.util\.function\.@Nullable Supplier<String> \w+(Json|Window)\b""").containsMatchIn(prof))
        assertTrue("ProfSections.startAll();" in prof && "ProfSections.appendSummaries(sb);" in prof && "ProfSections.windowFragments()" in prof)
        val owners = mapOf("src/performance/TickEngine.kt" to "\"tickWave\"", "src/performance/HookEngine.kt" to "\"hookWave\"",
            "src/render/overlay/WorldOverlays.kt" to "\"worldOverlays\"", "src/render/PackDisabler.kt" to "\"packDisabler\"",
            "src/render/terrain/TerrainDraw.kt" to "\"terrainDraw\"", "src/performance/ChunkBuildEngine.kt" to "\"chunkBuild\"",
            "src/performance/ItemNameTagEngine.kt" to "\"nameTagsItems\"", "src/performance/EntityEngine.kt" to "\"entityInstancing\"")
        for ((f, key) in owners) assertTrue("ProfSections.register($key" in File(f).readText(), "$f registers $key")
    }
}
