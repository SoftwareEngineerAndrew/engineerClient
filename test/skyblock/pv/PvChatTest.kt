package com.engineerclient.skyblock.pv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PvChatTest {
    private val profile by lazy { PvFixture.reader().use { PvReader.read(it, PvFixture.UUID, "Tester").getOrThrow() }.profiles[0] }
    private fun text(c: String, tables: Map<String, IntArray> = emptyMap()) = PvChat.text(c, "Tester", profile, tables).replace(Regex("§."), "")

    @Test fun readsNetherMiningAndEssence() {
        val m = profile.member.misc
        assertEquals(31749, m.essence["WITHER"])
        assertEquals(mapOf("none" to 34, "hot" to 133, "burning" to 2, "fiery" to 50, "infernal" to 420), m.kuudra)
        assertEquals("mages", m.faction)
        assertEquals(mapOf("mages" to 14000, "barbarians" to -5), m.reputation)
        assertEquals(950, m.dojo["mob_kb"])
        assertEquals(7, m.dojo.size)
        assertEquals(58, m.crystalsPlaced["amber"])
    }

    // amber is between runs (not found); the other four already placed for the next
    @Test fun nucleusIsLeastPlacedCrystal() = assertTrue(text("nucleus").endsWith("nucleus runs: 58"), text("nucleus"))

    @Test fun totals() {
        assertTrue(text("sblvl").contains("SkyBlock level: 544 (75/100 xp)"), text("sblvl"))
        assertTrue(text("kuudra").contains("Kuudra runs: 639"), text("kuudra"))
        assertTrue(text("kuudra").contains("Infernal 420"))
        assertTrue(text("dojo").contains("dojo points: 7200\nArcher 1312, Sword Swap 1168, Wall Jump 1035, Snake 1000"), text("dojo"))
        assertTrue(text("bank").contains("bank: 1.05B | Purse: 3.93B"), text("bank"))
        assertTrue(text("essence").startsWith("Tester (Apple) essence:\nUndead 106.53K, Crimson 75.21K"), text("essence"))
        assertTrue(text("faction").contains("faction: Mages\nMages reputation 14000, Barbarians reputation -5"), text("faction"))
    }

    @Test fun skillAverageIsMeanOfAveragedSkills() {
        val table = IntArray(60) { (it + 1) * 1000 }
        val all = Skills.order.associateWith { table }
        val avg = Skills.average(profile.member, all)
        val by = Skills.averaged.map { Skills.level(profile.member, it, all)!!.level }
        assertEquals(by.average(), avg)
        assertTrue(text("skillaverage", all).endsWith("skill average: ${"%.2f".format(java.util.Locale.US, avg)}"), text("skillaverage", all))
        assertTrue(text("skillaverage").contains("Couldn't load skill data"))
    }

    @Test fun everyLocalCommandAnswers() {
        val all = Skills.order.associateWith { IntArray(60) { (it + 1) * 1000 } }
        for (c in PvChat.commands) assertTrue(text(c, all).startsWith("Tester (Apple)"), "$c: ${text(c, all)}")
    }
}
