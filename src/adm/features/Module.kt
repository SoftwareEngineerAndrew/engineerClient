package com.adm.features

import com.mojang.blaze3d.platform.InputConstants
import com.adm.clickgui.settings.SettingState
import com.adm.AdmMod
import com.adm.clickgui.settings.AlwaysActive
import com.adm.clickgui.settings.DevModule
import com.adm.clickgui.settings.Setting
import com.adm.clickgui.settings.impl.HUDSetting
import com.adm.clickgui.settings.impl.HudElement
import com.adm.events.core.EventBus
import com.adm.features.impl.render.ClickGUIModule
import com.adm.utils.modMessage
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.reflect.full.hasAnnotation

abstract class Module(
    val name: String,
    val key: Int? = InputConstants.UNKNOWN.value,
    category: Category? = null,
    @Transient var description: String,
    toggled: Boolean = false,
) {

    val settings: LinkedHashMap<String, Setting<*>> = linkedMapOf()

    @Transient
    val category: Category = category ?: getCategoryFromPackage(this::class.java)

    var enabled: Boolean by SettingState(toggled)
        private set

    protected inline val mc get() = AdmMod.mc

    @Transient
    val alwaysActive = this::class.hasAnnotation<AlwaysActive>()

    @Transient
    val isDevModule = this::class.hasAnnotation<DevModule>()

    init {
        if (alwaysActive) {
            @Suppress("LeakingThis")
            EventBus.subscribe(this)
        }
    }

    // overrides must call super: EventBus (un)subscribe unless @AlwaysActive
    open fun onEnable() {
        if (!alwaysActive) EventBus.subscribe(this)
    }

    open fun onDisable() {
        if (!alwaysActive) EventBus.unsubscribe(this)
    }

    open fun onKeybind() {
        toggle()
        if (ClickGUIModule.enableNotification) modMessage("$name ${if (enabled) "§aenabled" else "§cdisabled"}.")
    }

    fun toggle() {
        enabled = !enabled
        if (enabled) onEnable()
        else onDisable()
        com.adm.events.core.SubscribeWhile.changed()
    }

    fun <K : Setting<*>> registerSetting(setting: K): K {
        settings[setting.name] = setting
        if (setting is com.adm.clickgui.settings.impl.HUDSetting && setting !in ModuleManager.hudSettingsCache) ModuleManager.hudSettingsCache.add(setting)
        return setting
    }

    operator fun <K : Setting<*>> K.unaryPlus(): K = registerSetting(this)

    // stateHash: zero-alloc, 0L idle; Retained HUD Caching redraws widget only when it changes
    @Suppress("FunctionName")
    fun HUD(
        name: String,
        desc: String,
        toggleable: Boolean = true,
        x: Int = 10,
        y: Int = 10,
        scale: Float = 1f,
        stateHash: com.engineerclient.hud.StateHash? = null,
        block: GuiGraphicsExtractor.(example: Boolean) -> Pair<Int, Int>
    ): HUDSetting {
        val element = HudElement(x, y, scale, !toggleable)
        return HUDSetting(name, element, toggleable, desc, this) {}.also {
            it.drawer = block
            it.stateHash = stateHash
        }
    }

    // binary compat: mods built against the () -> Long signature
    @Deprecated("use StateHash", level = DeprecationLevel.HIDDEN)
    @Suppress("FunctionName")
    fun HUD(
        name: String,
        desc: String,
        toggleable: Boolean = true,
        x: Int = 10,
        y: Int = 10,
        scale: Float = 1f,
        stateHash: (() -> Long)? = null,
        block: GuiGraphicsExtractor.(example: Boolean) -> Pair<Int, Int>
    ): HUDSetting = HUD(name, desc, toggleable, x, y, scale, stateHash?.let { f -> com.engineerclient.hud.StateHash { f() } }, block)

    private companion object {
        private fun getCategoryFromPackage(clazz: Class<out Module>): Category {
            val packageName = clazz.packageName
            return when {
                packageName.contains("dungeon") -> Category.DUNGEON
                packageName.contains("boss") -> Category.BOSS
                packageName.contains("nether") -> Category.NETHER
                packageName.contains("render") -> Category.RENDER
                packageName.contains("skyblock") -> Category.SKYBLOCK
                else -> throw IllegalStateException(
                    "Module ${clazz.name} failed to get category from the package it is in." +
                            "Either manually assign a category," +
                            " or put it under any valid package (dungeon, boss, nether, render, skyblock))"
                )
            }
        }
    }
}