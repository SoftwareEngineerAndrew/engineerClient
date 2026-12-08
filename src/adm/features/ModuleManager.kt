@file:Suppress("unused")

package com.adm.features

import com.adm.AdmMod
import com.adm.AdmMod.mc
import com.adm.clickgui.*
import com.adm.clickgui.settings.impl.*
import com.adm.config.ModuleConfig
import com.adm.events.InputEvent
import com.adm.events.core.on
import com.adm.features.impl.boss.*
import com.adm.features.impl.dungeon.*
import com.adm.features.impl.dungeon.dungeonwaypoints.DungeonWaypoints
import com.adm.features.impl.dungeon.map.DungeonMap
import com.adm.features.impl.dungeon.puzzlesolvers.PuzzleSolvers
import com.adm.features.impl.render.*
import com.adm.features.impl.skyblock.*
import com.engineerclient.hud.EngineerHudCache
import com.mojang.blaze3d.platform.InputConstants
import io.github.aeterna.gui.RetainedHudCache
import net.fabricmc.fabric.api.client.rendering.v1.hud.*
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.DeltaTracker
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.resources.Identifier.fromNamespaceAndPath
import java.io.File

object ModuleManager {
    val modules: HashMap<String, Module> = linkedMapOf(); val modulesByCategory: HashMap<Category, ArrayList<Module>> = hashMapOf()
    val configs: ArrayList<ModuleConfig> = arrayListOf(); val keybindSettingsCache: ArrayList<KeybindSetting> = arrayListOf(); val hudSettingsCache: ArrayList<HUDSetting> = arrayListOf()
    private val HUD_LAYER = fromNamespaceAndPath(AdmMod.MOD_ID, "adm_hud")

    init {
        HudElement.resolve = { id -> hudSettingsCache.firstOrNull { it.hud.id == id }?.hud }
        registerModules(
            ModuleConfig(File(AdmMod.configFile, "adm-config.json")),
            PuzzleSolvers, BlessingDisplay, LeapMenu, SecretClicked, Mimic, DoorHighlight, BloodCamp, TerracottaTimer, LividSolver,
            InvincibilityTimer, M4, StormLastBreath, DungeonWaypoints, BetterPartyFinder, Croesus, MageBeam, DungeonMap, ClassColors, AbilityKeybind,
            MelodyMessage, WitherDragons, ClickGUIModule, Camera, Etherwarp, PlayerSize, PlayerDisplay, Highlight, GyroWand,
            ChatCommands, Ragnarock, SpringBoots, MenuKeybinds, CommandKeybinds, SlotBinds, Splits, PetDisplay
        )
        on<InputEvent> { for (i in keybindSettingsCache.indices) { val s = keybindSettingsCache[i]; if (s.boundKey != InputConstants.UNKNOWN && s.boundKey == key) s.onPress?.invoke() } }
        HudElementRegistry.attachElementBefore(VanillaHudElements.SLEEP, HUD_LAYER, ModuleManager::render)
    }

    fun registerModules(config: ModuleConfig, vararg modules: Module) {
        val dev = FabricLoader.getInstance().isDevelopmentEnvironment
        for (m in modules) {
            if (m.isDevModule && !dev) continue; val lc = m.name.lowercase()
            config.modules[lc] = m; this.modules[lc] = m; modulesByCategory.getOrPut(m.category) { arrayListOf() }.add(m)
            m.key?.let { k -> m.registerSetting(KeybindSetting("Keybind", k, "Toggles this module.").apply { onPress = m::onKeybind }) }
            for ((_, s) in m.settings) when (s) { is KeybindSetting -> keybindSettingsCache.add(s); is HUDSetting -> if (s !in hudSettingsCache) hudSettingsCache.add(s) }
        }
        configs.add(config); config.load()
    }

    fun loadConfigurations() = configs.forEach { it.load() }
    fun saveConfigurations() { configs.forEach { it.saveAsync() } }
    fun saveConfigurationsNow() { configs.forEach { it.saveNow() } }
    fun saveModule(module: Module) { configs.firstOrNull { it.modules[module.name.lowercase()] === module }?.saveModule(module) ?: configs.forEach { it.saveAsync() } }
    fun render(guiGraphics: GuiGraphicsExtractor, tickCounter: DeltaTracker) { if (RetainedHudCache.shouldRenderEngineerInFabricSlot()) renderForCache(guiGraphics, tickCounter) }
    fun renderForCache(guiGraphics: GuiGraphicsExtractor, tickCounter: DeltaTracker, staticPass: Boolean) { if (mc.level != null && mc.player != null && mc.gui.screen() != HudManager) HudLayer.renderFiltered(guiGraphics, example = false, mouseX = -1, mouseY = -1, staticPass = staticPass) }
    fun renderForCache(guiGraphics: GuiGraphicsExtractor, tickCounter: DeltaTracker, tier: Int) { if (mc.level != null && mc.player != null && mc.gui.screen() != HudManager) HudLayer.renderFiltered(guiGraphics, example = false, mouseX = -1, mouseY = -1, tier = tier) }
    fun renderForCache(guiGraphics: GuiGraphicsExtractor, tickCounter: DeltaTracker) { if (mc.level != null && mc.player != null && mc.gui.screen() != HudManager) { EngineerHudCache.drawOverlays(guiGraphics); HudLayer.render(guiGraphics, example = false, mouseX = -1, mouseY = -1); EngineerHudCache.renderLiveMapPlayers(guiGraphics) } }
}
