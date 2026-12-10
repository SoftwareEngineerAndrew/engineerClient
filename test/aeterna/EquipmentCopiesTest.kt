package io.github.aeterna

import net.minecraft.SharedConstants
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.data.registries.VanillaRegistries
import net.minecraft.server.Bootstrap
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

// R1: last frame's equipment copy is reused only when a fresh copy would be identical to it.
class EquipmentCopiesTest {
    @BeforeTest fun boot() {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(VanillaRegistries.createWorldLookup()).forEach { it.apply() }
    }

    private fun ok(
        same: Boolean = true, v: Int = 3, rv: Int = 3, c: Int = 1, rc: Int = 1, p: Int = 0, rp: Int = 0, cv: Int = 0, rcv: Int = 0, cc: Int = 1,
    ) = EquipmentCopies.reusable(same, v, rv, c, rc, p, rp, cv, rcv, cc)

    @Test fun reusedOnlyWhenAFreshCopyWouldBeIdentical() {
        assertTrue(ok())
        assertFalse(ok(same = false), "the slot holds another stack object")
        assertFalse(ok(v = 4), "source edited in place (component mutator)")
        assertFalse(ok(c = 2), "source count changed")
        assertFalse(ok(p = 5), "source pop time changed")
        assertFalse(ok(cv = 1), "someone edited last frame's copy")
        assertFalse(ok(cc = 2), "someone changed last frame's copy's count")
        assertFalse(ok(v = -1, rv = -1), "untracked component map: never reused")
        assertFalse(ok(cv = -1, rcv = -1), "untracked copy: never reused")
    }

    // without the component-version mixin (unit tests) every map is untracked: always a fresh, equal, distinct copy
    @Test fun untrackedStacksAlwaysCopyLikeVanilla() {
        val memo = EquipmentCopies.Memo()
        val helmet = ItemStack(Items.DIAMOND_HELMET)
        val a = EquipmentCopies.memoCopy(memo, EquipmentCopies.HEAD, helmet)
        val b = EquipmentCopies.memoCopy(memo, EquipmentCopies.HEAD, helmet)
        assertNotSame(helmet, a)
        assertNotSame(a, b)
        assertTrue(ItemStack.matches(helmet, a) && ItemStack.matches(helmet, b))
    }

    @Test fun armorSlotsMapToTheirOwnMemoSlots() {
        assertEquals(listOf(0, 1, 2, 3), listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET).map(EquipmentCopies::armorSlot))
        assertEquals(-1, EquipmentCopies.armorSlot(EquipmentSlot.MAINHAND))
    }
}

// R1: the culling prefilter's per-class profile is read off the renderer, never looked up per entity per frame
class CullProfileOnRendererTest {
    @Test fun computeBoxReadsTheRenderersOwnProfile() {
        val src = java.nio.file.Files.readString(java.nio.file.Path.of("src/aeterna/culling/EntityCullPredicate.java")).replace("\r\n", "\n")
        val body = src.substringAfter("private static int computeBox(Entity e) {").substringBefore("\n   }\n")
        assertTrue("profileFor(r)" in body && "PROFILES.get" !in body, "computeBox must not do a ClassValue lookup per call")
        val lookup = src.substringAfter("static Profile profileFor(EntityRenderer<?, ?> r) {").substringBefore("\n   }\n")
        assertTrue(lookup.indexOf("aeterna\$cullProfile()") in 0 until lookup.indexOf("PROFILES.get"), "the renderer's copy first")
        val config = java.nio.file.Files.readString(java.nio.file.Path.of("src/resources/aeterna.mixins.json"))
        assertTrue("\"EntityRendererCullProfileMixin\"" in config && "\"HumanoidEquipmentCopyMixin\"" in config && "\"ArmedHandCopyMixin\"" in config)
    }
}
