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

    @Test
    fun wired() {
        assertTrue("\"PlayerSkinRenderCacheMemoMixin\"" in Files.readString(Path.of("src/resources/aeterna.mixins.json")))
        assertTrue("SkinInfoMemo.clear()" in Files.readString(Path.of("src/aeterna/ItemAppearanceCache.java")))
        assertTrue("SkinInfoMemo.resolved(profile)" in Files.readString(Path.of("src/aeterna/HeadProfiles.java")))
        val cap = Files.readString(Path.of("src/aeterna/mixin/PlayerHeadProfileCaptureMixin.java"))
        assertTrue(cap.indexOf("HeadProfiles.onExtract") in 0 until cap.indexOf("SkinInfoMemo.get(profile)"), "capture before the memo answers")
        assertTrue("cancellable" !in Files.readString(Path.of("src/aeterna/mixin/PlayerSkinRenderCacheMemoMixin.java")), "no per-head allocation")
        assertEquals(SkinInfoMemo.COUNTERS.size, SkinInfoMemo.counters().size)
    }
}
