package com.adm.utils

import com.adm.clickgui.settings.impl.MapSetting
import com.adm.features.Module
import com.adm.features.ModuleManager
import com.engineerclient.p3sim.P3Sim

// P3 Sim looks like F7 boss to ADM: sim times are shown against the stored PB but never stored (was PersonalBestSimMixin).
// format: the owner's chat-line formatting (terminal PBs: TermTimes' two-decimal option).
class PersonalBest(private val module: Module, name: String, private val format: (String) -> String = { it }) {

    private val mapSetting = module.registerSetting(MapSetting(name, mutableMapOf<String, Float>()))
    fun time(name: String, time: Float, unit: String = "s§7!", message: String, sendMessage: Boolean = true) {
        val stored = mapSetting.value[name] ?: 9999f
        // in sim nothing is stored, so a faster run would read "(New PB)" every time: compare against this run instead -> "(this time)"
        val oldPB = if (P3Sim.inSim) minOf(stored, time) else stored

        val msg = if (oldPB > time) {
            set(name, time)
            "§7(§d§lNew PB§r§7) Old PB was §8$oldPB"
        } else "§8(§7$oldPB§8)"
        if (sendMessage) modMessage(format("$message$time$unit $msg"))
    }

    fun get(index: String): Float? = mapSetting.value[index]

    fun set(index: String, time: Float) {
        if (P3Sim.inSim) return
        mapSetting.value[index] = time
        ModuleManager.saveModule(module)
    }

    fun reset() {
        mapSetting.value.clear()
        ModuleManager.saveConfigurations()
    }
}