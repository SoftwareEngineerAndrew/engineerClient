package adm

import adm.features.masks.Masks
import adm.features.terminals.SlotInput
import adm.features.terminals.TermKind
import adm.features.terminals.TermSolver
import adm.line.Blessings
import adm.line.BossState
import adm.line.Core
import adm.line.DungeonState
import adm.line.Encoder
import adm.line.DungeonScore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoreFeaturesTest {
    @Test
    fun scoreMathAndThresholdsTriggerOnce() {
        Encoder.live = false
        Core.reset()
        DungeonState.reset()
        var hit270 = 0
        var hit300 = 0
        DungeonScore.on270 { hit270++ }
        DungeonScore.on300 { hit300++ }
        DungeonScore.paulBonus = false

        DungeonScore.setCounts(crypts = 0, deaths = 0, secretPercent = 50.0, completedRooms = 10, totalRooms = 10)
        assertTrue(DungeonScore.total in 270..299, "Expected 270..299, got ${DungeonScore.total}")
        assertEquals(1, hit270)
        assertEquals(0, hit300)

        DungeonScore.setCounts(crypts = 5, deaths = 0, secretPercent = 100.0, completedRooms = 10, totalRooms = 10)
        assertEquals(305, DungeonScore.total)
        assertEquals(1, hit270)
        assertEquals(1, hit300)
    }

    @Test
    fun blessingsAndBossStateParseChatLines() {
        DungeonState.reset()
        Blessings.readChat("DUNGEON BUFF! You found a Blessing of Power IV!")
        Blessings.readTabLine("Blessing of Time II")
        assertEquals(4, Blessings.power)
        assertEquals(2, Blessings.time)
        assertEquals("IV", Blessings.roman(4))

        BossState.readChat("Player1 activated a terminal! (7/7)", 100, 5000L)
        assertEquals(1, BossState.section)
        assertEquals(7, BossState.sectionDone)
        BossState.readChat("The gate has been destroyed!", 105, 5250L)
        assertEquals(2, BossState.section)
        assertEquals(8, BossState.sectionTotal)

        BossState.readChat("Player2: melody 3/4", 120, 6000L)
        assertEquals("Player2", BossState.melodyPlayer)
        assertEquals(75, BossState.melodyProgress)
    }

    @Test
    fun masksDetectProcsAndSetCooldowns() {
        Masks.reset()
        assertNull(Masks.readChat("Nothing happened", 1000L))
        assertEquals("Bonzo", Masks.readChat("Your ⚚ Bonzo's Mask saved your life!", 1000L))
        assertEquals(181_000L, Masks.bonzoReadyAtMs)
        assertEquals("Spirit", Masks.readChat("Second Wind Activated! Your Spirit Mask saved your life!", 2000L))
        assertEquals(32_000L, Masks.spiritReadyAtMs)
        assertEquals("Phoenix", Masks.readChat("Your Phoenix Pet saved you from certain death!", 3000L))
        assertEquals(63_000L, Masks.phoenixReadyAtMs)
    }

    @Test
    fun termSolverHandlesAllSixTerminalTypes() {
        // Numbers
        val numMarks = TermSolver.solve(
            "Click in order!",
            listOf(
                SlotInput(10, "red_stained_glass_pane", "10", 4),
                SlotInput(11, "red_stained_glass_pane", "11", 1),
                SlotInput(12, "red_stained_glass_pane", "12", 2),
                SlotInput(13, "red_stained_glass_pane", "13", 3),
            ),
        )
        assertEquals(listOf(11, 12, 13), numMarks.map { it.index })
        assertEquals(listOf("1", "2", "3"), numMarks.map { it.label })

        // Select Color (with SILVER alias + glint filter + light_blue exclusion)
        val colorMarks = TermSolver.solve(
            "Select all the BLUE items!",
            listOf(
                SlotInput(1, "lapis_lazuli", "Lapis Lazuli", 1),
                SlotInput(2, "blue_wool", "Blue Wool", 1),
                SlotInput(3, "light_blue_wool", "Light Blue Wool", 1),
                SlotInput(4, "blue_dye", "Blue Dye", 1, glint = true),
            ),
        )
        assertEquals(listOf(1, 2), colorMarks.map { it.index })

        // Starts With
        val startsMarks = TermSolver.solve(
            "What starts with: 'C'?",
            listOf(
                SlotInput(1, "carrot", "Carrot", 1),
                SlotInput(2, "coal", "§fCoal", 1, glint = true),
                SlotInput(3, "compass", "§aCompass", 1),
                SlotInput(4, "apple", "Apple", 1),
            ),
        )
        assertEquals(listOf(1, 3), startsMarks.map { it.index })

        // Rubix
        val rubixMarks = TermSolver.solve(
            "Change all to same color!",
            listOf(
                SlotInput(1, "red_stained_glass_pane", "", 1), // 0 -> +1 to 1
                SlotInput(2, "orange_stained_glass_pane", "", 1), // 1 -> 0
                SlotInput(3, "orange_stained_glass_pane", "", 1), // 1 -> 0
                SlotInput(4, "yellow_stained_glass_pane", "", 1), // 2 -> -1 to 1
            ),
        )
        assertEquals(mapOf(1 to "+1", 4 to "-1"), rubixMarks.associate { it.index to it.label })

        // Panes
        val paneMarks = TermSolver.solve(
            "Correct all the panes!",
            listOf(
                SlotInput(11, "red_stained_glass_pane", "", 1),
                SlotInput(12, "lime_stained_glass_pane", "", 1),
                SlotInput(13, "red_stained_glass_pane", "", 1),
            ),
        )
        assertEquals(listOf(11, 13), paneMarks.map { it.index })

        // Melody
        assertEquals(TermKind.MELODY, TermSolver.detectKind("Click the button on time!"))
        val melodyMarks = TermSolver.solve(
            "Click the button on time!",
            listOf(
                SlotInput(3, "magenta_stained_glass_pane", "", 1),
                SlotInput(48, "lime_stained_glass_pane", "", 1), // indicator col 3 == target col 3
                SlotInput(16, "lime_terracotta", "", 1), // row 1 button
            ),
        )
        val button = melodyMarks.firstOrNull { it.index == 16 }
        assertNotNull(button)
        assertEquals("!", button.label)
    }
}
