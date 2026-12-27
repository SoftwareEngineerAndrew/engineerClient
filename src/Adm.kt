package adm

import adm.features.admmeta.HudSettings
import adm.features.admmeta.ImportFeature
import adm.features.admmeta.MenuSettings
import adm.features.admmeta.Sharing
import adm.features.admmeta.Themes
import adm.features.admmeta.UpdateFeature
import adm.features.adr.AdrFeature
import adm.features.commands.Commands
import adm.features.damage.DamageInfo
import adm.features.fastlaunch.FastLaunch
import adm.features.keybinds.Keybinds
import adm.features.performance.PerfMonitor
import adm.features.performance.Performance
import adm.features.queue.DungeonQueue
import adm.features.screens.FastReload
import adm.features.screens.HypixelItems
import adm.features.screens.HypixelPack
import adm.features.screens.Screens
import adm.features.splits.Splits
import adm.features.storm.StormInfo
import adm.features.terminals.TermSolver
import adm.features.waypoints.Waypoints
import com.mojang.brigadier.arguments.DoubleArgumentType
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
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
        // Active Freshgineer core features (EC owns all other modules)
        Splits,
        DamageInfo,
        TermSolver,
        StormInfo,
        Commands,
        Keybinds,
        Screens,
        Performance,
        FastLaunch,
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
    private var logFlushTicks = 0
    private val ecRenderBridge = object : Feature("ec_render_bridge", true) {}

    override fun onInitializeClient() {
        FastLaunch.markInit()
        Settings.load(features)
        MenuSettings.syncApiConfig()
        runCatching { adm.ec.utils.network.hypixelapi.HypixelData.discoverSharedProxyAsync() }
        Themes.applyTheme()
        runCatching { adm.ec.core.EngineerClientModules.registerAll() }
            .onFailure { adm.ec.AdmMod.logger.warn("EngineerClientModules register failed", it) }
        runCatching { com.engineerclient.misc.HealthMana.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("HealthMana install failed", it) }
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
        runCatching { com.engineerclient.hud.HudPhases.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("HudPhases install failed", it) }
        runCatching { com.engineerclient.render.overlay.WorldOverlays.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("WorldOverlays install failed", it) }
        runCatching { com.engineerclient.dungeon.ClearInfo.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("ClearInfo install failed", it) }
        runCatching { com.engineerclient.dungeon.SecretWaypoints.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("SecretWaypoints install failed", it) }
        runCatching { com.engineerclient.dungeon.TicTacToeSolver.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("TicTacToeSolver install failed", it) }
        runCatching { com.engineerclient.waterboard.WaterBoardSolver.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("WaterBoardSolver install failed", it) }
        runCatching { com.engineerclient.dungeon.CreeperBeamsDing.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("CreeperBeamsDing install failed", it) }
        runCatching { com.engineerclient.devices.Devices.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("Devices install failed", it) }
        runCatching { com.engineerclient.terminals.Terminals.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("Terminals install failed", it) }
        runCatching { com.engineerclient.terminals.TerminalSection.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("TerminalSection install failed", it) }
        runCatching { com.engineerclient.practice.TermInfo.init() }
            .onFailure { adm.ec.AdmMod.logger.warn("TermInfo init failed", it) }
        runCatching { adm.ec.skyblock.PartyUtils.init() }
            .onFailure { adm.ec.AdmMod.logger.warn("PartyUtils init failed", it) }
        runCatching { com.engineerclient.splits.DungeonSplits.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("DungeonSplits install failed", it) }
        runCatching { com.engineerclient.dungeon.F7Boss.init() }
            .onFailure { adm.ec.AdmMod.logger.warn("F7Boss init failed", it) }
        runCatching { com.engineerclient.DeadPlayers.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("DeadPlayers install failed", it) }
        runCatching { com.engineerclient.skyblock.PingMenus.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("PingMenus install failed", it) }
        runCatching { com.engineerclient.early.EarlyClick.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("EarlyClick install failed", it) }
        runCatching { com.engineerclient.early.Sent.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("Sent install failed", it) }
        runCatching { com.engineerclient.secretping.EarlyPickup.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("EarlyPickup install failed", it) }
        runCatching { com.engineerclient.dungeon.GhostMobs.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("GhostMobs install failed", it) }
        runCatching { com.engineerclient.dungeon.SecretCounter.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("SecretCounter install failed", it) }
        runCatching { com.engineerclient.misc.ItemHighlight.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("ItemHighlight install failed", it) }
        runCatching { com.engineerclient.misc.InstantChime.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("InstantChime install failed", it) }
        runCatching { com.engineerclient.tpmaze.TeamTpMaze.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("TeamTpMaze install failed", it) }
        runCatching { com.engineerclient.mimic.MimicFinder.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("MimicFinder install failed", it) }
        runCatching { com.engineerclient.skyblock.CloseChestOnKey.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("CloseChestOnKey install failed", it) }
        runCatching { com.engineerclient.skyblock.ItemWorth.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("ItemWorth install failed", it) }
        runCatching { com.engineerclient.practice.SimonSaysTracker.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("SimonSaysTracker install failed", it) }
        runCatching { com.engineerclient.misc.SimonSaysAlerts.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("SimonSaysAlerts install failed", it) }
        runCatching { com.engineerclient.party.PartyChat.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("PartyChat install failed", it) }
        runCatching { com.engineerclient.misc.MasksUsed.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("MasksUsed install failed", it) }
        runCatching { com.engineerclient.dungeon.MaskWarning.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("MaskWarning install failed", it) }
        runCatching { com.engineerclient.misc.MelodyChat.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("MelodyChat install failed", it) }
        runCatching { com.engineerclient.misc.LcmMeleeWarning.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("LcmMeleeWarning install failed", it) }
        runCatching { com.engineerclient.terminals.roles.StackAlert.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("StackAlert install failed", it) }
        runCatching { com.engineerclient.misc.FreezeReport.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("FreezeReport install failed", it) }
        runCatching { com.engineerclient.misc.PuzzleOverlay.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("PuzzleOverlay install failed", it) }
        runCatching { com.engineerclient.misc.HighlightLook.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("HighlightLook install failed", it) }
        runCatching { com.engineerclient.misc.Witherborn.register() }
            .onFailure { adm.ec.AdmMod.logger.warn("Witherborn register failed", it) }
        runCatching { com.engineerclient.misc.Zpew.register() }
            .onFailure { adm.ec.AdmMod.logger.warn("Zpew register failed", it) }
        runCatching { com.engineerclient.misc.I4Complete.register() }
            .onFailure { adm.ec.AdmMod.logger.warn("I4Complete register failed", it) }
        runCatching { adm.ec.features.dungeon.DungeonWaypoints.loadWaypoints() }
            .onFailure { adm.ec.AdmMod.logger.warn("DungeonWaypoints load failed", it) }
        val hadEcConfig = java.nio.file.Files.isRegularFile(Settings.configDir.resolve("adm/ec-modules.json"))
        adm.ec.features.ModuleManager.loadConfig()
        if (!hadEcConfig && ImportFeature.isAvailable(ImportFeature.Source.LEGACY)) {
            runCatching {
                val migrated = ImportFeature.importLegacyConfig(Settings.configDir)
                if (migrated > 0) {
                    adm.ec.AdmMod.logger.info("Auto-migrated {} settings from legacy EC/ADM config on first launch", migrated)
                }
            }.onFailure { adm.ec.AdmMod.logger.warn("Auto legacy EC config migration failed", it) }
        }
        runCatching { io.github.aeterna.Aeterna.initFromEngineerClient() }
            .onFailure { adm.ec.AdmMod.logger.warn("Aeterna init failed", it) }
        runCatching { com.engineerclient.performance.AeternaModule.installEngineSync() }
            .onFailure { adm.ec.AdmMod.logger.warn("AeternaModule sync failed", it) }
        runCatching { com.engineerclient.performance.ItemNameTagEngine.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("ItemNameTagEngine install failed", it) }
        runCatching { com.engineerclient.performance.EntityEngine.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("EntityEngine install failed", it) }
        runCatching { com.engineerclient.culling.ChunkCulling.installEngineSync() }
            .onFailure { adm.ec.AdmMod.logger.warn("ChunkCulling sync failed", it) }
        runCatching { com.engineerclient.culling.EntityCulling.installEngineSync() }
            .onFailure { adm.ec.AdmMod.logger.warn("EntityCulling sync failed", it) }
        runCatching { com.engineerclient.dungeon.PosMsgCommand.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("PosMsgCommand install failed", it) }
        runCatching { com.engineerclient.misc.LeapOrder.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("LeapOrder install failed", it) }
        runCatching { com.engineerclient.dungeon.BossWaypoints }
            .onFailure { adm.ec.AdmMod.logger.warn("BossWaypoints init failed", it) }
        runCatching { com.engineerclient.misc.UpdateCheck.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("UpdateCheck install failed", it) }
        runCatching { com.engineerclient.misc.ModConflicts.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("ModConflicts install failed", it) }
        runCatching { com.engineerclient.skyblock.RunsLogger.install() }
            .onFailure { adm.ec.AdmMod.logger.warn("RunsLogger install failed", it) }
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
                    .then(buildImportCommand())
                    .then(buildMenuKeyCommand())
                    .then(buildScaleCommand())
                    .then(buildApiCommand())
                    .then(buildEwpCommand("ewp"))
                    .then(
                        literal("chathide")
                            .executes { com.engineerclient.chat.ChatHider.listRules(); 1 }
                            .then(literal("list").executes { com.engineerclient.chat.ChatHider.listRules(); 1 })
                            .then(literal("reload").executes { com.engineerclient.chat.ChatHider.reload(); 1 })
                            .then(literal("add").then(argument("regex", StringArgumentType.greedyString()).executes { ctx ->
                                com.engineerclient.chat.ChatHider.addRule(StringArgumentType.getString(ctx, "regex"))
                                1
                            }))
                            .then(literal("remove").then(argument("index", IntegerArgumentType.integer(1)).executes { ctx ->
                                com.engineerclient.chat.ChatHider.removeRule(IntegerArgumentType.getInteger(ctx, "index"))
                                1
                            }))
                    )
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
            for (name in com.engineerclient.EngineerClient.COMMANDS) {
                if (name == "adm") continue
                d.register(
                    literal(name)
                        .executes { open = true; 1 }
                        .then(literal("hud").executes { openHud = true; 1 })
                        .then(literal("config").executes { ImportFeature.reportConfigPath(); 1 })
                        .then(buildImportCommand())
                )
            }
            d.register(
                literal("dt")
                    .executes {
                        DungeonQueue.setDowntime("")
                        com.engineerclient.dungeon.DungeonQueue.setDowntime("")
                        1
                    }
                    .then(argument("reason", StringArgumentType.greedyString()).executes { ctx ->
                        val reason = StringArgumentType.getString(ctx, "reason").trim()
                        if (reason.equals("clear", ignoreCase = true) || reason.equals("off", ignoreCase = true)) {
                            DungeonQueue.clearDowntime()
                            com.engineerclient.dungeon.DungeonQueue.clearDowntime()
                        } else {
                            DungeonQueue.setDowntime(reason)
                            com.engineerclient.dungeon.DungeonQueue.setDowntime(reason)
                        }
                        1
                    })
            )
            d.register(buildEwpCommand("ewp"))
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
            d.register(
                literal("termsim")
                    .executes { com.engineerclient.terminals.TermSimulator.open(); 1 }
                    .then(
                        literal("random")
                            .executes {
                                com.engineerclient.terminals.TermSimulator.openRandomFromCommand(com.engineerclient.terminals.Terminals.simPing.toLong())
                                1
                            }
                            .then(argument("ping", IntegerArgumentType.integer(0, 1000)).executes { ctx ->
                                val ping = IntegerArgumentType.getInteger(ctx, "ping")
                                com.engineerclient.terminals.TermSimulator.openRandomFromCommand(ping.toLong())
                                1
                            })
                    )
                    .then(literal("inf").executes {
                        net.minecraft.client.Minecraft.getInstance().schedule {
                            if (net.minecraft.client.Minecraft.getInstance().player != null) {
                                com.engineerclient.practice.InfNumbersSim.open(com.engineerclient.terminals.Terminals.simPing.toLong())
                            }
                        }
                        1
                    })
                    .then(argument("ping", IntegerArgumentType.integer(0, 1000)).executes { ctx ->
                        val ping = IntegerArgumentType.getInteger(ctx, "ping")
                        com.engineerclient.terminals.TermSimulator.open(ping.toLong())
                        1
                    })
            )
            Commands.register(d)
            com.engineerclient.skyblock.pv.PvCommand.register(d)
            d.register(literal("wi1y").executes { adm.kit.Alert.sendCommand("msg wi1y hey"); 1 })
        }
        ClientTickEvents.END_CLIENT_TICK.register { mc ->
            val mk = MenuSettings.menuKeyCode()
            val down = mk > 0 && mc.gui.screen() == null && InputConstants.isKeyDown(mk)
            if (down && !rshiftDown) open = true
            rshiftDown = down
            if (openHud) { openHud = false; mc.gui.setScreen(MenuScreen(HudEditor)) }
            else if (open) { open = false; mc.gui.setScreen(MenuHost.createScreen()) }
            Bus.tick()
            com.engineerclient.EngineerClient.safely("event dispatcher end tick") { adm.ec.events.EventDispatcher.onEndClientTick() }
            com.engineerclient.EngineerClient.safely("fast reload tick") { FastReload.tick() }
            if (++logFlushTicks >= 20) {
                logFlushTicks = 0
                Log.flush()
            }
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

    private fun buildImportCommand(): LiteralArgumentBuilder<FabricClientCommandSource> {
        fun runFor(src: ImportFeature.Source): Int {
            if (!ImportFeature.isAvailable(src)) {
                adm.kit.Alert.chat("No ${src.label} config found in §7${Settings.configDir}§f.")
                return 1
            }
            val n = ImportFeature.importSource(src)
            if (n > 0) {
                adm.kit.Alert.chat("Imported §e$n §fsettings from §b${src.label}§f (source files untouched).")
            } else {
                adm.kit.Alert.chat("No matching settings imported from §b${src.label}§f.")
            }
            return 1
        }
        return literal("import")
            .executes {
                if (ImportFeature.isAvailable(ImportFeature.Source.LEGACY)) {
                    runFor(ImportFeature.Source.LEGACY)
                } else {
                    adm.kit.Alert.chat("No legacy ADM/EC config found. Use §e/adm import <legacy|odin|devonian|blade> §for open §eClient -> Import§f.")
                    1
                }
            }
            .then(literal("legacy").executes { runFor(ImportFeature.Source.LEGACY) })
            .then(literal("odin").executes { runFor(ImportFeature.Source.ODIN) })
            .then(literal("devonian").executes { runFor(ImportFeature.Source.DEVONIAN) })
            .then(literal("blade").executes { runFor(ImportFeature.Source.BLADE) })
    }

    private fun buildMenuKeyCommand(): LiteralArgumentBuilder<FabricClientCommandSource> =
        literal("menukey")
            .executes {
                adm.kit.Alert.chat("Menu key: §e${MenuSettings.menuKeyName()}§f. Use §e/adm menukey <rshift|insert|f8|none|keycode>§f.")
                1
            }
            .then(argument("key", StringArgumentType.word()).executes { ctx ->
                val raw = StringArgumentType.getString(ctx, "key").trim().lowercase()
                val code = when (raw) {
                    "none", "off", "unbind", "clear", "0" -> 0
                    "rshift", "rightshift" -> InputConstants.KEY_RSHIFT
                    "lshift", "leftshift" -> InputConstants.KEY_LSHIFT
                    "rctrl", "rightctrl" -> InputConstants.KEY_RCONTROL
                    "lctrl", "leftctrl" -> InputConstants.KEY_LCONTROL
                    "ralt", "rightalt" -> InputConstants.KEY_RALT
                    "lalt", "leftalt" -> InputConstants.KEY_LALT
                    "insert", "ins" -> InputConstants.KEY_INSERT
                    "home" -> InputConstants.KEY_HOME
                    "end" -> InputConstants.KEY_END
                    "f6" -> InputConstants.KEY_F6
                    "f7" -> InputConstants.KEY_F7
                    "f8" -> InputConstants.KEY_F8
                    "f9" -> InputConstants.KEY_F9
                    "f10" -> InputConstants.KEY_F10
                    "f11" -> InputConstants.KEY_F11
                    else -> raw.toIntOrNull() ?: run {
                        adm.kit.Alert.chat("Unknown key §c$raw§f. Try rshift, insert, f8, none, or a GLFW key code.")
                        return@executes 1
                    }
                }
                MenuSettings.setMenuKey(code)
                adm.kit.Alert.chat("Menu key set to §e${MenuSettings.menuKeyName()}§f.")
                1
            })

    private fun buildScaleCommand(): LiteralArgumentBuilder<FabricClientCommandSource> =
        literal("scale")
            .executes {
                adm.kit.Alert.chat("Columns Menu scale: §e${"%.2f".format(MenuSettings.columnsScaleFactor())}x§f. Use §e/adm scale <0.5-2.0>§f.")
                1
            }
            .then(argument("factor", DoubleArgumentType.doubleArg(0.5, 2.0)).executes { ctx ->
                val factor = DoubleArgumentType.getDouble(ctx, "factor")
                val snapped = (Math.round(factor / 0.05) * 0.05).coerceIn(0.5, 2.0)
                MenuSettings.columnsScale.value = snapped
                adm.kit.Alert.chat("Columns Menu scale set to §e${"%.2f".format(MenuSettings.columnsScaleFactor())}x§f.")
                1
            })

    private fun buildApiCommand(): LiteralArgumentBuilder<FabricClientCommandSource> =
        literal("api")
            .executes {
                val url = adm.ec.utils.network.hypixelapi.HypixelData.effectiveProxyUrl().ifBlank { "(not configured yet)" }
                val src = adm.ec.utils.network.hypixelapi.HypixelData.effectiveProxySource()
                adm.kit.Alert.chat("API Proxy: §b$url §7(source: §e$src§7)")
                adm.kit.Alert.chat("Everyone shares the hosted proxy key with 5m caching. Override with §e/adm api url <url>§f or §e/adm api clear§f.")
                1
            }
            .then(literal("status").executes {
                val url = adm.ec.utils.network.hypixelapi.HypixelData.effectiveProxyUrl().ifBlank { "(not configured yet)" }
                val src = adm.ec.utils.network.hypixelapi.HypixelData.effectiveProxySource()
                adm.kit.Alert.chat("API Proxy: §b$url §7(source: §e$src§7)")
                1
            })
            .then(literal("url").then(argument("url", StringArgumentType.greedyString()).executes { ctx ->
                val url = StringArgumentType.getString(ctx, "url").trim()
                MenuSettings.apiProxyUrlSetting.value = url
                adm.ec.utils.network.hypixelapi.RequestUtils.clearCaches()
                adm.kit.Alert.chat("API Proxy URL set to §b$url§f.")
                1
            }))
            .then(literal("key").then(argument("key", StringArgumentType.greedyString()).executes { ctx ->
                val key = StringArgumentType.getString(ctx, "key").trim()
                MenuSettings.hypixelApiKeySetting.value = key
                adm.ec.utils.network.hypixelapi.RequestUtils.clearCaches()
                adm.kit.Alert.chat("Hypixel API key saved locally (never embedded in mod).")
                1
            }))
            .then(literal("clear").executes {
                MenuSettings.apiProxyUrlSetting.value = ""
                MenuSettings.hypixelApiKeySetting.value = ""
                adm.ec.utils.network.hypixelapi.RequestUtils.clearCaches()
                adm.kit.Alert.chat("Cleared API proxy URL and local key.")
                1
            })

    private fun buildEwpCommand(name: String): LiteralArgumentBuilder<FabricClientCommandSource> =
        literal(name)
            .executes { adm.ec.features.dungeon.DungeonWaypoints.listCurrentEtherwarps(); 1 }
            .then(literal("add").executes { adm.ec.features.dungeon.DungeonWaypoints.quickToggleEtherwarpAtCrosshair(); 1 })
            .then(literal("undo").executes { adm.ec.features.dungeon.DungeonWaypoints.undoLastEtherwarp(); 1 })
            .then(literal("clear").executes { adm.ec.features.dungeon.DungeonWaypoints.clearCurrentEtherwarps(); 1 })
            .then(literal("list").executes { adm.ec.features.dungeon.DungeonWaypoints.listCurrentEtherwarps(); 1 })
            .then(literal("export").executes { adm.ec.features.dungeon.DungeonWaypoints.exportCurrentRoomBase64(); 1 })
            .then(literal("import").then(argument("code", StringArgumentType.greedyString()).executes { ctx ->
                adm.ec.features.dungeon.DungeonWaypoints.importRoomBase64(StringArgumentType.getString(ctx, "code"))
                1
            }))
}
