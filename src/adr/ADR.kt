package com.engineerclient.adr

import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.*
import com.engineerclient.EngineerClient
import com.engineerclient.cleargallery.ClearStore
import com.engineerclient.mixin.ContainerScreenAccessor
import com.google.gson.*
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.screen.v1.*
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.*
import net.minecraft.network.protocol.game.*
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.BossEvent
import net.minecraft.world.entity.PositionMoveRotation
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.chunk.status.ChunkStatus
import java.io.*
import java.math.*
import java.net.URI
import java.net.http.*
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse.BodyHandlers
import java.nio.file.*
import java.security.*
import java.time.Duration
import java.util.*
import java.util.concurrent.*
import java.util.zip.*

object AdrCodec {
    val HTTP: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build()
    val adrDir: Path get() = EngineerClient.mc.gameDirectory.toPath().resolve("config/engineerclient/adr")
    val KIND_RE = Regex(""""k":"(\w+)""""); val HEAD_RE = Regex("""^\{"k":"(\w+)","t":(\d+)""")
    val ID_RE = Regex(""""id":(-?\d+)"""); val ROW_ID_RE = Regex("""\[(-?\d+),""")
    val FORMAT_CODES = Regex("§."); val DYE_RE = Regex("#[0-9a-f]{6}")
    private val POW10 = longArrayOf(1, 10, 100, 1000, 10000); private val NUMBER_RE = Regex("-?(?:0|[1-9]\\d*)(?:\\.\\d+)?(?:[eE][+-]?\\d+)?"); private const val MAX_SAFE = 1L shl 53

    fun kindOf(line: String): String? = KIND_RE.find(line.take(24))?.groupValues?.get(1)
    fun req(url: String, timeoutSec: Long = 30): HttpRequest.Builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(timeoutSec))
    fun gzipReader(path: Path): BufferedReader = BufferedReader(InputStreamReader(GZIPInputStream(Files.newInputStream(path)), Charsets.UTF_8))
    fun atomicWrite(path: Path, write: (Path) -> Unit) {
        path.parent?.let { Files.createDirectories(it) }; val tmp = path.resolveSibling("${path.fileName}.tmp"); write(tmp)
        try { Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) } catch (_: Exception) { Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING) }
    }
    fun jsonStr(sb: StringBuilder, s: String): StringBuilder {
        sb.append('"'); var i = 0; val n = s.length
        while (i < n) {
            val ch = s[i]
            when {
                ch == '"' -> sb.append("\\\""); ch == '\\' -> sb.append("\\\\"); ch == '\n' -> sb.append("\\n"); ch == '\r' -> sb.append("\\r"); ch == '\t' -> sb.append("\\t")
                ch < ' ' || ch == '\u2028' || ch == '\u2029' || ch == '\u007f' -> hex(sb, ch)
                Character.isHighSurrogate(ch) -> if (i + 1 < n && Character.isLowSurrogate(s[i + 1])) sb.append(ch).append(s[++i]) else hex(sb, ch)
                Character.isLowSurrogate(ch) -> hex(sb, ch); else -> sb.append(ch)
            }; i++
        }; return sb.append('"')
    }
    private fun hex(sb: StringBuilder, ch: Char) { val h = Integer.toHexString(ch.code); sb.append("\\u"); repeat(4 - h.length) { sb.append('0') }; sb.append(h) }
    fun jsonString(s: String) = jsonStr(StringBuilder(s.length + 2), s).toString()
    fun q(s: String?) = if (s == null) "null" else StringBuilder(s.length + 8).also { jsonStr(it, s) }.toString()
    fun appendNum(sb: StringBuilder, d: Double) { sb.append(when { d.isNaN() -> "\"NaN\""; d == Double.POSITIVE_INFINITY -> "\"Infinity\""; d == Double.NEGATIVE_INFINITY -> "\"-Infinity\""; else -> d }) }
    fun appendNum(sb: StringBuilder, f: Float) { sb.append(when { f.isNaN() -> "\"NaN\""; f == Float.POSITIVE_INFINITY -> "\"Infinity\""; f == Float.NEGATIVE_INFINITY -> "\"-Infinity\""; else -> f }) }
    fun appendNum(sb: StringBuilder, l: Long) { if (l > MAX_SAFE || l < -MAX_SAFE) sb.append('"').append(l).append('"') else sb.append(l) }
    fun appendNum(sb: StringBuilder, n: Number) {
        when (n) { is Double -> appendNum(sb, n); is Float -> appendNum(sb, n); is Long -> appendNum(sb, n); is Int, is Short, is Byte -> sb.append(n.toInt()); else -> n.toString().let { s -> if (s.matches(NUMBER_RE)) sb.append(s) else jsonStr(sb, s) } }
    }
    fun appendError(sb: StringBuilder, t: Throwable) { sb.append("{\"@error\":"); jsonStr(sb, t.toString()); sb.append('}') }
    fun jObj(vararg kv: Pair<String, Any?>) = JsonObject().apply {
        for ((k, v) in kv) when (v) { null -> {}; is JsonElement -> add(k, v); is Number -> addProperty(k, v); is Boolean -> addProperty(k, v); is Char -> addProperty(k, v); else -> addProperty(k, v.toString()) }
    }
    fun jArr(items: Iterable<*>) = JsonArray().apply {
        for (v in items) when (v) { null -> add(JsonNull.INSTANCE); is JsonElement -> add(v); is Number -> add(v); is Boolean -> add(v); is Char -> add(v); else -> add(v.toString()) }
    }
    fun jArr(vararg items: Any?) = jArr(items.asIterable())
    fun appendFixed(sb: StringBuilder, v: Double, decimals: Int): StringBuilder {
        if (!v.isFinite()) return sb.append('0'); val scale = POW10[decimals]; val r = Math.round(v * scale); val abs = kotlin.math.abs(r)
        if (r < 0) sb.append('-'); sb.append(abs / scale); if (decimals == 0) return sb
        sb.append('.'); val frac = (abs % scale).toString(); for (i in frac.length until decimals) sb.append('0'); return sb.append(frac)
    }
    fun fixed(v: Double, decimals: Int) = appendFixed(StringBuilder(20), v, decimals).toString()
    fun appendCompact2(sb: StringBuilder, v: Double): StringBuilder {
        if (!v.isFinite()) return sb.append('0'); val r = Math.round(v * 100); if (r % 100L == 0L) return sb.append(r / 100L)
        if (r < 0L) sb.append('-'); val abs = kotlin.math.abs(r); sb.append(abs / 100L).append('.'); val frac = (abs % 100L).toInt()
        if (frac % 10 == 0) sb.append(frac / 10) else { if (frac < 10) sb.append('0'); sb.append(frac) }; return sb
    }
    fun compact2(v: Double) = appendCompact2(StringBuilder(16), v).toString()
    fun roundDec(v: Double, scale: Int) = JsonPrimitive(BigDecimal(v).setScale(scale, RoundingMode.HALF_UP).stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it })
    fun turn(d: Double) = ((d % 360) + 540) % 360 - 180
    fun greedyThin(n: Int, fits: (Int, Int) -> Boolean): BooleanArray {
        if (n <= 0) return BooleanArray(0); val kept = BooleanArray(n); kept[0] = true; kept[n - 1] = true; var k = 0
        while (k < n - 1) { var m = k + 1; while (m + 1 < n && fits(k, m + 1)) m++; kept[m] = true; k = m }; return kept
    }
    fun chunksLoaded(level: ClientLevel, x0: Int, z0: Int, w: Int, d: Int): Boolean {
        for (cx in (x0 shr 4)..((x0 + w - 1) shr 4)) for (cz in (z0 shr 4)..((z0 + d - 1) shr 4)) if (level.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false) == null) return false
        return true
    }
    fun packPos(x: Int, y: Int, z: Int): Long = ((x.toLong() and 0x1FFFFFL) shl 42) or ((y.toLong() and 0x1FFFFFL) shl 21) or (z.toLong() and 0x1FFFFFL)
}

object ADRAuth {
    private const val AUTH_URL = "https://${ADR.SITE}/adr/api/auth"; private const val RENEW_MS = 2 * 86_400_000L; private const val RETRY_MS = 10 * 60_000L
    private val file get() = AdrCodec.adrDir.resolve("auth.json"); private class Token(val name: String, val token: String, val exp: Long)
    private var cached: Token? = null; private var loaded = false; private var failedAt = 0L

    @Synchronized fun headerFor(self: String): String? = try {
        val name = EngineerClient.mc.user.name; if (!name.equals(self, ignoreCase = true)) null else current(name)
    } catch (t: Throwable) { EngineerClient.logger.warn("[ec] adr: sign-in failed: ${t.javaClass.simpleName}"); failedAt = System.currentTimeMillis(); null }
    private fun current(name: String): String? {
        if (!loaded) { loaded = true; cached = runCatching { if (Files.exists(file)) JsonParser.parseString(Files.readString(file)).asJsonObject.let { Token(it["name"].asString, it["token"].asString, it["exp"].asLong) } else null }.getOrNull() }
        val now = System.currentTimeMillis(); cached?.let { if (it.name.equals(name, true) && it.exp - RENEW_MS > now) return it.token }
        if (now - failedAt < RETRY_MS) return cached?.takeIf { it.name.equals(name, true) && it.exp > now }?.token
        val fresh = signIn() ?: return null.also { failedAt = now }; cached = fresh
        runCatching { AdrCodec.atomicWrite(file) { Files.writeString(it, AdrCodec.jObj("name" to fresh.name, "token" to fresh.token, "exp" to fresh.exp).toString()) } }
            .onFailure { EngineerClient.logger.warn("[ec] adr: couldn't save auth.json: ${it.javaClass.simpleName}") }; return fresh.token
    }
    private fun signIn(): Token? {
        val user = EngineerClient.mc.user; val access = user.accessToken; if (access.isNullOrBlank() || access.length < 20) return null
        val cRes = AdrCodec.HTTP.send(AdrCodec.req("$AUTH_URL/challenge").GET().build(), BodyHandlers.ofString())
        val c = (if (cRes.statusCode() == 200) JsonParser.parseString(cRes.body()).asJsonObject["c"]?.asString else null) ?: return null
        val serverId = MessageDigest.getInstance("SHA-1").digest(c.toByteArray()).joinToString("") { "%02x".format(it) }
        EngineerClient.mc.services().sessionService().joinServer(user.profileId, access, serverId)
        val res = AdrCodec.HTTP.send(AdrCodec.req(AUTH_URL).header("Content-Type", "application/json").POST(BodyPublishers.ofString(AdrCodec.jObj("name" to user.name, "c" to c).toString())).build(), BodyHandlers.ofString())
        if (res.statusCode() != 200) { EngineerClient.logger.warn("[ec] adr: sign-in refused: ${res.statusCode()} ${res.body().trim().take(80)}"); return null }
        return JsonParser.parseString(res.body()).asJsonObject.let { Token(it["name"].asString, it["token"].asString, it["exp"].asLong) }
    }
}

object ADR : Module(
    name = "ADR", category = Category.custom("Engineer Client", 860, 10),
    description = "Records everything about each dungeon run (players, mobs, blocks, chat, rooms) and uploads it to the ADR viewer (undonecoffee.com/adr), where it can be replayed in the browser. Runs here older than 30 days that the viewer has are deleted from this computer.",
    key = null,
) {
    private var privateRuns by BooleanSetting("Unlisted Runs", true, desc = "Uploaded runs aren't listed on the viewer's home page: only people you give the link to can open them, unless someone in your party uploads the same run publicly - then yours shows as one of its POVs. /adr gives you a link to all your runs, unlisted ones included.")
    private val hidePrivateChats by BooleanSetting("Hide Private Chats", true, desc = "Leaves private messages, guild, officer and co-op chat, friend requests and friends coming online out of recordings, so they are never saved (they are never uploaded either way).")
    private val hideInventory by BooleanSetting("Hide Inventory", false, desc = "Leaves every window you open out of recordings except terminals: your inventory, chests, menus and what's in them (and your clicks and mouse there) are never saved. Terminals are still recorded, so the viewer can show them.")
    private val hidePartyChat by BooleanSetting("Hide Party Chat", false, desc = "Leaves party chat out of recordings and uploads. Off, the viewer shows what your party said during the run.")
    val runsLogger by BooleanSetting("Runs Logger", true, desc = "Saves every finished run; /runslog <floor> shows your stats, /runslog today reads today's from your recordings.")
    val savedMessage by BooleanSetting("Saved Message", true, desc = "Says \"saved run\" in chat, with the file's size, when a run's recording is saved.")
    private val uploadedMessage by BooleanSetting("Uploaded Message", true, desc = "Says in chat, with the link, when a run has been uploaded. A failed upload is always said.")
    private var unlistedChecked by BooleanSetting("Unlisted Runs Checked", false, desc = "").hide()
    private var ownerToken by StringSetting("Owner Token", "", 64, desc = "Identifies your uploads for /adr's link.", placeholder = "").hide()
    private val cameraFpsSetting by NumberSetting("Camera FPS", 30, 20..160, 10, desc = "How many times a second your view is saved (at most - never more than the game draws). Higher makes your POV in the viewer smoother on a high refresh rate screen; each 60 more adds about 3% to a run.")
    val cameraFps: Int get() = cameraFpsSetting.toInt()
    private val openOnline by ActionSetting("Open Online Page", desc = "Opens ADR Online (undonecoffee.com/adr/online) in your browser, signed in as you: everyone online with ADR and the party they are in, and your own looking-to-play settings. Each time signs the last browser out.") { OnlineLink.openPage() }
    private val uploadMissing by ActionSetting("Upload Missing Runs", desc = "Uploads every run saved on this computer that the viewer doesn't have yet - ones whose upload failed. One at a time, with progress in chat.") { uploadMissing() }

    const val SITE = "undonecoffee.com"; private const val RUNS_URL = "https://$SITE/adr/api/runs"
    private const val STAGGER_MS = 20_000L; private const val POLL_MS = 2_500L; private const val SIBLING_MAX = 16 shl 20; private const val KEEP_DAYS = 30L; private const val AUTO_DAYS = 3L
    private val HYPIXEL_HOSTS = listOf("hypixel.net", "hypixel.io")
    private val TERMINAL_TITLE = Regex("^(Click in order!|Select all the .+ items!|What starts with: '.+'\\?|Correct all the panes!|Change all to same color!|Click the button on time!)$")
    private val RUN_ID = Regex("""[A-Za-z0-9_-]{1,64}"""); private val PART_NAME = Regex("""^recording-(.+)\.jsonl\.gz\.part$""")
    private val LEGACY = Int2ObjectOpenHashMap<String>().also { m -> for (f in ChatFormatting.entries) TextColor.fromLegacyFormat(f)?.let { m.putIfAbsent(it.value, f.toString()) } }

    @Volatile private var session: RunRecorder? = null; @Volatile private var catchingUp = false; @Volatile private var uploadFailSaid = false
    private var tidied = false; private var recordedScreen: AbstractContainerScreen<*>? = null
    internal val recording: RunRecorder? get() = session?.takeIf { it.isConfirmed && !it.abandoned && !EngineerClient.mc.isLocalServer }
    private val runsDir get() = AdrCodec.adrDir.resolve("runs"); private val catDir get() = AdrCodec.adrDir.resolve("catalogue")

    @Synchronized internal fun token(): String {
        if (ownerToken.length < 32) { val r = SecureRandom(); ownerToken = CharArray(32) { "0123456789abcdef"[r.nextInt(16)] }.concatToString(); ModuleManager.saveConfigurations() }
        return ownerToken
    }
    fun onHypixel(): Boolean {
        if (EngineerClient.mc.hasSingleplayerServer()) return false
        val host = EngineerClient.mc.currentServer?.ip?.trim()?.lowercase()?.substringBefore(':')?.trimEnd('.') ?: return false
        return HYPIXEL_HOSTS.any { (host == it || host.endsWith(".$it")) && host != "alpha.$it" && !host.endsWith(".alpha.$it") }
    }
    private inline fun mcExec(tag: String, crossinline fn: (RunRecorder) -> Unit) = EngineerClient.mc.execute { EngineerClient.safely(tag) { session?.let(fn) } }

    init {
        on<LevelEvent.Load> {
            if (!tidied) { tidied = true; tidyRunsFolder(); checkUnlisted(); uploadMissing(auto = true) }
            EngineerClient.safely("adr start") { session?.finish(); RoomKeys.reset(); session = if (onHypixel()) RunRecorder(runsDir, true, ::upload) else null }
        }
        on<TickEvent.End> { EngineerClient.safely("adr online") { PartyTracker.tick(); OnlineLink.tick() } }
        ClientPlayConnectionEvents.JOIN.register { _, _, _ -> EngineerClient.safely("adr party join") { PartyTracker.onJoin() } }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ -> EngineerClient.safely("adr party leave") { PartyTracker.onDisconnect() } }
        on<LevelEvent.Unload> { EngineerClient.safely("adr end") { session?.finish(); session = null } }
        on<TickEvent.End> {
            val s = session ?: return@on; EngineerClient.safely("adr tick") { s.onTick(level) }
            trackedScreen()?.let { sc -> EngineerClient.safely("adr gui tick") { s.onContainerTick(sc.menu.slots.map { it.item }, sc.menu.carried) } }
            if (s.abandoned) session = null
        }
        on<RenderExtractEvent> {
            val s = session ?: return@on; val player = EngineerClient.mc.player ?: return@on; val pt = EngineerClient.mc.deltaTracker.getGameTimeDeltaPartialTick(true)
            EngineerClient.safely("adr frame") { s.onFrame(pt, player.yRot, player.xRot) }
            trackedScreen()?.let { sc -> EngineerClient.safely("adr gui mouse") { val mc = EngineerClient.mc; val b = sc as ContainerScreenAccessor; s.onContainerMouse(pt, (mc.mouseHandler.getScaledXPos(mc.window) - b.adrLeftPos()).toFloat(), (mc.mouseHandler.getScaledYPos(mc.window) - b.adrTopPos()).toFloat()) } }
        }
        on<BlockInteractEvent>(priority = -1) { val s = session ?: return@on; if (s.isSsButton(pos)) EngineerClient.safely("adr ss click") { s.onSsClick(pos, isCancelled) } }
        on<BlockUpdateEvent> { session?.let { s -> EngineerClient.safely("adr block") { s.onBlockUpdate(pos, updated) } } }
        on<TickEvent.Server> { session?.let { s -> EngineerClient.safely("adr server tick") { s.onServerTick() } } }
        onReceive<ClientboundPlayerPositionPacket> {
            if (session == null) return@onReceive; val player = EngineerClient.mc.player
            val abs = if (player != null) PositionMoveRotation.calculateAbsolute(PositionMoveRotation.of(player), change(), relatives()) else change()
            val rel = if (player == null) relatives().map { it.name } else emptyList()
            mcExec("adr tp") { it.onTeleport(abs.position().x, abs.position().y, abs.position().z, abs.yRot(), abs.xRot(), rel) }
        }
        onReceive<ClientboundSoundPacket> {
            if (session == null) return@onReceive; val sound = getSound().value()
            if (getX() in 105.0..116.0 && getY() in 116.0..127.0 && getZ() in 87.0..99.0) { val id = sound.location().toString(); val x = getX(); val y = getY(); val z = getZ(); val v = getVolume(); val p = getPitch(); mcExec("adr ss sound") { it.onSsSound(id, x, y, z, v, p) } }
            if (sound == SoundEvents.BAT_HURT || sound == SoundEvents.BAT_DEATH) { val x = getX(); val y = getY(); val z = getZ(); val v = getVolume(); mcExec("adr bat sound") { it.onBatSound(x, y, z, v) } }
        }
        onReceive<ClientboundTakeItemEntityPacket> { if (session != null) { val item = getItemId(); val by = getPlayerId(); mcExec("adr pickup") { it.onPickup(item, by) } } }
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) {
            if (overlay) { if (session != null) { val c = content; mcExec("adr action bar") { it.hud.actionBar(it.currentTick, c) } }; return@onReceive }
            val text = it.chatText; val colored = legacyText(content)
            var hide = false; EngineerClient.safely("adr party") { hide = PartyTracker.onChat(text, colored) }; if (hide) it.cancel()
            val cur = session ?: return@onReceive
            if ((hidePrivateChats && UploadPacker.privateChat(text)) || (hidePartyChat && UploadPacker.partyChat(text))) return@onReceive
            val n = cur.serverTickCount; mcExec("adr chat") { it.onChat(text, colored, n) }
        }
        onReceive<ClientboundBlockEventPacket> { if (session != null && b0 == 1 && (block == Blocks.CHEST || block == Blocks.TRAPPED_CHEST || block == Blocks.ENDER_CHEST)) { val at = pos.immutable(); val open = b1; mcExec("adr chest") { it.onChestEvent(at, open) } } }
        onReceive<ClientboundSetActionBarTextPacket> { if (session != null) { val c = text(); mcExec("adr action bar") { it.hud.actionBar(it.currentTick, c) } } }
        onReceive<ClientboundSetTitleTextPacket> { if (session != null) { val c = text(); mcExec("adr title") { it.hud.title(it.currentTick, false, c) } } }
        onReceive<ClientboundSetSubtitleTextPacket> { if (session != null) { val c = text(); mcExec("adr title") { it.hud.title(it.currentTick, true, c) } } }
        onReceive<ClientboundClearTitlesPacket> { if (session != null) mcExec("adr title") { it.hud.title(it.currentTick, false, null) } }
        onReceive<ClientboundBossEventPacket> { if (session != null) { val p = this; mcExec("adr boss bar") { p.dispatch(BossBars(it)) } } }
        on<RoomEnterEvent> { session?.let { s -> EngineerClient.safely("adr room") { s.onRoomEnter(room?.name) } } }
        ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
            if (session == null || screen !is AbstractContainerScreen<*> || !tracked(screen)) return@register
            EngineerClient.safely("adr gui") {
                val s = session ?: return@safely; val menu = screen.menu; val box = screen as ContainerScreenAccessor
                val type = if (menu is InventoryMenu) "inventory" else runCatching { BuiltInRegistries.MENU.getKey(menu.type)?.toString() }.getOrNull() ?: "unknown"
                recordedScreen = screen; s.onContainerOpen(screen.title.string, type, box.adrImageWidth(), box.adrImageHeight(), menu.slots.map { intArrayOf(it.x, it.y) }); s.onContainerTick(menu.slots.map { it.item }, menu.carried)
            }
            ScreenMouseEvents.afterMouseClick(screen).register { _, click, _ -> EngineerClient.safely("adr gui click") { val box = screen as ContainerScreenAccessor; session?.onContainerClick((click.x() - box.adrLeftPos()).toFloat(), (click.y() - box.adrTopPos()).toFloat(), click.button()) }; false }
            ScreenEvents.remove(screen).register { if (recordedScreen === screen) recordedScreen = null; EngineerClient.safely("adr gui close") { session?.onGuiClose() } }
        }
    }

    fun onSlotClick(slot: Int, button: Int, type: String) = EngineerClient.safely("adr slot click") { if (!hideInventory || trackedScreen() != null) session?.onSlotClick(slot, button, type) }
    fun onBlockUse(pos: BlockPos) = EngineerClient.safely("adr use") { session?.onBlockUse(pos) }
    private fun tracked(screen: AbstractContainerScreen<*>) = !hideInventory || TERMINAL_TITLE.matches(screen.title.string)
    private fun trackedScreen() = (EngineerClient.mc.gui.screen() as? AbstractContainerScreen<*>)?.takeIf { it === recordedScreen }

    internal fun legacyText(message: Component): String {
        val sb = StringBuilder(); var last = ""
        message.visit(FormattedText.StyledContentConsumer<Unit> { style, text ->
            if (text.isNotEmpty()) {
                val codes = buildString {
                    style.color?.let { append(LEGACY.get(it.value) ?: ("§#" + String.format(Locale.ROOT, "%06x", it.value and 0xFFFFFF))) }
                    if (style.isObfuscated) append("§k"); if (style.isBold) append("§l"); if (style.isStrikethrough) append("§m"); if (style.isUnderlined) append("§n"); if (style.isItalic) append("§o")
                }
                if (codes != last) { if (last.isNotEmpty()) sb.append("§r"); sb.append(codes); last = codes }; sb.append(text)
            }; Optional.empty()
        }, Style.EMPTY); return sb.toString()
    }

    fun runUrl(id: String) = "https://$SITE/adr/$id"
    fun mineUrl() = "https://$SITE/adr/?mine=${token()}"
    fun uploadNow(file: Path, then: (String?) -> Unit) = upload(file, then)

    private fun upload(file: Path, then: ((String?) -> Unit)? = null) {
        Thread.ofPlatform().name("engineerclient-adr-upload").daemon(true).priority(Thread.MIN_PRIORITY).start {
            try {
                val scan = UploadPacker.scan(file, privateRuns); val sibling = waitForSibling(scan.summary); var id: String? = null
                for ((i, wait) in longArrayOf(0L, 10_000L, 60_000L).withIndex()) {
                    if (wait > 0) Thread.sleep(wait)
                    try { id = send(file, scan, sibling); break }
                    catch (e: IOException) { if (i == 2) throw e; EngineerClient.logger.warn("[ec] adr upload try ${i + 1} failed, trying again: $e") }
                    catch (e: Refused) { if (!e.message.orEmpty().startsWith("409") || (i == 0 && then == null)) throw e; id = ""; break }
                }
                uploadFailSaid = false; if (!id.isNullOrEmpty()) ClearStore.setViewer(file.fileName.toString(), id)
                then?.let { cb -> EngineerClient.mc.execute { cb(id) } }
                if (uploadedMessage) EngineerClient.msg("§7ADR: uploaded${if (privateRuns) " unlisted" else ""}${if (id.isNullOrEmpty()) "" else " - §f$SITE/adr/$id"}")
            } catch (t: Throwable) {
                then?.let { cb -> EngineerClient.mc.execute { cb(null) } }
                if (t !is Refused) EngineerClient.logger.error("[ec] adr upload failed", t) else EngineerClient.logger.warn("[ec] adr upload refused: ${t.message}")
                if (!uploadFailSaid) { uploadFailSaid = true; EngineerClient.msg("§cADR: upload ${if (t is Refused) "refused (${t.message})" else "failed - the site can't be reached"}. Runs are still saved here; §fUpload Missing Runs§c sends them later.") }
            }
        }
    }
    private class Refused(message: String) : Exception(message)

    private fun waitForSibling(summary: JsonObject): String? {
        val self = summary["self"]?.asString?.lowercase() ?: return null; var until = 0L
        while (true) {
            val (id, uploaders) = askSibling(summary) ?: return null; if (id != null) return id
            if (until == 0L) {
                val names = uploaders ?: summary["party"]?.asJsonArray?.mapNotNull { runCatching { it.asJsonArray[0].asString }.getOrNull() } ?: return null
                val ahead = names.map { it.lowercase() }.distinct().count { it < self }; if (ahead == 0) return null
                until = System.currentTimeMillis() + ahead * STAGGER_MS
            }; if (System.currentTimeMillis() >= until) return null; Thread.sleep(POLL_MS)
        }
    }
    private fun askSibling(summary: JsonObject): Pair<String?, List<String>?>? = runCatching {
        val res = AdrCodec.HTTP.send(AdrCodec.req("$RUNS_URL/sibling").header("Content-Type", "application/json").POST(BodyPublishers.ofString(summary.toString())).build(), BodyHandlers.ofInputStream())
        val body = res.body().use { it.readNBytes(64 * 1024).toString(Charsets.UTF_8) }; if (res.statusCode() != 200) return null
        val o = JsonParser.parseString(body).asJsonObject
        o["id"]?.takeIf { !it.isJsonNull }?.asString?.takeIf { RUN_ID.matches(it) } to o["uploaders"]?.takeIf { it.isJsonArray }?.asJsonArray?.take(16)?.mapNotNull { runCatching { it.asString }.getOrNull() }
    }.onFailure { EngineerClient.logger.warn("[ec] adr: sibling lookup failed", it) }.getOrNull()

    private fun getCapped(url: String, cap: Int, label: String): ByteArray? = runCatching {
        val got = AdrCodec.HTTP.send(AdrCodec.req(url, 120).GET().build(), BodyHandlers.ofInputStream())
        got.body().use { s ->
            if (got.statusCode() != 200) return null
            val bytes = CompletableFuture.supplyAsync({ s.readNBytes(cap + 1) }, { Thread.ofVirtual().start(it) }).get(2, TimeUnit.MINUTES)
            if (bytes.size > cap) { EngineerClient.logger.warn("[ec] adr: $label over ${cap shr 20} MB"); null } else bytes
        }
    }.onFailure { EngineerClient.logger.warn("[ec] adr: $label download failed", it) }.getOrNull()

    private fun send(file: Path, scan: UploadPacker.Scan = UploadPacker.scan(file, privateRuns), siblingId: String? = askSibling(scan.summary)?.first): String {
        val summary = scan.summary
        val cat = runCatching { Catalogue.load(catDir) { getCapped("https://$SITE/adr/cat/$it", 16 shl 20, "catalogue") } }.onFailure { EngineerClient.logger.warn("[ec] adr: no catalogue", it) }.getOrNull()
        val (packed, left) = UploadPacker.pack(file, scan, siblingId?.let { getCapped("$RUNS_URL/$it", SIBLING_MAX, "sibling") }, hideParty = hidePartyChat, cat = cat)
        if (left > 0) EngineerClient.logger.info("[ec] adr: $left mobs left out, already uploaded by a party member")
        try {
            val auth = summary["self"]?.asString?.let(ADRAuth::headerFor)
            val req = AdrCodec.req(RUNS_URL, 300).header("X-Run-Summary", summary.toString()).header("X-Run-Owner", token())
                .apply { if (auth != null) header("X-ADR-Auth", auth) }.header("Content-Type", "application/octet-stream").POST(BodyPublishers.ofFile(packed)).build()
            val res = AdrCodec.HTTP.send(req, BodyHandlers.ofString()); if (res.statusCode() != 200) throw Refused("${res.statusCode()}: ${res.body().trim().take(80)}")
            return runCatching { JsonParser.parseString(res.body()).asJsonObject["id"].asString }.getOrDefault("")
        } finally { Files.deleteIfExists(packed) }
    }
    private fun queryHave(files: List<Path>): Triple<Int, Map<Path, String?>, Set<String>> {
        val keys = files.associateWith(::runKey); val ask = JsonArray().also { arr -> keys.values.filterNotNull().forEach(arr::add) }
        val have = AdrCodec.HTTP.send(AdrCodec.req("$RUNS_URL/have").header("Content-Type", "application/json").header("X-Run-Owner", token()).POST(BodyPublishers.ofString(ask.toString())).build(), BodyHandlers.ofString())
        val onSite = if (have.statusCode() == 200) JsonParser.parseString(have.body()).asJsonArray.mapTo(HashSet()) { it.asString } else emptySet()
        return Triple(have.statusCode(), keys, onSite)
    }
    private fun tidyRunsFolder() {
        Thread.ofPlatform().name("engineerclient-adr-tidy").daemon(true).priority(Thread.MIN_PRIORITY).start {
            try {
                if (!Files.isDirectory(runsDir)) return@start; val now = System.currentTimeMillis()
                Files.list(runsDir).use { s -> s.filter { PART_NAME.matches(it.fileName.toString()) }.toList() }.forEach { if (now - Files.getLastModifiedTime(it).toMillis() > 30 * 60_000L) salvage(it) }
                val old = Files.list(runsDir).use { s -> s.filter { it.fileName.toString().endsWith(".jsonl.gz") && now - Files.getLastModifiedTime(it).toMillis() > KEEP_DAYS * 86_400_000L }.toList() }
                if (old.isEmpty()) return@start; val (status, keys, onSite) = queryHave(old); if (status != 200) return@start
                val gone = old.filter { f -> keys[f]?.let { it in onSite } == true && Files.deleteIfExists(f) }
                if (gone.isNotEmpty()) EngineerClient.logger.info("[ec] adr: deleted ${gone.size} runs over $KEEP_DAYS days old that the viewer has")
            } catch (t: Throwable) { EngineerClient.logger.warn("[ec] adr: tidying the runs folder failed", t) }
        }
    }
    private fun salvage(part: Path) {
        val stamp = PART_NAME.find(part.fileName.toString())?.groupValues?.get(1) ?: return; val temp = part.resolveSibling("salvage-$stamp.tmp")
        var lines = 0; var floor = "unknown"; var meta = false
        GZIPOutputStream(Files.newOutputStream(temp)).bufferedWriter(Charsets.UTF_8).use { w ->
            try { AdrCodec.gzipReader(part).use { r -> while (true) { val line = r.readLine() ?: break; if (lines == 0) meta = line.startsWith("{\"k\":\"meta\""); if (line.startsWith("{\"k\":\"floor\"")) runCatching { floor = JsonParser.parseString(line).asJsonObject["floor"].asString }; w.write(line); w.newLine(); lines++ } } } catch (_: IOException) {}
        }
        if (!meta || lines < 2) { Files.deleteIfExists(temp); Files.deleteIfExists(part); return }
        val target = part.resolveSibling("${stamp}_${floor.replace(Regex("[^A-Za-z0-9]+"), "")}.jsonl.gz")
        if (Files.exists(target)) { Files.deleteIfExists(temp); return }
        Files.move(temp, target); Files.deleteIfExists(part); EngineerClient.logger.info("[ec] adr: saved $lines lines of an unfinished recording as ${target.fileName}")
    }
    fun myRunsLink() {
        val url = mineUrl()
        Thread.ofVirtual().name("adr-mine").start {
            EngineerClient.msg(Component.literal("§7ADR: ").append(Component.literal("§b§nyour runs").withStyle { it.withClickEvent(ClickEvent.OpenUrl(URI.create(url))).withHoverEvent(HoverEvent.ShowText(Component.literal("§7$url"))) }).append(Component.literal(" §8(unlisted ones too - keep this link to yourself)")))
        }
    }
    private fun checkUnlisted() {
        if (unlistedChecked) return
        Thread.ofVirtual().name("adr-unlisted-check").start {
            try {
                val res = AdrCodec.HTTP.send(AdrCodec.req("$RUNS_URL/relist").header("X-Run-Owner", token()).POST(BodyPublishers.noBody()).build(), BodyHandlers.ofString())
                if (res.statusCode() != 200) return@start; val o = JsonParser.parseString(res.body()).asJsonObject
                if (o["listed"]?.asBoolean == true) { privateRuns = false; val n = o["relisted"]?.asInt ?: 0; EngineerClient.msg("§7ADR: an update had switched §fUnlisted Runs§7 on - it's off again, as you had it${if (n > 0) ", and your $n runs since are listed again" else ""}.") }
                unlistedChecked = true; ModuleManager.saveConfigurations()
            } catch (t: Throwable) { EngineerClient.logger.warn("[ec] adr: unlisted check failed", t) }
        }
    }
    private fun uploadMissing(auto: Boolean = false) {
        if (catchingUp) return if (auto) Unit else EngineerClient.msg("§7ADR: already uploading missing runs."); catchingUp = true
        Thread.ofVirtual().name("adr-catch-up").start {
            try {
                if (auto) Thread.sleep(30_000L); if (auto && !Files.isDirectory(runsDir)) return@start
                val since = System.currentTimeMillis() - AUTO_DAYS * 86_400_000L
                val local = Files.list(runsDir).use { s -> s.filter { it.fileName.toString().endsWith(".jsonl.gz") && (!auto || Files.getLastModifiedTime(it).toMillis() > since) }.sorted().toList() }
                if (auto && local.isEmpty()) return@start; val (status, keys, onSite) = queryHave(local); if (status != 200) throw Refused("run check $status")
                val missing = local.filter { f -> keys[f]?.let { it !in onSite } ?: false }
                if (missing.isEmpty()) return@start if (auto) Unit else EngineerClient.msg("§7ADR: all ${local.size} runs here are already on the viewer.")
                if (!auto) EngineerClient.msg("§7ADR: ${missing.size} of ${local.size} runs aren't on the viewer - uploading them.")
                var done = 0
                for ((i, f) in missing.withIndex()) {
                    try {
                        send(f).takeIf { it.isNotEmpty() }?.let { ClearStore.setViewer(f.fileName.toString(), it) }; done++
                        if (!auto) EngineerClient.msg("§7ADR: uploaded ${i + 1}/${missing.size} §8(${f.fileName})")
                    } catch (t: Throwable) {
                        if (t is Refused && t.message?.startsWith("409") == true) continue
                        if (t is Refused && t.message?.startsWith("429") == true) {
                            if (auto) { if (done > 0) EngineerClient.msg("§7ADR: uploaded $done run${if (done == 1) "" else "s"} that didn't finish uploading last time."); return@start }
                            EngineerClient.msg("§eADR: $done uploaded - that's the hourly limit. Use Upload Missing Runs again later for the other ${missing.size - done}."); return@start
                        }
                        if (auto) { EngineerClient.logger.warn("[ec] adr catch-up: ${f.fileName}: $t"); continue }
                        EngineerClient.msg("§cADR: ${f.fileName} ${if (t is Refused) "refused (${t.message})" else "failed (${t.javaClass.simpleName})"}")
                    }
                }
                if (!auto) EngineerClient.msg("§aADR: done - $done of ${missing.size} uploaded.") else if (done > 0) EngineerClient.msg("§7ADR: uploaded $done run${if (done == 1) "" else "s"} that didn't finish uploading last time.")
            } catch (t: Throwable) { EngineerClient.logger.error("[ec] adr catch-up failed", t); if (!auto) EngineerClient.msg("§cADR: couldn't check which runs are missing (${t.message ?: t.javaClass.simpleName}).") }
            finally { catchingUp = false }
        }
    }
    private fun runKey(file: Path): String? = runCatching {
        AdrCodec.gzipReader(file).use { r -> val m = JsonParser.parseString(r.readLine() ?: return@use null).asJsonObject; if (m["k"]?.asString != "meta") null else m["self"].asString + "|" + m["startMs"].asLong }
    }.getOrNull()
    override fun onDisable() { session?.finish(); session = null; OnlineLink.close(); super.onDisable() }

    private class BossBars(private val s: RunRecorder) : ClientboundBossEventPacket.Handler {
        override fun add(id: UUID, name: Component, progress: Float, color: BossEvent.BossBarColor, overlay: BossEvent.BossBarOverlay, darkenScreen: Boolean, playMusic: Boolean, createWorldFog: Boolean) = s.hud.bossBar(s.currentTick, id, name, progress, false)
        override fun remove(id: UUID) = s.hud.bossBar(s.currentTick, id, null, null, true)
        override fun updateProgress(id: UUID, progress: Float) = s.hud.bossBar(s.currentTick, id, null, progress, false)
        override fun updateName(id: UUID, name: Component) = s.hud.bossBar(s.currentTick, id, name, null, false)
    }
}
