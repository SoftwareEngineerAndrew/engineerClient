package com.engineerclient.misc

import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.HUDSetting
import adm.ec.settings.impl.KeybindSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.features.ModuleManager
import com.engineerclient.EngineerClient
import com.google.gson.Gson
import com.google.gson.JsonPrimitive
import java.io.File

// Once after fresh install: enables what was on in Odin/Devonian/Blade Addons + takes Odin keybinds, from ModTakeover's copies. Launch stopping before this -> next launch.
object ModImport {
    private val gson = Gson()

    fun run(gameDir: File) {
        val dir = File(gameDir, "config/${ImportTables.IMPORTED}")
        val pending = File(dir, ImportTables.PENDING)
        if (!pending.isFile) return
        var on = 0
        for (step in ImportTables.plan(dir)) {
            try { if (apply(step)) on++ } catch (t: Throwable) { EngineerClient.logger.warn("[ec] importing ${step.to} failed", t) }
        }
        ModuleManager.saveConfigurations()
        DiskWrites.write { pending.delete() }
        EngineerClient.logger.info("[ec] took $on settings from other mods' configs")
    }

    private fun apply(step: ImportTables.Step): Boolean {
        val module = ModuleManager.getModuleByName(step.to.substringBefore('>')) ?: return false
        val name = step.to.substringAfter('>', "")
        if (name.isNotEmpty()) {
            val s = module.settings.firstOrNull { it.name == name }
            val v = step.value
            when {
                s is BooleanSetting && (v == null || (v as? JsonPrimitive)?.isBoolean == true) -> s.value = v?.asBoolean ?: true
                s is HUDSetting && v == null -> s.value.enabled = true
                s is KeybindSetting && v != null -> s.read(v)
                s is SelectorSetting<*> && v != null -> s.read(v)
                step.loose -> return false
            }
        }
        if (!module.enabled) module.toggle()
        return true
    }
}
