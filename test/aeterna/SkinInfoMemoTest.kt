package io.github.aeterna

import java.nio.file.Files
import java.nio.file.Path
import net.minecraft.client.renderer.PlayerSkinRenderCache
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode

// P05: the memo mirrors vanilla's getOrDefault (resolved answer, else default) and its expireAfterAccess.
class SkinInfoMemoTest {
    @Test
    fun vanillaGetOrDefaultIsLookupGetNowOrElseThenDefault() {
        val n = ClassNode()
        javaClass.classLoader.getResourceAsStream("net/minecraft/client/renderer/PlayerSkinRenderCache.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) }
        val calls = n.methods.single { it.name == "getOrDefault" }.instructions.filterIsInstance<MethodInsnNode>().map { "${it.owner.substringAfterLast('/')}.${it.name}" }
        assertEquals(listOf("PlayerSkinRenderCache.lookup", "Optional.empty", "CompletableFuture.getNow", "Optional.orElse", "LoadingCache.getUnchecked"), calls)
        assertEquals(1, calls.count { it == "Optional.orElse" }, "the store hook's single target")
    }

    @Test
    fun touchIntervalIsDerivedFromVanillasExpiry() {
        assertEquals(PlayerSkinRenderCache.CACHE_DURATION.toNanos(), SkinInfoMemo.CACHE_NS)
        assertEquals(SkinInfoMemo.CACHE_NS / 2, SkinInfoMemo.TOUCH_NS)
    }

    // the audit's case: stored at t0, drawn until t0+2.4 min, hidden, drawn again at t0+6 min. Vanilla still answers resolved then
    // (expireAfterAccess from the last draw, t0+7.4 min), so the memo must too; at t0+7.5 min both have expired.
    @Test
    fun lifetimeRunsFromTheLastDrawLikeVanilla() {
        val min = 60_000_000_000L
        val t0 = 1_000L * min
        var lastUse = t0
        val touch = t0
        var t = t0
        while (t < t0 + 24 * min / 10) {
            assertEquals(SkinInfoMemo.HIT, SkinInfoMemo.decide(t, lastUse, touch), "drawn every frame before a touch is due")
            lastUse = t
            t += min / 100
        }
        assertEquals(SkinInfoMemo.HIT_TOUCH, SkinInfoMemo.decide(t0 + 6 * min, lastUse, touch), "vanilla still has it: answered, Guava touched")
        assertEquals(SkinInfoMemo.MISS, SkinInfoMemo.decide(lastUse + SkinInfoMemo.CACHE_NS, lastUse, touch), "vanilla expired it too")
        assertEquals(SkinInfoMemo.HIT_TOUCH, SkinInfoMemo.decide(t0 + SkinInfoMemo.TOUCH_NS, t0 + SkinInfoMemo.TOUCH_NS - 1, t0), "touch while drawn")
    }

    @Test
    fun wired() {
        assertTrue("\"PlayerSkinRenderCacheMemoMixin\"" in Files.readString(Path.of("src/resources/aeterna.mixins.json")))
        assertTrue("SkinInfoMemo.clear()" in Files.readString(Path.of("src/aeterna/ItemAppearanceCache.java")))
        assertTrue("SkinInfoMemo.resolved(profile)" in Files.readString(Path.of("src/aeterna/HeadProfiles.java")))
        val cap = Files.readString(Path.of("src/aeterna/mixin/PlayerHeadProfileCaptureMixin.java"))
        assertTrue(cap.indexOf("HeadProfiles.onExtract") in 0 until cap.indexOf("SkinInfoMemo.answer(cache, profile, original)"), "capture before the memo answers")
        assertTrue("cancellable" !in Files.readString(Path.of("src/aeterna/mixin/PlayerSkinRenderCacheMemoMixin.java")), "no per-head allocation")
        assertEquals(SkinInfoMemo.COUNTERS.size, SkinInfoMemo.counters().size)
    }
}
