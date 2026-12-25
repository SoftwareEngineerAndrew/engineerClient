package adm

import adm.features.admmeta.HudSettings
import adm.features.admmeta.ImportFeature
import adm.features.admmeta.MenuSettings
import adm.features.admmeta.Sharing
import adm.features.admmeta.Themes
import adm.features.admmeta.UpdateFeature
import adm.features.adr.AdrFeature
import adm.features.animations.Animations
import adm.features.bloodcamp.BloodCamp
import adm.features.brroles.BrRoles
import adm.features.clearinfo.ClearInfo
import adm.features.clutter.Clutter
import adm.features.commands.Commands
import adm.features.damage.DamageInfo
import adm.features.devices.Devices
import adm.features.earlyenters.EarlyEnters
import adm.features.etherwarp.Etherwarp
import adm.features.fastlaunch.FastLaunch
import adm.features.highlight.Highlight
import adm.features.inventory.InventoryFeature
import adm.features.itemhelpers.ItemHelpers
import adm.features.keybinds.Keybinds
import adm.features.leap.LeapMenu
import adm.features.magebeam.MageBeam
import adm.features.map.DungeonMap
import adm.features.masks.Masks
import adm.features.party.PartyFeature
import adm.features.performance.PerfMonitor
import adm.features.performance.Performance
import adm.features.puzzles.Puzzles
import adm.features.queue.DungeonQueue
import adm.features.recore.Recore
import adm.features.secrets.Secrets
import adm.features.storm.StormInfo
import adm.features.terminals.TermSection
import adm.features.terminals.TermSolver
import adm.features.waypoints.Waypoints
import adm.features.witherking.WitherKing
import com.mojang.brigadier.arguments.DoubleArgumentType
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument
import adm.features.screens.FastReload
import adm.features.screens.HypixelItems
import adm.features.screens.HypixelPack
import adm.features.screens.Screens
import adm.features.serverticks.ServerTicks
import adm.features.splits.Splits
import adm.kit.Bus
import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.Settings
import adm.kit.menu.HudEditor
import adm.kit.menu.Layout
import adm.kit.menu.MenuHost
import adm.kit.menu.MenuScreen
import adm.line.BinItems
import adm.line.Blocks
import adm.line.Catalogue
import adm.line.Grids
import adm.line.Hypixel
import adm.line.Items
import adm.line.Log
import adm.line.Rooms
import adm.line.TabLog
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.resources.Identifier

object Adm : ClientModInitializer {
    val features = listOf<Feature>(
        // Dungeon
        Splits,
        Highlight,
        Waypoints,
        DamageInfo,
        LeapMenu,
        ServerTicks,
        MageBeam,
        DungeonQueue,
        PartyFeature,
        AdrFeature,
        // Clear
        DungeonMap,
        ClearInfo,
        BrRoles,
        Secrets,
        Puzzles,
        BloodCamp,
        // Boss
        TermSection,
        TermSolver,
        Devices,
        Masks,
        EarlyEnters,
        Recore,
        StormInfo,
        WitherKing,
        // Player
        Etherwarp,
        Commands,
        Keybinds,
        Animations,
        ItemHelpers,
        // Game
        InventoryFeature,
        Screens,
        Clutter,
        FastLaunch,
        Performance,
        // ADM
        HudSettings,
        MenuSettings,
        Themes,
        Sharing,
        UpdateFeature,
        ImportFeature,
    )
    private var open = false
    private var openHud = false
    private var rshiftDown = false
    private val ecRenderBridge = object : Feature("ec_render_bridge", true) {}

    override fun onInitializeClient() {
        FastLaunch.markInit()
        Settings.load(features)
        runCatching { ImportFeature.importIfFirstRun() }
            .onFailure { adm.ec.AdmMod.logger.warn("Legacy config import failed on startup", it) }
        adm.ec.core.EngineerClientModules.registerAll()
        runCatching {
            val admFile = Settings.configDir.resolve("adm.json")
            if (java.nio.file.Files.isRegularFile(admFile)) {
                val text = java.nio.file.Files.readString(admFile)
                if (text.isNotBlank()) {
                    val root = com.google.gson.JsonParser.parseString(text)
                    if (root.isJsonObject) HudEngine.loadFrom(root.asJsonObject)
                }
            }
        }.onFailure { adm.ec.AdmMod.logger.warn("Failed to re-apply _huds for EC modules", it) }
        val baseTabs = Layout.read(Adm::class.java.getResource("/features.txt")!!.readText(), features)
        MenuHost.tabs = adm.ec.features.ModuleManager.buildUnifiedTabs(baseTabs)
        MenuHost.init()
        adm.ec.events.EventDispatcher.install()
        adm.ec.features.ModuleManager.loadConfig()
        adm.kit.WorldRender.register(ecRenderBridge) { ctx ->
            if (adm.ec.events.core.EventBus.hasListeners(adm.ec.events.RenderExtractEvent::class.java)) {
                adm.ec.events.EventDispatcher.dispatchRender(ctx)
            }
        }
        Hypixel.install()
        HypixelPack.init(FabricLoader.getInstance().gameDir)
        Log.dir = FabricLoader.getInstance().gameDir.resolve("adm/logs")
        Log.asyncIo = true
        Log.packAndCompress = true
        Thread({
            runCatching {
                Catalogue.sizes
                Items.warmUp()
                BinItems.warmUp()
                Rooms.warmUp()
                Grids.warmUp()
                Blocks.warmUp()
                TabLog.warmUp()
                HypixelItems.warmUp()
            }
        }, "adm-warmup").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
        ClientCommandRegistrationCallback.EVENT.register { d, _ ->
            d.register(
                literal("adm")
                    .executes { open = true; 1 }
                    .then(literal("hud").executes { openHud = true; 1 })
                    .then(literal("launch").executes { FastLaunch.report(); 1 })
                    .then(literal("config").executes { ImportFeature.reportConfigPath(); 1 })
                    .then(literal("import").executes {
                        val n = ImportFeature.importLegacyConfig()
                        adm.kit.Alert.chat("Imported §e$n §fsettings from previous config.")
                        1
                    })
                    .then(
                        literal("perf")
                            .executes {
                                Performance.chat(PerfMonitor.dumpRollingReport())
                                1
                            }
                            .then(literal("dump").executes {
                                Performance.chat(PerfMonitor.dumpRollingReport())
                                1
                            })
                            .then(literal("reset").executes {
                                PerfMonitor.reset()
                                Performance.chat("Reset performance monitor counters.")
                                1
                            })
                            .then(literal("stop").executes {
                                if (!PerfMonitor.stopCapture()) Performance.chat("No active capture.")
                                1
                            })
                            .then(
                                literal("capture")
                                    .executes {
                                        PerfMonitor.startCapture(15) { Performance.chat(it) }
                                        Performance.chat("Capturing 15s of frames...")
                                        1
                                    }
                                    .then(
                                        argument("seconds", IntegerArgumentType.integer(2, 120)).executes { ctx ->
                                            val secs = IntegerArgumentType.getInteger(ctx, "seconds")
                                            PerfMonitor.startCapture(secs) { Performance.chat(it) }
                                            Performance.chat("Capturing ${secs}s of frames...")
                                            1
                                        }
                                    )
                            )
                    )
            )
            d.register(
                literal("dt")
                    .executes { DungeonQueue.setDowntime(""); 1 }
                    .then(argument("reason", StringArgumentType.greedyString()).executes { ctx ->
                        val reason = StringArgumentType.getString(ctx, "reason").trim()
                        if (reason.equals("clear", ignoreCase = true) || reason.equals("off", ignoreCase = true)) {
                            DungeonQueue.clearDowntime()
                        } else {
                            DungeonQueue.setDowntime(reason)
                        }
                        1
                    })
            )
            d.register(
                literal("wp")
                    .executes { Waypoints.list(); 1 }
                    .then(literal("list").executes { Waypoints.list(); 1 })
                    .then(literal("clear").executes { Waypoints.clear(); 1 })
                    .then(literal("remove").then(argument("name", StringArgumentType.word()).executes { ctx ->
                        Waypoints.remove(StringArgumentType.getString(ctx, "name"))
                        1
                    }))
                    .then(
                        literal("add")
                            .then(argument("name", StringArgumentType.word())
                                .then(argument("x", DoubleArgumentType.doubleArg())
                                    .then(argument("y", DoubleArgumentType.doubleArg())
                                        .then(argument("z", DoubleArgumentType.doubleArg()).executes { ctx ->
                                            Waypoints.add(
                                                StringArgumentType.getString(ctx, "name"),
                                                DoubleArgumentType.getDouble(ctx, "x"),
                                                DoubleArgumentType.getDouble(ctx, "y"),
                                                DoubleArgumentType.getDouble(ctx, "z"),
                                            )
                                            1
                                        }))))
                    )
            )
            d.register(
                literal("adr")
                    .executes { AdrFeature.printStatus(); 1 }
                    .then(literal("status").executes { AdrFeature.printStatus(); 1 })
                    .then(literal("folder").executes { AdrFeature.printFolder(); 1 })
            )
            Commands.register(d)
        }
        ClientTickEvents.END_CLIENT_TICK.register { mc ->
            val down = mc.gui.screen() == null && InputConstants.isKeyDown(InputConstants.KEY_RSHIFT)
            if (down && !rshiftDown) open = true
            rshiftDown = down
            if (openHud) { openHud = false; mc.gui.setScreen(MenuScreen(HudEditor)) }
            else if (open) { open = false; mc.gui.setScreen(MenuScreen()) }
            Bus.tick()
            FastReload.tick()
            Log.flush()
        }
        ClientLifecycleEvents.CLIENT_STOPPING.register {
            Log.end()
            Log.awaitIdle(5_000L)
            adm.ec.features.ModuleManager.saveConfig()
            Settings.flush()
        }
        HudElementRegistry.attachElementAfter(VanillaHudElements.PLAYER_LIST, Identifier.fromNamespaceAndPath("adm", "hud")) { g, _ ->
            HudEngine.render(g)
            Bus.hud(g)
            if (net.minecraft.client.Minecraft.getInstance().gui.screen() == null) {
                FastReload.renderProgressBar(g, true)
            }
        }
    }
}
