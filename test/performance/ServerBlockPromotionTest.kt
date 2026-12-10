package com.engineerclient.performance

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Latency audit bug 5, measured before any change: the flag-8 promotion vs Sodium's own important-rebuild rule.
class ServerBlockPromotionTest {
    @Test fun observationOnlyAndLoadsWithoutSodium() {
        val src = Files.readString(Path.of("src/performance/ServerBlockPromotion.java"))
        assertFalse(Regex("""^import net\.caffeinemc""", RegexOption.MULTILINE).containsMatchIn(src), "must load without Sodium (the mixin runs on vanilla too)")
        // Sodium's distance is read from Sodium, never copied (a copied 16 would be a second guessed number)
        assertTrue("getDeclaredField(\"NEARBY_REBUILD_DISTANCE\")" in src && "isModLoaded(\"sodium\")" in src)
        // Sodium's arithmetic: section centre = origin + 8, squared distance to the camera, strict <
        assertTrue("(pos.getX() & ~15) + 8" in src && "dx * dx + dy * dy + dz * dz < near" in src)
        val mixin = Files.readString(Path.of("src/aeterna/mixin/ClientLevelMixin.java"))
        assertTrue("ServerBlockPromotion.note(pos, promote);" in mixin)
        assertTrue("return promote ? flags | 8 : flags;" in mixin, "the decision itself is unchanged")
        val engine = Files.readString(Path.of("src/performance/ChunkBuildEngine.kt"))
        for (c in listOf("serverBlockUpdates", "promotedSodiumIgnores", "sodiumNearNotPromoted")) assertTrue("\"$c\" to" in engine, c)
        assertTrue("ServerBlockPromotion.describe()" in engine, "the guessed radius is on the overlay")
    }
}
