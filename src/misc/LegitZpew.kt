package com.engineerclient.misc

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.features.Category
import com.adm.features.Module

object LegitZpew : Module(
    name = "Legit Zpew",
    category = Category.DUNGEON,
    description = "Zero ping camera: your view jumps to where a teleport lands as you click.",
    key = null,
) {
    val etherwarp by BooleanSetting("Etherwarp", true, desc = "Sneaking etherwarps.")
    val etherwarpSound by BooleanSetting("0 Ping Etherwarp Sound", true, desc = "The etherwarp sound plays as your camera warps, not when the server's arrives.").withDependency { etherwarp }
    val aotv by BooleanSetting("AOTE / AOTV", true, desc = "Aspect of the End and Aspect of the Void teleports (unsneaked).")
    val aotvSound by BooleanSetting("0 Ping AOTV Sound", true, desc = "The teleport sound plays as your camera teleports, not when the server's arrives.").withDependency { aotv }
    val hyperion by BooleanSetting("Hyperion", true, desc = "Wither Impact teleports: Hyperion, Valkyrie, Astraea, Scylla, Necron's Blade with all three scrolls.")
    val hyperionSound by BooleanSetting("0 Ping Hyperion Sound", true, desc = "The teleport and Implosion sounds play as your camera teleports, not when the server's arrive.").withDependency { hyperion }
    val inPuzzles by BooleanSetting("In Puzzles", false, desc = "Also in puzzle rooms, except ones you can't teleport in.")
    val debug by BooleanSetting("Debug Log", false, desc = "Writes every click, teleport and camera jump to config/engineerclient/zpew-debug.log, for checking the predictions.")
    val capture by BooleanSetting("Capture Misses", false, desc = "When a prediction is wrong (warps where the server refuses, lands elsewhere, or refuses where the server warps), saves the click and the blocks around it to config/engineerclient/zpew-misses.txt, to fix the law from.")
    val captureHits by BooleanSetting("Capture Hits", false, desc = "Also saves every right prediction to zpew-misses.txt.").withDependency { capture }
}
