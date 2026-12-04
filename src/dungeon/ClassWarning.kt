package com.engineerclient.dungeon

import com.adm.AdmMod.mc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.modMessage
import com.adm.utils.noControlCodes
import com.adm.utils.skyblock.PartyUtils
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.Floor
import com.engineerclient.party.PartyChat
import net.minecraft.world.scores.DisplaySlot

/** The class to play alone on [floor], if you're on another. */
internal fun soloClass(floor: Floor, playing: DungeonClass): DungeonClass? = when (floor) {
    Floor.M7 -> DungeonClass.ARCHER
    Floor.F7 -> DungeonClass.MAGE
    else -> null
}.takeIf { playing != DungeonClass.EMPTY && playing != it }

// Only the green room's lines have a level: in the run it's health.
private val READY_LINE = Regex("^\\[([ABHMT])] (\\w{1,16}) \\[Lv")

/** Who plays what, from the green room's sidebar: the tab list says EMPTY until the run starts. */
internal fun greenRoomClasses(lines: List<String>): Map<String, DungeonClass> = buildMap {
    for (line in lines) {
        val (letter, name) = READY_LINE.find(line)?.destructured ?: continue
        put(name, DungeonClass.entries.first { it.name.startsWith(letter) })
    }
}

internal fun duplicates(classes: Map<String, DungeonClass>): Map<DungeonClass, List<String>> =
    classes.keys.groupBy { classes.getValue(it) }.filterValues { it.size > 1 }

/** Each duplicate class once, and all there still are as a countdown starts. */
internal class DuplicateReminder {
    private val warned = HashSet<DungeonClass>()
    private var counting = false

    fun due(dupes: Map<DungeonClass, List<String>>, countdown: Boolean): Map<DungeonClass, List<String>> {
        val started = countdown && !counting
        counting = countdown
        return dupes.filterKeys { warned.add(it) || started }
    }

    fun reset() {
        warned.clear()
        counting = false
    }
}

object ClassWarning : Module(
    name = "Class Warning",
    category = Category.DUNGEON,
    description = "Warns about the wrong class before the run starts.",
    key = null,
) {
    private val soloM7 by BooleanSetting("Solo M7 Archer", true, desc = "When you're alone in M7 without Archer.")
    private val soloF7 by BooleanSetting("Solo F7 Mage", true, desc = "When you're alone in F7 without Mage.")
    private val duplicate by BooleanSetting("Duplicate Class", true, desc = "When two players have the same class, and again as the countdown starts.")
    private val title by BooleanSetting("Title", true, desc = "A title naming the class.")
    private val chat by BooleanSetting("Chat Line", false, desc = "The same in your chat, with who plays it.")
    private val party by BooleanSetting("Tell Party", false, desc = "Says a duplicate class in party chat.").withDependency { duplicate }
    private val sound = SoundOption(this, "block.note_block.pling", 0.5f)

    private const val CHECK_TICKS = 5

    private var ticks = 0
    private var warnedSolo = DungeonClass.EMPTY
    private val reminder = DuplicateReminder()

    init {
        on<LevelEvent.Load> {
            warnedSolo = DungeonClass.EMPTY
            reminder.reset()
        }
        on<TickEvent.End> {
            if (++ticks % CHECK_TICKS != 0 || !DungeonUtils.inDungeons || DungeonUtils.clockRunning) return@on
            val lines = sidebar()
            val classes = greenRoomClasses(lines)
            if (classes.isEmpty()) return@on
            val countdown = lines.any { it.startsWith("Starting in") }
            if (duplicate) checkDuplicates(classes, countdown)
            // A party is still on its way in until the countdown.
            if (PartyUtils.members.size <= 1 || countdown) checkSolo(classes)
        }
    }

    private fun sidebar(): List<String> {
        val board = mc.level?.scoreboard ?: return emptyList()
        val objective = board.getDisplayObjective(DisplaySlot.SIDEBAR) ?: return emptyList()
        return board.listPlayerScores(objective).mapNotNull { line ->
            board.getPlayersTeam(line.owner())?.let { (it.playerPrefix.string + it.playerSuffix.string).noControlCodes }
        }
    }

    private fun checkSolo(classes: Map<String, DungeonClass>) {
        val playing = classes.values.singleOrNull() ?: return
        val floor = DungeonUtils.floor ?: return
        if (playing == warnedSolo) return
        warnedSolo = playing
        if (floor == Floor.M7 && !soloM7 || floor == Floor.F7 && !soloF7) return
        val want = soloClass(floor, playing) ?: return
        warn("&cNot &${want.colorCode}${label(want)}&c!", "§cYou're not on §${want.colorCode}${label(want)}§c!")
    }

    private fun checkDuplicates(classes: Map<String, DungeonClass>, countdown: Boolean) {
        val fresh = reminder.due(duplicates(classes), countdown)
        if (fresh.isEmpty()) return
        val text = fresh.entries.joinToString(", ") { (c, names) -> "${label(c)}: ${names.joinToString(" ")}" }
        warn(fresh.keys.joinToString(" ") { "&${it.colorCode}Dupe ${label(it)}" }, "§cDupe class! §f$text")
        if (party) PartyChat.say("Dupe class: $text")
    }

    private fun warn(big: String, line: String) {
        if (title) showTitle(big, 2.0)
        if (chat) modMessage(line)
        sound.play()
    }

    private fun label(c: DungeonClass) = c.name.lowercase().replaceFirstChar(Char::uppercase)
}
