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

    private val ACC = 0xFF3296DC.toInt()
    private val profile by lazy { PvFixture.reader().use { PvReader.read(it, PvFixture.UUID, "Tester").getOrThrow() }.profiles[0] }
    private val member get() = profile.member
    private fun items(m: PvMember = member) = PvItems(m) { it() }

    private fun build(tab: Tab, p: PvProfile = profile, sub: Sub = Sub.INV, skills: Map<String, IntArray>? = null) =
        PvLayout.build(tab, sub, 0, p, items(p.member), skills, 0, 230, 232, ACC)

    private fun texts(ops: List<Op>) = ops.filterIsInstance<Op.Text>().map { it.s.string }

    @Test fun overviewHasCoreLines() {
        val t = texts(build(Tab.OVERVIEW))
        assertTrue(t.any { it.contains(formatNumber(member.purse.toString())) }, t.toString())
        assertTrue(t.any { it.contains("Fairy Souls") })
        assertTrue(t.any { it.contains(member.fairySouls.toString()) })
        assertTrue(t.any { it.contains("Catacombs") })
        assertTrue(t.any { it.contains(member.dungeons.dungeonTypes.catacombs.level.toFixed()) })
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
        val ops = PvLayout.build(Tab.INVENTORIES, Sub.INV, 0, profile, items, null, 0, 230, 232, ACC)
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
        val mark = ops.filterIsInstance<Op.Round>().single { it.color == PvLayout.ACTIVE }
        val icon = assertNotNull(ops.filterIsInstance<Op.Item>().find { it.x == mark.x + 1 && it.y == mark.y + 1 })
        assertTrue(icon.stack.hoverName.string.contains("Jade Dragon"), icon.stack.hoverName.string)
    }

    @Test fun slayersLevels() {
        val t = texts(PvLayout.build(Tab.SLAYERS, Sub.INV, 0, profile, items(), null, 0, 230, 1000, ACC))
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

    @Test fun overviewCardsGrid() {
        val cards = build(Tab.OVERVIEW).filterIsInstance<Op.Round>().filter { it.color == PvTheme.surface }
        assertEquals(9, cards.size)
        assertEquals(3, cards.map { it.x }.distinct().size)
        assertTrue(cards.all { it.x + it.w <= 230 })
    }

    @Test fun overviewTwoColumnsWhenNarrow() {
        val cards = PvLayout.build(Tab.OVERVIEW, Sub.INV, 0, profile, items(), null, 0, 170, 232, ACC)
            .filterIsInstance<Op.Round>().filter { it.color == PvTheme.surface }
        assertEquals(2, cards.map { it.x }.distinct().size)
        assertTrue(cards.all { it.x + it.w <= 170 })
    }

    @Test fun cardValuesFitCard() {
        val ops = build(Tab.OVERVIEW)
        val cards = ops.filterIsInstance<Op.Round>().filter { it.color == PvTheme.surface }
        for (t in ops.filterIsInstance<Op.Text>()) {
            val c = cards.single { t.x in it.x until it.x + it.w && t.y in it.y until it.y + it.h }
            assertTrue(t.x + t.s.string.length * 6 * t.scale <= c.x + c.w, t.s.string)
        }
    }

    @Test fun accentFollowsArgument() {
        val red = 0xFFFF0000.toInt()
        val ops = PvLayout.build(Tab.OVERVIEW, Sub.INV, 0, profile, items(), null, 0, 230, 232, red)
        assertTrue(ops.filterIsInstance<Op.Round>().any { it.color == red })
    }

    @Test fun subTabHitMatchesDrawn() {
        val pills = build(Tab.INVENTORIES).filterIsInstance<Op.Round>().filter { it.y == 0 }.sortedBy { it.x }
        for ((i, s) in Sub.entries.withIndex()) {
            val p = pills[i]
            assertEquals(s, PvLayout.subAt(p.x + p.w / 2, p.y + 6) { it.length * 6 })
        }
    }

    private fun narrow(tab: Tab, w: Int, skills: Map<String, IntArray>? = null) =
        PvLayout.build(tab, Sub.INV, 0, profile, items(), skills, 0, w, 2000, ACC)

    @Test fun dungeonFloorsStackWhenNarrow() {
        val ops = narrow(Tab.DUNGEONS, 178)
        val texts = ops.filterIsInstance<Op.Text>()
        assertTrue(texts.all { it.x + it.s.string.length * 6 <= 178 })
        val floors = texts.filter { it.s.string.contains("F1") || it.s.string.contains("M1") }
        assertEquals(1, floors.map { it.x }.distinct().size)
        val normal = texts.single { it.s.string.contains("Normal") }
        val master = texts.single { it.s.string.contains("Master") }
        assertTrue(master.y > normal.y + 7 * PvLayout.LINE)
    }

    @Test fun dungeonFloorsTwoColumnsWhenWide() {
        val texts = narrow(Tab.DUNGEONS, 230).filterIsInstance<Op.Text>()
        assertEquals(texts.single { it.s.string.contains("Normal") }.y, texts.single { it.s.string.contains("Master") }.y)
        assertTrue(texts.all { it.x + it.s.string.length * 6 <= 230 })
    }

    @Test fun skillsLeftTextStopsBeforeXp() {
        val tables = PvLayout.averaged.associateWith { IntArray(61) { it * 1000 } }
        for (w in listOf(130, 178, 230)) {
            val texts = narrow(Tab.SKILLS, w, tables).filterIsInstance<Op.Text>()
            for (xp in texts.filter { it.s.string.endsWith(" XP") }) {
                val left = texts.single { it.y == xp.y && it !== xp }
                assertTrue(left.x + left.s.string.length * 6 < xp.x, "w=$w ${left.s.string}")
            }
            assertTrue(texts.all { it.x + it.s.string.length * 6 <= w })
        }
    }

    @Test fun overviewRowCardsShareHeight() {
        val tables = PvLayout.averaged.associateWith { IntArray(61) { it * 1000 } }
        for (sk in listOf(null, tables)) for (w in listOf(170, 230)) {
            val cards = narrow(Tab.OVERVIEW, w, sk).filterIsInstance<Op.Round>().filter { it.color == PvTheme.surface }
            for ((_, row) in cards.groupBy { it.y }) assertEquals(1, row.map { it.h }.distinct().size)
        }
    }

    @Test fun skillAverageCardHasNoBarWhenSkillsUnknown() {
        fun bars(sk: Map<String, IntArray>?) = narrow(Tab.OVERVIEW, 230, sk).filterIsInstance<Op.Round>().count { it.color == PvTheme.TRACK }
        val tables = PvLayout.averaged.associateWith { IntArray(61) { it * 1000 } }
        assertEquals(1, bars(null))
        assertEquals(1, bars(emptyMap()))
        assertEquals(2, bars(tables))
    }
}
