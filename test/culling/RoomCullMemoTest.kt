package com.engineerclient.culling

import java.nio.file.Files
import java.nio.file.Path
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// Q07: the room verdict per entity is a table read (exact vs keepsSpan), and the dragon-head part of the culling box is
// remembered per head stack (ItemStack.item is final).
class RoomCullMemoTest {
    @Test
    fun hiddenTableEqualsKeepsSpanForEverySpanPair() {
        val rnd = Random(7)
        val masks = listOf(1L, (1L shl 36) - 1, 0b101L, 1L shl 35) + List(40) { rnd.nextLong() and ((1L shl 36) - 1) or 1L }
        for (m in masks) {
            val t = CullState.hiddenTableFor(m)
            for (x0 in 0 until 6) for (x1 in x0 until 6) for (z0 in 0 until 6) for (z1 in z0 until 6) {
                val sx = x0 * 6 + x1; val sz = z0 * 6 + z1
                assertEquals(!CullState.keepsSpan(m, sx, sz), t[sx * CullState.SPANS + sz], "mask $m span $sx,$sz")
            }
        }
        val builds = CullState.hiddenTableBuilds
        CullState.hiddenTableFor(masks.last()); CullState.hiddenTableFor(masks.last())
        assertEquals(builds, CullState.hiddenTableBuilds, "same mask: no rebuild")
    }

    @Test
    fun cullBoxUsesTheMemosAndStorageIsRegistered() {
        val pred = Files.readString(Path.of("src/aeterna/culling/EntityCullPredicate.java"))
        assertTrue("CullHeadMemo.dragonHead(living)" in pred && "is(Items.DRAGON_HEAD)" !in pred)
        val memo = Files.readString(Path.of("src/aeterna/culling/CullHeadMemo.java"))
        assertTrue("head == h.aeterna\$cullHead()" in memo, "identity, never reads the stack on a hit")
        assertTrue("\"LivingEntityCullHeadMemoMixin\"" in Files.readString(Path.of("src/resources/aeterna.mixins.json")))
        val culling = Files.readString(Path.of("src/culling/EntityCulling.kt"))
        assertTrue("CullState.hiddenTableFor(tiles)" in culling && "keepsSpan(tiles" !in culling.substringAfter("private fun room(").substringBefore("private fun kept("))
        val mod = Files.readString(Path.of("src/performance/AeternaModule.kt"))
        assertTrue("CullHeadMemo.enabled = cullHeadMemo && Aeterna.enabled" in mod && "\"cullHeadMemo\"" in mod)
    }
}
