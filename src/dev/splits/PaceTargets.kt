package com.devgineerclient.splits

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.features.impl.skyblock.Splits
import com.engineerclient.splits.SplitsLook
import com.engineerclient.splits.SubSplitGrades

object PaceTargets {
    fun install() {
        SubSplitGrades.byTime = { (Splits.settings["Color Based Off Time"] as? BooleanSetting)?.value ?: true }
        SubSplitGrades.showBest = { (Splits.settings["Show PB"] as? BooleanSetting)?.value ?: false }
    }
    fun paceTarget(label: String, master: Boolean) = SplitsLook.paceTarget(label, master, DungeonSplits::bestOf)
}
