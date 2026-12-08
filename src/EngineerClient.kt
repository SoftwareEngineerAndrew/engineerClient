package com.engineerclient

import com.adm.config.ModuleConfig
import com.adm.events.LevelEvent
import com.adm.events.core.*
import com.adm.features.ModuleManager
import com.engineerclient.adr.ADR
import com.engineerclient.debug.EcLog
import com.engineerclient.misc.*
import com.engineerclient.pov.PosePov
import com.engineerclient.splits.*
import com.engineerclient.waypoints.BrWaypoints2
import com.mojang.brigadier.arguments.LongArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.*
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import org.slf4j.Logger
import org.slf4j.LoggerFactory

object EngineerClient : ClientModInitializer {
    val logger: Logger = LoggerFactory.getLogger("engineerclient")
    val mc: Minecraft get() = Minecraft.getInstance()
    private var tickCounter = 0
    @Volatile private var packsWarmed = false
    @Volatile private var dungeonAssetsWarmed = false
    private object PackWarm
    private var windowKept = false
    private var exclusiveChecked = false

    private fun warmDungeonAssets() {
        if (dungeonAssetsWarmed) return
        dungeonAssetsWarmed = true
        Thread({
            safely("warm dungeon assets") {
                com.adm.features.impl.dungeon.map.tile.RoomData.preload()
                com.adm.features.impl.dungeon.map.DungeonScan.preloadRoomCores()
                com.adm.features.impl.dungeon.map.precomputeMapArrowPixels()
                mc.execute { safely("warm dungeon map textures") { com.adm.features.impl.dungeon.map.warmDungeonMapTextures() } }
            }
        }, "ec warm dungeon assets").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    private fun warmPacks() {
        if (packsWarmed || !com.adm.utils.skyblock.dungeon.DungeonUtils.inDungeons) return
        packsWarmed = true
        Thread({ safely("warm packs") { com.engineerclient.dungeonpack.pack.doors.DoorPack.bundled; com.engineerclient.dungeonpack.pack.secrets.SecretPack.bundled } }, "ec warm packs")
            .apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    private fun checkWayland() {
        val isWayland = System.getenv("XDG_SESSION_TYPE") == "wayland"
        if (!exclusiveChecked) {
            exclusiveChecked = true
            if (isWayland && mc.options.exclusiveFullscreen().get()) {
                mc.options.exclusiveFullscreen().set(false); mc.options.save()
                logger.info("[ec] exclusive fullscreen off (it breaks on Wayland once the game loses focus)")
            }
        }
        if (!windowKept) {
            if (!isWayland) { windowKept = true; return }
            val h = mc.window.handle(); if (h == 0L) return
            org.lwjgl.sdl.SDLHints.SDL_SetHint(org.lwjgl.sdl.SDLHints.SDL_HINT_VIDEO_MINIMIZE_ON_FOCUS_LOSS, "0")
            if ((org.lwjgl.sdl.SDLVideo.SDL_GetWindowFlags(h) and org.lwjgl.sdl.SDLVideo.SDL_WINDOW_MINIMIZED) != 0L) org.lwjgl.sdl.SDLVideo.SDL_RestoreWindow(h)
            windowKept = true
        }
    }

    val MODULES: List<com.adm.features.Module> by lazy {
        listOf(
            PosePov, com.engineerclient.terminals.Terminals, com.engineerclient.terminals.TerminalSection, com.engineerclient.devices.Devices,
            com.engineerclient.p3sim.P3Sim, ADR, BrWaypoints2, AgroSphere, DungeonSplits, com.engineerclient.practice.Recore,
            com.engineerclient.practice.EeHighlight, RandomStuff, CommandAliases, com.engineerclient.dungeon.Refill, BlockInstaclear,
            com.engineerclient.performance.AeternaModule, com.engineerclient.culling.ChunkCulling, com.engineerclient.culling.EntityCulling,
            com.engineerclient.culling.ParticleCulling, ColorPalette, com.engineerclient.dungeon.ClearInfo,
            com.engineerclient.dungeon.CritHighlights, com.engineerclient.dungeon.SalvageOverlay, com.engineerclient.dungeon.LagWarning,
            com.engineerclient.dungeon.ClassWarning, com.engineerclient.dungeon.MaskWarning, com.engineerclient.dungeon.MiniWarning,
            com.engineerclient.secretping.SecretPing, LegitZpew, com.engineerclient.cleargallery.ClearGallery,
            com.engineerclient.dungeon.ExplosiveShot, com.engineerclient.dungeon.TickTimers, com.engineerclient.dungeon.BossDead,
            com.engineerclient.dungeon.PositionalMessages, com.engineerclient.dungeon.Relics, com.engineerclient.skyblock.ItemTweaks,
            com.engineerclient.skyblock.EnchantColors, com.engineerclient.skyblock.ItemProtection,
            com.engineerclient.render.BossBar, com.engineerclient.skyblock.Arrows, com.engineerclient.skyblock.SearchBar,
            com.engineerclient.skyblock.PingMenus, com.engineerclient.visual.Sounds, com.engineerclient.visual.Performance,
            com.engineerclient.render.Visibility, com.engineerclient.render.ScrollableTooltip, com.engineerclient.render.BlockOverlay,
            com.engineerclient.dungeon.Dungeonbreaker, com.engineerclient.dungeon.DungeonQueue, com.engineerclient.render.ItemAnimations,
        )
    }

    override fun onInitializeClient() {
        safely("moving Engineer Client's settings to ADM") { ConfigMigration.rename(mc.gameDirectory.toPath()) }
        safely("module settings migration") { ConfigMigration.run(com.adm.AdmMod.configFile.toPath()) }
        val firstRun = EcConfig.load()
        ClientPlayConnectionEvents.JOIN.register { _, _, _ -> EcConfig.migrateRoleBindings(); ModTakeover.announce(); warmDungeonAssets() }
        ModuleManager.registerModules(ModuleConfig("engineerclient.json"), *MODULES.toTypedArray())
        safely("subscribe enabled") { subscribeEnabled(MODULES) }

        val installs: Array<Pair<String, () -> Unit>> = arrayOf(
            "ss solver" to { com.engineerclient.practice.SimonSaysTracker.install() }, "masks used" to { MasksUsed.install() },
            "chat melody" to { MelodyChat.install() }, "highlight look" to { HighlightLook.install() },
            "door outline" to { DoorOutline.install() }, "instant chime" to { InstantChime.install() },
            "early clicks" to { com.engineerclient.early.Sent.install(); com.engineerclient.early.EarlyClick.install() },
            "early pickup" to { com.engineerclient.secretping.EarlyPickup.install() },
            "secret counter" to { com.engineerclient.dungeon.SecretCounter.install() }, "ss alerts" to { SimonSaysAlerts.install() },
            "custom keybinds" to { CustomKeybinds.install() }, "party chat" to { com.engineerclient.party.PartyChat.install() },
            "core link" to { com.engineerclient.party.OdinLink.install() }, "splits look" to { SplitsLook.install() },
            "sub splits tracking" to { DungeonSplits.install() }, "f7 boss" to { com.engineerclient.dungeon.F7Boss.init() },
            "term info" to { com.engineerclient.practice.TermInfo.init() }, "hud phases" to { com.engineerclient.hud.HudPhases.install() },
            "stack alert" to { com.engineerclient.terminals.roles.StackAlert.install() },
            "lcm style" to { com.engineerclient.lcm.LcmStyle.install() }, "locked chests" to { com.engineerclient.lcm.LockedChests.install() },
            "map prediction" to { com.engineerclient.mappred.MapPrediction.install() }, "mimic finder" to { com.engineerclient.mimic.MimicFinder.install() },
            "map icons" to { com.engineerclient.mapicons.MapIcons.install() }, "map sizes" to { com.engineerclient.mapicons.MapSizes.install() },
            "map layout" to { com.engineerclient.mapicons.MapLayout.install() }, "team tp maze" to { com.engineerclient.tpmaze.TeamTpMaze.install() },
            "water board" to { com.engineerclient.waterboard.WaterBoardSolver.install() },
            "tic tac toe" to { com.engineerclient.dungeon.TicTacToeSolver.install() }, "freeze report" to { FreezeReport.install() },
            "health mana" to { HealthMana.install() }, "lcm melee warning" to { LcmMeleeWarning.install() },
            "terminals" to { com.engineerclient.terminals.Terminals.install() },
            "terminal section" to { com.engineerclient.terminals.TerminalSection.install() },
            "devices" to { com.engineerclient.devices.Devices.install() }, "clear info" to { com.engineerclient.dungeon.ClearInfo.install() },
            "item worth" to { com.engineerclient.skyblock.ItemWorth.install() },
            "50 ping menus" to { com.engineerclient.skyblock.PingMenus.install() },
            "pov in leap menu" to { com.engineerclient.pov.PovInLeapMenu.install() },
            "creeper beams ding" to { com.engineerclient.dungeon.CreeperBeamsDing.install() },
            "puzzle overlay" to { PuzzleOverlay.install() }, "secret waypoints" to { com.engineerclient.dungeon.SecretWaypoints.install() },
            "item highlight" to { ItemHighlight.install() }, "close chest on key" to { com.engineerclient.skyblock.CloseChestOnKey.install() },
            "posmsg command" to { com.engineerclient.dungeon.PosMsgCommand.install() },
            "map configs" to { ModuleManager.loadConfigurations() },
            "aeterna init" to {
                io.github.aeterna.Aeterna.initFromEngineerClient()
                com.engineerclient.performance.AeternaModule.syncToEngine()
                com.engineerclient.culling.EntityCulling.syncToEngine()
            },
        )
        for ((what, fn) in installs) safely(what, fn)
        runCatching { UpdateCheck.install() }
        safely("leap order") { LeapOrder.install() }
        safely("runs logger") { com.engineerclient.skyblock.RunsLogger.install() }
        safely("p3sim") { com.engineerclient.p3sim.P3Sim.init() }

        if (firstRun) {
            listOf(
                AgroSphere, com.engineerclient.practice.Recore, com.engineerclient.p3sim.P3Sim, RandomStuff,
                com.engineerclient.dungeon.TickTimers, ADR, com.engineerclient.performance.AeternaModule,
                com.engineerclient.culling.ChunkCulling, com.engineerclient.culling.EntityCulling, com.engineerclient.culling.ParticleCulling,
            ).forEach { if (!it.enabled) it.toggle() }
            ModuleManager.saveConfigurations()
            com.engineerclient.performance.AeternaModule.syncToEngine()
            com.engineerclient.culling.EntityCulling.syncToEngine()
        }
        safely("mod import") { ModImport.run(mc.gameDirectory) }
        safely("chat hider preload") { com.engineerclient.chat.ChatHider.preload() }
        ClientLifecycleEvents.CLIENT_STOPPING.register { safely("save on exit") { ModuleManager.saveConfigurationsNow() } }

        on<LevelEvent.Load> { safely("levelLoad") { ClassDetect.reset() } }
        PackWarm.on<com.adm.events.LocationChangeEvent> { warmPacks() }
        SubscribeWhile.add(PackWarm, ::warmPacks, {
            packsWarmed = false
            com.engineerclient.dungeonpack.pack.doors.DoorPack.release()
            com.engineerclient.dungeonpack.pack.secrets.SecretPack.release()
        }) { PosePov.enabled || com.engineerclient.secretping.SecretPing.enabled || com.engineerclient.dungeon.SecretWaypoints.packWanted || com.engineerclient.mimic.MimicFinder.packWanted }
        EventBus.subscribe(this)

        var loggedSession = false
        ClientTickEvents.END_CLIENT_TICK.register { client ->
            if (++tickCounter % 20 == 0) safely("classPoll") { ClassDetect.poll() }
            if (!windowKept || !exclusiveChecked) safely("window") { checkWayland() }
            if (!loggedSession) client.player?.let { EcLog.log("SESSION", "I am ${it.name.string}"); loggedSession = true }
        }

        DeadPlayers.register(); ClassDetect.register(); Witherborn.register(); com.adm.features.impl.skyblock.ActivePet.register()
        Zpew.register(); I4Complete.register()
        EcLog.open(mc.gameDirectory.toPath(), listOf(
            "engineerclient ${FabricLoader.getInstance().getModContainer("engineerclient").map { it.metadata.version.friendlyString }.orElse("?")}",
        ))
        registerCommand()
        logger.info("[ec] initialized — class stash=${EcConfig.data.lastKnownClass}")
    }

    fun subscribeEnabled(modules: Iterable<com.adm.features.Module>) {
        val fixed = modules.filter { it.enabled && !it.alwaysActive && it !in EventBus.activeSubscribers }
        for (m in fixed) EventBus.subscribe(m)
        if (fixed.isNotEmpty()) logger.info("[ec] on but left off ADM's event bus, subscribed: ${fixed.joinToString { it.name }}")
    }

    inline fun safely(what: String, block: () -> Unit) {
        try { block() } catch (t: Throwable) { logger.error("[ec] $what failed", t) }
    }

    fun chat(msg: String) = chat(Component.literal(msg))
    fun chat(msg: Component) { mc.schedule { mc.gui.hud.chat.addClientSystemMessage(msg) } }
    const val BETA = true
    const val PREFIX = "§8[§6EC§8] "
    fun msg(text: String) = chat(PREFIX + text)
    fun msg(text: Component) = chat(Component.literal(PREFIX).append(text))

    val COMMANDS = listOf("adm", "ADM", "advanceddungeonsmod", "eclient", "ea", "eec", "em")
    val HELP = mutableListOf(
        "${PREFIX}§7commands:", "§f /adm keybinds§7 — Command Keybinds",
        "§f /adm worth§7 — what the held item is worth, part by part",
        "§f /adm log§7 [mark <note>] — the session log; §f/adm memreport",
    )
    private val OD = Regex("""^(?i)(od|odin)(\s+|$)""")
    private val FLOOR = Regex("""^(?i)(e|[fm][1-7])$""")
    fun admCommand(command: String): String {
        val m = OD.find(command) ?: return command
        val rest = command.substring(m.range.last + 1).trim()
        return if (FLOOR.matches(rest)) rest.lowercase() else "adm $rest".trim()
    }

    val markLines = mutableListOf<() -> List<String>>()
    private fun mark(note: String) {
        EcLog.log("MARK", note.ifBlank { "(no note)" })
        markLines.forEach { lines -> lines().forEach { EcLog.log("MARK", "  " + it.replace(Regex("§."), "")) } }
    }

    private fun registerCommand() {
        ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ ->
            for (name in listOf("adr", "ADR")) dispatcher.register(literal(name).executes { ADR.myRunsLink(); 1 }
                .then(literal("online").executes { com.engineerclient.adr.OnlineLink.openPage(); 1 }))
            val nums = listOf("one", "two", "three", "four", "five", "six", "seven")
            val floors = mapOf("e" to "catacombs_entrance") + (1..7).flatMap { n ->
                listOf("f$n" to "catacombs_floor_${nums[n - 1]}", "m$n" to "master_catacombs_floor_${nums[n - 1]}")
            }
            for ((name, inst) in floors) dispatcher.register(literal(name).executes { mc.schedule { com.adm.utils.sendCommand("joininstance $inst") }; 1 })
            dispatcher.register(literal("edt").executes { mc.schedule { com.adm.utils.sendCommand("pc #EndDungeonsToxicity") }; 1 })
            fun sim(open: (Long) -> Unit) = argument("ping", LongArgumentType.longArg(0, 2000))
                .executes { ctx -> val p = LongArgumentType.getLong(ctx, "ping"); mc.schedule { open(p) }; 1 }
            var termsim = literal("termsim").executes { mc.schedule { com.engineerclient.terminals.sim.StartGUI.open(com.engineerclient.terminals.Terminals.simPing.toLong()) }; 1 }
                .then(sim { com.engineerclient.terminals.sim.StartGUI.open(it) })
                .then(literal("inf").executes { mc.schedule { com.engineerclient.practice.InfNumbersSim.open(0L) }; 1 })
            for (t in com.engineerclient.terminals.TerminalTypes.entries) termsim = termsim.then(literal(t.name.lowercase())
                .executes { mc.schedule { t.simulator().open(com.engineerclient.terminals.Terminals.simPing.toLong()) }; 1 }
                .then(sim { t.simulator().open(it) }))
            dispatcher.register(termsim)
            val core = com.mojang.brigadier.CommandDispatcher<net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource>()
                .also { com.adm.commands.mainCommand.register(it) }.root.getChild("adm").children
            for (name in COMMANDS) dispatcher.register(
                literal(name).apply { core.forEach { then(it) } }
                    .executes { mc.schedule { mc.setScreenAndShow(com.engineerclient.gui.AdmClickGui) }; 1 }
                    .then(literal("keybinds").executes { mc.schedule { com.engineerclient.gui.AdmClickGui.open(com.adm.features.impl.skyblock.CommandKeybinds) }; 1 })
                    .then(literal("worth").executes { ctx ->
                        val stack = mc.player?.mainHandItem
                        val w = stack?.let(com.engineerclient.skyblock.ItemWorth::worth)
                        if (w == null) ctx.source.sendFeedback(Component.literal("${PREFIX}§7No price for the held item."))
                        else {
                            ctx.source.sendFeedback(Component.literal("${PREFIX}§7").append(stack.hoverName).append("§7: §6${com.engineerclient.skyblock.ItemWorth.coins(w.first)}"))
                            w.second.sortedByDescending { it.second }.forEach { (n, v) -> ctx.source.sendFeedback(Component.literal("§7 $n: §6${com.engineerclient.skyblock.ItemWorth.coins(v)}")) }
                        }; 1
                    })
                    .then(literal("help").executes { ctx -> HELP.forEach { ctx.source.sendFeedback(Component.literal(it)) }; 1 })
                    .then(literal("log")
                        .executes { ctx ->
                            ctx.source.sendFeedback(Component.literal("${PREFIX}§7log: §f${EcLog.path ?: "not open"}"))
                            ctx.source.sendFeedback(Component.literal("§7 send that file to debug a run; §f/adm log mark <note>§7 stamps a note into it")); 1
                        }
                        .then(literal("mark")
                            .executes { ctx -> mark(""); ctx.source.sendFeedback(Component.literal("${PREFIX}§7marked.")); 1 }
                            .then(argument("note", StringArgumentType.greedyString()).executes { ctx ->
                                val note = StringArgumentType.getString(ctx, "note"); mark(note)
                                ctx.source.sendFeedback(Component.literal("${PREFIX}§7marked: §f$note")); 1
                            })))
                    .then(literal("memreport").executes { com.engineerclient.debug.MemReport.write { msg(it) }; 1 })
            )
        }
    }
}

var <E : Enum<E>> com.adm.clickgui.settings.impl.SelectorSetting<E>.index: Int
    get() = options.indexOf(value)
    set(i) { value = options[Math.floorMod(i, options.size)] }
