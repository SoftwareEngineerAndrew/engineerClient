package com.engineerclient.adr

import com.engineerclient.EngineerClient
import com.adm.clickgui.settings.impl.ActionSetting
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.clickgui.settings.impl.StringSetting
import com.adm.events.BlockInteractEvent
import com.adm.events.BlockUpdateEvent
import com.adm.events.LevelEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.RoomEnterEvent
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.features.Category
import com.adm.features.Module
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents
import com.engineerclient.mixin.ContainerScreenAccessor
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import net.minecraft.network.chat.Style
import net.minecraft.network.chat.TextColor
import net.minecraft.network.protocol.game.ClientboundBlockEventPacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket
import net.minecraft.network.protocol.game.ClientboundClearTitlesPacket
import net.minecraft.network.protocol.game.ClientboundBossEventPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket
import net.minecraft.world.entity.PositionMoveRotation
import net.minecraft.sounds.SoundEvents
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import java.util.Optional
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.zip.GZIPInputStream

// Replay recorder for browser viewer (undonecoffee.com/adr); runs -> config/engineerclient/adr/runs/.
// Session starts every world load; RunRecorder keeps it only if world is a dungeon.
object ADR : Module(
    name = "ADR",
    category = Category.custom("Engineer Client", 860, 10),
    description = "Records everything about each dungeon run (players, mobs, blocks, chat, rooms) and uploads it to the ADR viewer (undonecoffee.com/adr), where it can be replayed in the browser. Runs here older than 30 days that the viewer has are deleted from this computer.",
    key = null,
) {
    private var privateRuns by BooleanSetting("Unlisted Runs", true, desc = "Keeps your runs off the viewer's leaderboard, the only runs everyone can see. Either way your other runs open only with the links you send, which last 48 hours. /adr lists your runs of the last 7 days.")
    private val hidePrivateChats by BooleanSetting("Hide Private Chats", true, desc = "Leaves private messages, guild, officer and co-op chat, friend requests and friends coming online out of recordings, so they are never saved (they are never uploaded either way).")
    private val hideInventory by BooleanSetting("Hide Inventory", false, desc = "Leaves every window you open out of recordings except terminals: your inventory, chests, menus and what's in them (and your clicks and mouse there) are never saved. Terminals are still recorded, so the viewer can show them.")
    private val hidePartyChat by BooleanSetting("Hide Party Chat", false, desc = "Leaves party chat out of recordings and uploads. Off, the viewer shows what your party said during the run.")
    // Per-run chat lines; errors (failed upload/save) always show.
    val runsLogger by BooleanSetting("Runs Logger", true, desc = "Saves every finished run; /runslog <floor> shows your stats, /runslog today reads today's from your recordings.")
    val savedMessage by BooleanSetting("Saved Message", true, desc = "Says \"saved run\" in chat, with the file's size, when a run's recording is saved.")
    private val uploadedMessage by BooleanSetting("Uploaded Message", true, desc = "Says in chat, with the link, when a run has been uploaded. A failed upload is always said.")
    val sendLosslessLogs by BooleanSetting("Send Lossless Logs", false, desc = "Records a compact lossless dungeon log (.admp.xz + manifest.json) locally and uploads it to undonecoffee.com/lossless.")
    val sendPerformanceData by BooleanSetting("Send Performance Data", false, desc = "Includes PC specs, frame-time metrics, and mod/client config diagnostics with lossless logs (coming soon).")
    // Site asked once (runs/relist) whether "Private Runs" rename reset this choice.
    private var unlistedChecked by BooleanSetting("Unlisted Runs Checked", false, desc = "").hide()
    // Secret sent with every upload; proves this install's runs to the site. Never put in a link. Made on first use.
    private var ownerToken by StringSetting("Owner Token", "", 64, desc = "Identifies your uploads for /adr.", placeholder = "").hide()

    @Synchronized
    internal fun token(): String {
        if (ownerToken.length < 32) {
            val r = java.security.SecureRandom()
            ownerToken = (1..32).joinToString("") { "0123456789abcdef"[r.nextInt(16)].toString() }
            com.adm.features.ModuleManager.saveConfigurations()
        }
        return ownerToken
    }

    private val cameraFpsSetting by NumberSetting("Camera FPS", 30, 20..160, 10, desc = "How many times a second your view is saved (at most - never more than the game draws). Higher makes your POV in the viewer smoother on a high refresh rate screen; each 60 more adds about 3% to a run.")
    val cameraFps: Int get() = cameraFpsSetting.toInt()

    private val openOnline by ActionSetting("Open Online Page", desc = "Opens ADR Online (undonecoffee.com/adr/online) in your browser, signed in as you: everyone online with ADR and the party they are in, and your own looking-to-play settings. Each time signs the last browser out.") { OnlineLink.openPage() }
    private val uploadMissing by ActionSetting("Upload Missing Runs", desc = "Uploads every run saved on this computer that the viewer doesn't have yet - ones whose upload failed. One at a time, with progress in chat.") { uploadMissing() }

    const val SITE = "undonecoffee.com"
    private const val RUNS_URL = "https://$SITE/adr/api/runs"
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build()

    private var session: RunRecorder? = null

    // Any remote multiplayer host except alpha.* (allows proxies and alternate domains like hypixel.fast).
    fun onHypixel(): Boolean {
        if (EngineerClient.mc.hasSingleplayerServer()) return false
        val trimmed = EngineerClient.mc.currentServer?.ip?.trim()?.lowercase() ?: return false
        if (trimmed.isEmpty()) return false
        val rawHost = if (trimmed.startsWith("[")) {
            val end = trimmed.indexOf(']')
            if (end < 0) return false
            trimmed.substring(1, end)
        } else {
            trimmed.substringBefore(':')
        }
        val host = rawHost.trimEnd('.')
        if (host.isEmpty() || host == "localhost" || host == "singleplayer" || host == "127.0.0.1" || host == "::1") return false
        if (host == "alpha" || host.startsWith("alpha.") || host.contains(".alpha.")) return false
        return true
    }
    internal val recording: RunRecorder? get() = session?.takeIf { it.isConfirmed && !it.abandoned && !EngineerClient.mc.isLocalServer }
    private val runsDir get() = EngineerClient.mc.gameDirectory.toPath().resolve("config").resolve("engineerclient").resolve("adr").resolve("runs")
    private val catDir get() = EngineerClient.mc.gameDirectory.toPath().resolve("config").resolve("engineerclient").resolve("adr").resolve("catalogue")

    init {
        on<LevelEvent.Load> {
            if (!tidied) { tidied = true; tidyRunsFolder(); checkUnlisted(); uploadMissing(auto = true) }
            EngineerClient.safely("adr start") {
                session?.finish()
                RoomKeys.reset()
                // ADS world + dungeon copies != Hypixel runs.
                session = if (onHypixel()) RunRecorder(runsDir, true, ::upload) else null
                DirtyFeed.follow()
            }
        }

        on<TickEvent.End> { EngineerClient.safely("adr online") { PartyTracker.tick(); OnlineLink.tick() } }
        ClientPlayConnectionEvents.JOIN.register { _, _, _ -> EngineerClient.safely("adr party join") { PartyTracker.onJoin() } }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ -> EngineerClient.safely("adr party leave") { PartyTracker.onDisconnect() } }

        on<LevelEvent.Unload> {
            EngineerClient.safely("adr end") { session?.finish(); session = null; DirtyFeed.follow() }
        }

        on<TickEvent.End> {
            val s = session ?: return@on
            val t0 = System.nanoTime()
            EngineerClient.safely("adr tick") { s.onTick(level) }
            val dt = System.nanoTime() - t0
            AdrStats.onTickNs += dt; AdrStats.lastOnTickNs = dt
            if (dt > AdrStats.onTickMaxNs) AdrStats.onTickMaxNs = dt
            trackedScreen()?.let { screen ->
                EngineerClient.safely("adr gui tick") { s.onContainerTick(screen.menu.slots, screen.menu.carried) }
            }
            if (s.abandoned) { session = null; DirtyFeed.follow() }
        }

        // Own camera every frame -> POV replay exact.
        on<RenderExtractEvent> {
            val s = session ?: return@on
            val player = EngineerClient.mc.player ?: return@on
            val pt = EngineerClient.mc.deltaTracker.getGameTimeDeltaPartialTick(true)
            EngineerClient.safely("adr frame") { s.onFrame(pt, player.yRot, player.xRot) }
            // Mouse over container, relative to window (GUI px).
            trackedScreen()?.let { screen ->
                EngineerClient.safely("adr gui mouse") {
                    val mc = EngineerClient.mc
                    val box = screen as ContainerScreenAccessor
                    s.onContainerMouse(pt, (mc.mouseHandler.getScaledXPos(mc.window) - box.adrLeftPos()).toFloat(), (mc.mouseHandler.getScaledYPos(mc.window) - box.adrTopPos()).toFloat())
                }
            }
        }

        // Simon Says clicks, after ADM so blocked ones are known.
        on<BlockInteractEvent>(priority = -1) {
            val s = session ?: return@on
            if (s.isSsButton(pos)) EngineerClient.safely("adr ss click") { s.onSsClick(pos, isCancelled) }
        }
        on<BlockUpdateEvent> { EngineerClient.safely("adr block") { session?.onBlockUpdate(pos, updated) } }
        // Server ticks (ADM, per-tick ping): lag behind 20/s when server lags; split/tick timers use them.
        on<TickEvent.Server> { EngineerClient.safely("adr server tick") { session?.onServerTick() } }
        onReceive<ClientboundPlayerPositionPacket> {
            val player = EngineerClient.mc.player
            val abs = if (player != null) PositionMoveRotation.calculateAbsolute(PositionMoveRotation.of(player), change(), relatives()) else change()
            val rel = relatives().map { it.name }
            EngineerClient.mc.execute { EngineerClient.safely("adr tp") { session?.onTeleport(abs.position().x, abs.position().y, abs.position().z, abs.yRot(), abs.xRot(), if (player == null) rel else emptyList()) } }
        }
        // Secret bats squeak quieter than any other bat.
        onReceive<ClientboundSoundPacket> {
            val sound = getSound().value()
            // All sounds at Simon Says device: start-button presses cause no block change.
            if (getX() in 105.0..116.0 && getY() in 116.0..127.0 && getZ() in 87.0..99.0) {
                val id = sound.location().toString(); val x = getX(); val y = getY(); val z = getZ(); val v = getVolume(); val p = getPitch()
                EngineerClient.mc.execute { EngineerClient.safely("adr ss sound") { session?.onSsSound(id, x, y, z, v, p) } }
            }
            if (sound != SoundEvents.BAT_HURT && sound != SoundEvents.BAT_DEATH) return@onReceive
            val x = getX(); val y = getY(); val z = getZ(); val v = getVolume()
            EngineerClient.mc.execute { EngineerClient.safely("adr bat sound") { session?.onBatSound(x, y, z, v) } }
        }
        onReceive<ClientboundTakeItemEntityPacket> {
            val item = getItemId(); val by = getPlayerId()
            EngineerClient.mc.execute { EngineerClient.safely("adr pickup") { session?.onPickup(item, by) } }
        }
        // Raw off network, before chat cleaners hide terminal/device/gate lines report needs. Overlay = action bar.
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) {
            if (overlay) { val c = content; EngineerClient.mc.execute { EngineerClient.safely("adr action bar") { session?.let { it.hud.actionBar(it.currentTick, c) } } }; return@onReceive }
            val text = it.chatText
            val colored = com.adm.events.ChatLines.of(content).legacy(::legacyText)
            // Reply to ADR's own /p list: consumed, hidden.
            var hide = false
            EngineerClient.safely("adr party") { hide = PartyTracker.onChat(text, colored) }
            if (hide) it.cancel()
            if (hidePrivateChats && UploadPacker.privateChat(text)) return@onReceive
            if (hidePartyChat && UploadPacker.partyChat(text)) return@onReceive
            val n = session?.serverTickCount
            EngineerClient.mc.execute { EngineerClient.safely("adr chat") { session?.onChat(text, colored, n) } }
        }
        // Chest lid block event b1 = players with it open -> viewer animates looted chests.
        onReceive<ClientboundBlockEventPacket> {
            if (b0 != 1 || (block != Blocks.CHEST && block != Blocks.TRAPPED_CHEST && block != Blocks.ENDER_CHEST)) return@onReceive
            val at = pos.immutable(); val open = b1
            EngineerClient.mc.execute { EngineerClient.safely("adr chest") { session?.onChestEvent(at, open) } }
        }
        onReceive<ClientboundSetActionBarTextPacket> { val c = text(); EngineerClient.mc.execute { EngineerClient.safely("adr action bar") { session?.let { it.hud.actionBar(it.currentTick, c) } } } }
        onReceive<ClientboundSetTitleTextPacket> { val c = text(); EngineerClient.mc.execute { EngineerClient.safely("adr title") { session?.let { it.hud.title(it.currentTick, false, c) } } } }
        onReceive<ClientboundSetSubtitleTextPacket> { val c = text(); EngineerClient.mc.execute { EngineerClient.safely("adr title") { session?.let { it.hud.title(it.currentTick, true, c) } } } }
        onReceive<ClientboundClearTitlesPacket> { EngineerClient.mc.execute { EngineerClient.safely("adr title") { session?.let { it.hud.title(it.currentTick, false, null) } } } }
        onReceive<ClientboundBossEventPacket> {
            val packet = this
            EngineerClient.mc.execute { EngineerClient.safely("adr boss bar") { session?.let { s -> packet.dispatch(BossBars(s)) } } }
        }
        on<RoomEnterEvent> { EngineerClient.safely("adr room") { session?.onRoomEnter(room?.name) } }

        // Container screens (terminals incl.) for exact terminal times.
        ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
            if (screen !is AbstractContainerScreen<*> || !tracked(screen)) return@register
            EngineerClient.safely("adr gui") {
                val s = session ?: return@safely
                val menu = screen.menu
                val box = screen as ContainerScreenAccessor
                // InventoryMenu has no registered type.
                val type = if (menu is InventoryMenu) "inventory" else runCatching { BuiltInRegistries.MENU.getKey(menu.type)?.toString() }.getOrNull() ?: "unknown"
                recordedScreen = screen
                s.onContainerOpen(screen.title.string, type, box.adrImageWidth(), box.adrImageHeight(), menu.slots.map { intArrayOf(it.x, it.y) })
                s.onContainerTick(menu.slots, menu.carried)
            }
            ScreenMouseEvents.afterMouseClick(screen).register { _, click, _ ->
                EngineerClient.safely("adr gui click") {
                    val box = screen as ContainerScreenAccessor
                    session?.onContainerClick((click.x() - box.adrLeftPos()).toFloat(), (click.y() - box.adrTopPos()).toFloat(), click.button())
                }
                false
            }
            ScreenEvents.remove(screen).register {
                if (recordedScreen === screen) recordedScreen = null
                EngineerClient.safely("adr gui close") { session?.onGuiClose() }
            }
        }
    }

    // Called by GameModeRecordMixin for every sent slot click.
    fun onSlotClick(slot: Int, button: Int, type: String) = EngineerClient.safely("adr slot click") {
        if (hideInventory && trackedScreen() == null) return@safely // hidden window or none (inventory key)
        session?.onSlotClick(slot, button, type)
    }

    // Hide Inventory records only these.
    private val TERMINAL_TITLE = Regex("^(Click in order!|Select all the .+ items!|What starts with: '.+'\\?|Correct all the panes!|Change all to same color!|Click the button on time!)$")

    private fun tracked(screen: AbstractContainerScreen<*>) = !hideInventory || TERMINAL_TITLE.matches(screen.title.string)

    // Only window whose "gui" line was written gets slots/mouse/clicks, even if Hide Inventory toggles.
    private var recordedScreen: AbstractContainerScreen<*>? = null

    private fun trackedScreen() = (EngineerClient.mc.gui.screen() as? AbstractContainerScreen<*>)?.takeIf { it === recordedScreen }

    // Called by GameModeRecordMixin.
    fun onBlockUse(pos: BlockPos) = EngineerClient.safely("adr use") { session?.onBlockUse(pos) }

    // Viewer format: colour (nearest of 16 legacy, else §#rrggbb) then §l§o§n§m§k, re-emitted on each style change; existing § kept.
    internal fun legacyText(message: Component): String {
        val sb = StringBuilder()
        var last = ""
        message.visit(FormattedText.StyledContentConsumer<Unit> { style, text ->
            if (text.isNotEmpty()) {
                val codes = styleCodes(style)
                if (codes != last) { if (last.isNotEmpty()) sb.append("§r"); sb.append(codes); last = codes }
                sb.append(text)
            }
            Optional.empty()
        }, Style.EMPTY)
        return sb.toString()
    }

    private fun styleCodes(style: Style): String {
        val sb = StringBuilder()
        style.color?.let { sb.append(colorCode(it)) }
        if (style.isObfuscated) sb.append("§k")
        if (style.isBold) sb.append("§l")
        if (style.isStrikethrough) sb.append("§m")
        if (style.isUnderlined) sb.append("§n")
        if (style.isItalic) sb.append("§o")
        return sb.toString()
    }

    private val LEGACY = it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<String>().also { m ->
        for (f in ChatFormatting.entries) TextColor.fromLegacyFormat(f)?.let { m.putIfAbsent(it.value, f.toString()) }
    }

    private fun colorCode(color: TextColor): String {
        val legacy = LEGACY.get(color.value)
        return if (legacy != null) legacy else "§#" + String.format(java.util.Locale.ROOT, "%06x", color.value and 0xFFFFFF)
    }

    fun runUrl(id: String) = "https://$SITE/adr/$id"

    // New page of own runs each time, good for an hour; site needs the Mojang sign-in. Off game thread.
    private fun mineUrl(): String? = runCatching {
        val auth = ADRAuth.headerFor(EngineerClient.mc.user.name) ?: return null
        val res = http.send(HttpRequest.newBuilder(URI.create("https://$SITE/adr/api/view")).header("X-ADR-Auth", auth).header("X-Run-Owner", token())
            .timeout(Duration.ofSeconds(30)).POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString())
        if (res.statusCode() != 200) return null
        JsonParser.parseString(res.body()).asJsonObject["url"].asString.takeIf { it.startsWith("https://$SITE/adr/") }
    }.onFailure { EngineerClient.logger.warn("[ec] adr: no link to own runs", it) }.getOrNull()

    private fun withMine(then: (String) -> Unit) {
        Thread.ofVirtual().name("adr-mine").start {
            val url = mineUrl()
            EngineerClient.mc.execute {
                if (url == null) EngineerClient.msg("§cADR: couldn't sign in to the site with your Minecraft account. Try again in a few minutes.") else then(url)
            }
        }
    }

    fun openMine() = withMine(OnlineLink::browse)

    fun uploadNow(file: Path, then: (String?) -> Unit) = upload(file, then)

    // Site stores files as-is (never unpacks) -> summary in header. MIN_PRIORITY: xz pack = seconds of CPU, mustn't slow next world load.
    private fun upload(file: Path, then: ((String?) -> Unit)? = null) {
        Thread.ofPlatform().name("engineerclient-adr-upload").daemon(true).priority(Thread.MIN_PRIORITY).start {
            try {
                // Party uploaders take turns so first one's run is on site for next (waitForSibling).
                val scan = UploadPacker.scan(file, privateRuns)
                val sibling = waitForSibling(scan.summary)
                // Packed once (xz preset 9 = seconds of CPU); retries resend the same file, streamed from disk.
                val packed = pack(file, scan, sibling)
                // Dropped conn (Cloudflare reset, offline) retried 2x (+10s, +1min); "already uploaded" after retry = done.
                var id: String? = null
                try {
                    for ((i, wait) in listOf(0L, 10_000L, 60_000L).withIndex()) {
                        if (wait > 0) Thread.sleep(wait)
                        try {
                            id = sendPacked(packed, scan.summary); break
                        } catch (e: java.io.IOException) {
                            if (i == 2) throw e
                            EngineerClient.logger.warn("[ec] adr upload try ${i + 1} failed, trying again: $e")
                        } catch (e: Refused) {
                            if (!e.message.orEmpty().startsWith("409") || i == 0 && then == null) throw e
                            id = ""; break
                        }
                    }
                } finally {
                    Files.deleteIfExists(packed)
                }
                uploadFailSaid = false
                if (!id.isNullOrEmpty()) com.engineerclient.cleargallery.ClearStore.setViewer(file.fileName.toString(), id)
                then?.let { cb -> EngineerClient.mc.execute { cb(id) } }
                if (uploadedMessage) EngineerClient.msg("§7ADR: uploaded${if (privateRuns) " unlisted" else ""}${if (id.isNullOrEmpty()) "" else " - §f$SITE/adr/$id"}")
            } catch (t: Throwable) {
                then?.let { cb -> EngineerClient.mc.execute { cb(null) } }
                if (t !is Refused) EngineerClient.logger.error("[ec] adr upload failed", t)
                else EngineerClient.logger.warn("[ec] adr upload refused: ${t.message}")
                // Said once until an upload succeeds; Upload Missing Runs resends later.
                if (!uploadFailSaid) {
                    uploadFailSaid = true
                    EngineerClient.msg("§cADR: upload ${if (t is Refused) "refused (${t.message})" else "failed - the site can't be reached"}. Runs are still saved here; §fUpload Missing Runs§c sends them later.")
                }
            }
        }
    }

    private class Refused(message: String) : Exception(message)

    // Party member's run already on site (id) or null. First uploader (site-sorted) goes at once; others wait <=STAGGER_MS per earlier one, polling POLL_MS.
    private fun waitForSibling(summary: JsonObject): String? {
        val self = summary["self"]?.asString?.lowercase() ?: return null
        var until = 0L
        while (true) {
            val (id, uploaders) = askSibling(summary) ?: return null
            if (id != null) return id
            if (until == 0L) {
                // Site didn't list uploaders: assume whole party.
                val names = uploaders ?: summary["party"]?.asJsonArray?.mapNotNull { runCatching { it.asJsonArray[0].asString }.getOrNull() } ?: return null
                val ahead = names.map { it.lowercase() }.distinct().count { it < self }
                if (ahead == 0) return null
                until = System.currentTimeMillis() + ahead * STAGGER_MS
            }
            if (System.currentTimeMillis() >= until) return null
            Thread.sleep(POLL_MS)
        }
    }

    private const val STAGGER_MS = 20_000L
    private const val POLL_MS = 2_500L

    // -> (earlier party upload id?, party uploaders? null=unknown); null if unreachable.
    private fun askSibling(summary: JsonObject): Pair<String?, List<String>?>? = runCatching {
        val res = http.send(HttpRequest.newBuilder(URI.create("$RUNS_URL/sibling")).header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(30)).POST(HttpRequest.BodyPublishers.ofString(summary.toString())).build(), HttpResponse.BodyHandlers.ofInputStream())
        val body = res.body().use { s -> s.readNBytes(64 * 1024).toString(Charsets.UTF_8) }
        if (res.statusCode() != 200) return null
        val o = JsonParser.parseString(body).asJsonObject
        val id = o["id"]?.takeIf { !it.isJsonNull }?.asString?.takeIf { RUN_ID.matches(it) }
        val uploaders = o["uploaders"]?.takeIf { it.isJsonArray }?.asJsonArray?.take(16)?.mapNotNull { runCatching { it.asString }.getOrNull() }
        id to uploaders
    }.onFailure { EngineerClient.logger.warn("[ec] adr: sibling lookup failed", it) }.getOrNull()

    private fun siblingBytes(id: String): ByteArray? {
        // Untrusted upload: size-capped; UploadPacker trusts nothing in it.
        return runCatching {
            val got = http.send(HttpRequest.newBuilder(URI.create("$RUNS_URL/$id")).timeout(Duration.ofMinutes(2)).GET().build(), HttpResponse.BodyHandlers.ofInputStream())
            got.body().use { s ->
                if (got.statusCode() != 200) return null
                // request timeout covers headers only; slow-drip body not covered
                val bytes = java.util.concurrent.CompletableFuture.supplyAsync({ s.readNBytes(SIBLING_MAX + 1) }, { Thread.ofVirtual().start(it) })
                    .get(2, java.util.concurrent.TimeUnit.MINUTES)
                if (bytes.size > SIBLING_MAX) { EngineerClient.logger.warn("[ec] adr: a party member's upload is over ${SIBLING_MAX shr 20} MB, nothing left out"); return null }
                bytes
            }
        }.onFailure { EngineerClient.logger.warn("[ec] adr: sibling download failed", it) }.getOrNull()
    }

    private fun catalogueBytes(name: String): ByteArray? = runCatching {
        val got = http.send(HttpRequest.newBuilder(URI.create("https://$SITE/adr/cat/$name")).timeout(Duration.ofMinutes(2)).GET().build(), HttpResponse.BodyHandlers.ofInputStream())
        got.body().use { s -> if (got.statusCode() != 200) null else s.readNBytes(16 shl 20) }
    }.onFailure { EngineerClient.logger.warn("[ec] adr: catalogue download failed", it) }.getOrNull()

    // Real ones ~few MB.
    private const val SIBLING_MAX = 16 shl 20
    private val RUN_ID = Regex("""[A-Za-z0-9_-]{1,64}""")

    private fun send(file: Path, scan: UploadPacker.Scan = UploadPacker.scan(file, privateRuns), siblingId: String? = askSibling(scan.summary)?.first): String {
        val packed = pack(file, scan, siblingId)
        try {
            return sendPacked(packed, scan.summary)
        } finally {
            Files.deleteIfExists(packed)
        }
    }

    // xz; mobs already in sibling upload dropped (UploadPacker); catalogue numbers replace known entries (Catalogue). -> temp file
    private fun pack(file: Path, scan: UploadPacker.Scan, siblingId: String?): Path {
        val cat = runCatching { Catalogue.load(catDir, ::catalogueBytes) }.onFailure { EngineerClient.logger.warn("[ec] adr: no catalogue", it) }.getOrNull()
        val t0 = System.nanoTime()
        val (packed, left) = UploadPacker.pack(file, scan, siblingId?.let(::siblingBytes), hideParty = hidePartyChat, cat = cat)
        packs++
        EngineerClient.logger.info("[TickWave][AdrPack] {} packed in {} ms -> {} KB (packs this game {})", file.fileName, (System.nanoTime() - t0) / 1_000_000, Files.size(packed) shr 10, packs)
        if (left > 0) EngineerClient.logger.info("[ec] adr: $left mobs left out, already uploaded by a party member")
        return packed
    }

    @Volatile @JvmField var packs = 0

    private fun sendPacked(file: Path, summary: JsonObject): String {
        // Site checks + rate-limits/hour (more for solo). Signed in as recorder (ADRAuth) if possible -> verified.
        val auth = summary["self"]?.asString?.let(ADRAuth::headerFor)
        val req = HttpRequest.newBuilder(URI.create(RUNS_URL))
            .header("X-Run-Summary", summary.toString())
            .header("X-Run-Owner", token())
            .apply { if (auth != null) header("X-ADR-Auth", auth) }
            .header("Content-Type", "application/octet-stream")
            .timeout(Duration.ofMinutes(5))
            .POST(HttpRequest.BodyPublishers.ofFile(file))
            .build()
        val res = http.send(req, HttpResponse.BodyHandlers.ofString())
        if (res.statusCode() != 200) throw Refused("${res.statusCode()}: ${res.body().trim().take(80)}")
        return runCatching { JsonParser.parseString(res.body()).asJsonObject["id"].asString }.getOrDefault("")
    }

    @Volatile private var catchingUp = false

    private var tidied = false
    private const val KEEP_DAYS = 30L
    private val PART_NAME = Regex("""^recording-(.+)\.jsonl\.gz\.part$""")

    // Once/game, background: crash-left .part -> salvaged run; runs > KEEP_DAYS that site has (by recorder+start) deleted.
    private fun tidyRunsFolder() {
        Thread.ofPlatform().name("engineerclient-adr-tidy").daemon(true).priority(Thread.MIN_PRIORITY).start {
            try {
                if (!Files.isDirectory(runsDir)) return@start
                val now = System.currentTimeMillis()
                // live .part is touched every few s
                val parts = Files.list(runsDir).use { s -> s.filter { PART_NAME.matches(it.fileName.toString()) }.toList() }
                for (part in parts) if (now - Files.getLastModifiedTime(part).toMillis() > 30 * 60_000L) salvage(part)
                val old = Files.list(runsDir).use { s ->
                    s.filter { it.fileName.toString().endsWith(".jsonl.gz") && now - Files.getLastModifiedTime(it).toMillis() > KEEP_DAYS * 86_400_000L }.toList()
                }
                if (old.isEmpty()) return@start
                val keys = old.associateWith { runKey(it) }
                val ask = JsonArray().also { arr -> keys.values.filterNotNull().forEach { arr.add(it) } }
                val have = http.send(HttpRequest.newBuilder(URI.create("$RUNS_URL/have")).header("Content-Type", "application/json").header("X-Run-Owner", token())
                    .timeout(Duration.ofSeconds(30)).POST(HttpRequest.BodyPublishers.ofString(ask.toString())).build(), HttpResponse.BodyHandlers.ofString())
                if (have.statusCode() != 200) return@start
                val onSite = JsonParser.parseString(have.body()).asJsonArray.mapTo(HashSet()) { it.asString }
                val gone = old.filter { f -> keys[f]?.let { it in onSite } == true && Files.deleteIfExists(f) }
                if (gone.isNotEmpty()) EngineerClient.logger.info("[ec] adr: deleted ${gone.size} runs over $KEEP_DAYS days old that the viewer has")
            } catch (t: Throwable) {
                EngineerClient.logger.warn("[ec] adr: tidying the runs folder failed", t)
            }
        }
    }

    private fun salvage(part: Path) {
        val stamp = PART_NAME.find(part.fileName.toString())?.groupValues?.get(1) ?: return
        val temp = part.resolveSibling("salvage-$stamp.tmp")
        var lines = 0
        var floor = "unknown"
        var meta = false
        java.util.zip.GZIPOutputStream(Files.newOutputStream(temp)).bufferedWriter(Charsets.UTF_8).use { w ->
            try {
                BufferedReader(InputStreamReader(GZIPInputStream(Files.newInputStream(part)), Charsets.UTF_8)).use { r ->
                    while (true) {
                        val line = r.readLine() ?: break
                        if (lines == 0) meta = line.startsWith("{\"k\":\"meta\"")
                        if (line.startsWith("{\"k\":\"floor\"")) runCatching { floor = JsonParser.parseString(line).asJsonObject["floor"].asString }
                        w.write(line); w.newLine(); lines++
                    }
                }
            } catch (_: java.io.IOException) {
                // truncated where crash cut it
            }
        }
        if (!meta || lines < 2) { Files.deleteIfExists(temp); Files.deleteIfExists(part); return }
        val target = part.resolveSibling("${stamp}_${floor.replace(Regex("[^A-Za-z0-9]+"), "")}.jsonl.gz")
        if (Files.exists(target)) { Files.deleteIfExists(temp); return }
        Files.move(temp, target)
        Files.deleteIfExists(part)
        EngineerClient.logger.info("[ec] adr: saved $lines lines of an unfinished recording as ${target.fileName}")
    }

    fun myRunsLink() = withMine { url ->
        EngineerClient.msg(Component.literal("§7ADR: ").append(
            Component.literal("§b§nyour runs").withStyle { s ->
                s.withClickEvent(net.minecraft.network.chat.ClickEvent.OpenUrl(URI.create(url)))
                    .withHoverEvent(net.minecraft.network.chat.HoverEvent.ShowText(Component.literal("§7Opens your runs of the last 7 days")))
            }
        ).append(Component.literal(" §8(works for an hour - send friends a run's link, not this one)")))
    }

    // Once/install: "Private Runs" -> "Unlisted Runs" (2026-10-30, ADM 1.0.10) lost saved choice; site knows who had it off.
    private fun checkUnlisted() {
        if (unlistedChecked) return
        Thread.ofVirtual().name("adr-unlisted-check").start {
            try {
                val res = http.send(HttpRequest.newBuilder(URI.create("$RUNS_URL/relist")).header("X-Run-Owner", token())
                    .timeout(Duration.ofSeconds(30)).POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString())
                if (res.statusCode() != 200) return@start
                val o = JsonParser.parseString(res.body()).asJsonObject
                if (o["listed"]?.asBoolean == true) {
                    privateRuns = false
                    val n = o["relisted"]?.asInt ?: 0
                    EngineerClient.msg("§7ADR: an update had switched §fUnlisted Runs§7 on - it's off again, as you had it${if (n > 0) ", and your $n runs since are listed again" else ""}.")
                }
                unlistedChecked = true
                com.adm.features.ModuleManager.saveConfigurations()
            } catch (t: Throwable) {
                EngineerClient.logger.warn("[ec] adr: unlisted check failed", t)
            }
        }
    }

    @Volatile private var uploadFailSaid = false

    // Site has a run = same recorder+start; unlisted reported only to owner -> token sent. .part never picked. Ignores Upload Runs.
    // auto: once/game, last AUTO_DAYS, quiet. Run's upload dies with game; 2026-10-28/29 most missing runs saved 1-3s before close.
    private fun uploadMissing(auto: Boolean = false) {

        if (catchingUp) return if (auto) Unit else EngineerClient.msg("§7ADR: already uploading missing runs.")
        catchingUp = true
        // platform MIN_PRIORITY like uploads: packs (xz preset 9) for seconds per run, mustn't compete with the game threads
        Thread.ofPlatform().name("engineerclient-adr-catch-up").daemon(true).priority(Thread.MIN_PRIORITY).start {
            try {
                // after world's first seconds + folder tidy
                if (auto) Thread.sleep(30_000L)
                if (auto && !Files.isDirectory(runsDir)) return@start
                val since = System.currentTimeMillis() - AUTO_DAYS * 86_400_000L
                val local = Files.list(runsDir).use { s -> s.filter { it.fileName.toString().endsWith(".jsonl.gz") && (!auto || Files.getLastModifiedTime(it).toMillis() > since) }.sorted().toList() }
                if (auto && local.isEmpty()) return@start
                val keys = local.associateWith { runKey(it) }
                val ask = JsonArray().also { arr -> keys.values.filterNotNull().forEach { arr.add(it) } }
                // Ask by key: run list omits unlisted runs.
                val have = http.send(HttpRequest.newBuilder(URI.create("$RUNS_URL/have")).header("Content-Type", "application/json").header("X-Run-Owner", token())
                    .timeout(Duration.ofSeconds(30)).POST(HttpRequest.BodyPublishers.ofString(ask.toString())).build(), HttpResponse.BodyHandlers.ofString())
                if (have.statusCode() != 200) throw Refused("run check ${have.statusCode()}")
                val onSite = JsonParser.parseString(have.body()).asJsonArray.mapTo(HashSet()) { it.asString }
                val missing = local.filter { f -> keys[f]?.let { it !in onSite } ?: false }
                if (missing.isEmpty()) return@start if (auto) Unit else EngineerClient.msg("§7ADR: all ${local.size} runs here are already on the viewer.")
                if (!auto) EngineerClient.msg("§7ADR: ${missing.size} of ${local.size} runs aren't on the viewer - uploading them.")
                var done = 0
                for ((i, f) in missing.withIndex()) {
                    try {
                        send(f).takeIf { it.isNotEmpty() }?.let { com.engineerclient.cleargallery.ClearStore.setViewer(f.fileName.toString(), it) }
                        done++
                        if (!auto) EngineerClient.msg("§7ADR: uploaded ${i + 1}/${missing.size} §8(${f.fileName})")
                    } catch (t: Throwable) {
                        // 409: already there (other install, or deleted there) = done.
                        if (t is Refused && t.message?.startsWith("409") == true) continue
                        // 429 hourly limit: rest later.
                        if (t is Refused && t.message?.startsWith("429") == true) {
                            if (auto) { if (done > 0) EngineerClient.msg("§7ADR: uploaded $done run${if (done == 1) "" else "s"} that didn't finish uploading last time."); return@start }
                            EngineerClient.msg("§eADR: $done uploaded - that's the hourly limit. Use Upload Missing Runs again later for the other ${missing.size - done}.")
                            return@start
                        }
                        if (auto) { EngineerClient.logger.warn("[ec] adr catch-up: ${f.fileName}: $t"); continue }
                        EngineerClient.msg("§cADR: ${f.fileName} ${if (t is Refused) "refused (${t.message})" else "failed (${t.javaClass.simpleName})"}")
                    }
                }
                if (!auto) EngineerClient.msg("§aADR: done - $done of ${missing.size} uploaded.")
                else if (done > 0) EngineerClient.msg("§7ADR: uploaded $done run${if (done == 1) "" else "s"} that didn't finish uploading last time.")
            } catch (t: Throwable) {
                EngineerClient.logger.error("[ec] adr catch-up failed", t)
                if (!auto) EngineerClient.msg("§cADR: couldn't check which runs are missing (${t.message ?: t.javaClass.simpleName}).")
            } finally {
                catchingUp = false
            }
        }
    }

    private const val AUTO_DAYS = 3L

    // "recorder|startMs" from meta line; null if unreadable.
    private fun runKey(file: Path): String? = runCatching {
        BufferedReader(InputStreamReader(GZIPInputStream(Files.newInputStream(file)), Charsets.UTF_8)).use { r ->
            val meta = JsonParser.parseString(r.readLine() ?: return null).asJsonObject
            if (meta["k"]?.asString != "meta") return null
            meta["self"].asString + "|" + meta["startMs"].asLong
        }
    }.getOrNull()

    override fun onDisable() {
        session?.finish()
        session = null
        DirtyFeed.follow()
        OnlineLink.close()
        LosslessBridge.syncEnabled()
        Catalogue.clearCache()
        super.onDisable()
    }

    // Entity change events -> session's dirty set (RunRecorder.markDirty). On the bus only while a session exists, so
    // SetData/SetItemSlot events aren't built for ADR off Hypixel. Both fire on the client thread.
    private object DirtyFeed {
        init {
            on<com.adm.events.EntityEvent.SetData> { session?.let { AdrStats.dirtyMarks++; it.markDirty(entity.id) } }
            on<com.adm.events.EntityEvent.SetItemSlot> { session?.let { AdrStats.dirtyMarks++; it.markDirty(entity.id) } }
        }

        fun follow() {
            if (session != null && ADR.enabled) com.adm.events.core.EventBus.subscribe(this) else com.adm.events.core.EventBus.unsubscribe(this)
        }
    }
}

private class BossBars(private val s: RunRecorder) : ClientboundBossEventPacket.Handler {
    override fun add(id: java.util.UUID, name: Component, progress: Float, color: net.minecraft.world.BossEvent.BossBarColor, overlay: net.minecraft.world.BossEvent.BossBarOverlay, darkenScreen: Boolean, playMusic: Boolean, createWorldFog: Boolean) =
        s.hud.bossBar(s.currentTick, id, name, progress, false)
    override fun remove(id: java.util.UUID) = s.hud.bossBar(s.currentTick, id, null, null, true)
    override fun updateProgress(id: java.util.UUID, progress: Float) = s.hud.bossBar(s.currentTick, id, null, progress, false)
    override fun updateName(id: java.util.UUID, name: Component) = s.hud.bossBar(s.currentTick, id, name, null, false)
}
