package com.adm.features.impl.m4

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.clickgui.settings.impl.StringSetting
import com.adm.events.core.onReceive
import com.adm.features.Category
import com.adm.features.Module
import com.engineerclient.dungeon.showTitle
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket

object M4Titles : Module(
    name = "M4 Titles",
    category = Category.M4,
    description = "Titles for when to kill and stop. Leave a title blank to turn it off."
) {
    private val hideTitles by BooleanSetting("Hide Default Titles", true, desc = "Hides Hypixel's titles in the boss, such as bow pickups and bear deaths.")
    private val killTitle by StringSetting("Kill Title", "§aResume Killing", 64, desc = "When the bear dies.", placeholder = "")
    private val lastTitle by StringSetting("Last Kills Title", "§eLast Kills", 64, desc = "When the ring is this many kills from full.", placeholder = "")
    private val lastAt by NumberSetting("Last Kills At", 3, 1..10, 1, desc = "Kills left when the last kills title shows.")
    private val stopTitle by StringSetting("Stop Title", "§cSTOP KILLING", 64, desc = "When the last lamp lights and the bear starts spawning.", placeholder = "")
    private val missTitle by StringSetting("Miss Title", "§cBow Missed", 64, desc = "When the Spirit Bow misses Thorn.", placeholder = "")
    private val titleTime by NumberSetting("Title Time", 1.0, 0.5..5.0, 0.1, desc = "How long a title stays up.", unit = "s")

    private fun title(text: String) { if (enabled && text.isNotBlank()) showTitle(text, titleTime) }

    fun bearDied() = title(killTitle)
    fun missed() = title(missTitle)
    fun stop() = title(stopTitle)

    // true once shown, so it shows once per bear
    fun lastKills(left: Int): Boolean {
        if (!enabled || left !in 1..lastAt) return false
        title(lastTitle)
        return true
    }

    init {
        onReceive<ClientboundSetTitleTextPacket> { if (hideTitles && M4.active) it.cancel() }
        onReceive<ClientboundSetSubtitleTextPacket> { if (hideTitles && M4.active) it.cancel() }
        onReceive<ClientboundSetTitlesAnimationPacket> { if (hideTitles && M4.active) it.cancel() }
    }
}
