package com.engineerclient.p3sim

import com.engineerclient.EngineerClient
import com.google.gson.*
import com.mojang.brigadier.arguments.StringArgumentType
import net.fabricmc.fabric.api.event.lifecycle.v1.*
import net.fabricmc.fabric.api.event.player.*
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.server.IntegratedServer
import net.minecraft.commands.Commands
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.*
import net.minecraft.network.protocol.game.*
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.*
import net.minecraft.sounds.*
import net.minecraft.tags.FluidTags
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.*
import net.minecraft.world.level.Level
import net.minecraft.world.level.gamerules.GameRules
import net.minecraft.world.level.storage.LevelResource
import net.minecraft.world.phys.*
import java.io.File
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import kotlin.collections.ArrayDeque
import kotlin.properties.ReadWriteProperty
import kotlin.random.Random
import kotlin.reflect.KProperty

object Sim {
    const val TAG = "p3sim"
    val level: ServerLevel get() = SimServer.level ?: error("sim not running"); val player: ServerPlayer? get() = acting ?: SimServer.player
    val acting: ServerPlayer? get() = actor?.takeIf { SimServer.server?.isSameThread == true }; private var actor: ServerPlayer? = null; private var all = false
    val toAll: Boolean get() = all && SimServer.server?.isSameThread == true; fun players(): List<ServerPlayer> = SimServer.server?.playerList?.players?.toList().orEmpty()
    val host: ServerPlayer? get() = SimServer.player; fun isHost(p: ServerPlayer?) = p != null && (p === SimServer.player || p.uuid == SimServer.server?.singleplayerProfile?.id())
    fun <T> asPlayer(p: ServerPlayer?, toAll: Boolean = false, run: () -> T): T { val was = actor; val wasAll = all; actor = p; all = toAll; return try { run() } finally { actor = was; all = wasAll } }
    @JvmStatic fun enterPacket(p: ServerPlayer) { val s = SimServer.server ?: return; if (s.isSameThread && p.level().server === s) { actor = p; all = false } }
    @JvmStatic fun leavePacket(p: ServerPlayer) { if (actor === p && SimServer.server?.isSameThread == true) actor = null }
    fun clearActor() { actor = null; all = false }; fun forEachPlayer(run: (ServerPlayer) -> Unit) { for (p in players()) asPlayer(p) { run(p) } }
    fun <T> everyone(run: () -> T): T { val was = all; all = true; return try { run() } finally { all = was } }; private fun audience(): List<ServerPlayer> = acting?.takeIf { !toAll }?.let(::listOf) ?: players()

    private var guarded = false
    fun guardBlocks() {
        if (guarded) return; guarded = true
        PlayerBlockBreakEvents.BEFORE.register { l, _, _, _, _ -> !SimServer.isSimLevel(l) }
        UseBlockCallback.EVENT.register { _, l, _, _ -> if (SimServer.isSimLevel(l)) InteractionResult.FAIL else InteractionResult.PASS }
    }

    val me: String get() = player?.gameProfile?.name ?: "You"; val hostName: String get() = host?.gameProfile?.name ?: "You"
    fun isPlayerName(name: String?) = name != null && players().any { it.gameProfile.name == name }
    private fun sendChat(text: String, styled: Boolean) { val to = audience(); if (to.any { isHost(it) }) Recorder.event(text); val comp = if (styled) legacy(text) else Component.literal(text); to.forEach { it.sendSystemMessage(comp) } }
    fun chat(text: String) = sendChat(text, false); fun chatStyled(text: String) = sendChat(text, true)
    fun chatOthers(text: String) { val a = acting ?: return; val comp = Component.literal(text); for (p in players()) if (p !== a) { if (isHost(p)) Recorder.event(text); p.sendSystemMessage(comp) } }
    fun note(text: String) = chat("§8[§6ADS§8] §7$text")
    fun legacy(text: String): Component {
        val out = Component.empty(); var style = Style.EMPTY; val sb = StringBuilder(); var i = 0
        fun flush() { if (sb.isNotEmpty()) { out.append(Component.literal(sb.toString()).withStyle(style)); sb.clear() } }
        while (i < text.length) {
            if (text[i] == '§' && i + 1 < text.length) ChatFormatting.getByCode(text[i + 1])?.let { f -> flush(); style = if (f == ChatFormatting.RESET) Style.EMPTY else if (TextColor.fromLegacyFormat(f) != null) Style.EMPTY.withColor(f) else style.applyFormat(f); i += 2; continue }
            sb.append(text[i++])
        }; flush(); return out
    }
    fun boss(name: String, line: String, at: Vec3? = null, stand: Boolean = true) = everyone { chat("§4[BOSS] $name§r§c: $line"); if (stand) BossWither.speak(name, line); sound(SoundEvents.WITHER_AMBIENT, 5f, 1.19f, at) }
    fun title(title: String, sub: String = "", fadeIn: Int = 0, stay: Int = 30, fadeOut: Int = 5) { val to = audience(); if (to.any { isHost(it) }) Recorder.event("title: $title | $sub"); val tc = legacy(title); val sc = legacy(sub); for (p in to) p.connection.apply { send(ClientboundSetTitlesAnimationPacket(fadeIn, stay, fadeOut)); send(ClientboundSetTitleTextPacket(tc)); send(ClientboundSetSubtitleTextPacket(sc)) } }
    fun sound(sound: SoundEvent, volume: Float = 1f, pitch: Float = 1f, at: Vec3? = null, source: SoundSource = SoundSource.MASTER) {
        if (at != null) { level.playSound(null, at.x, at.y, at.z, sound, source, volume, pitch); return }; val h = BuiltInRegistries.SOUND_EVENT.wrapAsHolder(sound); val seed = level.random.nextLong()
        for (p in audience()) p.connection.send(ClientboundSoundPacket(h, source, p.x, p.y, p.z, volume, pitch, seed))
    }
    fun sound(sound: Holder<SoundEvent>, volume: Float = 1f, pitch: Float = 1f, at: Vec3? = null, source: SoundSource = SoundSource.MASTER) = sound(sound.value(), volume, pitch, at, source)
    internal fun alert(line: String, sub: String = line, styled: Boolean = false, pling: Boolean = true) { if (styled) chatStyled(line) else chat(line); title("", sub, 0, 40, 0); if (pling) sound(SoundEvents.NOTE_BLOCK_PLING, 8f, 4.047619f, source = SoundSource.BLOCKS) }
    internal fun stand(at: Vec3, name: String? = null, marker: Boolean = true, invisible: Boolean = true, leverFlags: Boolean = false): SimStand = SimStand(level).also { s -> s.snapTo(at.x, at.y, at.z, 0f, 0f); s.isInvisible = invisible; s.isPermanentlyInvulnerable = true; s.isSilent = true; if (!name.isNullOrEmpty()) { s.setCustomName(legacy(name)); s.isCustomNameVisible = true }; if (marker) Station.setMarker(s); if (leverFlags) Station.setLeverFlags(s); spawn(s) }
    internal fun bolt(x: Double, y: Double, z: Double) = LightningBolt(EntityTypes.LIGHTNING_BOLT, level).also { it.setVisualOnly(true); it.snapTo(x, y, z, 0f, 0f); spawn(it) }
    internal fun jsonRes(file: String): JsonObject? = runCatching { Sim::class.java.getResourceAsStream("/assets/engineerclient/p3sim/$file")?.use { JsonParser.parseString(it.readBytes().toString(Charsets.UTF_8)).asJsonObject } }.getOrNull()
    internal fun stepBot(b: Party.Bot, to: Vec3, speed: Double, snapFar: Double = Double.MAX_VALUE): Boolean {
        val d = to.subtract(b.pos); val len = d.length(); if (len < 0.05) return true; if (Math.abs(d.x) + Math.abs(d.z) > 0.01) b.yaw = Math.toDegrees(Math.atan2(-d.x, d.z)).toFloat()
        b.pos = if (len <= speed || len > snapFar) to else b.pos.add(d.scale(speed / len)); b.entity?.let { e -> e.snapTo(b.pos.x, b.pos.y, b.pos.z, b.yaw, 0f); e.yHeadRot = b.yaw; e.yBodyRot = b.yaw }; return len <= speed
    }
    fun <T : Entity> spawn(e: T): T { e.addTag(TAG); level.addFreshEntity(e); return e }
    fun clearEntities() { level.allEntities.filter { TAG in it.entityTags() }.toList().forEach { it.discard() } }
    fun tp(p: ServerPlayer, x: Double, y: Double, z: Double, yaw: Float? = null, pitch: Float? = null) { p.teleportTo(level, x, y, z, emptySet<Relative>(), yaw ?: p.yRot, pitch ?: p.xRot, false); p.deltaMovement = Vec3.ZERO; p.fallDistance = 0.0 }
    fun box(x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double) = AABB(x0, y0, z0, x1, y1, z1); fun pos(x: Int, y: Int, z: Int) = BlockPos(x, y, z)
    fun command(cmd: String) { SimServer.server?.let { it.commands.performPrefixedCommand(it.createCommandSourceStack().withSuppressedOutput(), cmd) } }
}

class PerPlayer<T>(private val init: () -> T) : ReadWriteProperty<Any?, T> {
    private class Box<T>(var v: T); private val map = ConcurrentHashMap<UUID, Box<T>>(); init { all += this }
    private fun box(): Box<T> = map.getOrPut(Sim.player?.uuid ?: NOBODY) { Box(init()) }
    override fun getValue(thisRef: Any?, property: KProperty<*>): T = box().v; override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) { box().v = value }
    fun values(): List<T> = map.values.map { it.v }
    companion object { private val NOBODY = UUID(0, 0); private val all = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<PerPlayer<*>, Boolean>())); fun clearAll() = synchronized(all) { all.toList() }.forEach { it.map.clear() } }
}
fun <T> perPlayer(init: () -> T) = PerPlayer(init)

object SimServer {
    @Volatile var server: MinecraftServer? = null; private set; @Volatile var devTick: ((MinecraftServer) -> Unit)? = null
    fun isSim(server: MinecraftServer?): Boolean = server is IntegratedServer && server.worldData.levelName == SimWorld.NAME && (SimWorld.opening || SimWorld.isBuilt(server.getWorldPath(LevelResource.ROOT)))
    @JvmStatic fun isSimLevel(level: Level): Boolean = server != null && level is ServerLevel && level.server === server
    val level: ServerLevel? get() = server?.overworld(); val player: ServerPlayer? get() = server?.playerList?.players?.let { l -> val me = Minecraft.getInstance().user.profileId; l.firstOrNull { it.uuid == me } ?: l.firstOrNull() }
    fun run(what: String, block: (MinecraftServer) -> Unit) { val s = server ?: return; s.execute { if (server === s) EngineerClient.safely("p3sim $what") { Sim.asPlayer(null) { block(s) } } } }

    fun register() {
        AdsServer.register(); ServerLifecycleEvents.SERVER_STARTING.register { s -> if (isSim(s)) { server = s; EngineerClient.logger.info("[p3sim] sim server starting") }; SimWorld.opening = false }
        ServerLifecycleEvents.SERVER_STARTED.register { s -> if (s === server) EngineerClient.safely("p3sim started") { rules(s); commands(s); SimWorld.markBuilt(s.getWorldPath(LevelResource.ROOT)); Fight.reset(s) } }
        ServerLifecycleEvents.SERVER_STOPPING.register { s -> if (s === server) { EngineerClient.safely("p3sim keep hotbars") { Sim.forEachPlayer { HotbarLayout.keep(it, save = true); HotbarLayout.forgetGiven() } }; EngineerClient.safely("p3sim stopping") { P3Party.stopHosting(false); AdsServer.stop(false); Fight.stop(); Party.clear(); Sim.clearEntities(); Blocks.restoreAll() } } }
        ServerLifecycleEvents.SERVER_STOPPED.register { s -> if (s === server) { server = null; Arena.unload(); LagRuntime.reset() } }
        ServerTickEvents.END_SERVER_TICK.register { s -> if (s === server) { EngineerClient.safely("p3sim tick") { Fight.tick(s) }; devTick?.let { t -> EngineerClient.safely("ads dev tick") { t(s) } }; EngineerClient.safely("ads lag") { LagRuntime.settingPreset = P3Sim.lagPresetS.value; LagRuntime.burstRate = P3Sim.lagBurstS.value.toDouble(); LagRuntime.afterTick(s) } } }
        ServerPlayConnectionEvents.JOIN.register { h, _, s -> if (s === server) EngineerClient.safely("p3sim join") { Fight.join(h.player) } }
        ServerPlayConnectionEvents.DISCONNECT.register { h, s -> if (s === server) EngineerClient.safely("p3sim leave") { Fight.leave(h.player) } }; SimItems.register()
    }
    private fun commands(s: MinecraftServer) {
        s.commands.dispatcher.register(Commands.literal("pc").then(Commands.argument("message", StringArgumentType.greedyString()).executes { c -> val name = c.source.player?.gameProfile?.name ?: "You"; Sim.everyone { Sim.chat("§9Party §8> §b[MVP§4+§b] $name§f: ${StringArgumentType.getString(c, "message")}") }; 1 }))
        s.commands.dispatcher.register(Commands.literal("gfs").then(Commands.argument("what", StringArgumentType.greedyString()).executes { c -> val p = c.source.player ?: return@executes 0; Sim.asPlayer(p) { getFromSacks(p, StringArgumentType.getString(c, "what")) }; 1 }))
    }
    private val SACK_ITEMS = mapOf("ender_pearl" to Triple("Ender Pearl", { SimItems.PEARLS }, 16), "superboom_tnt" to Triple("Superboom TNT", { SimItems.SUPERBOOM }, 64), "superboom" to Triple("Superboom TNT", { SimItems.SUPERBOOM }, 64))
    private fun getFromSacks(p: ServerPlayer, what: String) {
        val words = what.trim().split(Regex("\\s+")); val amount = words.last().toIntOrNull(); val key = (if (amount != null) words.dropLast(1) else words).joinToString("_").lowercase().removeSuffix("s")
        val (name, make, max) = SACK_ITEMS[key] ?: return Sim.chat("§cCouldn't find an item in your Sacks with that name!"); val want = (amount ?: 64).coerceAtLeast(1); val id = SimItems.idOf(make()); val inv = p.inventory; var left = want
        for (i in 0 until 36) if (left > 0) inv.getItem(i).let { s -> if (!s.isEmpty && SimItems.idOf(s) == id && s.count < max) { val n = minOf(left, max - s.count); s.grow(n); left -= n } }
        for (i in 0 until 36) if (left > 0 && inv.getItem(i).isEmpty) { val n = minOf(left, max); inv.setItem(i, make().apply { count = n }); left -= n }
        if (want == left) return Sim.chat("§cYou don't have enough space in your inventory!"); p.inventoryMenu.broadcastChanges(); Sim.chat("§aMoved §f${want - left} $name§a from your Sacks to your inventory.")
    }
    private val FALSE_RULES = listOf(GameRules.ADVANCE_TIME, GameRules.ADVANCE_WEATHER, GameRules.SPAWN_MOBS, GameRules.SPAWN_MONSTERS, GameRules.SPAWN_PHANTOMS, GameRules.SPAWN_PATROLS, GameRules.SPAWN_WANDERING_TRADERS, GameRules.FALL_DAMAGE, GameRules.FIRE_DAMAGE, GameRules.DROWNING_DAMAGE, GameRules.SHOW_DEATH_MESSAGES, GameRules.SHOW_ADVANCEMENT_MESSAGES, GameRules.MOB_GRIEFING, GameRules.TNT_EXPLODES, GameRules.PLAYER_MOVEMENT_CHECK, GameRules.ELYTRA_MOVEMENT_CHECK, GameRules.BLOCK_DROPS, GameRules.ENTITY_DROPS, GameRules.MOB_DROPS, GameRules.SEND_COMMAND_FEEDBACK, GameRules.COMMAND_BLOCK_OUTPUT, GameRules.LOCATOR_BAR)
    private fun rules(s: MinecraftServer) = s.gameRules.run { FALSE_RULES.forEach { set(it, false, s) }; listOf(GameRules.KEEP_INVENTORY, GameRules.IMMEDIATE_RESPAWN).forEach { set(it, true, s) }; listOf(GameRules.RANDOM_TICK_SPEED, GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER, GameRules.RESPAWN_RADIUS).forEach { set(it, 0, s) } }
}

object Lava {
    private const val HIGH_PITCH = -40.7f; private const val VY = 2.25; private const val VY_HIGH = 3.0375; private const val COOLDOWN = 4
    private class Seen(val ns: Long, val inLava: Boolean, val pitch: Float); private val seen: ArrayDeque<Seen> by perPlayer { ArrayDeque() }
    private var bouncedAt by perPlayer { -1000 }; private var hurtAt by perPlayer { -1000 }; private val mpos = BlockPos.MutableBlockPos()
    fun reset() { seen.clear(); bouncedAt = -1000; hurtAt = -1000 }
    fun tick(p: ServerPlayer) {
        if (p.isSpectator || p.isCreative) return reset(); val now = Fight.serverTick; if (p.remainingFireTicks > 0) p.clearFire()
        val nowNs = System.nanoTime(); seen.addLast(Seen(nowNs, inLava(p), p.xRot)); while (seen.size > 40) seen.removeFirst(); if (now % 2 != 0) return
        val half = P3Sim.ping / 2.0; val target = nowNs - (half * 1e6).toLong(); val s = seen.lastOrNull { it.ns <= target } ?: seen.first()
        if (!s.inLava || now - bouncedAt < COOLDOWN + 2 * Math.round(half / 50.0).toInt()) return
        val sinceLast = now - bouncedAt; bouncedAt = now; val vy = if (s.pitch <= HIGH_PITCH) VY_HIGH else VY
        Fight.afterMs(if (half > 0) Fight.pingMs() / 2 else 0.0, "lava bounce") { if (!p.isRemoved) bounce(p, vy, sinceLast) }
    }
    private fun inLava(p: ServerPlayer): Boolean { val l = Sim.level; for (x in Math.floor(p.x - 0.2).toInt()..Math.floor(p.x + 0.2).toInt()) for (y in Math.floor(p.y + 0.4).toInt()..Math.floor(p.y + 1.4).toInt()) for (z in Math.floor(p.z - 0.2).toInt()..Math.floor(p.z + 0.2).toInt()) if (l.getFluidState(mpos.set(x, y, z)).`is`(FluidTags.LAVA)) return true; return false }
    private fun silentChance(sinceLast: Int, sinceHurt: Int) = when { sinceHurt < 10 -> 0.75; sinceLast < 50 -> 0.07; sinceLast < 150 -> 0.16; sinceLast < 200 -> 0.20; sinceLast < 250 -> 0.32; else -> 0.47 }
    private fun bounce(p: ServerPlayer, vy: Double, sinceLast: Int) {
        p.deltaMovement = Vec3(0.0, vy, 0.0); p.syncVelocity = true; p.fallDistance = 0.0; p.clearFire(); val now = Fight.serverTick; if (Random.nextDouble() < silentChance(sinceLast, now - hurtAt)) return; hurtAt = now
        val hurt = { if (!p.isRemoved) { p.connection.send(ClientboundHurtAnimationPacket(p)); Sim.sound(SoundEvents.PLAYER_HURT, 1f, 1f, p.position(), SoundSource.PLAYERS) } }; if (Random.nextDouble() < 0.4) Fight.later(1, "lava hurt") { hurt() } else hurt()
    }
}

object Stats {
    private var from = 1; private var practice = false; private val sections = IntArray(5) { -1 }; private val mine = ConcurrentHashMap<String, Int>(); private val deaths = ConcurrentHashMap<String, Int>()
    private val bestFile get() = File(Minecraft.getInstance().gameDirectory, "config/engineerclient/p3sim-pb.properties"); private val bests: Properties by lazy { Properties().apply { runCatching { bestFile.inputStream().use(::load) } } }; var runStart = -1
    fun reset(from: Int, practice: Boolean = false) { this.from = from; this.practice = practice; sections.fill(-1); mine.clear(); deaths.clear() }
    private fun s(ticks: Int) = "%.2fs".format(Locale.ROOT, ticks / 20.0); fun done(by: String) { mine.merge(by, 1, Int::plus) }; fun deathTick(by: String) { deaths.merge(by, 1, Int::plus) }; fun runTicks() = if (runStart >= 0) Fight.serverTick - runStart else 0
    fun section(s: Int, ticks: Int) { if (s !in 1..4 || sections[s] >= 0) return; sections[s] = ticks; val best = if (practice) "" else best("S$s", ticks); for (p in Sim.players()) Sim.asPlayer(p) { if (P3Sim.showTimes) Sim.note("§fS$s§7 ${s(ticks)}" + if (Sim.isHost(p)) best else "") }; PartyClient.send("sectionTime", ticks) }
    fun best(what: String, ticks: Int): String {
        val key = "$what @ ${P3Plan.skillName()} ${Roles.label(P3Sim.ownClass)}" + if (P3Plan.skill == P3Plan.RANDOM) " ${P3Plan.botMin}-${P3Plan.botMax}s" else ""
        val old = bests.getProperty(key)?.toIntOrNull(); if (old != null && ticks >= old) return " §8PB ${s(old)}"; bests.setProperty(key, ticks.toString())
        runCatching { bestFile.parentFile.mkdirs(); bestFile.outputStream().use { bests.store(it, "ADS personal bests, server ticks") } }; return if (old == null) " §6PB" else " §6§lNEW PB §8(was ${s(old)})"
    }
    fun p3(n: Int) {
        val parts = (1..4).filter { sections[it] >= 0 }.joinToString(" §8|§7 ") { "S$it ${s(sections[it])}" }; val best = if (from == 1 && !practice && P3Sim.showTimesS.value) best("P3", n) else ""; val total = if (from == 1) " §8|§f P3 ${s(n)}" else ""
        for (p in Sim.players()) Sim.asPlayer(p) { if (!P3Sim.showTimes) return@asPlayer; Sim.note("$parts$total" + if (Sim.isHost(p)) best else ""); val name = p.gameProfile.name; Sim.note("You did §f${mine[name] ?: 0}§7 of the jobs; death ticks taken: §f${deaths[name] ?: 0}") }
    }
}