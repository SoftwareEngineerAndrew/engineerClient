package com.engineerclient.dungeon

import com.engineerclient.party.PartyChat
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.events.LevelEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.modMessage
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonPlayer

object DupeClass : Module(
    name = "Dupe Class Warning",
    category = Category.DUNGEON,
    description = "A title when two teammates play the same class.",
    key = null,
) {
    private val title by BooleanSetting("Title", true, desc = "A title naming the class.")
    private val chat by BooleanSetting("Chat Line", true, desc = "Who plays it, in your chat.")
    private val party by BooleanSetting("Tell Party", false, desc = "Says it in party chat.")
    private val sound = SoundOption(this, "block.note_block.pling", 0.5f)

    // Classes already warned about this run, as a bit each: a run warns once per new dupe, not on every tab update.
    private var warned = 0

    init {
        on<LevelEvent.Load> { warned = 0 }
    }

    fun check(mates: List<DungeonPlayer>) {
        if (!enabled) return
        var seen = 0
        var dupes = 0
        for (i in mates.indices) {
            val c = mates[i].clazz
            if (c == DungeonClass.EMPTY) continue
            val bit = 1 shl c.ordinal
            if (seen and bit != 0) dupes = dupes or bit else seen = seen or bit
        }
        val fresh = dupes and warned.inv()
        if (fresh == 0) return
        warned = warned or dupes
        val classes = DungeonClass.entries.filter { fresh and (1 shl it.ordinal) != 0 }
        if (title) showTitle(classes.joinToString(" ") { "&${it.colorCode}Dupe ${it.name.lowercase().replaceFirstChar(Char::uppercase)}" }, 2.0)
        val text = classes.joinToString(", ") { c -> "${c.name.lowercase().replaceFirstChar(Char::uppercase)}: ${mates.filter { it.clazz == c }.joinToString(" ") { it.name }}" }
        if (chat) modMessage("§cDupe class! §f$text")
        if (party) PartyChat.say("Dupe class: $text")
        sound.play()
    }
}
