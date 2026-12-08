package com.engineerclient.p3sim

import com.adm.clickgui.settings.impl.*
import com.adm.features.*
import com.adm.utils.Colors
import com.adm.utils.render.text
import com.adm.utils.skyblock.*
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.*
import com.engineerclient.EngineerClient.mc
import com.engineerclient.hud.EngineerHudCache
import com.google.gson.*
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.client.command.v2.*
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.screen.v1.*
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.*
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.commands.Commands
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.contents.TranslatableContents
import net.minecraft.util.Mth
import net.minecraft.world.entity.*
import net.minecraft.world.entity.decoration.Mannequin
import net.minecraft.world.phys.*
import java.util.Locale

object P3Sim : Module(
    name = "ADS", category = Category.custom("Engineer Client", 860, 10),
    description = "Advanced Dungeon Simulator: F7's boss in a singleplayer world of its own. /ads (or the title screen button) opens it. Only ever active in that world.", key = null,
) {
    const val NAME = "ADS"; const val FULL_NAME = "Advanced Dungeon Simulator"
    val menuKey by KeybindSetting("Menu Keybind", InputConstants.UNKNOWN, "Opens the ADS menu in the sim world, or opens the sim outside it.").onPress { openMenuOrSim() }
    val restartKey by KeybindSetting("Restart Keybind", InputConstants.UNKNOWN, "Restarts whatever you last started (or practice).").onPress { if (inSim) SimActions.send("restart") }
    val practiceKey by KeybindSetting("Practice Restart Keybind", InputConstants.UNKNOWN, "Restarts your practice (Infinileap left click does too).").onPress { if (inSim) SimActions.send("practiceRestart") }

    enum class ClassOption { HEALER, BERSERK, ARCHER, TANK, MAGE }; enum class DeathTickOption { OFF, WARN, MASKS }
    enum class TerminalOption { RANDOM, ORDER, PANES, RUBIX, STARTS_WITH, SELECT, MELODY }; enum class MaskOption { SPIRIT, BONZO }

    val classS = +SelectorSetting("Your Class", ClassOption.ARCHER, desc = "Your dungeon class.")
    val speedS = +NumberSetting("Speed", 500, 100..750, 10, desc = "Your Skyblock speed without Black Cat.")
    val botsS = +BooleanSetting("Party Bots", true, desc = "Show the four bots doing the party's jobs.")
    val deathTicksS = +SelectorSetting("Death Ticks", DeathTickOption.MASKS, desc = "Goldor's death tick behaviour.")
    val terminalS = +SelectorSetting("Terminals", TerminalOption.RANDOM, desc = "Force a terminal type or random.")
    val pingS = +NumberSetting("Simulated Ping", 0, 0..300, 10, unit = "ms", desc = "Simulated server ping.")
    val jitterS = +BooleanSetting("Ping Jitter", true, desc = "Simulated ping varies like a real connection.")
    val goldorKillS = +NumberSetting("Goldor Kill Time", 20, 10..120, 1, unit = " ticks", desc = "Ticks after Goldor flies into core until death.")
    val shortbowCooldownS = +NumberSetting("Shortbow Shot Cooldown", 5, 1..20, 1, unit = " ticks", desc = "Ticks between shortbow shots.")
    val hydraStartS = +NumberSetting("Hydra Stacks At Start", 10, 0..10, 1, desc = "Hydra Strike stacks at menu starts.")
    val clickLimitS = +BooleanSetting("Terminal Click Limit", true, desc = "Cap terminals at 5 clicks per 500 ms.")
    val noMelodiesS = +BooleanSetting("No Melodies", true, desc = "Random terminals are never melodies.")
    val termLuckS = +NumberSetting("Terminal Luck", 0, -100..100, 5, unit = "%", desc = "Bias terminal puzzle difficulty.")
    val ssLuckS = +NumberSetting("SS Luck", 0, -100..100, 5, unit = "%", desc = "Bias Simon Says paths and restarts.")
    val mageAllS = +BooleanSetting("Mage Beam On All Classes", false, desc = "Allow Mage Beam and Guided Sheep on any class.")
    val firstClickMelodyS = +BooleanSetting("Always First Click Melody", false, desc = "Melody first row purple always in slot 1.")
    val recordS = +BooleanSetting("Record Runs", false, desc = "Write tick-by-tick runs to p3sim-runs (auto-off after 50).")
    val debugBotsS = +BooleanSetting("Debug Bots", false, desc = "Chat lines for P3 bot actions.")
    val breakerRefillS = +NumberSetting("Dungeonbreaker Refill", 3, 1..10, 1, unit = "/s", desc = "Charges refilled per second.")
    val breakerRegenS = +NumberSetting("Dungeonbreaker Regen", 11.0, 1.0..30.0, 0.5, unit = "s", desc = "How long broken blocks stay broken.")
    val breakerInfiniteS = +BooleanSetting("Infinite Breaker Charges", false, desc = "Dungeonbreaker never runs out.")
    val breakerPermaS = +BooleanSetting("Perma Break", false, desc = "Dungeonbreaker breaks persist until toggled off.")
    val realMasksS = +BooleanSetting("Real Masks", true, desc = "Only worn mask helmet can save you.")
    val wornMaskS = +SelectorSetting("Starting Mask", MaskOption.SPIRIT, desc = "Mask worn at start when Real Masks is on.")
    val phoenixS = +BooleanSetting("Phoenix Pet", false, desc = "Start with Phoenix pet instead of Black Cat.")
    val realMovesS = +BooleanSetting("Real Bot Movement", true, desc = "P3 bots follow recorded routes/ghost runs.")
    val terrorAtTermsS = +BooleanSetting("Terror At Terms", false, desc = "Equip Terror loadout at P3 starts.")
    val blackCatS = +BooleanSetting("Black Cat At Start", true, desc = "Equip Black Cat on start/restart.")
    val lavaS = +BooleanSetting("Lava Bounce", true, desc = "Lava bounces as on Hypixel.")
    val termsOnlyS = +BooleanSetting("Stop After Terms", false, desc = "Stop run when core opens.")
    val p3OnlyS = +BooleanSetting("Stop After Goldor", false, desc = "Stop run after Goldor dies.")
    val autoStartS = +BooleanSetting("Start On Join", false, desc = "Start P3 on joining sim world.")
    val lagPresetS = +SelectorSetting("Lag Preset", LagPreset.OFF, desc = "Simulate Hypixel freezes and bursts.")
    val lagBurstS = +NumberSetting("Lag Burst Rate", LagBurst.DEFAULT_RATE, 1.0..6.0, 0.5, desc = "Catch-up burst tick rate.")
    val showTimesS = +BooleanSetting("Section Times", true, desc = "Show section times and summary in chat.")

    private val practiceHud by HUD("Practice Splits", "In practice: time and each task completion.", true, 10, 210, 1.5f) { example ->
        val lines = if (example) listOf("§6Practice S2 §f6.45", "§7Lights §a2.10", "§7T3 §a4.85", "§7EE3 §e...")
        else { val mode = Practice.mode; if (!inSim || mode == null || Practice.ticks < 0 || Practice.tasks.isEmpty()) return@HUD 0 to 0; val next = Practice.tasks.firstOrNull { it.at < 0 }; listOf("§6Practice $mode ${if (Practice.endTicks >= 0) "§a" else "§f"}${Practice.secs(Practice.ticks)}") + Practice.tasks.map { t -> "§7${t.label} " + if (t.at >= 0) "§a${Practice.secs(t.at)}" else if (t === next) "§e..." else "§8-" } }
        lines.forEachIndexed { i, l -> text(l, 0, i * 10, Colors.WHITE, shadow = true) }; lines.maxOf { mc.font.width(it) } to lines.size * 10
    }.withStateHash { if (!inSim || !Practice.active || Practice.ticks < 0) return@withStateHash 0L; val tasks = Practice.tasks; var h = EngineerHudCache.mix(EngineerHudCache.mix(1L, Practice.ticks), Practice.endTicks); for (i in tasks.indices) h = EngineerHudCache.mix(h, tasks[i].at); h }

    private val practiceTimeHud by HUD("Practice Time", "Practice final time for 4 seconds.", true, 420, 300, 5f) { example ->
        val t = if (example) "§514.35" else Practice.endTicks.takeIf { inSim && Practice.active && it >= 0 && System.currentTimeMillis() - Practice.endMs < 4000 }?.let { "§5${Practice.secs(it)}" } ?: return@HUD 0 to 0; text(t, 0, 0, Colors.WHITE, shadow = true); mc.font.width(t) to 10
    }.withStateHash { if (inSim && Practice.active && Practice.endTicks >= 0 && System.currentTimeMillis() - Practice.endMs < 4000) Practice.endTicks + 1L else 0L }

    private val practiceStartHud by HUD("Practice Start Timer", "Practice countdown timer.", true, 440, 250, 4f) { example ->
        val t = if (example) "§e2.4" else Practice.ticks.takeIf { inSim && Practice.active && it < 0 }?.let { "§e${"%.1f".format(Locale.ROOT, -it / 20.0)}" } ?: return@HUD 0 to 0; text(t, 0, 0, Colors.WHITE, shadow = true); mc.font.width(t) to 10
    }.withStateHash { EngineerHudCache.tickWhile(inSim && Practice.active && Practice.ticks < 0) }

    init { practiceHud.enabled = true; practiceTimeHud.enabled = true; practiceStartHud.enabled = true }
    private inline fun <T> mine(key: String, own: () -> T, read: (JsonElement) -> T): T = Players.joiner()?.vals?.get(key)?.let { runCatching { read(it) }.getOrNull() } ?: own()
    private fun bool(s: BooleanSetting?, def: Boolean = false) = s?.value ?: def; private fun toggle(s: BooleanSetting?) { s?.let { it.value = !it.value } }

    val autoStart get() = autoStartS.value; val showTimes get() = mine("showTimes", { showTimesS.value }) { it.asBoolean }; val ownClass: DungeonClass get() = Party.CLASSES[classS.index.coerceIn(0, 4)]
    val myClass: DungeonClass get() = Sim.acting?.takeIf { !Sim.isHost(it) }?.let { Players.classOf(it) } ?: ownClass; val speed get() = mine("speed", { speedS.value.toInt() }) { it.asDouble.toInt() }
    val bots get() = botsS.value; val deathTicks get() = deathTicksS.index; val jitter get() = mine("jitter", { jitterS.value }) { it.asBoolean }
    val ping get() = mine("ping", { pingS.value.toInt() }) { it.asDouble.toInt() }.let { v -> val j = Sim.acting?.takeIf { Players.joiner() != null } ?: return@let v; (v - j.connection.latency()).coerceAtLeast(0) }
    val goldorKill get() = goldorKillS.value.toInt(); val p3Only get() = p3OnlyS.value; val termsOnly get() = bool(termsOnlyS)
    fun toggleStopAfter(terms: Boolean) { val (it, other) = if (terms) termsOnlyS to p3OnlyS else p3OnlyS to termsOnlyS; it.value = !it.value; if (it.value) other.value = false }
    val shortbowCooldown get() = mine("shortbow", { shortbowCooldownS.value.toInt() }) { it.asDouble.toInt() }
    val terrorPieces get() = Sim.player?.let { p -> listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET).count { SimItems.idOf(p.getItemBySlot(it))?.startsWith("TERROR_") == true } } ?: 0
    val hydraStart get() = mine("hydra", { hydraStartS.value.toInt() }) { it.asDouble.toInt() }; val lava get() = lavaS.value; val noMelodies get() = noMelodiesS.value
    val ssLuck get() = ((ssLuckS as NumberSetting<*>?)?.value?.toDouble() ?: 0.0) / 100.0; val termLuck get() = ((termLuckS as NumberSetting<*>?)?.value?.toDouble() ?: 0.0) / 100.0
    val mageAll get() = mine("mageAll", { bool(mageAllS) }) { it.asBoolean }; val firstClickMelody get() = bool(firstClickMelodyS); val clickLimit get() = clickLimitS.value
    val debugBots get() = debugBotsS.value; val record get() = recordS.value; val hidePlayers get() = com.engineerclient.render.Visibility.hidesSimPlayers(); fun toggleHidePlayers() = com.engineerclient.render.Visibility.toggleHidePlayers()
    @JvmStatic fun hideBot(e: Entity) = hidePlayers && inSim && e is Mannequin && com.engineerclient.render.Visibility.withinHideRange(e)
    val breakerRefill get() = breakerRefillS.value.toInt(); val breakerRegen get() = breakerRegenS.value.toDouble(); val breakerInfinite get() = mine("infinite", { bool(breakerInfiniteS) }) { it.asBoolean }; val breakerPerma get() = bool(breakerPermaS)
    fun toggleBreakerInfinite() = toggle(breakerInfiniteS); fun toggleBreakerPerma() = toggle(breakerPermaS)
    val realMasks get() = mine("realMasks", { realMasksS.value }) { it.asBoolean }; val phoenix get() = mine("phoenix", { phoenixS.value }) { it.asBoolean }; val wornMask get() = mine("wornMask", { wornMaskS.index }) { it.asInt }
    fun setPhoenix(on: Boolean) = setMine("phoenix", JsonPrimitive(on)) { phoenixS.value = on }; fun setWornMask(i: Int) = setMine("wornMask", JsonPrimitive(i)) { wornMaskS.index = i }
    private fun setMine(key: String, v: JsonElement, own: () -> Unit) { val p = Sim.acting?.takeIf { !Sim.isHost(it) } ?: run { own(); Sim.player?.let { PartyServer.notePersonal(it) }; return }; Players.profile(p).vals[key] = v; SimNet.send(p, "set", JsonObject().apply { add(key, v) }.toString()); PartyServer.notePersonal(p) }
    val realMoves get() = bool(realMovesS, true); fun toggleRealMoves() = toggle(realMovesS); val terrorAtTerms get() = mine("terror", { bool(terrorAtTermsS) }) { it.asBoolean }; fun toggleTerrorAtTerms() = toggle(terrorAtTermsS)
    val blackCatAtStart get() = mine("blackCat", { bool(blackCatS, true) }) { it.asBoolean }; fun toggleBlackCatAtStart() = toggle(blackCatS); val forcedTerminal: Terminals.Type? get() = terminalS.index.let { if (it == 0) null else Terminals.Type.entries[it - 1] }
    @JvmStatic val localSim get() = SimServer.server.let { s -> s != null && mc.hasSingleplayerServer() && mc.singleplayerServer === s && mc.level != null }
    @JvmStatic val inSim get() = localSim || (P3Party.joined && mc.level != null)

    fun init() {
        SimNet.register(); PartyServer.register(); PartyClient.register(); SimServer.register(); P3Plan.load(); Practice.load()
        CommandRegistrationCallback.EVENT.register { d, _, _ ->
            fun simCmd(n: String, fn: (net.minecraft.server.level.ServerPlayer) -> Unit) = d.register(Commands.literal(n).requires { it.server === SimServer.server }.executes { ctx -> ctx.source.player?.let { p -> Sim.asPlayer(p) { fn(p) } }; 1 })
            simCmd("stats", Masks::openStats); simCmd("loadouts", Loadouts::open)
        }
        ClientCommandRegistrationCallback.EVENT.register { d, _ ->
            for (name in listOf("ads", "p3sim")) { val cmd = ClientCommands.literal(name).executes { openMenuOrSim(); 1 }; for (s in Fight.Start.entries) cmd.then(ClientCommands.literal(s.name.lowercase()).executes { if (inSim) SimActions.send("start", "what" to s.name) else SimWorld.open(); 1 }); cmd.then(ClientCommands.literal("stop").executes { SimActions.send("stop"); 1 }).then(ClientCommands.literal("rebuild").executes { SimWorld.rebuild(); 1 }); d.register(cmd) }
            d.register(ClientCommands.literal("pos").executes { pos(); 1 })
        }
        EngineerClient.safely("ads join hook") { ClientPlayConnectionEvents.JOIN.register { _, _, _ -> if (inSim) EngineerClient.safely("ads join area") { setArea(Island.Dungeon); DungeonListener.floor = Floor.F7 } } }
        ClientTickEvents.START_CLIENT_TICK.register { EngineerClient.safely("p3sim bridge") { bridge() }; EngineerClient.safely("p3sim client items") { SimItems.clientTick() }; EngineerClient.safely("p3sim party client") { PartyClient.tick() }; EngineerClient.safely("p3sim ghost guard") { GhostGuard.clientTick() } }
        ScreenEvents.AFTER_INIT.register { _, screen, w, _ ->
            fun key(b: Button) = (b.message.contents as? TranslatableContents)?.key
            if (screen is TitleScreen) EngineerClient.safely("ads title button") {
                val widgets = Screens.getWidgets(screen); val buttons = widgets.filterIsInstance<Button>(); val single = buttons.firstOrNull { key(it) == "menu.singleplayer" }
                widgets += Button.builder(Component.literal(FULL_NAME)) { SimWorld.open() }.let { if (single != null) it.bounds(single.x, single.y - single.height - 4, single.width, single.height) else it.bounds(w - 164, 4, 160, 16) }.build()
                val realms = buttons.firstOrNull { key(it) == "menu.online" } ?: return@safely; widgets.remove(realms); widgets += Button.builder(Component.literal("Join Hypixel")) { com.engineerclient.misc.RandomStuff.joinHypixel(screen) }.bounds(realms.x, realms.y, realms.width, realms.height).build()
            }
            if (screen is PauseScreen && inSim) EngineerClient.safely("p3sim pause button") {
                val widgets = Screens.getWidgets(screen); val buttons = widgets.filterIsInstance<Button>(); val lan = buttons.firstOrNull { key(it) in LAN_KEYS }; val quit = buttons.firstOrNull { key(it) in QUIT_KEYS } ?: buttons.maxByOrNull { it.y }
                val main = Button.builder(Component.literal("§6$NAME Menu")) { mc.gui.setScreen(SimRestartScreen()) }; val b = when { lan != null -> { widgets.remove(lan); main.bounds(lan.x, lan.y, lan.width, lan.height) }; quit != null -> main.bounds(quit.x, quit.y + quit.height + 4, quit.width, 20); else -> main.bounds(4, 4, 110, 20) }.build()
                widgets += b; if (lan != null || quit != null) { val dy = screen.height / 2 - (b.y + b.height / 2); widgets.forEach { it.y += dy } }
            }
        }
    }
    private val QUIT_KEYS = setOf("menu.returnToMenu", "menu.disconnect"); private val LAN_KEYS = setOf("menu.shareToLan", "menu.multiplayerOptions.button")
    private fun pos() {
        val p = mc.player ?: return
        fun f(v: Double) = String.format(Locale.ROOT, "%.2f", v)
        var line = "${f(p.x)}, ${f(Math.floor(p.y * 100 + 1e-6) / 100)}, ${f(p.z)}, yaw ${f(Mth.wrapDegrees(p.yRot).toDouble())}, pitch ${f(p.xRot.toDouble())}"
        (mc.hitResult as? BlockHitResult)?.takeIf { it.type == HitResult.Type.BLOCK }?.blockPos?.let { line += ", looking at ${it.x}, ${it.y}, ${it.z}" }
        mc.keyboardHandler.clipboard = line; EngineerClient.msg("§f$line §8(copied)")
    }
    fun openMenuOrSim() { if (inSim) mc.execute { mc.gui.setScreen(SimRestartScreen()) } else SimWorld.open() }

    private var bridged = false; private var teamClass = -1; private var roster = ""
    private fun bridge() {
        if (!inSim) { if (bridged) { bridged = false; unbridge() }; return }; bridged = true; if (!enabled) toggle()
        val me = mc.player?.name?.string ?: return; setArea(Island.Dungeon); DungeonListener.floor = Floor.F7; DungeonListener.inBoss = true
        val sent = PartyClient.team.takeIf { PartyClient.me != null && it.isNotEmpty() } ?: return; val names = sent.joinToString { "${it.name}/${it.clazz}" }; val mine = PartyClient.me ?: return
        if (DungeonListener.dungeonTeammates.size != 1 + sent.size || DungeonListener.dungeonTeammates.none { it.name == me } || teamClass != mine.ordinal || roster != names) {
            teamClass = mine.ordinal; roster = names; val team = arrayListOf(DungeonPlayer(me, mine, 50, mc.player?.skin))
            sent.forEach { m -> team += DungeonPlayer(m.name, m.clazz, 50, if (m.player) mc.level?.players()?.firstOrNull { it.gameProfile.name == m.name }?.let { (it as? AbstractClientPlayer)?.skin } else null) }
            DungeonListener.dungeonTeammates = team; team.filter { it.name != me }.let { DungeonListener.dungeonTeammatesNoSelf = it; DungeonListener.leapTeammates = it }
        }
    }
    private fun unbridge() { teamClass = -1; DungeonListener.floor = null; DungeonListener.inBoss = false; DungeonListener.dungeonTeammates = arrayListOf(); DungeonListener.dungeonTeammatesNoSelf = emptyList(); DungeonListener.leapTeammates = emptyList(); setArea(Island.Unknown) }
    private val areaField = runCatching { LocationUtils::class.java.getDeclaredField("currentArea").apply { isAccessible = true } }.getOrNull()
    private val skyblockField = runCatching { LocationUtils::class.java.getDeclaredField("isInSkyblock").apply { isAccessible = true } }.getOrNull()
    private fun setArea(area: Island) { val af = areaField ?: return; val sf = skyblockField ?: return; if (LocationUtils.currentArea != area) af.set(null, area); val sb = area == Island.Dungeon || area == Island.SinglePlayer; if (sf.getBoolean(null) != sb) sf.setBoolean(null, sb) }
}