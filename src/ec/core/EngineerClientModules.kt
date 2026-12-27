@file:Suppress("unused", "UNUSED_PARAMETER")

package adm.ec.core

import adm.ec.AdmMod
import adm.ec.features.ModuleManager

/**
 * Registers all ported EngineerClient `Module` objects into `ModuleManager`
 * so they appear under `EC: <Category>` tabs in `/adm` and persist in `ec-modules.json`.
 */
object EngineerClientModules {
    fun registerAll() {
        ModuleManager.register(
            // ADR
            com.engineerclient.adr.ADR,
            // Clear gallery
            com.engineerclient.cleargallery.ClearGallery,
            // Culling
            com.engineerclient.culling.ChunkCulling,
            com.engineerclient.culling.EntityCulling,
            com.engineerclient.culling.ParticleCulling,
            // Devices
            com.engineerclient.devices.Devices,
            // Dungeon
            com.engineerclient.dungeon.BossDead,
            com.engineerclient.dungeon.ClassWarning,
            com.engineerclient.dungeon.ClearInfo,
            com.engineerclient.dungeon.CritHighlights,
            com.engineerclient.dungeon.Dungeonbreaker,
            com.engineerclient.dungeon.DungeonQueue,
            com.engineerclient.dungeon.ExplosiveShot,
            com.engineerclient.dungeon.LagWarning,
            com.engineerclient.dungeon.MaskWarning,
            com.engineerclient.dungeon.MiniWarning,
            com.engineerclient.dungeon.PositionalMessages,
            com.engineerclient.dungeon.Refill,
            com.engineerclient.dungeon.Relics,
            com.engineerclient.dungeon.SalvageOverlay,
            com.engineerclient.dungeon.TickTimers,
            // Misc
            com.engineerclient.misc.AgroSphere,
            com.engineerclient.misc.BlockInstaclear,
            com.engineerclient.misc.ColorPalette,
            com.engineerclient.misc.CommandAliases,
            com.engineerclient.misc.LegitZpew,
            com.engineerclient.misc.RandomStuff,
            // P3 Sim
            com.engineerclient.p3sim.P3Sim,
            // Performance / Aeterna
            com.engineerclient.performance.AeternaModule,
            com.engineerclient.performance.ChunkBuildEngine,
            com.engineerclient.performance.EntityEngine,
            com.engineerclient.performance.HookEngine,
            com.engineerclient.performance.ItemNameTagEngine,
            com.engineerclient.performance.TickEngine,
            // POV
            com.engineerclient.pov.PosePov,
            // Practice
            com.engineerclient.practice.EeHighlight,
            com.engineerclient.practice.Recore,
            // Render
            com.engineerclient.render.BlockOverlay,
            com.engineerclient.render.BossBar,
            com.engineerclient.render.CustomTextures,
            com.engineerclient.render.ItemAnimations,
            com.engineerclient.render.PackDisabler,
            com.engineerclient.render.ScrollableTooltip,
            com.engineerclient.render.Visibility,
            com.engineerclient.render.overlay.WorldOverlays,
            com.engineerclient.render.terrain.TerrainDraw,
            // Secret ping
            com.engineerclient.secretping.SecretPing,
            // Skyblock
            com.engineerclient.skyblock.Arrows,
            com.engineerclient.skyblock.EnchantColors,
            com.engineerclient.skyblock.ItemProtection,
            com.engineerclient.skyblock.ItemTweaks,
            com.engineerclient.skyblock.PingMenus,
            com.engineerclient.skyblock.SearchBar,
            com.engineerclient.skyblock.StoragePreview,
            // Splits
            com.engineerclient.splits.DungeonSplits,
            // Terminals
            com.engineerclient.terminals.TerminalSection,
            com.engineerclient.terminals.Terminals,
            // Visual
            com.engineerclient.visual.Performance,
            com.engineerclient.visual.Sounds,
            // Waypoints
            com.engineerclient.waypoints.BrWaypoints2,
            // Phase 3 clean-room Boss (5)
            adm.ec.features.boss.LividSolver,
            adm.ec.features.boss.MelodyMessage,
            adm.ec.features.boss.StormLastBreath,
            adm.ec.features.boss.TerracottaTimer,
            adm.ec.features.boss.WitherDragons,
            // Phase 3 clean-room Dungeon (12)
            adm.ec.features.dungeon.BetterPartyFinder,
            adm.ec.features.dungeon.BlessingDisplay,
            adm.ec.features.dungeon.BloodCamp,
            adm.ec.features.dungeon.ClassColors,
            adm.ec.features.dungeon.Croesus,
            adm.ec.features.dungeon.DoorHighlight,
            adm.ec.features.dungeon.DungeonWaypoints,
            adm.ec.features.dungeon.Highlight,
            adm.ec.features.dungeon.InvincibilityTimer,
            adm.ec.features.dungeon.LeapMenu,
            adm.ec.features.dungeon.MageBeam,
            adm.ec.features.dungeon.Mimic,
            adm.ec.features.dungeon.SecretClicked,
            // Phase 3 clean-room M4 (10)
            adm.ec.features.m4.BearTimer,
            adm.ec.features.m4.BlockOverkill,
            adm.ec.features.m4.HideCrowd,
            adm.ec.features.m4.HideSpiritTags,
            adm.ec.features.m4.M4Highlight,
            adm.ec.features.m4.M4Titles,
            adm.ec.features.m4.M4Waypoints,
            adm.ec.features.m4.MobCounter,
            adm.ec.features.m4.Rabbits,
            adm.ec.features.m4.StunTimer,
            // Phase 3 clean-room Map (1)
            adm.ec.features.map.DungeonMap,
            // Phase 3 clean-room Player (12)
            adm.ec.features.player.AbilityKeybind,
            adm.ec.features.player.Camera,
            adm.ec.features.player.ChatCommands,
            adm.ec.features.player.Etherwarp,
            adm.ec.features.player.GyroWand,
            adm.ec.features.player.ItemAbilityCooldown,
            adm.ec.features.player.MenuKeybinds,
            adm.ec.features.player.PetDisplay,
            adm.ec.features.player.PlayerDisplay,
            adm.ec.features.player.PlayerSize,
            adm.ec.features.player.Ragnarock,
            adm.ec.features.player.SlotBinds,
            adm.ec.features.player.SpringBoots,
            // Phase 3 clean-room Puzzles (1)
            adm.ec.features.puzzles.PuzzleSolvers,
        )
        AdmMod.logger.info("Registered {} EngineerClient modules", ModuleManager.modules.size)
    }
}
