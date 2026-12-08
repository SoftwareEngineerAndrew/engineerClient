package com.adm.features

import com.adm.AdmMod
import com.adm.clickgui.settings.*
import com.adm.clickgui.settings.impl.*
import com.adm.events.core.*
import com.adm.features.impl.render.ClickGUIModule
import com.adm.utils.modMessage
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.reflect.full.hasAnnotation

abstract class Module(
    val name: String, val key: Int? = InputConstants.UNKNOWN.value, category: Category? = null,
    @Transient var description: String, toggled: Boolean = false,
) {
    val settings: LinkedHashMap<String, Setting<*>> = linkedMapOf()
    @Transient val category: Category = category ?: PKG_MAP.firstOrNull { this::class.java.packageName.contains(it.first) }?.second ?: throw IllegalStateException("Module ${this::class.java.name} failed to get category from package.")
    var enabled: Boolean by SettingState(toggled); private set
    protected inline val mc get() = AdmMod.mc
    @Transient val alwaysActive = this::class.hasAnnotation<AlwaysActive>()
    @Transient val isDevModule = this::class.hasAnnotation<DevModule>()

    init { if (alwaysActive) @Suppress("LeakingThis") EventBus.subscribe(this) }
    open fun onEnable() { if (!alwaysActive) EventBus.subscribe(this) }
    open fun onDisable() { if (!alwaysActive) EventBus.unsubscribe(this) }
    open fun onKeybind() { toggle(); if (ClickGUIModule.enableNotification) modMessage("$name ${if (enabled) "§aenabled" else "§cdisabled"}.") }
    fun toggle() { enabled = !enabled; if (enabled) onEnable() else onDisable(); SubscribeWhile.changed() }
    fun <K : Setting<*>> registerSetting(setting: K): K = setting.also { settings[it.name] = it; if (it is HUDSetting && it !in ModuleManager.hudSettingsCache) ModuleManager.hudSettingsCache.add(it) }
    operator fun <K : Setting<*>> K.unaryPlus(): K = registerSetting(this)

    @Suppress("FunctionName")
    fun HUD(
        name: String, desc: String, toggleable: Boolean = true, x: Int = 10, y: Int = 10, scale: Float = 1f,
        stateHash: (() -> Long)? = null, block: GuiGraphicsExtractor.(example: Boolean) -> Pair<Int, Int>
    ): HUDSetting = HUDSetting(name, HudElement(x, y, scale, !toggleable), toggleable, desc, this) {}.also { it.drawer = block; it.stateHash = stateHash }

    private companion object {
        private val PKG_MAP = arrayOf("dungeon" to Category.DUNGEON, "boss" to Category.BOSS, "nether" to Category.NETHER, "render" to Category.RENDER, "skyblock" to Category.SKYBLOCK)
    }
}
