package io.github.aeterna

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Replay audit A1: every cached name (live pose-only entry, hologram resident) keys on all of EngineerClient's own name inputs.
class NameInputsTest {
    private fun sources(root: String, ext: Set<String>): List<Path> = Files.walk(Path.of(root)).use { s ->
        s.filter { p -> ext.any { p.toString().endsWith(it) } }.toList()
    }

    // Each EC hook that rewrites a name, with its declared inputs. A new hook fails here until its inputs are routed:
    // settings / module toggles -> HudVersions.settings (automatic), synced data -> SynchedEntityDataMixin (automatic),
    // anything else per entity -> RenderStateCache.onEcTagInputsChanged.
    private val reviewed = mapOf(
        "src/adm/mixin/mixins/EntityRendererMixin.java" to "ec\$compactDamage: Visibility.damageName (setting, custom name) + HighlightLook.tagName (settings, custom name, claim)",
    )

    @Test fun everyNameRewriteHookIsReviewed() {
        val hooks = sources("src", setOf(".java", ".kt")).filter { p ->
            val t = Files.readString(p)
            Regex("""method\s*=\s*\{?\s*"getNameTag""").containsMatchIn(t) && "@Invoker" !in t
        }.map { it.toString().replace('\\', '/') }.toSet()
        assertEquals(reviewed.keys, hooks, "a new getNameTag hook: declare its inputs (NameInputsTest.reviewed)")
    }

    @Test fun featureCodeUsesTheSingleEntryPoint() {
        val offenders = sources("src", setOf(".java", ".kt")).filter { p ->
            val n = p.toString().replace('\\', '/')
            !n.startsWith("src/aeterna/") && Files.readString(p).let { "dirtyName" in it || "clearEcHide" in it }
        }
        assertEquals(emptyList(), offenders, "go through RenderStateCache.onEcTagInputsChanged")
        val look = Files.readString(Path.of("src/misc/HighlightLook.kt"))
        assertEquals(3, Regex("""RenderStateCache::onEcTagInputsChanged|RenderStateCache\.onEcTagInputsChanged\(""").findAll(look).count(), "claim, unclaim, reset")
    }

    @Test fun theLiveNameKeyCarriesTheSettingsVersion() {
        val src = Files.readString(Path.of("src/aeterna/RenderStateCache.java"))
        assertTrue("nameEcKey(e.nameInputs, io.github.aeterna.gui.HudVersions.settings)" in src)
        val resident = Files.readString(Path.of("src/aeterna/residency/EntityResident.java"))
        assertTrue("this.nameSettings != HudVersions.settings" in resident, "hologram names key on the same settings version")
    }
}
