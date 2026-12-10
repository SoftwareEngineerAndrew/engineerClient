package io.github.aeterna.terrain

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Owner decision (tech-debt flag "MDI tripwire"): the tripwire clears only when its cause can be gone (renderer rebuilt, resource
// reload, device capabilities changed), never on a toggle; the A/B block it fired in is tainted and never fitted.
class TerrainTripwireTest {
    private fun src(p: String) = Files.readString(Path.of(p)).replace("\r\n", "\n")

    @Test fun aToggleNeverClearsTheTripwire() {
        val r = src("src/aeterna/terrain/TerrainMdiRenderer.java")
        val reset = r.substring(r.indexOf("public static void reset(boolean mdiOn)"))
        val body = reset.substring(0, reset.indexOf("\n   }\n"))
        assertFalse("tripwireDisabled = false" in body, "reset (the module switch) must not re-arm MDI")
        assertFalse("clearTripwire(" in body)
        // the only assignment to false is in clearTripwire
        assertTrue(Regex("""tripwireDisabled = false""").findAll(r).count() == 1)
        val clear = r.substring(r.indexOf("static void clearTripwire(String cause)"))
        assertTrue(clear.substring(0, clear.indexOf("\n   }\n")).contains("tripwireDisabled = false"))
    }

    @Test fun causeGonePointsClearIt() {
        val r = src("src/aeterna/terrain/TerrainMdiRenderer.java")
        val deleted = r.substring(r.indexOf("public static void onRendererDeleted()"))
        assertTrue(deleted.substring(0, deleted.indexOf("\n   }\n")).contains("clearTripwire(\"rendererDeleted\")"))
        assertTrue("clearTripwire(\"capabilitiesChanged\")" in r && "!tripCapabilities.equals(TerrainDrawStats.capabilities)" in r,
            "a re-probe clears only when the device changed")
        val p = src("src/aeterna/terrain/TerrainMdiPipelines.java")
        assertTrue("TerrainMdiRenderer.clearTripwire(\"resourceReload\")" in p)
    }

    @Test fun theBlockItFiredInIsTainted() {
        val r = src("src/aeterna/terrain/TerrainMdiRenderer.java")
        val fail = r.substring(r.indexOf("private static void midPassFailure("))
        assertTrue(fail.substring(0, fail.indexOf("\n   }\n")).contains("AbHarness.taint(\"terrainTripwire\")"))
        val a = src("src/aeterna/prof/AbAnalysis.java")
        assertTrue("b.taint() == null" in a, "tainted blocks never enter a fit")
        val kt = src("src/render/terrain/TerrainDraw.kt")
        assertFalse("tripwire cleared" in kt, "the switch log no longer claims a toggle clears it")
    }
}
