package adm.features.performance

import adm.features.screens.Screens
import net.minecraft.client.Minecraft
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.decoration.ArmorStand
import kotlin.math.abs

/**
 * Latency-safe 0.1% low pacer and zero-cost bypasses:
 *  - Spreads bulk distant chunk load/unload packets across frames (350us/frame budget)
 *    while keeping ALL combat/movement/GUI/entity/block/nearby-chunk packets instant (0ms added latency).
 *  - Forces nearby chunk rebuilds async instead of blocking the render thread (kills 4.9ms compileSync spikes).
 *  - Bypasses the light engine whenever Fullbright is active.
 *  - Skips redundant physics ticks on stationary invisible marker ArmorStands (SkyBlock holograms).
 */
object FramePacer {
    // Max nanoseconds per frame spent draining deferred distant chunk packets.
    private const val CHUNK_BUDGET_NS = 350_000L
    // Chunks within this Chebyshev distance of the player are ALWAYS processed immediately (zero pop-in).
    private const val NEAR_CHUNK_RADIUS = 2

    @Volatile var totalPacedChunks: Long = 0L; private set
    @Volatile var currentDeferredQueue: Int = 0; private set

    @JvmStatic
    fun pacingOn(): Boolean = Performance.enabled && Performance.framePacing

    @JvmStatic
    fun lightBypassOn(): Boolean = Performance.enabled && Performance.lightBypass &&
        (com.engineerclient.render.Visibility.fullbright() || Screens.fullbrightOn())

    @JvmStatic
    fun asyncCompileOn(): Boolean = Performance.enabled && Performance.framePacing

    @JvmStatic
    fun shouldDeferPacket(packet: Packet<*>): Boolean {
        if (packet !is ClientboundLevelChunkWithLightPacket && packet !is ClientboundForgetLevelChunkPacket) return false
        if (!pacingOn()) return false
        val mc = Minecraft.getInstance()
        val player = mc.player ?: return false
        // Never defer chunks during initial spawn/world load so spawn chunks finish immediately.
        if (player.tickCount < 20) return false
        if (packet is ClientboundForgetLevelChunkPacket) return true
        val chunk = packet as ClientboundLevelChunkWithLightPacket
        val pcx = player.chunkPosition().x
        val pcz = player.chunkPosition().z
        return abs(chunk.x - pcx) > NEAR_CHUNK_RADIUS || abs(chunk.z - pcz) > NEAR_CHUNK_RADIUS
    }

    @JvmStatic
    fun chunkBudgetNs(): Long = CHUNK_BUDGET_NS

    @JvmStatic
    fun recordPacedChunk(remainingQueueSize: Int) {
        totalPacedChunks++
        currentDeferredQueue = remainingQueueSize
    }

    @JvmStatic
    fun updateDeferredQueue(size: Int) {
        currentDeferredQueue = size
    }

    @JvmStatic
    fun shouldSkipEntityTick(entity: Entity): Boolean {
        if (!Performance.enabled) return false
        // Hypixel spawns 100+ stationary invisible marker armor stands for name tags & holograms.
        // Server packets still update their exact position/metadata; client physics tick is pure waste.
        if (entity is ArmorStand) {
            return entity.isMarker && entity.isNoGravity && entity.isInvisible && entity.passengers.isEmpty()
        }
        return false
    }

    fun reset() {
        totalPacedChunks = 0L
        currentDeferredQueue = 0
    }
}
