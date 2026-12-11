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

    // every reader of renderInfoCache is redirected: only lookup and createLookup read it (plus the constructor's write)
    @Test
    fun renderInfoCacheIsReadOnlyInLookupAndCreateLookup() {
        val n = ClassNode()
        javaClass.classLoader.getResourceAsStream("net/minecraft/client/renderer/PlayerSkinRenderCache.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) }
        val readers = n.methods.filter { m -> m.instructions.any { it is org.objectweb.asm.tree.FieldInsnNode && it.opcode == org.objectweb.asm.Opcodes.GETFIELD && it.name == "renderInfoCache" } }.map { it.name }.sorted()
        assertEquals(listOf("createLookup", "lookup"), readers)
        assertEquals("expireAfterAccess", n.methods.single { it.name == "<init>" }.instructions.filterIsInstance<MethodInsnNode>().first { it.name.startsWith("expireAfter") }.name)
    }

    // audit scenario: an equal profile in a different object, drawn after a memo-only stretch let Guava expire, gets the
    // resolved future vanilla would still hold, never a pending re-resolve (default skin)
    @Test
    fun equalInstancesShareVanillasLifetime() {
        var clock = 0L
        var loads = 0
        val cache: com.google.common.cache.LoadingCache<Any, Any> = com.google.common.cache.CacheBuilder.newBuilder()
            .ticker(object : com.google.common.base.Ticker() { override fun read() = clock })
            .expireAfterAccess(SkinInfoMemo.CACHE_NS, java.util.concurrent.TimeUnit.NANOSECONDS)
            .build(com.google.common.cache.CacheLoader.from { _: Any? -> loads++; java.util.concurrent.CompletableFuture.completedFuture(java.util.Optional.of("v$loads")) })
        SkinInfoMemo.clear()
        val a = String(charArrayOf('p', '1'))
        val b = String(charArrayOf('p', '1'))
        val min = 60_000_000_000L
        val first = SkinInfoMemo.answer(cache, a, clock)
        while (clock < 24 * min / 10) { clock += 16_000_000L; assertTrue(SkinInfoMemo.answer(cache, a, clock) === first) }
        assertEquals(1, loads, "memo hits never reached Guava before a touch was due")
        clock = 6 * min
        assertTrue(SkinInfoMemo.answer(cache, b, clock) === first, "equal instance inside vanilla's lifetime answers the kept future")
        assertEquals(2, loads, "Guava had expired: re-resolve is background work only")
        assertEquals(1, SkinInfoMemo.profiles())
        assertEquals(2, SkinInfoMemo.size())
        clock += SkinInfoMemo.CACHE_NS
        val later = SkinInfoMemo.answer(cache, b, clock)
        assertTrue(later !== first, "past vanilla's lifetime the memo defers to Guava")
        SkinInfoMemo.clear()
    }

    // audit 3: a profile object seen once must not live as long as an equal profile keeps being drawn; a re-resolve counts once
    @Test
    fun deadAliasesExpireWhileTheirProfileIsStillDrawn() {
        var clock = 0L
        var loads = 0
        val cache: com.google.common.cache.LoadingCache<Any, Any> = com.google.common.cache.CacheBuilder.newBuilder()
            .ticker(object : com.google.common.base.Ticker() { override fun read() = clock })
            .expireAfterAccess(SkinInfoMemo.CACHE_NS, java.util.concurrent.TimeUnit.NANOSECONDS)
            .build(com.google.common.cache.CacheLoader.from { _: Any? -> loads++; java.util.concurrent.CompletableFuture.completedFuture(java.util.Optional.of("v$loads")) })
        SkinInfoMemo.clear()
        val drawn = String(charArrayOf('p', '2'))
        SkinInfoMemo.answer(cache, drawn, clock)
        SkinInfoMemo.answer(cache, String(charArrayOf('p', '2')), clock) // a one-off object (menu refresh / re-track)
        assertEquals(2, SkinInfoMemo.size())
        val step = SkinInfoMemo.TOUCH_NS / 4
        while (clock < SkinInfoMemo.CACHE_NS + SkinInfoMemo.TOUCH_NS) { clock += step; SkinInfoMemo.answer(cache, drawn, clock) }
        // audit 4: hits alone (no new object) run the prune at their Guava touches
        assertEquals(1, SkinInfoMemo.size(), "only the drawn object; the dead alias went at a touch")
        SkinInfoMemo.answer(cache, String(charArrayOf('p', '2')), clock) // a new object is aliased to the live profile
        assertEquals(2, SkinInfoMemo.size(), "the drawn object and the newest one")
        assertEquals(1, SkinInfoMemo.profiles())
        val reloadsBefore = SkinInfoMemo.guavaReloads
        repeat(6) { clock += SkinInfoMemo.TOUCH_NS; SkinInfoMemo.answer(cache, drawn, clock) }
        assertTrue(SkinInfoMemo.guavaReloads - reloadsBefore <= 1, "a Guava re-resolve is counted once, not at every touch")
        SkinInfoMemo.clear()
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
        assertTrue("cache == this.renderInfoCache" in Files.readString(Path.of("src/aeterna/mixin/PlayerSkinRenderCacheMemoMixin.java")))
        assertEquals(SkinInfoMemo.COUNTERS.size, SkinInfoMemo.counters().size)
    }
}
