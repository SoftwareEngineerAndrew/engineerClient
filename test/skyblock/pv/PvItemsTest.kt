package com.engineerclient.skyblock.pv

import com.adm.utils.network.hypixelapi.HypixelData
import net.minecraft.SharedConstants
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.data.registries.VanillaRegistries
import net.minecraft.server.Bootstrap
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PvItemsTest {
    @BeforeTest fun boot() {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(VanillaRegistries.createWorldLookup()).forEach { it.apply() }
    }

    private val member by lazy { PvFixture.reader().use { PvReader.read(it, PvFixture.UUID, "Tester").getOrThrow() }.profiles[0].member }

    private var runs = 0
    private val sync: (() -> Unit) -> Unit = { runs++; it() }

    private fun PvMember.with(blobs: Map<Blob, String>, prism: Boolean = consumedPrism) = PvMember(
        purse, fairySouls, sbXp, skillXp, slayers, pets, dungeons, power, tunings,
        blobs, backpacks, wardrobe, prism, abiContacts, farmingCap, tamingCap, worn,
    )

    @Test fun decodesOnce() {
        val items = PvItems(member, sync)
        var ready = 0
        items.onReady = { ready++ }
        val a = items.get(Blob.INV)
        val b = items.get(Blob.INV)
        assertIs<ItemsState.Ready>(a)
        assertSame(a, b)
        assertEquals(1, runs)
        assertEquals(1, ready)
        assertEquals(36, a.items.size)
    }

    @Test fun offWhenEmpty() {
        val items = PvItems(member.with(mapOf(Blob.INV to "")), sync)
        assertSame(ItemsState.Off, items.get(Blob.INV))
        assertSame(ItemsState.Off, items.get(Blob.VAULT))
        assertSame(ItemsState.Off, items.backpack(999))
        assertSame(ItemsState.Off, items.wardrobePage(99))
        assertEquals(0, runs)
    }

    @Test fun corruptBlobFails() {
        val items = PvItems(member.with(mapOf(Blob.INV to "bm90IG5idA==", Blob.ENDER to member.blobs.getValue(Blob.ENDER))), sync)
        assertEquals("Couldn't read items", assertIs<ItemsState.Failed>(items.get(Blob.INV)).msg)
        assertIs<ItemsState.Ready>(items.get(Blob.ENDER))
    }

    @Test fun backpackAndWardrobe() {
        val items = PvItems(member, sync)
        val n = member.backpacks.keys.min()
        assertIs<ItemsState.Ready>(items.backpack(n))
        val page = (member.wardrobe.keys.min() - 1) / 9
        val w = assertIs<ItemsState.Ready>(items.wardrobePage(page))
        assertEquals(36, w.items.size)
        assertTrue(w.items.any { !it.isEmpty })
    }

    @Test fun mpMatchesExisting() {
        val expected = PvFixture.reader().use { HypixelData.readSelected(it, PvFixture.UUID) }.member!!.magicalPower
        val items = PvItems(member, sync)
        assertTrue(expected > 0)
        assertEquals(expected, items.magicalPower())
    }

    @Test fun mpZeroWithoutBag() {
        val m = member.with(mapOf(Blob.INV to member.blobs.getValue(Blob.INV)), prism = true)
        assertEquals(0, PvItems(m, sync).magicalPower())
        assertEquals("§d0", PvInv.mp(m, PvItems(m, sync)))
    }

    @Test fun mpEstimatedWithApiOff() {
        val m = member.with(emptyMap())
        val expected = PvFixture.reader().use { HypixelData.readSelected(it, PvFixture.UUID) }.member!!.currentTunings.values.sum() * 10
        assertTrue(expected > 0)
        assertEquals("§d~$expected §8(API off)", PvInv.mp(m, PvItems(m, sync)))
    }

    @Test fun mpShowsFailure() {
        val m = member.with(member.blobs + (Blob.TALISMAN to "bm90IG5idA=="))
        assertEquals("§cCouldn't read items", PvInv.mp(m, PvItems(m, sync)))
    }

    @Test fun wornSetFromArmor() {
        assertEquals(5, member.worn)
        assertTrue(member.wardrobe[5] == null)
        val armor = assertIs<ItemsState.Ready>(PvItems(member, sync).get(Blob.ARMOR)).items
        assertEquals(4, armor.size)
        assertTrue(armor[0].skyblockId.orEmpty().contains("BOOTS"), armor.map { it.skyblockId }.toString())
        assertTrue(armor[3].skyblockId.orEmpty().let { "HELMET" in it || "HAT" in it || "HEAD" in it || "MASK" in it }, armor.map { it.skyblockId }.toString())
        val w = assertIs<ItemsState.Ready>(PvItems(member, sync).wardrobePage(0)).items
        for (row in 0..3) assertEquals(armor[3 - row].skyblockId, w[row * 9 + 4].skyblockId)
        assertTrue(w[4].skyblockId != null)
    }

    @Test fun mpNullUntilReady() {
        val items = PvItems(member) { }
        assertNull(items.magicalPower())
        assertIs<ItemsState.Loading>(items.get(Blob.TALISMAN))
        assertNull(items.magicalPower())
    }
}
