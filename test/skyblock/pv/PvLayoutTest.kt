package com.engineerclient.skyblock.pv

import com.adm.utils.formatNumber
import com.adm.utils.toFixed
import net.minecraft.SharedConstants
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.data.registries.VanillaRegistries
import net.minecraft.server.Bootstrap
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PvLayoutTest {
    @BeforeTest fun boot() {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(VanillaRegistries.createWorldLookup()).forEach { it.apply() }
    }

    private val profile by lazy { PvFixture.reader().use { PvReader.read(it, PvFixture.UUID, "Tester").getOrThrow() }.profiles[0] }
    private val member get() = profile.member
    private fun items(m: PvMember = member) = PvItems(m) { it() }

    private fun build(tab: Tab, p: PvProfile = profile, sub: Sub = Sub.INV, skills: Map<String, IntArray>? = null) =
        PvLayout.build(tab, sub, 0, p, items(p.member), skills, 0, 230, 232)

    private fun texts(ops: List<Op>) = ops.filterIsInstance<Op.Text>().map { it.s.string }

    @Test fun overviewHasCoreLines() {
        val t = texts(build(Tab.OVERVIEW))
        assertTrue(t.any { it.contains(formatNumber(member.purse.toString())) }, t.toString())
        assertTrue(t.any { it.contains("Fairy Souls") && it.contains(member.fairySouls.toString()) })
        assertTrue(t.any { it.contains("Catacombs") && it.contains(member.dungeons.dungeonTypes.catacombs.level.toFixed()) })
    }

    @Test fun inventoryOffMessage() {
        val m = member.run {
            PvMember(purse, fairySouls, sbXp, skillXp, slayers, pets, dungeons, power, tunings,
                emptyMap(), backpacks, wardrobe, consumedPrism, abiContacts)
        }
        val p = PvProfile(profile.id, profile.cuteName, profile.gameMode, true, profile.bank, m)
        val ops = build(Tab.INVENTORIES, p)
        assertEquals(1, ops.size)
        assertEquals("Inventory API off", assertIs<Op.Text>(ops[0]).s.string)
    }

    @Test fun inventorySlots() {
        val items = items()
        val inv = assertIs<ItemsState.Ready>(items.get(Blob.INV)).items
        val ops = PvLayout.build(Tab.INVENTORIES, Sub.INV, 0, profile, items, null, 0, 230, 232)
        val grid = ops.filterIsInstance<Op.Item>().filter { it.x < 9 * 18 }
        assertEquals(36, grid.size)
        val x0 = grid.minOf { it.x }
        val y0 = grid.minOf { it.y }
        assertTrue(grid.all { (it.x - x0) % 18 == 0 && (it.y - y0) % 18 == 0 })
        val bottom = grid.maxOf { it.y }
        for (i in 0..8) {
            val op = grid[27 + i]
            assertEquals(bottom, op.y)
            assertEquals(x0 + i * 18, op.x)
            assertSame(inv[i], op.stack)
        }
    }

    @Test fun petsActiveMarked() {
        val ops = build(Tab.PETS)
        val mark = ops.filterIsInstance<Op.Rect>().single { it.color == PvLayout.ACTIVE }
        val icon = assertNotNull(ops.filterIsInstance<Op.Item>().find { it.x == mark.x + 1 && it.y == mark.y + 1 })
        assertTrue(icon.stack.hoverName.string.contains("Jade Dragon"), icon.stack.hoverName.string)
    }

    @Test fun slayersLevels() {
        val t = texts(build(Tab.SLAYERS))
        assertTrue(member.slayers.isNotEmpty())
        for ((boss, s) in member.slayers) {
            val name = PvLayout.bossNames.getValue(boss)
            val lvl = Levels.slayer(s.xp, boss).level
            assertTrue(t.any { it.startsWith(name) && it.contains("Lvl $lvl") }, "$boss $lvl $t")
        }
    }

    @Test fun tamingCapped() {
        val table = IntArray(60) { (it + 1) * 1000 }
        fun taming(cap: Int): String {
            val m = member.run {
                PvMember(purse, fairySouls, sbXp, mapOf("SKILL_TAMING" to table[54].toDouble()), slayers, pets, dungeons, power, tunings,
                    blobs, backpacks, wardrobe, consumedPrism, abiContacts, farmingCap, cap)
            }
            val p = PvProfile(profile.id, profile.cuteName, profile.gameMode, true, profile.bank, m)
            return texts(build(Tab.SKILLS, p, skills = mapOf("taming" to table))).single { it.contains("Taming") }
        }
        assertTrue(taming(50).contains("Taming §f50 §6MAX"), taming(50))
        assertTrue(taming(60).contains("Taming §f55 "), taming(60))
    }

    @Test fun skillsWaitsForTables() {
        assertTrue(texts(build(Tab.SKILLS)).contains("Loading..."))
        assertTrue(texts(build(Tab.SKILLS, skills = emptyMap())).contains("Couldn't load skill data"))
    }
}
