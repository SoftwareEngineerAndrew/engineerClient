@file:Suppress("unused")

package com.adm.features

import com.mojang.blaze3d.platform.InputConstants
import com.adm.AdmMod
import com.adm.AdmMod.mc
import com.adm.clickgui.HudLayer
import com.adm.clickgui.HudManager
import com.adm.clickgui.settings.impl.HUDSetting
import com.adm.clickgui.settings.impl.KeybindSetting
import com.adm.config.ModuleConfig
import com.adm.events.InputEvent
import com.adm.events.core.on
import com.adm.features.impl.boss.*
import com.adm.features.impl.dungeon.*
import com.adm.features.impl.dungeon.dungeonwaypoints.DungeonWaypoints
import com.adm.features.impl.dungeon.map.DungeonMap
import com.adm.features.impl.m4.*
import com.adm.features.impl.dungeon.puzzlesolvers.PuzzleSolvers
import com.adm.features.impl.render.*
import com.adm.features.impl.skyblock.*
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.DeltaTracker
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.resources.Identifier
import net.minecraft.resources.Identifier.fromNamespaceAndPath
import java.io.File

object ModuleManager {

    val modules: HashMap<String, Module> = linkedMapOf()

    val modulesByCategory: HashMap<Category, ArrayList<Module>> = hashMapOf()

    val configs: ArrayList<ModuleConfig> = arrayListOf()

    val keybindSettingsCache: ArrayList<KeybindSetting> = arrayListOf()
    val hudSettingsCache: ArrayList<HUDSetting> = arrayListOf()

    init {
        com.adm.clickgui.settings.impl.HudElement.resolve = { id -> hudSettingsCache.firstOrNull { it.hud.id == id }?.hud }
    }

    @JvmField val HUD_LAYER: Identifier = fromNamespaceAndPath(AdmMod.MOD_ID, "adm_hud")

    init {
        registerModules(config = ModuleConfig(file = File(AdmMod.configFile, "adm-config.json")),
            PuzzleSolvers, BlessingDisplay, LeapMenu, SecretClicked, Mimic,
            DoorHighlight, BloodCamp, TerracottaTimer, LividSolver,
            InvincibilityTimer, StormLastBreath, DungeonWaypoints, BetterPartyFinder, Croesus, MageBeam,
            DungeonMap, ClassColors, AbilityKeybind,

            MelodyMessage, WitherDragons,

            BearTimer, M4Waypoints, M4Highlight, StunTimer, Rabbits, M4Titles, MobCounter, BlockOverkill, HideCrowd, HideSpiritTags,

            ClickGUIModule, Camera, Etherwarp, PlayerSize,
            PlayerDisplay, Highlight, GyroWand,

            ChatCommands, Ragnarock, SpringBoots, MenuKeybinds,
            CommandKeybinds, SlotBinds, Splits, PetDisplay,
        )
        M4.start()

        on<InputEvent> {
            for (setting in keybindSettingsCache) {
                if (setting.boundKey != InputConstants.UNKNOWN && setting.boundKey == key) setting.onPress?.invoke()
            }
        }

        HudElementRegistry.attachElementBefore(VanillaHudElements.SLEEP, HUD_LAYER, ModuleManager::render)
        // our element is drawn by the retained cache, not "third-party": excluded when deriving which HUD roots have mods attached
        io.github.aeterna.gui.HudRegistryScan.setOwnLayer(HUD_LAYER)
    }

    fun registerModules(config: ModuleConfig, vararg modules: Module) {
        for (module in modules) {
            if (module.isDevModule && !FabricLoader.getInstance().isDevelopmentEnvironment) continue

            val lowercase = module.name.lowercase()
            config.modules[lowercase] = module
            this.modules[lowercase] = module
            this.modulesByCategory.getOrPut(module.category) { arrayListOf() }.add(module)

            module.key?.let { keybind ->
                val setting = KeybindSetting("Keybind", keybind, "Toggles this module.")
                setting.onPress = module::onKeybind
                module.registerSetting(setting)
            }

            for ((_, setting) in module.settings) {
                when (setting) {
                    is KeybindSetting -> keybindSettingsCache.add(setting)
                    is HUDSetting -> if (setting !in hudSettingsCache) hudSettingsCache.add(setting)
                }
            }
        }
        configs.add(config)
        config.load()
    }

    fun loadConfigurations() {
        for (config in configs) {
            config.load()
        }
    }

    fun saveConfigurations() {
        for (config in configs) {
            config.save()
        }
    }

    fun saveModule(module: Module) {
        configs.firstOrNull { it.modules[module.name.lowercase()] === module }?.saveModule(module) ?: saveConfigurations()
    }

    fun render(guiGraphics: GuiGraphicsExtractor, tickCounter: DeltaTracker) {
        if (!io.github.aeterna.gui.RetainedHudCache.shouldRenderEngineerInFabricSlot()) return
        renderForCache(guiGraphics, tickCounter)
    }

    fun renderForCache(guiGraphics: GuiGraphicsExtractor, tickCounter: DeltaTracker, staticPass: Boolean) {
        if (mc.level == null || mc.player == null || mc.gui.screen() == HudManager) return

        HudLayer.renderFiltered(guiGraphics, example = false, mouseX = -1, mouseY = -1, staticPass = staticPass)
    }

    fun renderForCache(guiGraphics: GuiGraphicsExtractor, tickCounter: DeltaTracker, tier: Int) {
        if (mc.level == null || mc.player == null || mc.gui.screen() == HudManager) return

        HudLayer.renderFiltered(guiGraphics, example = false, mouseX = -1, mouseY = -1, tier = tier)
    }

    fun renderForCache(guiGraphics: GuiGraphicsExtractor, tickCounter: DeltaTracker) {
        if (mc.level == null || mc.player == null || mc.gui.screen() == HudManager) return

        com.engineerclient.hud.EngineerHudCache.drawOverlays(guiGraphics)
        HudLayer.render(guiGraphics, example = false, mouseX = -1, mouseY = -1)
        com.engineerclient.hud.EngineerHudCache.renderLiveMapPlayers(guiGraphics)
    }
}