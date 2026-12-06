package com.engineerclient.skyblock.pv

import net.minecraft.SharedConstants
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.data.registries.VanillaRegistries
import net.minecraft.server.Bootstrap
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PvChromeTest {
    @BeforeTest fun boot() {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(VanillaRegistries.createWorldLookup()).forEach { it.apply() }
    }

    private val profile by lazy { PvFixture.reader().use { PvReader.read(it, PvFixture.UUID, "Tester").getOrThrow() }.profiles[0] }
    private fun mode(m: String?) = PvProfile(profile.id, profile.cuteName, m, profile.selected, profile.bank, profile.member)

    @Test fun tabOrder() = assertEquals(
        listOf("DUNGEONS", "INVENTORIES", "ACCESSORIES", "PETS", "OVERVIEW", "SKILLS", "SLAYERS"), Tab.entries.map { it.name })

    @Test fun tabHitRows() {
        for ((i, t) in Tab.entries.withIndex())
            assertEquals(t, PvChrome.tabAt(PvChrome.SIDE_W / 2, PvChrome.TABS_Y + i * (PvChrome.TAB_H + 2) + 9))
        assertNull(PvChrome.tabAt(PvChrome.SIDE_W / 2, PvChrome.TABS_Y + PvChrome.TAB_H))
        assertNull(PvChrome.tabAt(2, PvChrome.TABS_Y + 2))
    }

    @Test fun tabAtIgnoresRowsPastWindow() {
        val row = 3
        val ry = PvChrome.TABS_Y + row * (PvChrome.TAB_H + 2) + 9
        val bottom = PvChrome.TABS_Y + row * (PvChrome.TAB_H + 2) + PvChrome.TAB_H
        assertEquals(Tab.entries[row], PvChrome.tabAt(PvChrome.SIDE_W / 2, ry, bottom))
        assertNull(PvChrome.tabAt(PvChrome.SIDE_W / 2, ry, bottom - 1))
    }

    @Test fun pillLabels() {
        val n = profile.cuteName
        assertEquals("$n ♲", PvChrome.pillLabel(mode("ironman")))
        assertEquals("$n ☀", PvChrome.pillLabel(mode("island")))
        assertEquals("$n Ⓑ", PvChrome.pillLabel(mode("bingo")))
        assertEquals(n, PvChrome.pillLabel(mode(null)))
    }

    @Test fun pillsKeepSelectedVisible() {
        val ps = List(8) { profile }
        val out = PvChrome.pills(ps, 7, 120) { 30 }
        assertTrue(out.any { it[0] == 7 })
        assertTrue(out.all { it[1] + it[2] <= 120 })
    }

    @Test fun pillsFitAllWhenRoom() {
        val out = PvChrome.pills(List(3) { profile }, 0, 400) { 30 }
        assertEquals(listOf(0, 1, 2), out.map { it[0] })
    }
}
