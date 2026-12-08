package com.engineerclient.misc

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.*
import com.adm.features.impl.dungeon.*
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.features.impl.skyblock.CommandKeybinds
import com.adm.utils.*
import com.adm.utils.render.*
import com.adm.utils.skyblock.LocationUtils
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.EngineerClient
import com.engineerclient.p3sim.*
import com.engineerclient.party.PartyChat
import com.engineerclient.secretping.EarlyPickup
import com.mojang.blaze3d.platform.InputConstants
import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.StringRange
import com.mojang.brigadier.suggestion.*
import net.fabricmc.fabric.api.client.command.v2.*
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.*
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.resolver.ServerAddress
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.core.BlockPos
import net.minecraft.network.Connection
import net.minecraft.network.protocol.game.*
import net.minecraft.world.entity.*
import net.minecraft.world.entity.ambient.Bat
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.*
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.*
import java.util.*
import java.util.concurrent.CompletableFuture
import kotlin.math.*

object RandomStuff : Module("Random Stuff", null, Category.custom("Engineer Client", 860, 10), "A collection of small unrelated QoL toggles.") {
    private val autoSprint by BooleanSetting("Auto Sprint", false, desc = "Always sprints.")
    fun sprints() = enabled && autoSprint
    private val noCursorReset by BooleanSetting("No Cursor Reset", false, desc = "Keeps the cursor where it was when a menu opens.")
    private val unhookTimeout by NumberSetting("Unhook Timeout", 150, 0..1000, 10, desc = "How long after a menu opens the cursor is kept.", unit = "ms").withDependency { noCursorReset }
    private var cursorClock = 0L; private var hadScreen = false
    @JvmStatic fun shouldHookMouse() = enabled && noCursorReset && System.currentTimeMillis() - cursorClock < unhookTimeout
    private val signEnterConfirms by BooleanSetting("Enter Confirms Sign", true, desc = "On a sign edit screen, Enter finishes it; Shift+Enter starts a new line.")
    private val blessOnLeave by BooleanSetting("Bless On Party Leave", true, desc = "Sends \"bless\" in party chat whenever someone leaves the party.")
    private val autoJoinSkyblock by BooleanSetting("Auto Join Skyblock", false, desc = "Each time you connect to Hypixel (Prism's join on launch, the server list...), /skyblock goes out right after you land, and again until you're on Skyblock.")
    private val skyblockDelay by NumberSetting("Skyblock Join Delay", 0.2, 0.0..3.0, 0.05, desc = "How long after landing on Hypixel the first /skyblock goes out.", unit = "s").withDependency { autoJoinSkyblock }
    private val partyLeaveRegex = Regex("^(?:\\[[^]]*?] ?)?\\w{1,16} has left the party\\.$")
    private var lastBless = 0L; private var pendingSkyblockJoin = false; private var skyblockConnection: Connection? = null
    private var ticksUntilSkyblock = -1; private var attempts = 0
    fun joinHypixel(screen: net.minecraft.client.gui.screens.Screen) = ConnectScreen.startConnecting(screen, mc, ServerAddress.parseString("hypixel.net"), ServerData("Hypixel", "hypixel.net", ServerData.Type.OTHER), false, null)
    fun inClickGui() = mc.gui.screen() === com.engineerclient.gui.AdmClickGui
    fun smoothsGuiText(scale: Float) = abs(scale * mc.window.guiScale - round(scale * mc.window.guiScale)) > 0.01f
    fun signEnterFinishes(key: Int) = enabled && signEnterConfirms && LocationUtils.isInSkyblock && (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER)
    init {
        on<TickEvent.End> {
            val open = mc.gui.screen() != null; if (open || hadScreen) cursorClock = System.currentTimeMillis(); hadScreen = open
        }
        on<MessageEvent.Chat> { if (blessOnLeave && partyLeaveRegex.matches(message) && System.currentTimeMillis() - lastBless >= 10_000L) { lastBless = System.currentTimeMillis(); PartyChat.say("bless") } }
        ClientPlayConnectionEvents.JOIN.register { handler, _, client ->
            val wasPending = pendingSkyblockJoin; val cd = ticksUntilSkyblock; pendingSkyblockJoin = false; ticksUntilSkyblock = -1
            if (!enabled || !autoJoinSkyblock || "hypixel" !in (client.currentServer?.ip?.lowercase().orEmpty())) return@register
            if (handler.connection === skyblockConnection) { if (wasPending) { pendingSkyblockJoin = true; ticksUntilSkyblock = if (attempts > 0) 60 else cd }; return@register }
            skyblockConnection = handler.connection; pendingSkyblockJoin = true; attempts = 0; ticksUntilSkyblock = (skyblockDelay * 20).toInt()
            if (ticksUntilSkyblock == 0) { attempts = 1; handler.send(ServerboundChatCommandPacket("skyblock")); ticksUntilSkyblock = 60 }
        }
        onReceive<ClientboundRespawnPacket> { if (enabled && autoJoinSkyblock && pendingSkyblockJoin && attempts != 0) ticksUntilSkyblock = 60 }
        ClientTickEvents.END_CLIENT_TICK.register { client ->
            if (!pendingSkyblockJoin || ticksUntilSkyblock < 0) return@register
            if (!enabled || !autoJoinSkyblock || LocationUtils.isInSkyblock || attempts >= 5) { pendingSkyblockJoin = false; ticksUntilSkyblock = -1; return@register }
            if (client.player == null || ticksUntilSkyblock-- > 0) return@register
            attempts++; sendCommand("skyblock"); ticksUntilSkyblock = 60
        }
    }
}
object CommandAliases : Module("Command Aliases", null, Category.SKYBLOCK, "Your own short commands: /alias runs its command, with anything typed after it.", toggled = true) {
    private class Slot(val alias: StringSetting, val command: StringSetting) {
        var words: List<String> = emptyList(); var seenAlias: String? = null; var seenCommand: String? = null
        fun used() = alias.value.isNotBlank() || command.value.isNotBlank(); fun live() = words.isNotEmpty() && command.value.isNotBlank()
    }
    private val slots = ArrayList<Slot>(20); private val active = ArrayList<Slot>(); private var suggesting = false; private var lastTyped = ""; private var lastRunAt = 0L
    private var livePrefixes = HashSet<String>(); private val ownRoots = HashSet<String>(); private var ownRootsIn: CommandDispatcher<FabricClientCommandSource>? = null; private var quietTicks = 0
    init {
        for (i in 1..20) {
            val prev = slots.lastOrNull(); val shown = { prev == null || prev.used() }
            val a = StringSetting("Alias $i", if (i == 1) "d" else "", 32, desc = "What you type, without the slash; can be several words.", placeholder = "d")
            val c = StringSetting("Command $i", if (i == 1) "warp dungeon_hub" else "", 200, desc = "What Alias $i runs.", placeholder = "warp dungeon_hub")
            registerSetting(a.withDependency(shown)); registerSetting(c.withDependency(shown)); slots += Slot(a, c)
        }
        ClientSendMessageEvents.ALLOW_COMMAND.register { typed -> !(enabled && run(typed)) }
        ClientCommandRegistrationCallback.EVENT.register { d, _ -> recompute(); register(d) }
        on<TickEvent.End> {
            if (slots.any { it.alias.value !== it.seenAlias || it.command.value !== it.seenCommand }) { recompute(); quietTicks = 10 }
            else if (quietTicks > 0 && --quietTicks == 0) { val d = ClientCommands.getActiveDispatcher() ?: return@on; if (mc.connection != null) { register(d); runCatching { ClientCommands.refreshCommandCompletions() } } }
        }
    }
    private fun recompute() {
        val prefixes = HashSet<String>()
        for (s in slots) { s.seenAlias = s.alias.value; s.seenCommand = s.command.value; s.words = s.alias.value.trim().removePrefix("/").split(' ').filter(String::isNotEmpty); if (s.live()) for (n in 1..s.words.size) prefixes += s.words.subList(0, n).joinToString(" ") }
        livePrefixes = prefixes
    }
    private fun register(d: CommandDispatcher<FabricClientCommandSource>) {
        if (ownRootsIn !== d) { ownRoots.clear(); ownRootsIn = d }
        for (s in slots) {
            if (!s.live()) continue; val w = s.words; if (w[0] !in ownRoots && d.root.getChild(w[0]) != null) continue
            ownRoots += w[0]; val full = w.joinToString(" ")
            var node: LiteralArgumentBuilder<FabricClientCommandSource> = literal(w.last()).requires { full in livePrefixes }.executes { if (enabled) run(full); 1 }
                .then(argument("args", StringArgumentType.greedyString())
                    .suggests { _, b -> if (enabled) slots.firstOrNull { it.live() && it.words.joinToString(" ") == full }?.let { suggest(it, b) } ?: b.buildFuture() else b.buildFuture() }
                    .executes { c -> if (enabled) run("$full ${StringArgumentType.getString(c, "args")}"); 1 })
            for (i in w.size - 2 downTo 0) { val pref = w.subList(0, i + 1).joinToString(" "); node = literal(w[i]).requires { pref in livePrefixes }.then(node) }
            d.register(node)
        }
    }
    private fun aliasEnd(slot: Slot, typed: String): Int {
        var at = 0
        for (w in slot.words) { while (at < typed.length && typed[at] == ' ') at++; if (!typed.regionMatches(at, w, 0, w.length, true)) return -1; at += w.length; if (at < typed.length && typed[at] != ' ') return -1 }
        return at
    }
    private fun target(s: Slot) = EngineerClient.admCommand(s.command.value.trim().removePrefix("/"))
    private fun suggest(slot: Slot, builder: SuggestionsBuilder): CompletableFuture<Suggestions> {
        val conn = mc.connection ?: return builder.buildFuture(); if (suggesting) return builder.buildFuture()
        val tgt = target(slot); val start = tgt.length + 1; val shift = builder.start - start; val cmds = conn.commands; suggesting = true
        val f = try { cmds.getCompletionSuggestions(cmds.parse("$tgt ${builder.remaining}", conn.suggestionsProvider)) } finally { suggesting = false }
        return f.thenApply { found ->
            val moved = found.list.mapNotNull { if (it.range.start >= start) Suggestion(StringRange(it.range.start + shift, it.range.end + shift), it.text, it.tooltip) else null }
            if (moved.isEmpty()) Suggestions.empty().join() else Suggestions(StringRange(moved.minOf { it.range.start }, moved.maxOf { it.range.end }), moved)
        }
    }
    private fun run(typed: String): Boolean {
        var slot: Slot? = null; var end = -1
        for (s in slots) { if (!s.live() || (slot != null && s.words.size <= slot.words.size)) continue; val at = aliasEnd(s, typed); if (at >= 0) { slot = s; end = at } }
        if (slot == null) return false; val rest = typed.substring(end).trim(); if (slot in active || active.size >= 5) return true
        if (active.isEmpty()) { val now = System.currentTimeMillis(); if (typed == lastTyped && now - lastRunAt < 100) return true; lastTyped = typed; lastRunAt = now }
        val tgt = target(slot); active += slot
        try { mc.player?.connection?.sendCommand(if (rest.isBlank()) tgt else "$tgt $rest") } finally { active.removeLast() }
        return true
    }
}
object CustomKeybinds {
    private class Slot(val key: KeybindSetting, val command: StringSetting) { fun used() = key.value != InputConstants.UNKNOWN || command.value.isNotBlank() }
    private val slots = ArrayList<Slot>(50)
    init {
        for (i in 1..50) {
            val prev = slots.lastOrNull(); val shown = { prev == null || prev.used() }
            val cmd = StringSetting("Custom Command $i", "", 100, desc = "Run when Custom Key $i is pressed, with or without the slash.", placeholder = "/command")
            val key = KeybindSetting("Custom Key $i", InputConstants.UNKNOWN, "Sends Custom Command $i.").onPress {
                if (CommandKeybinds.enabled && cmd.value.isNotBlank() && Minecraft.getInstance().player != null) sendCommand(EngineerClient.admCommand(cmd.value.trim().removePrefix("/").trim()))
            }
            key.withDependency(shown); cmd.withDependency(shown); slots += Slot(key, cmd)
        }
    }
    fun install() { for (s in slots) { CommandKeybinds.registerSetting(s.key); CommandKeybinds.registerSetting(s.command) }; ModuleManager.keybindSettingsCache.addAll(slots.map { it.key }) }
}
object AgroSphere : Module("Agro Sphere", null, Category.custom("Engineer Client", 860, 10), "F7 only: in P1/P2, a see-through sphere around Maxor/Storm through the closest player: the aggro boundary. If you're closest, it shows your margin to the 2nd closest.") {
    private val sphereColor by ColorSetting("Sphere Color", Color(255, 85, 85, 0.18f), true, desc = "Sphere colour when someone else has aggro.")
    private val aggroColor by ColorSetting("Sphere Color (Your Aggro)", Color(85, 255, 85, 0.18f), true, desc = "Sphere colour when you are the closest and it shows the 2nd closest.")
    private var boss: WitherBoss? = null; private var players: List<Player> = emptyList()
    private var activePhase: M7Phases? = null; private var sawBossLine = false; private var leftPhase = false; private var stormLightning = false
    private val stormLightningRegex = Regex("^\\[BOSS] Storm: (?:ENERGY HEED MY CALL!|THUNDER LET ME BE YOUR CATALYST!)$"); private val maxorRegex = Regex("^\\[BOSS] Maxor: ")
    data class Member(val isMe: Boolean, val distance: Double); data class Result(val radius: Double, val youHaveAggro: Boolean)
    fun radius(distances: List<Member>) = distances.sortedBy { it.distance }.let { s -> val c = s.firstOrNull() ?: return@let null; if (!c.isMe) Result(c.distance, false) else s.getOrNull(1)?.let { Result(it.distance, true) } }
    override fun onDisable() { super.onDisable(); boss = null; players = emptyList() }
    init {
        on<LevelEvent.Load> { activePhase = null; sawBossLine = false; leftPhase = false; stormLightning = false; boss = null; players = emptyList() }
        on<MessageEvent.Chat> {
            when {
                message == "[BOSS] Storm: Pathetic Maxor, just like expected." -> { activePhase = M7Phases.P2; sawBossLine = true; leftPhase = false; stormLightning = false }
                stormLightningRegex.matches(message) -> stormLightning = true
                message == "[BOSS] Storm: I should have known that I stood no chance." || message == "[BOSS] Goldor: Who dares trespass into my domain?" -> { activePhase = null; sawBossLine = true }
                maxorRegex.containsMatchIn(message) && !sawBossLine -> { activePhase = M7Phases.P1; sawBossLine = true; leftPhase = false }
            }
        }
        on<TickEvent.End> {
            if (DungeonUtils.floor?.name != "F7") { boss = null; players = emptyList(); return@on }
            val here = DungeonUtils.getF7Phase(); if (sawBossLine && activePhase != null && here != activePhase) leftPhase = true
            val phase = (if (leftPhase) null else if (sawBossLine) activePhase else here)?.takeUnless { it == M7Phases.P2 && sawBossLine && !stormLightning }
            val name = when (phase) { M7Phases.P1 -> "Maxor"; M7Phases.P2 -> "Storm"; else -> null } ?: run { boss = null; players = emptyList(); return@on }
            val me = mc.player ?: return@on; val withers = level.entitiesForRendering().filterIsInstance<WitherBoss>().filter { it.isAlive && Witherborn.isBoss(it) }
            boss = withers.filter { it.name.string.contains(name, true) }.minByOrNull { it.distanceToSqr(me) } ?: withers.minByOrNull { it.distanceToSqr(me) }
            players = if (boss == null) emptyList() else DungeonUtils.dungeonTeammates.mapNotNull { t -> if (t.isDead) null else t.entity?.takeIf { it.isAlive } ?: level.players().firstOrNull { it.gameProfile.name() == t.name } }
        }
        on<RenderExtractEvent> {
            val b = boss?.takeIf { it.isAlive } ?: return@on; val me = mc.player ?: return@on; val pt = mc.deltaTracker.getGameTimeDeltaPartialTick(false); val center = b.getPosition(pt)
            var min1 = Double.MAX_VALUE; var min1IsMe = false; var min2 = Double.MAX_VALUE; var count = 0
            for (p in players) if (p.isAlive) { val d = p.getPosition(pt).distanceTo(center); count++; if (d < min1) { min2 = min1; min1 = d; min1IsMe = p === me } else if (d < min2) min2 = d }
            if (count == 0 || (min1IsMe && count < 2)) return@on; val r = if (min1IsMe) min2 else min1; if (r <= 0.05) return@on
            val cam = mc.gameRenderer.mainCamera().position(); val pose = context.poseStack(); pose.pushPose(); pose.translate(center.x - cam.x, center.y - cam.y, center.z - cam.z)
            val argb = (if (min1IsMe) aggroColor else sphereColor).rgba; val rf = r.toFloat(); val u = unitSphere
            context.submitNodeCollector().submitCustomGeometry(pose, RenderTypes.debugQuads()) { last, buf ->
                fun v(lat: Int, lon: Int) { val i = (lat * 49 + lon) * 3; buf.addVertex(last, u[i] * rf, u[i + 1] * rf, u[i + 2] * rf).setColor(argb) }
                for (lat in 0 until 24) for (lon in 0 until 48) { v(lat, lon); v(lat + 1, lon); v(lat + 1, lon + 1); v(lat, lon + 1) }
            }
            pose.popPose()
        }
    }
    private val unitSphere = FloatArray(25 * 49 * 3).also { a -> for (lat in 0..24) for (lon in 0..48) { val th = PI * lat / 24; val ph = 2 * PI * lon / 48; val i = (lat * 49 + lon) * 3; a[i] = (sin(th) * cos(ph)).toFloat(); a[i + 1] = cos(th).toFloat(); a[i + 2] = (sin(th) * sin(ph)).toFloat() } }
}
object BlockInstaclear : Module("Block Instaclear", null, Category.custom("Engineer Client", 860, 10), "Blood rush: stops a left or right click on a wither door until the room behind has its mobs, so it can't instaclear (room white at once, no key).", toggled = true) {
    private val waitTicks by NumberSetting("Door Tile Wait", 15, 0..40, 1, desc = "With no mob seen in the room behind, the door opens once a teammate has stood this long in the tile in front of it.", unit = " ticks")
    private val showAlert by BooleanSetting("Alert", true, desc = "Show a title when a door click is held back.")
    private val alertText by StringSetting("Alert Text", "&cRoom not loaded!", 64, desc = "The title shown. & codes work.", placeholder = "").withDependency { showAlert }
    private val playSound by BooleanSetting("Sound", true, desc = "Play a sound when a door click is held back.")
    private val soundId = +StringSetting("Sound Id", "block.note_block.bass", 64, desc = "Sound id, as /playsound takes it.", placeholder = "").withDependency { playSound }
    private val soundPitch = +NumberSetting("Sound Pitch", 0.5f, 0.1..2.0, 0.01f, desc = "Pitch.").withDependency { playSound }
    private val soundVolume = +NumberSetting("Sound Volume", 1f, 0.1..1.0, 0.01f, desc = "Volume.").withDependency { playSound }
    private fun sound() = Triple(soundId.value, soundVolume.value, soundPitch.value)
    private var ticks = 0; private val firstIn = IntArray(36) { -1 }; private var lastAlert = Int.MIN_VALUE / 2; private class Door(val near: Int, val behind: Int)
    init {
        +ActionSetting("Play Sound", desc = "Plays it.") { playSoundSettings(sound()) }.withDependency { playSound }
        on<LevelEvent.Load> { firstIn.fill(-1); ticks = 0; lastAlert = Int.MIN_VALUE / 2 }
        on<TickEvent.End> {
            ticks++; if (!DungeonUtils.inDungeons || DungeonUtils.inBoss) return@on
            EngineerClient.safely("block instaclear tiles") {
                val names = DungeonUtils.dungeonTeammates.mapTo(HashSet()) { it.name }
                for (p in level.players()) if (p === mc.player || p.gameProfile.name() in names) tileAt(p.x, p.z)?.let { if (firstIn[it] < 0) firstIn[it] = ticks }
            }
        }
    }
    @JvmStatic fun onAttack() = hold(true); @JvmStatic fun blocksContinueAttack() = hold(false); @JvmStatic fun onUse() = hold(true)
    private fun hold(alert: Boolean): Boolean {
        if (!enabled || !DungeonUtils.inDungeons || DungeonUtils.inBoss) return false; var held = false
        EngineerClient.safely("block instaclear") {
            val door = aimedDoor() ?: return@safely; if (safe(door)) return@safely; held = true
            if (alert && ticks - lastAlert >= 10) { lastAlert = ticks; if (showAlert) alert(alertText.replace('&', '§'), false); if (playSound) playSoundSettings(sound()) }
        }
        return held
    }
    private fun aimedDoor(): Door? {
        val player = mc.player ?: return null; val level = mc.level ?: return null; val eye = player.eyePosition
        val hit = level.clip(ClipContext(eye, eye.add(player.getViewVector(1f).scale(6.5)), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
        if (hit.type != HitResult.Type.BLOCK) return null; val pos = (hit as BlockHitResult).blockPos
        if (level.getBlockState(pos).block != Blocks.COAL_BLOCK || pos.y !in 68..73) return null
        val gx = Math.floorDiv(pos.x + 185, 32); val gz = Math.floorDiv(pos.z + 185, 32); val cx = Math.floorDiv(pos.x + 201, 32); val cz = Math.floorDiv(pos.z + 201, 32)
        val gapX = -169 + 32 * gx; val gapZ = -169 + 32 * gz; val midX = -185 + 32 * cx; val midZ = -185 + 32 * cz
        return when {
            abs(pos.x - gapX) <= 1 && abs(pos.z - midZ) <= 1 -> { val w = index(gx, cz) ?: return null; val e = index(gx + 1, cz) ?: return null; if (player.x < gapX + 0.5) Door(w, e) else Door(e, w) }
            abs(pos.z - gapZ) <= 1 && abs(pos.x - midX) <= 1 -> { val n = index(cx, gz) ?: return null; val s = index(cx, gz + 1) ?: return null; if (player.z < gapZ + 0.5) Door(n, s) else Door(s, n) }
            else -> null
        }
    }
    private fun safe(door: Door): Boolean {
        val room = DungeonScan.tiles.getOrNull(door.behind)?.room
        if (room != null && (room.type == RoomType.FAIRY || room.type == RoomType.BLOOD || room.type == RoomType.ENTRANCE)) return true
        val since = firstIn[door.near]; if (since >= 0 && ticks - since >= waitTicks) return true
        for (e in (mc.level ?: return true).entitiesForRendering()) {
            val mob = when (e) { is ArmorStand -> e.customName?.string?.contains('❤') == true; is Bat -> false; is Mob -> e.isAlive; else -> false }
            if (mob) { val t = tileAt(e.x, e.z) ?: continue; if (if (room == null) t == door.behind else DungeonScan.tiles.getOrNull(t)?.room === room) return true }
        }
        return false
    }
    private fun tileAt(x: Double, z: Double): Int? { val fx = floor(x).toInt() + 200; val fz = floor(z).toInt() + 200; return if (Math.floorMod(fx, 32) > 30 || Math.floorMod(fz, 32) > 30) null else index(Math.floorDiv(fx, 32), Math.floorDiv(fz, 32)) }
    private fun index(tx: Int, tz: Int) = if (tx in 0..5 && tz in 0..5) tx + tz * 6 else null
}
object ItemHighlight {
    private val dropdown = DropdownSetting("Items", desc = "Boxes dropped secret items.")
    private val on = BooleanSetting("Item Highlight", false, desc = "Boxes keys, revive stones, leaps and other dropped dungeon items through walls.").withDependency { dropdown.value }
    private val farColor = ColorSetting("Far Color", Color(255, 85, 85, 1f), true, desc = "More than 3.5 blocks away.").withDependency { dropdown.value && on.value }
    private val freshColor = ColorSetting("Fresh Color", Color(255, 170, 0, 1f), true, desc = "Within 3.5 blocks but not pickable yet.").withDependency { dropdown.value && on.value }
    private val readyColor = ColorSetting("Ready Color", Color(85, 255, 85, 1f), true, desc = "Within 3.5 blocks and pickable.").withDependency { dropdown.value && on.value }
    private val secretItems = hashSetOf("Revive Stone", "Trap", "Decoy", "Inflatable Jerry", "Defuse Kit", "Dungeon Chest Key", "Treasure Talisman", "Architect's First Draft", "Spirit Leap", "Healing VIII Splash Potion", "Training Weights", "Candycomb")
    private val secretNamed = NameMemo { it.string in secretItems }; private val boxed: MutableSet<ItemEntity> = Collections.newSetFromMap(IdentityHashMap()); private val boxes = BoxBatch()
    private fun active() = SecretClicked.enabled && on.value
    fun isHideEnabled() = active(); fun hides(item: ItemEntity) = active() && item in boxed; fun wanted(item: ItemEntity) = DungeonUtils.inClear && secretNamed[item, item.item.hoverName]
    fun install() {
        for (s in arrayOf(dropdown, on, farColor, freshColor, readyColor)) SecretClicked.registerSetting(s)
        on<TickEvent.End> {
            if (!active()) { if (boxed.isNotEmpty()) boxed.clear(); return@on }; val level = EngineerClient.mc.level ?: return@on; boxed.removeIf { it.isRemoved }
            if (DungeonUtils.inClear) for (e in level.entitiesForRendering()) if (e is ItemEntity && e !in boxed && wanted(e)) { boxed.add(e); e.deltaMovement = Vec3.ZERO }
        }
        on<LevelEvent.Load> { boxed.clear() }
        on<RenderExtractEvent> {
            if (!active() || boxed.isEmpty()) return@on; val me = EngineerClient.mc.player ?: return@on; boxes.clear()
            for (item in boxed) {
                val dist = item.position().distanceTo(me.position()); if (dist > 20.0) continue
                val c = when { dist > 3.5 -> farColor.value; item.tickCount > 6 -> readyColor.value; else -> freshColor.value }
                val s = item.getDimensions(item.pose); val half = s.width() / 2f; val x = item.renderX; val y = item.renderY; val z = item.renderZ
                boxes.filled(AABB(x - half - 0.1, y - 0.05, z - half - 0.1, x + half + 0.1, y + s.height() + 0.15, z + half + 0.1), c, depth = false)
            }
            drawBoxes(boxes)
        }
        SubscribeWhile.add(this, { boxed.clear() }) { SecretClicked.enabled && on.value }
    }
}
object InstantChime {
    private val instant = BooleanSetting("Instant Item Chime", false, desc = "Secret items chime as soon as they can be picked up, not when the server confirms it. Added by ADM.").withDependency { (SecretClicked.settings["Clicked"] as? DropdownSetting)?.value == true && (SecretClicked.settings["Secret Chime"] as? BooleanSetting)?.value == true }
    private val chimed = HashSet<Int>()
    @Suppress("UNCHECKED_CAST") private val soundSettings by lazy { SecretClicked::class.java.getDeclaredField("soundSettings").apply { isAccessible = true }.get(null) as () -> Triple<String, Float, Float> }
    @JvmStatic fun alreadyChimed(item: ItemEntity) = item.id in chimed
    fun install() {
        SecretClicked.registerSetting(instant); on<LevelEvent.Load> { chimed.clear() }
        on<TickEvent.End> { if (DungeonUtils.inClear) for (e in (EngineerClient.mc.level ?: return@on).entitiesForRendering()) if (e is ItemEntity && !e.isRemoved && e.id !in chimed && ItemHighlight.wanted(e) && EarlyPickup.due(e)) { chimed.add(e.id); playSoundSettings(soundSettings()) } }
        SubscribeWhile.add(this, { chimed.clear() }) { instant.value && SecretClicked.enabled && (SecretClicked.settings["Secret Chime"] as? BooleanSetting)?.value == true }
    }
}
object LcmMeleeWarning {
    private val on = BooleanSetting("LCM Melee Warning", false, desc = "As Mage in boss: a title while a wither boss is in melee range.")
    private val playSoundSetting = BooleanSetting("Melee Warning Sound", true, desc = "Play the alert sound with the title.").withDependency { on.value }
    private val repeatSetting = NumberSetting("Melee Warning Repeat", 10, 1..60, 1, desc = "How often the warning shows again while in range.", unit = " ticks").withDependency { on.value }
    private var sinceAlert = Int.MAX_VALUE
    fun install() {
        for (s in listOf(on, playSoundSetting, repeatSetting)) MageBeam.registerSetting(s)
        on<LevelEvent.Load> { sinceAlert = Int.MAX_VALUE }
        on<TickEvent.End> {
            val me = Minecraft.getInstance().player; if (!MageBeam.enabled || !on.value || me == null || !DungeonUtils.inBoss || DungeonUtils.currentDungeonPlayer.clazz != DungeonClass.MAGE) { sinceAlert = Int.MAX_VALUE; return@on }
            val eye = me.eyePosition; val reach = me.entityInteractionRange()
            val near = level.getEntitiesOfClass(WitherBoss::class.java, me.boundingBox.inflate(reach + 4.0)) { it.isAlive && Witherborn.isBoss(it) && !it.name.string.contains("Miner", true) && it.boundingBox.distanceToSqr(eye) <= reach * reach }.isNotEmpty()
            if (sinceAlert < Int.MAX_VALUE) sinceAlert++; if (near && sinceAlert >= repeatSetting.value) { alert("§c§lMELEE RANGE!", playSoundSetting.value); sinceAlert = 0 }
        }
        SubscribeWhile.add(this, { sinceAlert = Int.MAX_VALUE }) { MageBeam.enabled && on.value }
    }
}
object MasksUsed {
    private val onlyUsed = BooleanSetting("Only Used", false, desc = "Only show the masks and Phoenix that have saved you this run. Added by engineerClient.").withDependency { (InvincibilityTimer.settings["Displayed Items"] as? DropdownSetting)?.value ?: true }
    private val used = BooleanArray(3)
    @JvmStatic fun shows(index: Int, setting: Boolean) = setting && (!onlyUsed.value || used[index]) && !(P3Sim.inSim && PartyClient.phase.isEmpty())
    fun resetTimers() { used.fill(false); InvincibilityTimer.resetTimers() }
    fun markUsed(index: Int) { used[index] = true }; fun clearUsed() = used.fill(false); fun install() { InvincibilityTimer.registerSetting(onlyUsed) }
}
object DropAnimation {
    private var scheduledFix = 0; @JvmStatic var droppedItem: ItemStack? = null; private set; @JvmStatic var selectedSlot = -1; private set
    @JvmStatic fun shouldProceed() = com.engineerclient.render.Visibility.hidesDropAnimation() && DungeonUtils.inDungeons
    @JvmStatic fun setDroppedData(stack: ItemStack, slot: Int) { if (stack.item != Items.AIR) { droppedItem = stack; selectedSlot = slot; scheduledFix = 20 } }
    @JvmStatic fun clearData() { droppedItem = null; selectedSlot = -1; scheduledFix = 0 }
    @JvmStatic fun tick() { if (droppedItem != null) { if (scheduledFix <= 0) clearData() else scheduledFix-- } }
}
