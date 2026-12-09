package adm.line

import net.minecraft.client.Minecraft
import net.minecraft.network.ConnectionProtocol
import net.minecraft.network.DisconnectionDetails
import net.minecraft.network.PacketListener
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.PacketFlow
import net.minecraft.network.protocol.common.*
import net.minecraft.network.protocol.configuration.*
import net.minecraft.network.protocol.cookie.*
import net.minecraft.network.protocol.game.*
import net.minecraft.network.protocol.ping.*
import net.minecraft.util.Util
import org.slf4j.LoggerFactory

sealed interface Event

data class Failed(val name: String, val error: String) : Event

// A packet calls its own method on the encoder (packet.handle), and each method belongs to one family. A packet a
// new Minecraft adds doesn't build until a family takes it or Dropped lists it.
object Encoder : Session, Terrain, Entities, You, Texts, Menus, Sounds, Dropped {
    @JvmField
    @Volatile
    var enabled: Boolean = false
    @JvmField
    @Volatile
    var inDungeon: Boolean = false
    // When true, told/sent/frame/netty/hypixel push into AsyncEncoder's lock-free SPSC ring (ec-lossless-enc thread).
    var async: Boolean = false
        set(value) {
            field = value
            if (value && (clockUs === LIVE_CLOCK_US || clockUs == null)) clockUs = ASYNC_CLOCK_US
            else if (!value && clockUs === ASYNC_CLOCK_US) clockUs = if (live) LIVE_CLOCK_US else null
        }
    private val LIVE_CLOCK_US: () -> Long = { System.nanoTime() / 1000L }
    private val ASYNC_CLOCK_US: () -> Long = { AsyncEncoder.currentTsUs }
    var clockUs: (() -> Long)? = LIVE_CLOCK_US
    internal fun wallMs(): Long = if (clockUs === ASYNC_CLOCK_US) AsyncEncoder.currentWallMs else System.currentTimeMillis()
    // chat text that never goes on the log (private, guild, party): set by the host, which knows Hypixel's formats
    @Volatile
    var hideChat: ((String) -> Boolean)? = null
    internal fun hides(text: String) = hideChat?.invoke(text) == true
    private val LOGGER = LoggerFactory.getLogger("ec-lossless")
    private val failedTypes = HashSet<Class<*>>()
    var live = true
        set(value) {
            field = value
            if (!value && (clockUs === LIVE_CLOCK_US || clockUs === ASYNC_CLOCK_US)) clockUs = null
            else if (value && clockUs == null) clockUs = if (async) ASYNC_CLOCK_US else LIVE_CLOCK_US
        }
    // Worker-owned snapshots captured on the game thread so ec-lossless-enc never touches Minecraft.getInstance().
    internal var liveServerIp: String? = null
    internal var livePlayerUuid: java.util.UUID? = null
    internal var livePlayerName: String? = null
    internal var liveEnabledSettings: Map<String, Map<String, Any>>? = null
    // every packet as a raw event: the run harness, and the log once it keeps raw
    var all = false
    // cosmetics and mining progress go on the log too: the recording's extras setting
    var extras = false
    var tap: ((Event) -> Unit)? = null
    var stats: HashMap<String, Int>? = null
    var tick = 0
        internal set
    internal val mc get() = Minecraft.getInstance()
    val write: (Line) -> Unit = { Log.write(tick, it) }
    // per-packet classification: 0 = unknown, 1 = templated, 2 = dropped
    private var state = 0
    internal fun claim() { state = 1 }
    internal fun drop() { state = 2 }

    // Live wall-clock / monotonic timing state (active only when clockUs != null)
    private var lastTickUs = Long.MIN_VALUE
    private var lastTsUs = Long.MIN_VALUE
    private var ticksSinceClock = 0

    internal fun resetClock(nowUs: Long = Long.MIN_VALUE) {
        lastTickUs = nowUs
        lastTsUs = nowUs
        ticksSinceClock = 0
    }

    internal fun onClientTickEnd() {
        val clk = clockUs ?: return
        val nowUs = clk()
        val dt = if (lastTickUs == Long.MIN_VALUE) 0 else (nowUs - lastTickUs).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        lastTickUs = nowUs
        lastTsUs = nowUs
        write(SessDt(dt))
        if (++ticksSinceClock >= 1200) {
            ticksSinceClock = 0
            write(SessClock(wallMs(), nowUs))
        }
    }

    internal fun emitTs() {
        val clk = clockUs ?: return
        val nowUs = clk()
        val delta = if (lastTsUs == Long.MIN_VALUE) 0 else (nowUs - lastTsUs).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        lastTsUs = nowUs
        write(SessTs(delta))
    }

    inline fun <reified E : Event> raw(make: () -> E) { if (all || Bus.wants(E::class.java)) emit(make()) }

    fun emit(e: Event) {
        tap?.invoke(e)
        Bus.post(e)
    }

    fun captureEnvSnapshot(): AsyncEncoder.EnvSnapshot? {
        if (!live) return null
        val client = mc
        val player = client.player
        return AsyncEncoder.EnvSnapshot(
            registries = client.connection?.registryAccess(),
            serverIp = client.currentServer?.ip,
            playerId = player?.id ?: -1,
            playerUuid = player?.gameProfile?.id() ?: player?.uuid,
            playerName = player?.gameProfile?.name(),
            enabledSettings = runCatching { RunManifest.settingsSupplier?.invoke() }.getOrNull(),
        )
    }

    fun told(p: Packet<*>) {
        if (!enabled) return
        if (async) {
            if (!inDungeon && !AsyncEncoder.needsPreDungeon(p)) return
            if (p is ClientboundLoginPacket) captureEnvSnapshot()?.let(AsyncEncoder::enqueueEnv)
            AsyncEncoder.enqueueTold(p)
            return
        }
        take(p, 0)
    }

    fun sent(p: Packet<*>) {
        if (!enabled) return
        if (live && !mc.isSameThread) return mc.execute { sent(p) }
        if (async) {
            if (!inDungeon) return
            AsyncEncoder.enqueueSent(p)
            return
        }
        take(p, 1)
    }

    fun frame() {
        if (!enabled) return
        You.frame()
    }

    @JvmOverloads
    fun netty(p: Packet<*>, now: Long = Util.getMillis()) {
        if (!enabled) return
        if (p is ClientboundPongResponsePacket) {
            val ms = (now - p.time()).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
            later {
                if (!enabled) return@later
                if (async) {
                    if (inDungeon) AsyncEncoder.enqueuePong(ms)
                } else {
                    recordPongDirect(ms)
                }
            }
        }
    }

    internal fun recordPongDirect(ms: Int) {
        if (Rooms.on) {
            write(SessRtt(ms))
            RunManifest.recordRtt(ms)
        }
        raw { Rtt(ms.toLong()) }
    }

    fun hypixel(e: Event) {
        if (!enabled) return
        later {
            if (!enabled) return@later
            if (async) {
                if (e is Location) {
                    val entering = e.mode == "dungeon"
                    if (entering) {
                        captureEnvSnapshot()?.let(AsyncEncoder::enqueueEnv)
                        You.resetLiveFrameCache()
                        You.pollSensitivity(force = true)
                        inDungeon = true
                        AsyncEncoder.enqueueHypixel(e)
                    } else {
                        AsyncEncoder.enqueueHypixel(e)
                        inDungeon = false
                    }
                } else {
                    AsyncEncoder.enqueueHypixel(e)
                }
            } else {
                if (e is Location) inDungeon = e.mode == "dungeon"
                Session.hypixel(e)
            }
        }
    }

    fun reset() {
        tick = 0
        resetClock()
        RunManifest.reset()
        RunManifest.clearSessionCache()
        Blocks.reset()
        You.reset()
        Mates.reset()
        Mobs.reset()
        Projectiles.reset()
        Stands.reset()
        Displays.reset()
        MiscEntities.reset()
        EntUuids.reset()
        MenuLog.reset()
        SoundLog.reset()
        MiscLog.reset()
        ParticleLog.reset()
        TabLog.reset()
        TextLog.reset()
        Items.resetRun()
        BinItems.resetRun()
        DataDefs.resetRun()
        AttrDefs.resetRun()
        GearDefs.resetRun()
        Grids.resetBiomes()
    }

    internal fun takeDirect(p: Packet<*>, dir: Int) = take(p, dir)

    @Suppress("UNCHECKED_CAST")
    private fun take(p: Packet<*>, dir: Int) {
        val prev = state
        state = 0
        val linesBefore = Log.lines
        try {
            (p as Packet<PacketListener>).handle(this)
            val s = state
            if (Rooms.on) {
                stats?.merge(when (s) { 1 -> "packets: templated"; 2 -> "packets: dropped"; else -> "packets: unknown" }, 1, Int::plus)
                if (s == 0 && Log.keepRaw) {
                    val data = Values.encodePacket(dir, p)
                    if (data != null) Log.write(tick, RawPacket(dir, data))
                }
            }
        } catch (t: Exception) {
            if (failedTypes.add(p.javaClass)) LOGGER.warn("Lossless encoder failed on {}", p.javaClass.simpleName, t)
            stats?.merge("packets: failed", 1, Int::plus)
            // nothing of it reached the log: keep it whole as a raw packet instead
            if (Rooms.on && Log.keepRaw && Log.lines == linesBefore && state != 2) {
                try {
                    Values.encodePacket(dir, p)?.let { Log.write(tick, RawPacket(dir, it)) }
                } catch (e: Exception) {
                    LOGGER.warn("Lossless raw fallback failed on {}", p.javaClass.simpleName, e)
                }
            }
            emit(Failed(p.javaClass.simpleName, t.toString()))
        } finally {
            state = prev
        }
    }

    private inline fun later(crossinline f: () -> Unit) = if (!live || mc.isSameThread) f() else mc.execute { f() }
}

interface Family : ClientGamePacketListener, ClientConfigurationPacketListener, ServerGamePacketListener, ServerConfigurationPacketListener {
    override fun protocol() = ConnectionProtocol.PLAY
    override fun flow() = PacketFlow.CLIENTBOUND
    override fun onPacketError(p: Packet<*>, e: Exception) {}
    override fun onDisconnect(d: DisconnectionDetails) {}
    override fun isAcceptingMessages() = true
}

// The protocol's own bookkeeping, and what can't happen or can't change a run (docs/raw.md "Dropped").
interface Dropped : Family {
    override fun handleAcceptCodeOfConduct(p: ServerboundAcceptCodeOfConductPacket) = Encoder.drop()
    override fun handleAwardStats(p: ClientboundAwardStatsPacket) = Encoder.drop()
    override fun handleBlockEntityTagQuery(p: ServerboundBlockEntityTagQueryPacket) = Encoder.drop()
    override fun handleChangeDifficulty(p: ClientboundChangeDifficultyPacket) = Encoder.drop()
    override fun handleChangeDifficulty(p: ServerboundChangeDifficultyPacket) = Encoder.drop()
    override fun handleChangeGameMode(p: ServerboundChangeGameModePacket) = Encoder.drop()
    override fun handleChatAck(p: ServerboundChatAckPacket) = Encoder.drop()
    override fun handleChatSessionUpdate(p: ServerboundChatSessionUpdatePacket) = Encoder.drop()
    override fun handleChunkBatchFinished(p: ClientboundChunkBatchFinishedPacket) = Encoder.drop()
    override fun handleChunkBatchReceived(p: ServerboundChunkBatchReceivedPacket) = Encoder.drop()
    override fun handleChunkBatchStart(p: ClientboundChunkBatchStartPacket) = Encoder.drop()
    override fun handleCodeOfConduct(p: ClientboundCodeOfConductPacket) = Encoder.drop()
    override fun handleCommands(p: ClientboundCommandsPacket) = Encoder.drop()
    override fun handleCommandSuggestions(p: ClientboundCommandSuggestionsPacket) = Encoder.drop()
    override fun handleConfigurationAcknowledged(p: ServerboundConfigurationAcknowledgedPacket) = Encoder.drop()
    override fun handleConfigurationFinished(p: ClientboundFinishConfigurationPacket) = Encoder.drop()
    override fun handleConfigurationFinished(p: ServerboundFinishConfigurationPacket) = Encoder.drop()
    override fun handleConfigurationStart(p: ClientboundStartConfigurationPacket) = Encoder.drop()
    override fun handleCookieResponse(p: ServerboundCookieResponsePacket) = Encoder.drop()
    override fun handleCustomChatCompletions(p: ClientboundCustomChatCompletionsPacket) = Encoder.drop()
    override fun handleCustomCommandSuggestions(p: ServerboundCommandSuggestionPacket) = Encoder.drop()
    override fun handleCustomPayload(p: ClientboundCustomPayloadPacket) = Encoder.drop()
    override fun handleCustomPayload(p: ServerboundCustomPayloadPacket) = Encoder.drop()
    override fun handleCustomReportDetails(p: ClientboundCustomReportDetailsPacket) = Encoder.drop()
    override fun handleDebugBlockValue(p: ClientboundDebugBlockValuePacket) = Encoder.drop()
    override fun handleDebugChunkValue(p: ClientboundDebugChunkValuePacket) = Encoder.drop()
    override fun handleDebugEntityValue(p: ClientboundDebugEntityValuePacket) = Encoder.drop()
    override fun handleDebugEvent(p: ClientboundDebugEventPacket) = Encoder.drop()
    override fun handleDebugSample(p: ClientboundDebugSamplePacket) = Encoder.drop()
    override fun handleDebugSubscriptionRequest(p: ServerboundDebugSubscriptionRequestPacket) = Encoder.drop()
    override fun handleEnabledFeatures(p: ClientboundUpdateEnabledFeaturesPacket) = Encoder.drop()
    override fun handleEntityTagQuery(p: ServerboundEntityTagQueryPacket) = Encoder.drop()
    override fun handleGameRuleValues(p: ClientboundGameRuleValuesPacket) = Encoder.drop()
    override fun handleGameTestHighlightPos(p: ClientboundGameTestHighlightPosPacket) = Encoder.drop()
    override fun handleInitializeBorder(p: ClientboundInitializeBorderPacket) = Encoder.drop()
    override fun handleJigsawGenerate(p: ServerboundJigsawGeneratePacket) = Encoder.drop()
    override fun handleKeepAlive(p: ClientboundKeepAlivePacket) = Encoder.drop()
    override fun handleKeepAlive(p: ServerboundKeepAlivePacket) = Encoder.drop()
    override fun handleLockDifficulty(p: ServerboundLockDifficultyPacket) = Encoder.drop()
    override fun handleLowDiskSpaceWarning(p: ClientboundLowDiskSpaceWarningPacket) = Encoder.drop()
    override fun handlePaddleBoat(p: ServerboundPaddleBoatPacket) = Encoder.drop()
    override fun handlePingRequest(p: ServerboundPingRequestPacket) = Encoder.drop()
    override fun handlePlaceRecipe(p: ClientboundPlaceGhostRecipePacket) = Encoder.drop()
    override fun handlePlaceRecipe(p: ServerboundPlaceRecipePacket) = Encoder.drop()
    override fun handlePongResponse(p: ClientboundPongResponsePacket) = Encoder.drop()
    override fun handleRecipeBookAdd(p: ClientboundRecipeBookAddPacket) = Encoder.drop()
    override fun handleRecipeBookChangeSettingsPacket(p: ServerboundRecipeBookChangeSettingsPacket) = Encoder.drop()
    override fun handleRecipeBookRemove(p: ClientboundRecipeBookRemovePacket) = Encoder.drop()
    override fun handleRecipeBookSeenRecipePacket(p: ServerboundRecipeBookSeenRecipePacket) = Encoder.drop()
    override fun handleRecipeBookSettings(p: ClientboundRecipeBookSettingsPacket) = Encoder.drop()
    override fun handleRegistryData(p: ClientboundRegistryDataPacket) = Encoder.drop()
    override fun handleRequestCookie(p: ClientboundCookieRequestPacket) = Encoder.drop()
    override fun handleResetChat(p: ClientboundResetChatPacket) = Encoder.drop()
    override fun handleResourcePackPop(p: ClientboundResourcePackPopPacket) = Encoder.drop()
    override fun handleResourcePackPush(p: ClientboundResourcePackPushPacket) = Encoder.drop()
    override fun handleResourcePackResponse(p: ServerboundResourcePackPacket) = Encoder.drop()
    override fun handleSeenAdvancements(p: ServerboundSeenAdvancementsPacket) = Encoder.drop()
    override fun handleSelectAdvancementsTab(p: ClientboundSelectAdvancementsTabPacket) = Encoder.drop()
    override fun handleSelectKnownPacks(p: ClientboundSelectKnownPacks) = Encoder.drop()
    override fun handleSelectKnownPacks(p: ServerboundSelectKnownPacks) = Encoder.drop()
    override fun handleServerData(p: ClientboundServerDataPacket) = Encoder.drop()
    override fun handleServerLinks(p: ClientboundServerLinksPacket) = Encoder.drop()
    override fun handleSetBeaconPacket(p: ServerboundSetBeaconPacket) = Encoder.drop()
    override fun handleSetBorderCenter(p: ClientboundSetBorderCenterPacket) = Encoder.drop()
    override fun handleSetBorderLerpSize(p: ClientboundSetBorderLerpSizePacket) = Encoder.drop()
    override fun handleSetBorderSize(p: ClientboundSetBorderSizePacket) = Encoder.drop()
    override fun handleSetBorderWarningDelay(p: ClientboundSetBorderWarningDelayPacket) = Encoder.drop()
    override fun handleSetBorderWarningDistance(p: ClientboundSetBorderWarningDistancePacket) = Encoder.drop()
    override fun handleSetChunkCacheCenter(p: ClientboundSetChunkCacheCenterPacket) = Encoder.drop()
    override fun handleSetChunkCacheRadius(p: ClientboundSetChunkCacheRadiusPacket) = Encoder.drop()
    override fun handleSetCommandBlock(p: ServerboundSetCommandBlockPacket) = Encoder.drop()
    override fun handleSetCommandMinecart(p: ServerboundSetCommandMinecartPacket) = Encoder.drop()
    override fun handleSetCreativeModeSlot(p: ServerboundSetCreativeModeSlotPacket) = Encoder.drop()
    override fun handleSetGameRule(p: ServerboundSetGameRulePacket) = Encoder.drop()
    override fun handleSetJigsawBlock(p: ServerboundSetJigsawBlockPacket) = Encoder.drop()
    override fun handleSetSimulationDistance(p: ClientboundSetSimulationDistancePacket) = Encoder.drop()
    override fun handleSetSpawn(p: ClientboundSetDefaultSpawnPositionPacket) = Encoder.drop()
    override fun handleSetStructureBlock(p: ServerboundSetStructureBlockPacket) = Encoder.drop()
    override fun handleSetTestBlock(p: ServerboundSetTestBlockPacket) = Encoder.drop()
    override fun handleStoreCookie(p: ClientboundStoreCookiePacket) = Encoder.drop()
    override fun handleTagQueryPacket(p: ClientboundTagQueryPacket) = Encoder.drop()
    override fun handleTeleportToEntityPacket(p: ServerboundTeleportToEntityPacket) = Encoder.drop()
    override fun handleTestInstanceBlockAction(p: ServerboundTestInstanceBlockActionPacket) = Encoder.drop()
    override fun handleTestInstanceBlockStatus(p: ClientboundTestInstanceBlockStatus) = Encoder.drop()
    override fun handleTransfer(p: ClientboundTransferPacket) = Encoder.drop()
    override fun handleUpdateAdvancementsPacket(p: ClientboundUpdateAdvancementsPacket) = Encoder.drop()
    override fun handleUpdateRecipes(p: ClientboundUpdateRecipesPacket) = Encoder.drop()
    override fun handleUpdateTags(p: ClientboundUpdateTagsPacket) = Encoder.drop()
}
