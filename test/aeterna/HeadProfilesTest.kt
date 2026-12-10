package io.github.aeterna

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

// PD5: item caches judge a head by the skin vanilla's head renderer actually drew (after every mod's hook), never by a profile
// they re-derive from the stack; a resolution that drew a still-loading skin is never kept.
class HeadProfilesTest {
    @Test fun aWindowReportsTheFirstSkinStillLoadingAndNothingOutsideIt() {
        val loading = CompletableFuture<Any>()
        val loaded = CompletableFuture.completedFuture<Any>(Any())
        HeadProfiles.begin()
        HeadProfiles.note(loaded)
        assertNull(HeadProfiles.end(), "every drawn skin had loaded")

        HeadProfiles.begin()
        HeadProfiles.note(loaded)
        HeadProfiles.note(loading)
        HeadProfiles.note(CompletableFuture<Any>())
        assertSame(loading, HeadProfiles.end(), "the first still-loading lookup")

        // outside a window (or on another thread) a head drawn is nobody's resolution
        HeadProfiles.note(loading)
        assertNull(HeadProfiles.end())
        HeadProfiles.begin()
        val t = Thread { HeadProfiles.note(loading) }
        t.start(); t.join()
        assertNull(HeadProfiles.end(), "another thread's head is not this resolution's")
    }

    @Test fun aWindowLeftOpenByAThrowingResolutionIsResetAndCounted() {
        val before = HeadProfiles.reopened
        HeadProfiles.begin()
        HeadProfiles.note(CompletableFuture<Any>())
        HeadProfiles.begin()
        assertEquals(before + 1, HeadProfiles.reopened)
        assertNull(HeadProfiles.end(), "the reopened window starts clean")
    }

    // the caches never re-derive a head profile (Pack Disabler's or the stack's own): every hook would have to be known to them
    @Test fun noItemCacheDerivesAHeadProfileItself() {
        for (f in listOf("src/aeterna/gui/GuiItemCache.java", "src/aeterna/ItemAppearanceCache.java")) {
            val src = Files.readString(Path.of(f))
            assertFalse("PackDisabler" in src, "$f calls Pack Disabler")
            assertFalse("playerSkinRenderCache()" in src, "$f asks the skin cache about a profile it derived")
            assertTrue("HeadProfiles." in src, "$f must judge heads through HeadProfiles")
        }
        val aeterna = Files.walk(Path.of("src/aeterna")).use { s -> s.filter { it.toString().endsWith(".java") }.toList() }
        for (f in aeterna) assertFalse("render.PackDisabler.profile" in Files.readString(f), "$f re-derives Pack Disabler's head profile")
        val mixin = Files.readString(Path.of("src/aeterna/mixin/PlayerHeadProfileCaptureMixin.java"))
        assertTrue("PlayerSkinRenderCache;getOrDefault(Lnet/minecraft/world/item/component/ResolvableProfile;)" in mixin)
        assertFalse("require = 0" in mixin, "the capture is required, like ItemRootCaptureMixin")
        assertTrue("\"PlayerHeadProfileCaptureMixin\"" in Files.readString(Path.of("src/resources/aeterna.mixins.json")))
    }

    // both caches open the window right around the resolution they may keep, and a deferred head is never put in a cache
    @Test fun cachesKeepOnlyResolutionsWhoseSkinsHadLoaded() {
        val gui = Files.readString(Path.of("src/aeterna/gui/GuiItemCache.java"))
        assertEquals(2, Regex("HeadProfiles\\.begin\\(\\);").findAll(gui).count())
        assertEquals(2, Regex("skin = HeadProfiles\\.end\\(\\);").findAll(gui).count())
        assertEquals(2, Regex("if \\(skin != null\\) \\{\\s*return deferHead\\(").findAll(gui).count())
        val app = Files.readString(Path.of("src/aeterna/ItemAppearanceCache.java")).replace("\r\n", "\n")
        assertTrue("boolean skinsLoaded = HeadProfiles.end() == null;" in app)
        assertTrue(app.indexOf("boolean skinsLoaded = HeadProfiles.end() == null;") < app.indexOf("if (!RenderStateCache.appearanceCaching()) {\n         return;\n      }\n      Holder h"),
            "record closes the window before any early return")
    }
}
