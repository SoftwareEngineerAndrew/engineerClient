package com.engineerclient.dungeon

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.events.LevelEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.modMessage
import com.adm.utils.skyblock.PartyUtils
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.Floor

/** The class to play alone on [floor], if you're on another. */
internal fun soloClass(floor: Floor, playing: DungeonClass): DungeonClass? = when (floor) {
    Floor.M7 -> DungeonClass.ARCHER
    Floor.F7 -> DungeonClass.MAGE
    else -> null
}.takeIf { playing != DungeonClass.EMPTY && playing != it }

object ClassWarning : Module(
    name = "Class Warning",
    category = Category.DUNGEON,
    description = "A title when you're in a solo M7 without Archer or a solo F7 without Mage.",
    key = null,
) {
    private val title by BooleanSetting("Title", true, desc = "A title naming the class you want.")
    private val chat by BooleanSetting("Chat Line", false, desc = "The same in your chat.")
    private val sound = SoundOption(this, "block.note_block.pling", 0.5f)

    private var warned = DungeonClass.EMPTY

    init {
        on<LevelEvent.Load> { warned = DungeonClass.EMPTY }
    }

    fun check() {
        if (!enabled) return
        val playing = DungeonUtils.dungeonTeammates.singleOrNull()?.clazz ?: return
        // A party is still on its way in until the run starts.
        if (playing == warned || PartyUtils.members.size > 1 && !DungeonUtils.clockRunning) return
        val want = soloClass(DungeonUtils.floor ?: return, playing)
        warned = playing
        if (want == null) return
        val name = want.name.lowercase().replaceFirstChar(Char::uppercase)
        if (title) showTitle("&cNot &${want.colorCode}$name&c!", 2.0)
        if (chat) modMessage("§cYou're not on §${want.colorCode}$name§c!")
        sound.play()
    }
}
