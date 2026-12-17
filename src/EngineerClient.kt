package com.engineerclient

import com.engineerclient.adr.ADR
import com.engineerclient.misc.AgroSphere
import com.engineerclient.misc.RandomStuff
import com.engineerclient.debug.EcLog
import com.engineerclient.pov.PosePov

import com.engineerclient.splits.DungeonSplits
import com.engineerclient.splits.SplitsLook
import com.engineerclient.waypoints.BrWaypoints2
import com.mojang.brigadier.arguments.StringArgumentType
import com.adm.config.ModuleConfig
import com.adm.events.LevelEvent
import com.adm.events.core.EventBus
import com.adm.events.core.on
import com.adm.features.ModuleManager
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.loader.api.FabricLoader
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import org.slf4j.Logger
import org.slf4j.LoggerFactory

object EngineerClient : ClientModInitializer {

    val logger: Logger = LoggerFactory.getLogger("engineerclient")
    val mc: Minecraft get() = Minecraft.getInstance()
    // the Devgineer jar: debug checks (shadows, drift checks) default on there only
    val devgineer: Boolean by lazy { runCatching { Class.forName("com.devgineerclient.DevgineerClient", false, EngineerClient::class.java.classLoader) }.isSuccess }

    private var tickCounter = 0
    @Volatile private var packsWarmed = false
    @Volatile private var dungeonAssetsWarmed = false
    private object PackWarm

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

    // once suffices: attr sticks
    private var windowKept = false

    private var exclusiveChecked = false

    // Wayland exclusive FS goes via Xwayland; KDE never reshows window after focus loss. Borderless looks same, doesn't break. 26.3+: option applies live
    private fun noExclusiveFullscreen() {
        exclusiveChecked = true
        if (System.getenv("XDG_SESSION_TYPE") != "wayland") return
        val o = mc.options
        if (!o.exclusiveFullscreen().get()) return
        o.exclusiveFullscreen().set(false)
        o.save()
        logger.info("[ec] exclusive fullscreen off (it breaks on Wayland once the game loses focus)")
    }

    // KDE Wayland: FS window auto-minimized on focus loss returns blank (game never sees restore, skips frames).
    // Wayland only: elsewhere (Windows) non-minimizing FS stays in front on Alt-Tab.
    private fun keepWindowUp() {
        if (System.getenv("XDG_SESSION_TYPE") != "wayland") { windowKept = true; return }
        val h = mc.window.handle()
        if (h == 0L) return
        // 26.3 = SDL3: auto-minimize is a hint, read each focus loss
        org.lwjgl.sdl.SDLHints.SDL_SetHint(org.lwjgl.sdl.SDLHints.SDL_HINT_VIDEO_MINIMIZE_ON_FOCUS_LOSS, "0")
        if ((org.lwjgl.sdl.SDLVideo.SDL_GetWindowFlags(h) and org.lwjgl.sdl.SDLVideo.SDL_WINDOW_MINIMIZED) != 0L) org.lwjgl.sdl.SDLVideo.SDL_RestoreWindow(h)
        windowKept = true
    }

    val MODULES: List<com.adm.features.Module> by lazy {
        listOf(
            PosePov, com.engineerclient.terminals.Terminals, com.engineerclient.terminals.TerminalSection, com.engineerclient.devices.Devices, com.engineerclient.p3sim.P3Sim, ADR, BrWaypoints2, AgroSphere, DungeonSplits, com.engineerclient.practice.Recore, com.engineerclient.practice.EeHighlight,
            RandomStuff, com.engineerclient.misc.CommandAliases, com.engineerclient.dungeon.Refill,
            com.engineerclient.misc.BlockInstaclear,
            com.engineerclient.performance.AeternaModule,
            com.engineerclient.performance.TickEngine,
            com.engineerclient.performance.HookEngine,
            com.engineerclient.performance.ChunkBuildEngine,
            com.engineerclient.render.overlay.WorldOverlays,
            com.engineerclient.render.terrain.TerrainDraw,
            com.engineerclient.performance.ItemNameTagEngine,
            com.engineerclient.performance.EntityEngine,
            com.engineerclient.culling.ChunkCulling,
            com.engineerclient.culling.EntityCulling,
            com.engineerclient.culling.ParticleCulling,
            com.engineerclient.misc.ColorPalette,
            com.engineerclient.dungeon.ClearInfo, com.engineerclient.dungeon.CritHighlights, com.engineerclient.dungeon.SalvageOverlay, com.engineerclient.dungeon.LagWarning, com.engineerclient.dungeon.ClassWarning, com.engineerclient.dungeon.MaskWarning, com.engineerclient.dungeon.MiniWarning, com.engineerclient.secretping.SecretPing, com.engineerclient.misc.LegitZpew, com.engineerclient.cleargallery.ClearGallery, com.engineerclient.dungeon.ExplosiveShot,
            com.engineerclient.dungeon.TickTimers, com.engineerclient.dungeon.BossDead, com.engineerclient.dungeon.PositionalMessages, com.engineerclient.dungeon.Relics,
            com.engineerclient.skyblock.ItemTweaks,
            com.engineerclient.skyblock.EnchantColors,
            com.engineerclient.skyblock.ItemProtection,
            com.engineerclient.render.BossBar,
            com.engineerclient.skyblock.Arrows,
            com.engineerclient.skyblock.SearchBar,
            com.engineerclient.skyblock.PingMenus,
            com.engineerclient.visual.Sounds,
            com.engineerclient.visual.Performance,
            com.engineerclient.render.Visibility,
            com.engineerclient.render.ScrollableTooltip,
            com.engineerclient.render.PackDisabler,
            com.engineerclient.render.CustomTextures,
            com.engineerclient.render.BlockOverlay,
            com.engineerclient.dungeon.Dungeonbreaker,
            com.engineerclient.dungeon.DungeonQueue,
            com.engineerclient.render.ItemAnimations,
        )
    }

    override fun onInitializeClient() {
        try { ConfigMigration.rename(mc.gameDirectory.toPath()) } catch (t: Throwable) { logger.warn("[ec] moving Engineer Client's settings to ADM failed", t) }
        try { ConfigMigration.run(com.adm.AdmMod.configFile.toPath()) } catch (t: Throwable) { logger.warn("[ec] module settings migration failed", t) }
        val firstRun = EcConfig.load()
        net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.JOIN.register { _, _, _ -> EcConfig.migrateRoleBindings(); ModTakeover.announce(); warmDungeonAssets() }
        net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.DISCONNECT.register { _, _ -> com.engineerclient.render.HypixelPack.left() }

        // ADM addon path: own ClickGUI panel "Engineer Client", config config/core/addons/engineerclient.json
        ModuleManager.registerModules(ModuleConfig("engineerclient.json"), *MODULES.toTypedArray())
        safely("subscribe enabled") { subscribeEnabled(MODULES) }
        safely("lossless logger") { com.engineerclient.adr.LosslessBridge.init() }

        // settings added to ADM modules (e.g. SplitsLook on ADM Splits) must exist before any config save, else saved values dropped
        safely("ss solver") { com.engineerclient.practice.SimonSaysTracker.install() }
        safely("masks used") { com.engineerclient.misc.MasksUsed.install() }
        safely("chat melody") { com.engineerclient.misc.MelodyChat.install() }
        safely("highlight look") { com.engineerclient.misc.HighlightLook.install() }
        safely("door outline") { com.engineerclient.misc.DoorOutline.install() }
        safely("instant chime") { com.engineerclient.misc.InstantChime.install() }
        safely("early clicks") { com.engineerclient.early.Sent.install(); com.engineerclient.early.EarlyClick.install() }
        safely("early pickup") { com.engineerclient.secretping.EarlyPickup.install() }
        safely("secret counter") { com.engineerclient.dungeon.SecretCounter.install() }
        safely("ss alerts") { com.engineerclient.misc.SimonSaysAlerts.install() }
        safely("custom keybinds") { com.engineerclient.misc.CustomKeybinds.install() }
        safely("party chat") { com.engineerclient.party.PartyChat.install() }
        safely("core link") { com.engineerclient.party.OdinLink.install() }
        safely("splits look") { SplitsLook.install() }
        safely("sub splits tracking") { com.engineerclient.splits.DungeonSplits.install() }
        // SlotPlan providers that replaced per-slot draw hooks; registration order = old draw order (PF fill, rarity, junk, then over-item)
        safely("slot plan providers") {
            com.engineerclient.gui.SlotPlan.register(com.adm.features.impl.dungeon.BetterPartyFinder.slotPlanProvider)
            com.engineerclient.gui.SlotPlan.register(com.engineerclient.render.Visibility.slotPlanProvider)
            com.engineerclient.gui.SlotPlan.register(com.engineerclient.skyblock.PingMenus.slotPlanProvider)
        }
        safely("f7 boss") { com.engineerclient.dungeon.F7Boss.init() }
        safely("term info") { com.engineerclient.practice.TermInfo.init() }
        safely("hud phases") { com.engineerclient.hud.HudPhases.install() }
        safely("stack alert") { com.engineerclient.terminals.roles.StackAlert.install() }
        // these add settings to ADM modules (Room Prediction/LCM Style keep Ascent Client names -> saved values carry); ADM configs re-read after (read never writes)
        safely("lcm style") { com.engineerclient.lcm.LcmStyle.install() }
        safely("locked chests") { com.engineerclient.lcm.LockedChests.install() }
        safely("map prediction") { com.engineerclient.mappred.MapPrediction.install() }
        safely("mimic finder") { com.engineerclient.mimic.MimicFinder.install() }
        safely("map icons") { com.engineerclient.mapicons.MapIcons.install() }
        safely("map sizes") { com.engineerclient.mapicons.MapSizes.install() }
        safely("map layout") { com.engineerclient.mapicons.MapLayout.install() }
        safely("team tp maze") { com.engineerclient.tpmaze.TeamTpMaze.install() }
        safely("water board") { com.engineerclient.waterboard.WaterBoardSolver.install() }
        safely("tic tac toe") { com.engineerclient.dungeon.TicTacToeSolver.install() }
        safely("ghost mobs") { com.engineerclient.dungeon.GhostMobs.install() }
        // before the first resource reload: overlay pipelines must be registered to be precompiled
        safely("world overlays") { com.engineerclient.render.overlay.WorldOverlays.install() }
        safely("item name tag engine") { com.engineerclient.performance.ItemNameTagEngine.install() }
        safely("entity engine") { com.engineerclient.performance.EntityEngine.install() }
        safely("freeze report") { com.engineerclient.misc.FreezeReport.install() }
        safely("health mana") { com.engineerclient.misc.HealthMana.install() }
        safely("lcm melee warning") { com.engineerclient.misc.LcmMeleeWarning.install() }
        safely("terminals") { com.engineerclient.terminals.Terminals.install() }
        safely("terminal section") { com.engineerclient.terminals.TerminalSection.install() }
        safely("devices") { com.engineerclient.devices.Devices.install() }
        safely("clear info") { com.engineerclient.dungeon.ClearInfo.install() }
        safely("item worth") { com.engineerclient.skyblock.ItemWorth.install() }
        safely("50 ping menus") { com.engineerclient.skyblock.PingMenus.install() }
        safely("pov in leap menu") { com.engineerclient.pov.PovInLeapMenu.install() }
        safely("creeper beams ding") { com.engineerclient.dungeon.CreeperBeamsDing.install() }
        safely("puzzle overlay") { com.engineerclient.misc.PuzzleOverlay.install() }
        safely("secret waypoints") { com.engineerclient.dungeon.SecretWaypoints.install() }
        safely("item highlight") { com.engineerclient.misc.ItemHighlight.install() }
        safely("close chest on key") { com.engineerclient.skyblock.CloseChestOnKey.install() }
        safely("posmsg command") { com.engineerclient.dungeon.PosMsgCommand.install() }
        // packet latency legs for /aeterna prof (NetLatency): the client tick's phase against the newest server tick
        safely("net latency") {
            net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.START_CLIENT_TICK.register { com.adm.utils.ServerUtils.sampleTickPhase() }
        }
        safely("map configs") { ModuleManager.loadConfigurations() }
        safely("aeterna init") {
            io.github.aeterna.Aeterna.initFromEngineerClient()
            // copies now, then on every SubscribeWhile.changed() (settings, module and HUD toggles)
            com.engineerclient.performance.AeternaModule.installEngineSync()
            com.engineerclient.culling.EntityCulling.installEngineSync()
            com.engineerclient.culling.ChunkCulling.installEngineSync()
        }
        runCatching { com.engineerclient.misc.UpdateCheck.install() }
        safely("mod conflicts") { com.engineerclient.misc.ModConflicts.install() }
        safely("leap order") { com.engineerclient.misc.LeapOrder.install() }
        safely("runs logger") { com.engineerclient.skyblock.RunsLogger.install() }
        safely("p3sim") { com.engineerclient.p3sim.P3Sim.init() }

        // modules default off, only config load toggles -> fresh install enables these once
        if (firstRun) {
            for (m in listOf(
                AgroSphere,
                com.engineerclient.practice.Recore,
                com.engineerclient.p3sim.P3Sim,
                RandomStuff,
                com.engineerclient.dungeon.TickTimers,
                ADR,
                com.engineerclient.performance.AeternaModule,
                com.engineerclient.culling.ChunkCulling,
                com.engineerclient.culling.EntityCulling,
                com.engineerclient.culling.ParticleCulling,
            )) if (!m.enabled) m.toggle() // each toggle signals SubscribeWhile.changed(): the engine syncs follow
            ModuleManager.saveConfigurations()
        }
        safely("mod import") { com.engineerclient.misc.ModImport.run(mc.gameDirectory) }

        // keybinds/commands change settings w/o a screen that saves on close
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STOPPING.register { safely("save on exit") { ModuleManager.saveConfigurations(); com.engineerclient.misc.DiskWrites.flush() } }

        on<LevelEvent.Load> { safely("levelLoad") { ClassDetect.reset() } }
        PackWarm.on<com.adm.events.LocationChangeEvent> { warmPacks() }
        com.adm.events.core.SubscribeWhile.add(PackWarm, ::warmPacks, {
            packsWarmed = false
            com.engineerclient.dungeonpack.pack.doors.DoorPack.release()
            com.engineerclient.dungeonpack.pack.secrets.SecretPack.release()
        }) { PosePov.enabled || com.engineerclient.secretping.SecretPing.enabled || com.engineerclient.dungeon.SecretWaypoints.packWanted || com.engineerclient.mimic.MimicFinder.packWanted }
        EventBus.subscribe(this)

        // own-class tab poll 1/s; ADM keeps teammate list fresh from packets
        ClientTickEvents.END_CLIENT_TICK.register {
            if (++tickCounter % 20 == 0) safely("classPoll") { ClassDetect.poll() }
            if (!windowKept) safely("window") { keepWindowUp() }
            if (!exclusiveChecked) safely("exclusive fullscreen") { noExclusiveFullscreen() }
        }

        DeadPlayers.register()
        ClassDetect.register()
        com.engineerclient.misc.Witherborn.register()
        com.engineerclient.performance.ColdStart.register()
        com.adm.features.impl.skyblock.ActivePet.register()
        com.engineerclient.misc.Zpew.register()
        com.engineerclient.misc.I4Complete.register()
        EcLog.open(mc.gameDirectory.toPath(), listOf(
            "engineerclient ${FabricLoader.getInstance().getModContainer("engineerclient").map { it.metadata.version.friendlyString }.orElse("?")}",
        ))
        // player unknown until login
        ClientTickEvents.END_CLIENT_TICK.register(object : ClientTickEvents.EndTick {
            var done = false
            override fun onEndTick(client: Minecraft) {
                if (done) return
                client.player?.let { EcLog.log("SESSION", "I am ${it.name.string}"); done = true }
            }
        })

        registerCommand()

        logger.info("[ec] initialized — class stash=${EcConfig.data.lastKnownClass}")
    }

    // ADM subscribes a module only on toggle (onEnable) or alwaysActive: toggled=true + saved "enabled" -> never subscribed,
    // handlers dead until off/on (ADM 0.4.0, 2026-11-07). Call right after registerModules; double subscribe harmless.
    fun subscribeEnabled(modules: Iterable<com.adm.features.Module>) {
        val fixed = modules.filter { it.enabled && !it.alwaysActive && it !in EventBus.activeSubscribers }
        for (m in fixed) EventBus.subscribe(m)
        if (fixed.isNotEmpty()) logger.info("[ec] on but left off ADM's event bus, subscribed: ${fixed.joinToString { it.name }}")
    }

    inline fun safely(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            logger.error("[ec] $what failed", t)
        }
    }

    fun chat(msg: String) {
        mc.schedule { mc.gui.hud.chat.addClientSystemMessage(Component.literal(msg)) }
    }

    fun chat(msg: Component) {
        mc.schedule { mc.gui.hud.chat.addClientSystemMessage(msg) }
    }

    // promote.sh flips to false for public ADM build -> hides unfinished ADS buttons (full run, GUI)
    const val BETA = true

    const val PREFIX = "§8[§6EC§8] "

    fun msg(text: String) = chat(PREFIX + text)

    fun msg(text: Component) = chat(Component.literal(PREFIX).append(text))

    // other files add subcommands under these
    val COMMANDS = listOf("adm", "ADM", "advanceddungeonsmod", "eclient", "ea", "eec", "em")

    // other files append lines
    val HELP = mutableListOf(
        "${PREFIX}§7commands:",
        "§f /adm keybinds§7 — Command Keybinds",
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

    // extra lines stamped under /adm log mark; other files add
    val markLines = mutableListOf<() -> List<String>>()

    private fun mark(note: String) {
        EcLog.log("MARK", note.ifBlank { "(no note)" })
        markLines.forEach { lines -> lines().forEach { EcLog.log("MARK", "  " + it.replace(Regex("§."), "")) } }
    }

    private fun registerCommand() {
        ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ ->
            for (name in listOf("adr", "ADR")) dispatcher.register(literal(name).executes { ADR.myRunsLink(); 1 }
                .then(literal("online").executes { com.engineerclient.adr.OnlineLink.openPage(); 1 }))
            val numbers = listOf("one", "two", "three", "four", "five", "six", "seven")
            val floors = mapOf("e" to "catacombs_entrance") + (1..7).flatMap { n ->
                listOf("f$n" to "catacombs_floor_${numbers[n - 1]}", "m$n" to "master_catacombs_floor_${numbers[n - 1]}")
            }
            for ((name, instance) in floors) dispatcher.register(literal(name).executes { mc.schedule { com.adm.utils.sendCommand("joininstance $instance") }; 1 })
            dispatcher.register(literal("edt").executes { mc.schedule { com.adm.utils.sendCommand("pc #EndDungeonsToxicity") }; 1 })
            fun sim(open: (Long) -> Unit) = argument("ping", com.mojang.brigadier.arguments.LongArgumentType.longArg(0, 2000))
                .executes { ctx -> val p = com.mojang.brigadier.arguments.LongArgumentType.getLong(ctx, "ping"); mc.schedule { open(p) }; 1 }
            var termsim = literal("termsim").executes { mc.schedule { com.engineerclient.terminals.sim.StartGUI.open(com.engineerclient.terminals.Terminals.simPing.toLong()) }; 1 }
                .then(sim { com.engineerclient.terminals.sim.StartGUI.open(it) })
            for (alias in listOf("inf", "infinite")) termsim = termsim.then(literal(alias)
                .executes { mc.schedule { com.engineerclient.practice.InfNumbersSim.open(0L) }; 1 }
                .then(sim { com.engineerclient.practice.InfNumbersSim.open(it) }))
            for (type in com.engineerclient.terminals.TerminalTypes.entries) termsim = termsim.then(literal(type.name.lowercase())
                .executes { mc.schedule { type.simulator().open(com.engineerclient.terminals.Terminals.simPing.toLong()) }; 1 }
                .then(sim { type.simulator().open(it) }))
            dispatcher.register(termsim)
            // tree built fresh per alias (Brigadier literals case-sensitive): bare redirect skips root executes on alias
            val core = com.mojang.brigadier.CommandDispatcher<net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource>()
                .also { com.adm.commands.mainCommand.register(it) }.root.getChild("adm").children
            for (name in COMMANDS) dispatcher.register(
                literal(name).apply { core.forEach { then(it) } }
                    .executes { mc.schedule { mc.gui.setScreen(com.engineerclient.gui.AdmClickGui) }; 1 }
                    .then(literal("keybinds").executes {
                        mc.schedule { com.engineerclient.gui.AdmClickGui.open(com.adm.features.impl.skyblock.CommandKeybinds) }
                        1
                    })
                    .then(literal("worth").executes { ctx ->
                        val stack = mc.player?.mainHandItem
                        val w = stack?.let(com.engineerclient.skyblock.ItemWorth::worth)
                        if (w == null) ctx.source.sendFeedback(Component.literal("${EngineerClient.PREFIX}§7No price for the held item."))
                        else {
                            ctx.source.sendFeedback(Component.literal("${EngineerClient.PREFIX}§7").append(stack.hoverName).append("§7: §6${com.engineerclient.skyblock.ItemWorth.coins(w.first)}"))
                            for ((name, v) in w.second.sortedByDescending { it.second }) ctx.source.sendFeedback(Component.literal("§7 $name: §6${com.engineerclient.skyblock.ItemWorth.coins(v)}"))
                        }
                        1
                    })
                    .then(literal("help").executes { ctx ->
                        HELP.forEach { ctx.source.sendFeedback(Component.literal(it)) }
                        1
                    })
                    .then(literal("log")
                        .executes { ctx ->
                            ctx.source.sendFeedback(Component.literal("${EngineerClient.PREFIX}§7log: §f${EcLog.path ?: "not open"}"))
                            ctx.source.sendFeedback(Component.literal("§7 send that file to debug a run; §f/adm log mark <note>§7 stamps a note into it"))
                            1
                        }
                        .then(literal("mark")
                            .executes { ctx -> mark(""); ctx.source.sendFeedback(Component.literal("${EngineerClient.PREFIX}§7marked.")); 1 }
                            .then(argument("note", StringArgumentType.greedyString()).executes { ctx ->
                                val note = StringArgumentType.getString(ctx, "note")
                                mark(note)
                                ctx.source.sendFeedback(Component.literal("${EngineerClient.PREFIX}§7marked: §f$note"))
                                1
                            })))
                    .then(literal("memreport").executes {
                        com.engineerclient.debug.MemReport.write { line -> msg(line) }
                        1
                    })
            )
        }
    }
}

var <E : Enum<E>> com.adm.clickgui.settings.impl.SelectorSetting<E>.index: Int
    get() = options.indexOf(value)
    set(i) { value = options[Math.floorMod(i, options.size)] }
