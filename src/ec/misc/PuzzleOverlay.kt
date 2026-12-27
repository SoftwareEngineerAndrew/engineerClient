package com.engineerclient.misc

import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.HUDSetting
import adm.ec.settings.impl.HudElement
import adm.ec.settings.impl.SelectorSetting
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.SubscribeWhile
import adm.ec.events.core.on
import adm.ec.features.impl.dungeon.puzzlesolvers.PuzzleSolvers
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.render.text
import adm.ec.skyblock.SplitsManager
import adm.ec.skyblock.DungeonUtils
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor

// "Puzzles(N):" + line/puzzle: green done, orange+cross failed, red else, "???" unfound. Tab-list order kept -> later-found puzzle fills own "???". Classic style = ADM Puzzle HUD look/order
// Visual style credit: Compact puzzle list look inspired by dtMap (DTM) by rice.who (ricedotwho, github.com/ricedotwho/dtMap); Classic style inspired by Odin's Puzzle HUD by odtheking (github.com/odtheking/Odin). Clean-room implementation.
object PuzzleOverlay {
    private val mc: Minecraft get() = Minecraft.getInstance()
    private val dropdown = DropdownSetting("Overlay", desc = "Shows settings for the puzzle overlay.")
    private val hud = HUDSetting(
        "Puzzle Overlay",
        HudElement(10, 60, 1f, true) { g, example ->
            val s = if (example) EXAMPLE else section?.takeIf { shown() } ?: return@HudElement 0 to 0
            if (styleSetting.value == Style.CLASSIC) g.drawClassic(s) else g.draw(s)
        },
        true,
        "The dungeon's puzzles in the tab list's order: green done, orange failed, red not, ??? not found yet.",
    ).withStateHash {
        if (!shown()) 0L
        else com.engineerclient.hud.EngineerHudCache.mix(
            System.identityHashCode(section).toLong(),
            styleSetting.value.ordinal or (if (playerNames) 16 else 0)
        )
    }.withDependency { dropdown.value }
    private val beforeStartSetting = BooleanSetting("Before Start", true, desc = "Shows before the run starts (default).").withDependency { dropdown.value }
    private val duringClearSetting = BooleanSetting("During Clear", true, desc = "Shows during the clear too, until the boss.").withDependency { dropdown.value }
    private val styleSetting = SelectorSetting("Overlay Style", Style.ADM, desc = "ADM: compact list. Classic: the Puzzle HUD.").withDependency { dropdown.value }
    private val playerNamesSetting = BooleanSetting("Overlay Player Names", true, desc = "Shows who solved or failed each puzzle.").withDependency { dropdown.value && styleSetting.value == Style.CLASSIC }
    private val beforeStart get() = beforeStartSetting.value
    private val duringClear get() = duringClearSetting.value
    private val playerNames get() = playerNamesSetting.value

    private enum class Style(private val label: String) { ADM("ADM"), CLASSIC("Classic"); override fun toString() = label }

    private var section: TabPuzzles.Section? = null
    private var started = false

    private val EXAMPLE = TabPuzzles.Section(3, listOf(
        TabPuzzles.Slot("Tic Tac Toe", TabPuzzles.Status.COMPLETED),
        TabPuzzles.Slot("Quiz", TabPuzzles.Status.FAILED, "Player"),
        TabPuzzles.Slot(null, TabPuzzles.Status.INCOMPLETE),
    ))

    private val GREEN = Color(0, 255, 0)
    private val RED = Color(255, 0, 0)
    private val ORANGE = Color(255, 150, 0)

    private fun mayShow(): Boolean {
        if (!DungeonUtils.inDungeons || DungeonUtils.inBoss) return false
        return if (started) duringClear else beforeStart || duringClear
    }

    private fun shown(): Boolean {
        if (!DungeonUtils.inDungeons || DungeonUtils.inBoss) return false
        return if (started) duringClear else beforeStart
    }

    private var linesFor: TabPuzzles.Section? = null
    private var linesClassic = false
    private var linesNames = false
    private var lines = emptyArray<String>()
    private var lineColors = emptyArray<Color>()

    private fun linesOf(s: TabPuzzles.Section, classic: Boolean): Array<String> {
        val names = classic && playerNames
        if (s === linesFor && classic == linesClassic && names == linesNames) return lines
        linesFor = s; linesClassic = classic; linesNames = names
        if (classic) {
            val count = maxOf(s.count ?: s.slots.size, s.slots.size)
            lines = if (count == 0) emptyArray() else Array(count + 1) { i ->
                if (i == 0) return@Array "§5Puzzles §8(§3$count§8)"
                val slot = s.slots.getOrNull(i - 1)
                val (icon, color) = when (slot?.status ?: TabPuzzles.Status.INCOMPLETE) {
                    TabPuzzles.Status.COMPLETED -> "✔" to "§a"
                    TabPuzzles.Status.FAILED -> "✖" to "§c"
                    TabPuzzles.Status.INCOMPLETE -> "✦" to "§6"
                }
                val player = if (names && slot?.player != null) " §7(§6${slot.player}§7)" else ""
                "§e${slot?.name ?: "???"}§8: [$color$icon§8]$player"
            }
        } else {
            val rows = TabPuzzles.overlayLines(s)
            lines = Array(rows.size) { rows[it].first }
            lineColors = Array(rows.size) {
                when (rows[it].second) {
                    null -> Colors.WHITE
                    TabPuzzles.Status.COMPLETED -> GREEN
                    TabPuzzles.Status.FAILED -> ORANGE
                    TabPuzzles.Status.INCOMPLETE -> RED
                }
            }
        }
        return lines
    }

    private fun GuiGraphicsExtractor.draw(s: TabPuzzles.Section): Pair<Int, Int> {
        val rows = linesOf(s, false)
        val colors = lineColors
        val step = mc.font.lineHeight + 2
        var width = 0
        for (i in rows.indices) {
            text(rows[i], 0, i * step, colors[i], shadow = true)
            width = maxOf(width, mc.font.width(rows[i]))
        }
        return width to rows.size * step - 2
    }

    private fun GuiGraphicsExtractor.drawClassic(s: TabPuzzles.Section): Pair<Int, Int> {
        val rows = linesOf(s, true)
        if (rows.isEmpty()) return 0 to 0
        val lineHeight = 12
        var width = 0
        for (i in rows.indices) {
            text(rows[i], 0, i * lineHeight, Colors.WHITE)
            width = maxOf(width, mc.font.width(rows[i]))
        }
        return width to rows.size * lineHeight
    }

    fun install() {
        // Note: PuzzleSolvers.moveToEnd is not exposed in PuzzleSolvers.kt.
        for (s in listOf(dropdown, hud, beforeStartSetting, duringClearSetting, styleSetting, playerNamesSetting)) PuzzleSolvers.registerSetting(s)
        on<LevelEvent.Load> { started = false; section = null }
        on<MessageEvent.Chat>(chat = adm.ec.events.core.ChatKeys.contains(MORT_START)) { if (text.contains(MORT_START)) started = true }
        on<TickEvent.End> {
            section = if (PuzzleSolvers.enabled && hud.value.enabled && mayShow()) TabPuzzles.readIfChanged().takeIf { it != section } ?: section else null
        }
        // Mort's line missed while off -> ADM splits have it
        SubscribeWhile.add(this, { started = DungeonUtils.inDungeons && SplitsManager.currentSplits().isNotEmpty() }, { section = null }) {
            PuzzleSolvers.enabled && (beforeStart || duringClear)
        }
    }

    private const val MORT_START = "Mort: Here, I found this map when I first entered the dungeon."
}
