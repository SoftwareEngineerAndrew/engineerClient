package com.engineerclient.p3sim

import com.adm.clickgui.settings.impl.*
import com.adm.features.ModuleManager
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.engineerclient.*
import com.engineerclient.EngineerClient.mc
import com.engineerclient.dungeon.TickTimers
import com.engineerclient.misc.*
import com.engineerclient.mixin.AdsServerLoginAccessor
import com.engineerclient.practice.TermInfo
import com.engineerclient.splits.DungeonSplits
import com.google.common.collect.ImmutableMultimap
import com.google.gson.*
import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.*
import io.netty.buffer.Unpooled
import net.fabricmc.fabric.api.client.networking.v1.*
import net.fabricmc.fabric.api.networking.v1.*
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.*
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.resolver.ServerAddress
import net.minecraft.network.*
import net.minecraft.network.chat.Component
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.network.ServerLoginPacketListenerImpl
import net.minecraft.util.HttpUtil
import java.io.*
import java.net.*
import java.net.http.*
import java.nio.ByteBuffer
import java.nio.file.*
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.*
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal fun jsonObj(s: String): JsonObject? = runCatching { JsonParser.parseString(s).asJsonObject }.getOrNull()
internal fun daemon(name: String, run: () -> Unit) = Thread(run, name).apply { isDaemon = true }.start()
internal fun pumpSocket(name: String, s: Socket, chunkSize: Int, keepGoing: () -> Boolean = { true }, onData: (ByteArray, Int) -> Unit, onDone: () -> Unit) = daemon(name) {
    val buf = ByteArray(chunkSize); try { val inp = s.getInputStream(); while (true) { val n = inp.read(buf); if (n < 0 || !keepGoing()) break; if (n > 0) onData(buf, n) } } catch (_: Exception) {} finally { runCatching { s.close() }; onDone() }
}

object SimNet {
    class Msg(val kind: String, val data: String) : CustomPacketPayload { override fun type() = TYPE }
    val TYPE = CustomPacketPayload.Type<Msg>(Identifier.fromNamespaceAndPath("engineerclient", "p3sim")); private const val MAX = 1 shl 21
    private val CODEC: StreamCodec<RegistryFriendlyByteBuf, Msg> = StreamCodec.of({ b, m -> b.writeUtf(m.kind, 64); b.writeUtf(m.data, MAX) }, { b -> Msg(b.readUtf(64), b.readUtf(MAX)) })
    private val serverSide = HashMap<String, (ServerPlayer, String) -> Unit>(); private val clientSide = HashMap<String, (String) -> Unit>(); private var registered = false
    fun onServer(kind: String, run: (ServerPlayer, String) -> Unit) { serverSide[kind] = run }; fun onClient(kind: String, run: (String) -> Unit) { clientSide[kind] = run }
    private fun registerClientChannel() { if (TYPE.id() !in ClientPlayNetworking.getReceived()) ClientPlayNetworking.registerReceiver(TYPE) { m, _ -> clientSide[m.kind]?.let { EngineerClient.safely("p3sim net ${m.kind}") { it(m.data) } } } }
    fun register() {
        if (registered) return; registered = true; PayloadTypeRegistry.serverboundPlay().register(TYPE, CODEC); PayloadTypeRegistry.clientboundPlay().register(TYPE, CODEC)
        ServerPlayNetworking.registerGlobalReceiver(TYPE) { m, ctx -> val p = ctx.player(); val s = SimServer.server; if (s != null && p.level().server === s) serverSide[m.kind]?.let { run -> EngineerClient.safely("p3sim net ${m.kind}") { Sim.asPlayer(p) { run(p, m.data) } } } }
        ClientPlayConnectionEvents.INIT.register { _, client -> if (client.hasSingleplayerServer()) registerClientChannel() }
        ServerboundPlayChannelEvents.REGISTER.register { _, _, _, ch -> if (TYPE.id() in ch) registerClientChannel() }
    }
    fun send(kind: String, data: String = "") { if (P3Sim.inSim) runCatching { if (ClientPlayNetworking.canSend(TYPE)) ClientPlayNetworking.send(Msg(kind, data)) } }
    fun send(p: ServerPlayer, kind: String, data: String = "") { runCatching { if (ServerPlayNetworking.canSend(p, TYPE)) ServerPlayNetworking.send(p, Msg(kind, data)) } }
    fun sendAll(kind: String, data: String = "") = Sim.players().forEach { send(it, kind, data) }
}

object Players {
    class Profile {
        val vals = ConcurrentHashMap<String, JsonElement>(); @Volatile var clazz: DungeonClass? = null; @Volatile var asked: String? = null
        val files = ConcurrentHashMap<String, String>(); @Volatile var mine: Set<String>? = null; @Volatile var mineFor: String? = null
        val spots = ConcurrentHashMap<String, Spots.Spot>(); @Volatile var order: List<DungeonClass>? = null; @Volatile var stacks: Map<String, DungeonClass> = emptyMap()
    }
    private val profiles = ConcurrentHashMap<UUID, Profile>(); private var hostClassSeen: DungeonClass? = null; @Volatile var joinerClasses: Set<DungeonClass> = emptySet(); private set
    fun profile(p: ServerPlayer): Profile = profiles.getOrPut(p.uuid) { Profile() }; fun forgetFiles(p: ServerPlayer) { HotbarLayout.forget(p.uuid); Loadouts.forget(p.uuid) }
    fun joiner(): Profile? = Sim.acting?.takeIf { !Sim.isHost(it) }?.let { profiles[it.uuid] }
    fun classOf(p: ServerPlayer): DungeonClass = if (Sim.isHost(p)) P3Sim.ownClass else profiles[p.uuid]?.clazz ?: P3Sim.ownClass
    fun playerOf(c: DungeonClass?): ServerPlayer? = c?.let { Sim.players().firstOrNull { hasClass(it) && classOf(it) == c } }
    fun playerClasses(): Set<DungeonClass> = joinerClasses + P3Sim.ownClass; fun isPlayerClass(c: DungeonClass?) = c != null && c in playerClasses()
    fun hasClass(p: ServerPlayer) = Sim.isHost(p) || profiles[p.uuid]?.clazz != null; fun classByName(n: String?) = Party.CLASSES.firstOrNull { it.name == n }
    fun spotOf(p: ServerPlayer, key: String): Spots.Spot? = if (Sim.isHost(p)) P3Plan.customSpot(key) else classOf(p).let { c -> profiles[p.uuid]?.spots?.get("${P3Plan.skill}/${c.name}/$key") ?: P3Plan.defaultSpot(c, key) }
    fun jobsOf(p: ServerPlayer): Set<String> { if (Sim.isHost(p)) return P3Plan.mine(); if (!hasClass(p)) return emptySet(); val c = classOf(p); val prof = profiles[p.uuid]; return prof?.mine?.takeIf { prof.mineFor == "${P3Plan.skill}/$c" } ?: P3Plan.plan().jobsOf[c].orEmpty().toSet() }
    fun isPlayerJob(job: String) = Sim.players().any { job in jobsOf(it) }; fun playerDoing(job: String) = Sim.players().firstOrNull { job in jobsOf(it) }
    fun joined(p: ServerPlayer) { val prof = profile(p); val want = prof.vals["class"]?.let { classByName(it.asString) }; if (prof.clazz == null || prof.clazz in takenBy(p)) prof.clazz = free(p, want); refresh() }
    fun request(p: ServerPlayer, want: DungeonClass?): DungeonClass { val prof = profile(p); val taken = takenBy(p); val got = if (want != null && want !in taken) want else prof.clazz?.takeIf { it !in taken } ?: free(p, want); prof.clazz = got; refresh(); return got }
    fun left(p: ServerPlayer) { profiles[p.uuid]?.clazz = null; refresh(p) }
    private fun takenBy(p: ServerPlayer) = Sim.players().filter { it !== p && hasClass(it) }.map { classOf(it) }.toSet()
    private fun free(p: ServerPlayer, want: DungeonClass?) = takenBy(p).let { t -> want?.takeIf { it !in t } ?: Party.CLASSES.firstOrNull { it !in t } ?: want ?: Party.CLASSES.first() }
    fun refresh(gone: ServerPlayer? = null) { joinerClasses = Sim.players().filter { !Sim.isHost(it) && it !== gone }.mapNotNull { profiles[it.uuid]?.clazz }.toSet() }
    private fun assignAndNotify(p: ServerPlayer, c: DungeonClass, msg: String) {
        if (Sim.isHost(p)) { hostClassSeen = c; P3Sim.classS.index = Party.CLASSES.indexOf(c).coerceAtLeast(0); mc.execute { ModuleManager.saveConfigurations() } } else { profile(p).clazz = c; SimNet.send(p, "set", JsonObject().apply { addProperty("class", c.name) }.toString()) }
        Sim.asPlayer(p) { Sim.note(msg) }
    }
    fun changeClass(p: ServerPlayer, want: DungeonClass) {
        val mine = classOf(p); if (want == mine) return; val holder = playerOf(want)?.takeIf { it !== p }
        if (holder != null) assignAndNotify(holder, mine, "§f${p.gameProfile.name}§7 took the §f${Roles.label(want)}§7: you're the §f${Roles.label(mine)}§7 now.")
        assignAndNotify(p, want, "You're the §f${Roles.label(want)}§7${holder?.let { " (§f${it.gameProfile.name}§7 is the ${Roles.label(mine)} now)" } ?: ""}."); refresh(); Party.rosterChanged(); PartyServer.rosterDirty = true
    }
    fun tick() {
        val now = P3Sim.ownClass; val was = hostClassSeen; hostClassSeen = now; if (was == null || was == now) return
        val holder = Sim.players().firstOrNull { !Sim.isHost(it) && profiles[it.uuid]?.clazz == now } ?: run { Party.rosterChanged(); PartyServer.rosterDirty = true; return }
        assignAndNotify(holder, was, "§f${Sim.hostName}§7 took the §f${Roles.label(now)}§7: you're the §f${Roles.label(was)}§7 now."); refresh(); Party.rosterChanged(); PartyServer.rosterDirty = true
    }
    fun clear() { profiles.clear(); joinerClasses = emptySet(); hostClassSeen = null }
}

object PartySettings {
    class Opt(val key: String, val get: () -> JsonElement, val set: (JsonElement) -> Unit)
    private fun bool(key: String, s: () -> BooleanSetting?) = Opt(key, { JsonPrimitive(s()?.value == true) }, { v -> s()?.let { it.value = v.asBoolean } })
    @Suppress("UNCHECKED_CAST") private fun num(key: String, s: () -> NumberSetting<*>?) = Opt(key, { JsonPrimitive(s()?.value?.toDouble() ?: 0.0) }, { v -> s()?.let { n -> when (n.value) { is Int -> (n as NumberSetting<Int>).value = Math.round(v.asDouble).toInt(); is Float -> (n as NumberSetting<Float>).value = v.asFloat; is Long -> (n as NumberSetting<Long>).value = v.asLong; else -> (n as NumberSetting<Double>).value = v.asDouble } } })
    val SHARED: List<Opt> by lazy { listOf(bool("bots") { P3Sim.botsS }, Opt("deathTicks", { JsonPrimitive(P3Sim.deathTicksS.index) }, { P3Sim.deathTicksS.index = it.asInt }), Opt("terminal", { JsonPrimitive(P3Sim.terminalS.index) }, { P3Sim.terminalS.index = it.asInt }), num("goldorKill") { P3Sim.goldorKillS }, bool("clickLimit") { P3Sim.clickLimitS }, bool("noMelodies") { P3Sim.noMelodiesS }, num("termLuck") { P3Sim.termLuckS }, num("ssLuck") { P3Sim.ssLuckS }, bool("firstClickMelody") { P3Sim.firstClickMelodyS }, bool("debugBots") { P3Sim.debugBotsS }, num("breakerRefill") { P3Sim.breakerRefillS }, num("breakerRegen") { P3Sim.breakerRegenS }, bool("breakerPerma") { P3Sim.breakerPermaS }, bool("realMoves") { P3Sim.realMovesS }, bool("lava") { P3Sim.lavaS }, bool("p3Only") { P3Sim.p3OnlyS }, bool("termsOnly") { P3Sim.termsOnlyS }) }
    val PERSONAL: List<Opt> by lazy { listOf(Opt("class", { JsonPrimitive(P3Sim.ownClass.name) }, { v -> Players.classByName(v.asString)?.let { P3Sim.classS.index = Party.CLASSES.indexOf(it) } }), num("speed") { P3Sim.speedS }, bool("phoenix") { P3Sim.phoenixS }, bool("realMasks") { P3Sim.realMasksS }, Opt("wornMask", { JsonPrimitive(P3Sim.wornMaskS.index) }, { P3Sim.wornMaskS.index = it.asInt }), num("ping") { P3Sim.pingS }, bool("jitter") { P3Sim.jitterS }, num("shortbow") { P3Sim.shortbowCooldownS }, num("hydra") { P3Sim.hydraStartS }, bool("mageAll") { P3Sim.mageAllS }, bool("infinite") { P3Sim.breakerInfiniteS }, bool("terror") { P3Sim.terrorAtTermsS }, bool("blackCat") { P3Sim.blackCatS }, bool("showTimes") { P3Sim.showTimesS }) }
    fun snapshot(opts: List<Opt>) = JsonObject().apply { opts.forEach { runCatching { add(it.key, it.get()) } } }
    fun apply(opts: List<Opt>, o: JsonObject) { opts.forEach { opt -> o.get(opt.key)?.let { v -> runCatching { opt.set(v) } } } }
    fun diff(was: JsonObject?, now: JsonObject) = JsonObject().apply { now.entrySet().forEach { (k, v) -> if (was?.get(k) != v) add(k, v) } }
}

object PartyServer {
    @Volatile var rosterDirty = true; private var lastShared: String? = null; private var lastPlan: String? = null; private val sentRoster = HashMap<UUID, String>(); private var lastPerma = false
    private data class PersonalState(val speed: Int, val phoenix: Boolean, val realMasks: Boolean, val wornMask: Int)
    private val lastPersonal = ConcurrentHashMap<UUID, PersonalState>(); private var lastOrder = ""; private var syncTick = 0; private var lastPhase = ""
    private fun personalOf(p: ServerPlayer) = Sim.asPlayer(p) { PersonalState(P3Sim.speed, P3Sim.phoenix, P3Sim.realMasks, if (Sim.isHost(p)) P3Sim.wornMaskS.index else Players.profile(p).vals["wornMask"]?.asInt ?: -1) }
    fun notePersonal(p: ServerPlayer) { if (SimServer.server?.isSameThread == true) lastPersonal[p.uuid] = personalOf(p) }
    fun register() {
        SimNet.onServer("hello") { p, d -> hello(p, d) }; SimNet.onServer("profile") { p, d -> profile(p, d) }; SimNet.onServer("shared") { p, d -> shared(p, d) }; SimNet.onServer("plan") { p, d -> plan(p, d) }
        SimNet.onServer("act") { p, d -> SimActions.run(p, d) }; SimNet.onServer("hit") { p, d -> SimItems.serverHit(p, d) }; SimNet.onServer("left") { p, d -> SimItems.serverLeftClick(p, d) }; SimNet.onServer("drop") { p, d -> SimItems.serverDrop(p, d == "1") }
    }
    private fun hello(p: ServerPlayer, data: String) {
        lastShared = null; lastPlan = null; sentRoster.remove(p.uuid); rosterDirty = true
        if (!Sim.isHost(p)) {
            val o = jsonObj(data) ?: JsonObject(); val prof = Players.profile(p); val again = prof.clazz != null
            o.getAsJsonObject("files")?.entrySet()?.forEach { (k, v) -> prof.files[k] = v.asString }; Players.forgetFiles(p); o.getAsJsonObject("settings")?.entrySet()?.forEach { (k, v) -> prof.vals[k] = v }
            val want = prof.vals["class"]?.asString?.let(Players::classByName); prof.asked = want?.name; val got = Players.request(p, want); if (want != got) SimNet.send(p, "set", JsonObject().apply { addProperty("class", got.name) }.toString()); Party.rosterChanged()
            if (!again) { Fight.setup(p); BossBar.showTo(p); Sim.everyone { Sim.note("§e${p.gameProfile.name}§7 joined the party as the §f${Roles.label(got)}§7.") }; if (want != null && want != got) Sim.note("${Players.playerOf(want)?.gameProfile?.name ?: "Someone"} plays the ${Roles.label(want)}, so you're the §f${Roles.label(got)}§7. Pick a class in the menu: taking someone's swaps you."); if (Fight.phase != null) Sim.note("The run is under way: §fRestart§7 (menu or keybind) to play it from the start together.") }
        }
        SimNet.send(p, "shared", PartySettings.snapshot(PartySettings.SHARED).toString()); SimNet.send(p, "planShared", P3Plan.sharedJson().toString()); roster(p, force = true); SimNet.send(p, "phase", phaseName())
    }
    private fun profile(p: ServerPlayer, data: String) {
        if (Sim.isHost(p)) return; val o = jsonObj(data) ?: return; val prof = Players.profile(p)
        o.getAsJsonObject("files")?.let { f -> f.entrySet().forEach { (k, v) -> prof.files[k] = v.asString }; Players.forgetFiles(p) }; o.getAsJsonObject("settings")?.entrySet()?.forEach { (k, v) -> prof.vals[k] = v }
        val want = o.getAsJsonObject("settings")?.get("class")?.asString?.let(Players::classByName); if (prof.clazz == null) return; if (want != null && want != prof.clazz && want.name != prof.asked) Players.changeClass(p, want); prof.asked = want?.name
    }
    private fun shared(p: ServerPlayer, data: String) { if (Sim.isHost(p)) return; val o = jsonObj(data) ?: return; mc.execute { PartySettings.apply(PartySettings.SHARED, o); ModuleManager.saveConfigurations() }; o.keySet().joinToString(", ").takeIf { it.isNotEmpty() }?.let { what -> Sim.everyone { Sim.note("§f${p.gameProfile.name}§7 changed: $what") } } }
    private fun plan(p: ServerPlayer, data: String) {
        if (Sim.isHost(p)) return; val o = jsonObj(data) ?: return; val prof = Players.profile(p)
        o.getAsJsonArray("mine")?.let { a -> prof.mine = a.map { it.asString }.toSet(); prof.mineFor = o.get("mineFor")?.asString }
        o.getAsJsonArray("order")?.let { a -> prof.order = a.mapNotNull { Players.classByName(it.asString) } }
        o.getAsJsonObject("stacks")?.let { st -> prof.stacks = st.entrySet().mapNotNull { (k, v) -> Players.classByName(v.asString)?.let { k to it } }.toMap() }
        o.getAsJsonObject("spots")?.let { sp -> prof.spots.clear(); sp.entrySet().forEach { (k, v) -> v.asJsonArray.takeIf { it.size() >= 5 }?.let { a -> prof.spots[k] = Spots.Spot(k, a[0].asDouble, a[1].asDouble, a[2].asDouble, a[3].asFloat, a[4].asFloat) } } }
        o.getAsJsonObject("shared")?.let { sh -> mc.execute { P3Plan.applyShared(sh, save = true) } }
    }
    private fun phaseName() = when (Fight.phase) { null -> ""; is P1Maxor -> "P1"; is P2Storm -> "P2"; is P4Necron -> "P4"; else -> "P3" }
    fun tick() {
        val players = Sim.players(); Players.tick(); Players.refresh(); val poll = ++syncTick % 5 == 0
        if (poll && players.size > 1) { val joiners = players.filter { !Sim.isHost(it) }; if (joiners.isNotEmpty()) { val sh = PartySettings.snapshot(PartySettings.SHARED).toString(); if (sh != lastShared) { lastShared = sh; joiners.forEach { SimNet.send(it, "shared", sh) } }; val pl = P3Plan.sharedJson().toString(); if (pl != lastPlan) { lastPlan = pl; joiners.forEach { SimNet.send(it, "planShared", pl) } } } }
        phaseName().let { ph -> if (ph != lastPhase) { lastPhase = ph; SimNet.sendAll("phase", ph) } }; P3Sim.breakerPerma.let { perma -> if (lastPerma && !perma) Sim.forEachPlayer { SimItems.unPerma() }; lastPerma = perma }
        for (p in players) Sim.asPlayer(p) { val now = personalOf(p); val was = lastPersonal.put(p.uuid, now); if (was != null && was != now) { if (was.speed != now.speed || was.phoenix != now.phoenix) Fight.applySpeed(p); if ((was.realMasks != now.realMasks || was.wornMask != now.wornMask) && !Masks.ghost) Masks.equip(p) } }
        if (poll) players.joinToString { p -> Party.mates(p).joinToString { it.name } }.let { if (it != lastOrder) { lastOrder = it; rosterDirty = true } }
        if (rosterDirty || Fight.serverTick % 20 == 0) { rosterDirty = false; players.forEach { roster(it) } }
    }
    private fun roster(p: ServerPlayer, force: Boolean = false) {
        val a = JsonArray().apply { for (m in Party.mates(p)) add(JsonObject().apply { addProperty("n", m.name); addProperty("c", m.clazz.name); addProperty("p", m.player != null) }) }
        val s = JsonObject().apply { addProperty("me", Players.classOf(p).name); addProperty("in", Players.hasClass(p)); add("team", a); addProperty("party", Sim.players().size > 1) }.toString()
        if (force || sentRoster[p.uuid] != s) { sentRoster[p.uuid] = s; SimNet.send(p, "roster", s) }
    }
    fun left(p: ServerPlayer) { sentRoster.remove(p.uuid); lastPersonal.remove(p.uuid); rosterDirty = true }; fun reset() { lastShared = null; lastPlan = null; sentRoster.clear(); lastPersonal.clear(); rosterDirty = true; lastPhase = "" }
}

object PartyClient {
    class Mate(val name: String, val clazz: DungeonClass, val player: Boolean)
    @Volatile var me: DungeonClass? = null; private set; @Volatile var team: List<Mate> = emptyList(); private set; @Volatile var party = false; private set; @Volatile var phase = ""; private set
    private var helloSent = false; private var lastProfile: String? = null; private var lastShared: JsonObject? = null; private var lastPlan: String? = null; private var ownShared: JsonObject? = null; private var gotShared = false
    private var helloTicks = 0; private var pollTicks = 0; private var restoredOwn = false; val joiner: Boolean get() = P3Sim.inSim && !P3Sim.localSim
    private val ownFile get() = File(mc.gameDirectory, "config/engineerclient/p3sim-own-settings.json")

    fun register() {
        SimNet.onClient("shared") { data -> if (!joiner) return@onClient; val o = JsonParser.parseString(data).asJsonObject; if (!gotShared) { gotShared = true; ownShared = PartySettings.snapshot(PartySettings.SHARED).also { keepOwn(it) } }; PartySettings.apply(PartySettings.SHARED, o); lastShared = PartySettings.snapshot(PartySettings.SHARED) }
        SimNet.onClient("planShared") { data -> if (joiner) P3Plan.receiveShared(JsonParser.parseString(data).asJsonObject) }
        SimNet.onClient("set") { data -> PartySettings.apply(PartySettings.PERSONAL, JsonParser.parseString(data).asJsonObject); lastProfile = null; ModuleManager.saveConfigurations() }
        SimNet.onClient("roster") { data -> val o = JsonParser.parseString(data).asJsonObject; me = if (o.get("in")?.asBoolean != false) Players.classByName(o.get("me")?.asString) else null; team = o.getAsJsonArray("team").mapNotNull { e -> val m = e.asJsonObject; Players.classByName(m.get("c").asString)?.let { Mate(m.get("n").asString, it, m.get("p").asBoolean) } }; party = o.get("party")?.asBoolean == true }
        SimNet.onClient("phase") { phase = it }; SimNet.onClient("fx") { fx(it) }; SimNet.onClient("say") { EngineerClient.msg(it) }
        SimNet.onClient("file") { data -> jsonObj(data)?.let { o -> PlayerFiles.writeLocal(o.get("name").asString, o.get("text").asString); HotbarLayout.forgetLocal(); Loadouts.forgetLocal() } }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ -> mc.execute { left() } }
    }
    private fun restoreOwn() { restoredOwn = true; EngineerClient.safely("p3sim own settings restore") { if (!ownFile.exists()) return@safely; runCatching { PartySettings.apply(PartySettings.SHARED, JsonParser.parseString(ownFile.readText()).asJsonObject) }; ModuleManager.saveConfigurations(); dropOwn() } }
    private fun keepOwn(o: JsonObject) = EngineerClient.safely("p3sim own settings keep") { DiskWrites.write { ownFile.parentFile.mkdirs(); ownFile.writeText(o.toString()) } }
    private fun dropOwn() = DiskWrites.write { ownFile.delete() }
    private fun fx(what: String) {
        val o = jsonObj(what) ?: return; val n = o.get("n")?.asInt ?: 0
        when (o.get("fx")?.asString) {
            "splitsStart" -> o.get("split")?.asString?.let { sp -> EngineerClient.safely("p3sim splits") { DungeonSplits.simStart(sp, n) }; EngineerClient.safely("p3sim arrows device") { Fight.resetArrowsDevice() } }
            "splitsStop" -> { EngineerClient.safely("p3sim splits stop") { DungeonSplits.simStop() }; EngineerClient.safely("p3sim arrows device") { Fight.resetArrowsDevice() }; EngineerClient.safely("p3sim tick timers stop") { TickTimers.stopAll() } }
            "masksReset" -> EngineerClient.safely("p3sim masks") { MasksUsed.resetTimers() }; "arrowsReset" -> EngineerClient.safely("p3sim arrows device") { Fight.resetArrowsDevice() }
            "termStart" -> EngineerClient.safely("p3sim term info") { TermInfo.simStart(n) }; "termClear" -> EngineerClient.safely("p3sim term info") { TermInfo.simClearTime() }; "sectionTime" -> EngineerClient.safely("p3sim term info") { TermInfo.simSectionTime(n) }
        }
    }
    fun send(fx: String, n: Int = 0, split: String? = null, to: ServerPlayer? = null) { val o = JsonObject().apply { addProperty("fx", fx); addProperty("n", n); split?.let { addProperty("split", it) } }.toString(); if (to != null) SimNet.send(to, "fx", o) else SimNet.sendAll("fx", o) }
    fun tick() {
        if (!restoredOwn && !P3Sim.inSim) restoreOwn(); if (!P3Sim.inSim || mc.player == null) { if (helloSent) left(); return }
        if (!helloSent) { helloSent = true; lastProfile = if (joiner) profileJson(false) else null; SimNet.send("hello", if (joiner) profileJson(true) else "{}"); if (joiner) sendPlan(force = true); helloTicks = 0; pollTicks = 0; return }
        if (me == null && ++helloTicks % 100 == 0) { SimNet.send("hello", if (joiner) profileJson(true) else "{}"); if (joiner) sendPlan(force = true) }
        if (!joiner || (lastProfile != null && ++pollTicks % 5 != 0)) return; val prof = profileJson(false); if (prof != lastProfile) { lastProfile = prof; SimNet.send("profile", prof) }
        if (gotShared) { val now = PartySettings.snapshot(PartySettings.SHARED); val d = PartySettings.diff(lastShared, now); if (d.size() > 0) { lastShared = now; SimNet.send("shared", d.toString()) }; sendPlan() }
    }
    private fun profileJson(withFiles: Boolean) = JsonObject().apply { add("settings", PartySettings.snapshot(PartySettings.PERSONAL)); if (withFiles) add("files", JsonObject().apply { PlayerFiles.NAMES.forEach { n -> PlayerFiles.readLocal(n)?.let { addProperty(n, it) } } }) }.toString()
    private fun sendPlan(force: Boolean = false) { val j = P3Plan.partyJson().toString(); if (force || j != lastPlan) { lastPlan = j; SimNet.send("plan", j) } }
    private fun left() { if (gotShared) ownShared?.let { PartySettings.apply(PartySettings.SHARED, it); EngineerClient.safely("p3sim own settings back") { ModuleManager.saveConfigurations() }; dropOwn() }; if (helloSent && !P3Sim.localSim) P3Plan.leaveParty(); helloSent = false; gotShared = false; ownShared = null; lastShared = null; lastProfile = null; lastPlan = null; team = emptyList(); me = null; party = false; phase = "" }
}

object PlayerFiles {
    const val HOTBAR = "p3sim-hotbar.json"; const val LOADOUTS = "p3sim-loadouts.json"; val NAMES = listOf(HOTBAR, LOADOUTS); private val setAside = HashSet<String>()
    private fun file(name: String) = File(Minecraft.getInstance().gameDirectory, "config/engineerclient/$name")
    fun readLocal(name: String) = runCatching { file(name).takeIf { it.exists() }?.readText() }.getOrNull()
    fun writeLocal(name: String, text: String) { if (name in NAMES) EngineerClient.safely("p3sim file $name") { writeAtomic(file(name), text) } }
    fun setAsideLocal(name: String) { if (owner() == null) setAside(file(name)) }
    fun setAside(f: File) { if (f.exists() && setAside.add(f.path)) runCatching { f.copyTo(File("${f.path}.corrupt"), overwrite = true) }.onSuccess { EngineerClient.logger.warn("[ec] p3sim: ${f.name} couldn't be read, kept as ${it.name}") } }
    fun writeAtomic(f: File, text: String) { f.parentFile.mkdirs(); val tmp = File("${f.path}.tmp"); tmp.writeText(text); try { Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) } catch (_: AtomicMoveNotSupportedException) { Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING) } }
    fun read(name: String) = Sim.acting?.takeIf { !Sim.isHost(it) }?.let { Players.profile(it).files[name] } ?: readLocal(name)
    fun write(name: String, text: String) { val p = Sim.acting?.takeIf { !Sim.isHost(it) } ?: return writeLocal(name, text); Players.profile(p).files[name] = text; SimNet.send(p, "file", JsonObject().apply { addProperty("name", name); addProperty("text", text) }.toString()) }
    fun owner(): UUID? = Sim.acting?.takeIf { !Sim.isHost(it) }?.uuid
}

object SimActions {
    fun send(action: String, vararg args: Pair<String, Any?>) = SimNet.send("act", JsonObject().apply { addProperty("a", action); for ((k, v) in args) when (v) { null -> {}; is Number -> addProperty(k, v); is Boolean -> addProperty(k, v); else -> addProperty(k, v.toString()) } }.toString())
    fun run(p: ServerPlayer, data: String) {
        val o = jsonObj(data) ?: return
        fun s(k: String) = o.get(k)?.takeIf { !it.isJsonNull }?.asString
        fun d(k: String) = o.get(k)?.takeIf { !it.isJsonNull }?.asDouble
        val b = { k: String -> o.get(k)?.takeIf { !it.isJsonNull }?.asBoolean == true }; val who = p.gameProfile.name; val host = Sim.isHost(p)
        fun hostOnly(fn: () -> Unit) { if (host) fn() else Sim.note("Practice is the host's: their start, jobs and checkpoints.") }
        when (s("a")) {
            "start" -> { val what = runCatching { Fight.Start.valueOf(s("what") ?: "P3") }.getOrNull() ?: return; if (!host) Sim.everyone { Sim.note("§f$who§7 started §f${what.label}§7.") }; Fight.start(what) }
            "restart" -> if (Practice.active) hostOnly { Practice.restart() } else { if (!host) Sim.everyone { Sim.note("§f$who§7 restarted.") }; Fight.start(Fight.lastStart) }
            "practiceRestart" -> hostOnly { Practice.restart() }; "stop" -> { if (!host) Sim.everyone { Sim.note("§f$who§7 stopped the run.") }; Fight.end() }
            "tp" -> { if (host) GhostCapture.invalidate("a menu teleport"); Sim.tp(p, d("x") ?: return, d("y") ?: return, d("z") ?: return, d("yaw")?.toFloat(), d("pitch")?.toFloat()) }
            "hotbarSave" -> Sim.chat("§8[§6ADS§8] " + HotbarLayout.save(p, b("p3"))); "hotbarReset" -> { Sim.chat("§8[§6ADS§8] " + HotbarLayout.reset(b("p3"))); SimItems.giveHotbar(p, b("p3"), start = true) }
            "resetItems" -> { HotbarLayout.dropLive(b("p3")); SimItems.giveHotbar(p, b("p3"), start = true) }; "practiceCustom" -> hostOnly { Practice.startCustom() }; "practicePreset" -> { val n = s("name") ?: return; hostOnly { Practice.startPreset(n) } }
        }
    }
}

object P3Party {
    private const val RELAY = "wss://undonecoffee.com/p3sim/api"; private const val CHUNK = 32 * 1024; private const val PARTY_NAME = "ADS party"
    @JvmStatic @Volatile var loopbackOnly = false; private set; private val version by lazy { FabricLoader.getInstance().getModContainer("engineerclient").map { it.metadata.version.friendlyString }.orElse("?").substringBefore('+').substringBefore('-') }
    private val http by lazy { HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(10)).build() }
    private class Host(val port: Int) { @Volatile var ws: WebSocket? = null; @Volatile var code: String? = null; val sockets = ConcurrentHashMap<Int, Socket>(); val lock = Any() }
    @Volatile private var host: Host? = null; val hosting get() = host != null; val joined get() = !mc.hasSingleplayerServer() && (mc.currentServer?.name?.startsWith(PARTY_NAME) == true || AdsServer.inHostsSim); val code get() = host?.code
    fun players(): List<String> = runCatching { SimServer.server?.playerList?.players?.map { it.gameProfile.name }.orEmpty() }.getOrDefault(emptyList())
    fun host() {
        if (host != null) return; val server = mc.singleplayerServer?.takeIf { SimServer.isSim(it) } ?: return; loopbackOnly = true; val port = if (server.isPublished) server.port else HttpUtil.getAvailablePort()
        if (!server.isPublished && !server.publishServer(MinecraftServer.MultiplayerScope.LAN, false, port)) { loopbackOnly = false; EngineerClient.msg("§cCouldn't open your sim to a party."); return }
        val h = Host(port); host = h
        connect("$RELAY/host?v=${enc(version)}", { onHostText(h, it) }, { b -> if (b.isNotEmpty()) h.sockets[b[0].toInt() and 0xff]?.let { s -> runCatching { s.getOutputStream().write(b, 1, b.size - 1) }.onFailure { runCatching { s.close() } } } },
            { why -> if (host === h) { EngineerClient.msg("§cThe party closed${why?.let { ": $it" } ?: ""}."); mc.execute { stopHosting() } } }).whenComplete { ws, err -> if (err != null) { EngineerClient.msg("§cCouldn't reach the party relay: ${err.cause?.message ?: err.message}"); mc.execute { stopHosting() } } else h.ws = ws }
    }
    private fun onHostText(h: Host, text: String) {
        val m = jsonObj(text) ?: return
        when (m.get("t")?.asString) {
            "code" -> { h.code = m.get("code").asString; EngineerClient.msg("§7Party code: §b§l${h.code}§7") }
            "open" -> {
                val id = m.get("id").asInt; val s = runCatching { Socket(InetAddress.getLoopbackAddress(), h.port).apply { tcpNoDelay = true } }.getOrElse { send(h.lock) { h.ws?.sendText("""{"t":"close","id":$id}""", true)?.get(10, TimeUnit.SECONDS) }; return }
                h.sockets[id] = s; pumpSocket("p3party-host-$id", s, CHUNK, onData = { buf, n -> send(h.lock) { h.ws?.sendBinary(ByteBuffer.wrap(ByteArray(n + 1).apply { this[0] = id.toByte(); System.arraycopy(buf, 0, this, 1, n) }), true)?.get(30, TimeUnit.SECONDS) } }) { if (h.sockets.remove(id, s)) send(h.lock) { h.ws?.sendText("""{"t":"close","id":$id}""", true)?.get(10, TimeUnit.SECONDS) } }
            }
            "close" -> h.sockets.remove(m.get("id").asInt)?.let { runCatching { it.close() } }
        }
    }
    private inline fun send(lock: Any, block: () -> Unit) = synchronized(lock) { runCatching(block) }
    fun stopHosting(unpublish: Boolean = true) { val h = host ?: return; host = null; h.sockets.values.forEach { runCatching { it.close() } }; h.sockets.clear(); runCatching { h.ws?.sendClose(WebSocket.NORMAL_CLOSURE, "closed") }; runCatching { h.ws?.abort() }; if (unpublish) mc.singleplayerServer?.let { s -> if (SimServer.isSim(s) && s.isPublished) runCatching { s.unpublishServer() } }; loopbackOnly = false }
    fun join(code: String, asVersion: String = version) {
        val c = code.trim().uppercase(); if (!Regex("[A-HJ-NP-Z2-9]{4}").matches(c)) { EngineerClient.msg("§cA party code is 4 letters and numbers."); return }; if (host != null) { EngineerClient.msg("§cClose your own party first."); return }
        val local = ServerSocket(0, 1, InetAddress.getLoopbackAddress()); val sock = CompletableFuture<Socket>(); val lock = Any(); var wsRef: WebSocket? = null
        connect("$RELAY/join/$c?v=${enc(asVersion)}", { t ->
            val m = jsonObj(t)
            when (m?.get("t")?.asString) {
                "error" -> { runCatching { local.close() }; val msg = m.get("msg").asString; val theirs = Regex("host has (?:EngineerClient|ADM) (\\S+?),").find(msg)?.groupValues?.get(1); if (theirs != null && theirs != asVersion && theirs.substringBefore('+').substringBefore('-') == version) mc.execute { join(c, theirs) } else EngineerClient.msg("§c$msg") }
                "ok" -> {
                    daemon("p3party-accept") { val s = runCatching { local.soTimeout = 30_000; local.accept().apply { tcpNoDelay = true } }.getOrNull(); runCatching { local.close() }; if (s == null) { runCatching { wsRef?.abort() }; return@daemon }; sock.complete(s); pumpSocket("p3party-join", s, CHUNK, onData = { buf, n -> send(lock) { wsRef?.sendBinary(ByteBuffer.wrap(buf, 0, n), true)?.get(30, TimeUnit.SECONDS) } }) { runCatching { wsRef?.sendClose(WebSocket.NORMAL_CLOSURE, "left") } } }
                    mc.execute { if (mc.level != null) mc.disconnectFromWorld(Component.literal("Joining party $c")); ConnectScreen.startConnecting(TitleScreen(), mc, ServerAddress("127.0.0.1", local.localPort), ServerData("$PARTY_NAME $c", "127.0.0.1:${local.localPort}", ServerData.Type.OTHER), false, null) }
                }
            }
        }, { b -> runCatching { sock.get(30, TimeUnit.SECONDS).getOutputStream().write(b) } }, { runCatching { local.close() }; if (sock.isDone) runCatching { sock.get().close() } })
            .whenComplete { ws, err -> if (err != null) { runCatching { local.close() }; EngineerClient.msg("§cCouldn't reach the party relay: ${err.cause?.message ?: err.message}") } else wsRef = ws }
    }
    private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8)
    private fun connect(url: String, onText: (String) -> Unit, onBinary: (ByteArray) -> Unit, onClose: (String?) -> Unit) =
        http.newWebSocketBuilder().buildAsync(URI.create(url), object : WebSocket.Listener {
            private val text = StringBuilder(); private val bin = ByteArrayOutputStream(); private var closed = false
            private fun close(why: String?) { if (!closed) { closed = true; EngineerClient.safely("p3party close") { onClose(why) } } }
            override fun onText(ws: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? { text.append(data); if (last) { val t = text.toString(); text.setLength(0); EngineerClient.safely("p3party text") { onText(t) } }; ws.request(1); return null }
            override fun onBinary(ws: WebSocket, data: ByteBuffer, last: Boolean): CompletionStage<*>? { val a = ByteArray(data.remaining()); data.get(a); bin.write(a); if (last) { val b = bin.toByteArray(); bin.reset(); EngineerClient.safely("p3party bytes") { onBinary(b) } }; ws.request(1); return null }
            override fun onClose(ws: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? { close(reason.takeIf { it.isNotBlank() && it != "bye" }); return null }; override fun onError(ws: WebSocket, error: Throwable) { close(error.message) }
        })
}

object AdsServer {
    private const val DEFAULT_PROXY = "127.0.0.1:25570"; private const val FORWARDING_ASK = 4; private const val MAX_FRAME = 1 shl 20; private val PLAYER_INFO = Identifier.fromNamespaceAndPath("velocity", "player_info")
    private const val HELLO = 1; private const val CHALLENGE = 2; private const val JOINED = 3; private const val WELCOME = 4; private const val OPEN = 5; private const val DATA = 6; private const val CLOSE = 7; private const val INFO = 8; private const val PING = 9; private const val ERROR = 10
    private class Host(val port: Int) { @Volatile var socket: Socket? = null; @Volatile var out: DataOutputStream? = null; @Volatile var secret: ByteArray? = null; @Volatile var closed = false; val streams = ConcurrentHashMap<Int, Socket>() }
    @Volatile private var host: Host? = null; @JvmStatic val active: Boolean get() = host != null; val listed: Boolean get() = host?.secret != null; @Volatile var inHostsSim = false; private set
    private fun proxyAddress() = runCatching { mc.gameDirectory.toPath().resolve("config/engineerclient/ads-server.txt").takeIf { Files.exists(it) }?.let { Files.readAllLines(it).firstOrNull { l -> l.isNotBlank() }?.trim() } }.getOrNull() ?: DEFAULT_PROXY
    private val version by lazy { FabricLoader.getInstance().getModContainer("engineerclient").map { it.metadata.version.friendlyString }.orElse("?") }
    fun start() {
        if (host != null) return; if (P3Party.hosting) return EngineerClient.msg("§cClose your party first."); val server = mc.singleplayerServer ?: return; if (!SimServer.isSim(server)) return
        val port = if (server.isPublished) server.port else HttpUtil.getAvailablePort(); val h = Host(port); host = h
        if (!server.isPublished && !server.publishServer(MinecraftServer.MultiplayerScope.LAN, false, port)) { host = null; return EngineerClient.msg("§cCouldn't open your sim for the server.") }
        EngineerClient.msg("§7Connecting to the ADS server..."); daemon("ads-server") { run(h) }; daemon("ads-server-info") { heartbeat(h) }
    }
    fun stop(unpublish: Boolean = true) { val h = host ?: return; host = null; h.closed = true; h.streams.values.forEach { runCatching { it.close() } }; h.streams.clear(); runCatching { h.socket?.close() }; if (unpublish) mc.singleplayerServer?.let { s -> if (SimServer.isSim(s) && s.isPublished) runCatching { s.unpublishServer() } } }
    private fun send(h: Host, type: Int, body: ByteArray = ByteArray(0)) = h.out?.let { out -> synchronized(out) { out.writeInt(body.size + 1); out.writeByte(type); out.write(body); out.flush() } }
    private fun sendId(h: Host, type: Int, id: Int, data: ByteArray? = null, n: Int = 0) = h.out?.let { out -> synchronized(out) { out.writeInt(n + 3); out.writeByte(type); out.writeShort(id); if (n > 0) out.write(data!!, 0, n); out.flush() } }
    private fun run(h: Host) {
        var why: String? = null
        try {
            val addr = proxyAddress(); val s = Socket().apply { connect(InetSocketAddress(addr.substringBeforeLast(':'), addr.substringAfterLast(':').toInt()), 10_000); tcpNoDelay = true; soTimeout = 45_000 }; h.socket = s; if (h.closed) return
            h.out = DataOutputStream(BufferedOutputStream(s.getOutputStream(), 65536)); val inp = DataInputStream(BufferedInputStream(s.getInputStream(), 65536)); val user = mc.user
            send(h, HELLO, JsonObject().apply { addProperty("v", 1); addProperty("name", user.name); addProperty("uuid", user.profileId.toString()); addProperty("mod", version) }.toString().toByteArray())
            while (!h.closed) {
                val n = inp.readInt(); require(n in 1..MAX_FRAME) { "bad frame length $n" }; val type = inp.readUnsignedByte(); val body = ByteArray(n - 1); inp.readFully(body)
                when (type) {
                    CHALLENGE -> { mc.services().sessionService().joinServer(user.profileId, user.accessToken, JsonParser.parseString(String(body)).asJsonObject["serverId"].asString); send(h, JOINED) }
                    WELCOME -> { h.secret = JsonParser.parseString(String(body)).asJsonObject["secret"].asString.toByteArray(); EngineerClient.msg("§aYour sim is listed on the ADS server.") }
                    OPEN -> open(h, sid(body)); DATA -> h.streams[sid(body)]?.let { st -> runCatching { st.getOutputStream().write(body, 2, body.size - 2) }.onFailure { closeStream(h, sid(body), st) } }
                    CLOSE -> h.streams.remove(sid(body))?.let { runCatching { it.close() } }; PING -> send(h, PING); ERROR -> { why = String(body); break }
                }
            }
        } catch (e: Exception) { if (why == null && !h.closed) why = e.message ?: e.javaClass.simpleName } finally { runCatching { h.socket?.close() }; if (host === h) { EngineerClient.msg("§cOff the ADS server${why?.let { ": $it" } ?: ""}."); mc.execute { if (host === h) stop() } } }
    }
    private fun sid(b: ByteArray) = ((b[0].toInt() and 0xff) shl 8) or (b[1].toInt() and 0xff)
    private fun closeStream(h: Host, id: Int, s: Socket) { runCatching { s.close() }; if (h.streams.remove(id, s)) runCatching { sendId(h, CLOSE, id) } }
    private fun open(h: Host, id: Int) { val s = runCatching { Socket(InetAddress.getLoopbackAddress(), h.port).apply { tcpNoDelay = true } }.getOrElse { sendId(h, CLOSE, id); return }; h.streams.put(id, s)?.let { runCatching { it.close() } }; pumpSocket("ads-server-$id", s, 32768, { h.streams[id] === s }, { buf, n -> sendId(h, DATA, id, buf, n) }) { closeStream(h, id, s) } }
    private fun heartbeat(h: Host) { var last = ""; var tick = 0; while (!h.closed) { Thread.sleep(3000); if (h.secret == null) continue; val info = JsonObject().apply { addProperty("what", "ADS"); add("players", JsonArray().apply { P3Party.players().forEach(::add) }); addProperty("max", 5) }.toString(); runCatching { if (info != last) { send(h, INFO, info.toByteArray()); last = info } else if (++tick % 5 == 0) send(h, PING) } } }
    @JvmStatic fun forwards(server: MinecraftServer) = host != null && SimServer.isSim(server)
    private fun proxied(server: MinecraftServer, handler: ServerLoginPacketListenerImpl) = forwards(server) && !(handler as AdsServerLoginAccessor).`ec$connection`().isMemoryConnection
    fun register() {
        SimNet.onClient("adsHello") { inHostsSim = true }; ClientPlayConnectionEvents.JOIN.register { _, _, _ -> inHostsSim = false }; ClientPlayConnectionEvents.DISCONNECT.register { _, _ -> inHostsSim = false }
        ServerPlayConnectionEvents.JOIN.register { h, _, s -> if (forwards(s) && h.player.uuid != s.singleplayerProfile?.id()) SimNet.send(h.player, "adsHello") }
        ClientboundPlayChannelEvents.REGISTER.register { h, _, s, ch -> if (SimNet.TYPE.id() in ch && forwards(s) && h.player.uuid != s.singleplayerProfile?.id()) SimNet.send(h.player, "adsHello") }
        ServerLoginConnectionEvents.QUERY_START.register { h, s, sender, _ -> if (proxied(s, h)) sender.sendPacket(PLAYER_INFO, FriendlyByteBuf(Unpooled.wrappedBuffer(byteArrayOf(FORWARDING_ASK.toByte())))) }
        ServerLoginNetworking.registerGlobalReceiver(PLAYER_INFO) { s, h, ok, buf, sync, _ ->
            if (!proxied(s, h)) return@registerGlobalReceiver; if (!ok) return@registerGlobalReceiver h.disconnect(Component.literal("Join this sim through the ADS server."))
            val profile = runCatching { forwarded(buf) }.getOrElse { EngineerClient.logger.warn("[ads] proxied login refused: ${it.message}"); return@registerGlobalReceiver h.disconnect(Component.literal("Couldn't check your login with the ADS server.")) }
            if (profile.id() == s.singleplayerProfile?.id()) return@registerGlobalReceiver h.disconnect(Component.literal("That's the host's own account."))
            sync.waitFor(s.submit { (h as AdsServerLoginAccessor).`ec$setAuthenticatedProfile`(profile) })
        }
    }
    private fun forwarded(buf: FriendlyByteBuf): GameProfile {
        val secret = host?.secret ?: error("not listed yet"); val sig = ByteArray(32).also { buf.readBytes(it) }; val data = ByteArray(buf.readableBytes()).also { buf.getBytes(buf.readerIndex(), it) }
        if (!MessageDigest.isEqual(sig, Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret, "HmacSHA256")) }.doFinal(data))) error("bad signature")
        val v = buf.readVarInt(); if (v != 1 && v != FORWARDING_ASK) error("forwarding version $v"); buf.readUtf(Short.MAX_VALUE.toInt()); val uuid = buf.readUUID(); val name = buf.readUtf(16); val props = ImmutableMultimap.builder<String, Property>()
        repeat(buf.readVarInt()) { val k = buf.readUtf(Short.MAX_VALUE.toInt()); props.put(k, Property(k, buf.readUtf(Short.MAX_VALUE.toInt()), if (buf.readBoolean()) buf.readUtf(Short.MAX_VALUE.toInt()) else null)) }; return GameProfile(uuid, name, PropertyMap(props.build()))
    }
}
