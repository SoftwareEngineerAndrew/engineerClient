package io.github.aeterna

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Owner contract: FPS features never add, remove or change a packet sent to the server, however they are toggled; and hot
// paths carry no per-submit bookkeeping.
class FpsContractPinsTest {
    private fun src(p: String) = Files.readString(Path.of(p))

    @Test fun noFpsFeatureTouchesTheOutgoingCompressor() {
        // Fast Packet Compression set the zlib level of CompressionEncoder: different bytes on the wire for no latency gain
        assertFalse(Files.exists(Path.of("src/aeterna/mixin/CompressionEncoderMixin.java")))
        val mixins = Files.list(Path.of("src/resources")).use { files ->
            files.filter { it.fileName.toString().endsWith(".mixins.json") }.toList().joinToString("\n") { Files.readString(it) }
        }
        assertFalse(mixins.contains("CompressionEncoder"), "a mixin into the packet compressor is back")
        assertFalse(src("src/performance/AeternaModule.kt").contains("Fast Packet Compression"))
        assertFalse(src("src/aeterna/Aeterna.java").contains("fastPacketCompression"))
    }

    @Test fun vanillaModelPrepareCarriesNoPerSubmitDiagnostics() {
        // O8: a per-submit HashMap.addTo duplicated RetainedModelEngine.BY_MODEL at ~1.1 us/frame
        assertFalse(src("src/aeterna/mixin/ModelFeatureRendererMixin.java").contains("Diagnostics."))
        assertFalse(src("src/aeterna/Diagnostics.java").contains("noteModelMiss"))
        assertTrue(src("src/aeterna/Diagnostics.java").contains("RetainedModelEngine.BY_MODEL"))
    }
}
