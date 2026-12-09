package com.engineerclient.culling

import com.engineerclient.EngineerClient
import java.util.concurrent.atomic.AtomicLong

// Runtime tripwires of the cull hooks. The frame clock ticks at LevelExtractor.extract HEAD (CullFrameClockMixin, every
// rendered frame); every mask reader runs inside that extract after the solve (Sodium setupTerrain -> prepareFrame solve ->
// render lists; entities; block entities; particles). A mask counts as fresh only in the frame a solve validated it.
// - Render-thread checks (CullState.culls, particle render cull) refuse a stale mask: nothing culled (fail open).
// - Sodium's async graph pass refuses a mask older than the previous frame.
// - At extract RETURN: an active mask nobody validated this frame, or Sodium loaded and its frame hook missing while the
//   engine is active, for CullTunables.hookDeadFrames frames -> "[CULL][HOOK_DEAD]" (budgeted) and the mask is cleared.
object CullHealth {
    // rendered frames (LevelExtractor.extract), render thread writes; volatile for Sodium's cull thread
    @Volatile @JvmField var frame = 0L
    @Volatile @JvmField var validFrame = -1L

    // session totals (never reset): Culling HUD
    @JvmField var frameHooks = 0L
    @JvmField var vanillaHooks = 0L
    @JvmField val occlusionPasses = AtomicLong()
    @JvmField val occlusionStale = AtomicLong()
    @JvmField var staleRefusals = 0L
    @JvmField var hookDeadEvents = 0L

    private var frameHookThisFrame = false
    private var missed = 0
    private var missedHook = 0
    private var logged = 0
    private const val LOG_BUDGET = 20

    @JvmField val sodiumLoaded: Boolean = runCatching {
        net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium")
    }.getOrDefault(false)

    @JvmStatic
    fun beginExtract() {
        frame++
        ParticleCulling.newFrame()
        frameHookThisFrame = false
    }

    @JvmStatic
    fun onFrameHook() {
        frameHooks++
        frameHookThisFrame = true
        if (chunkHookDead) {
            chunkHookDead = false
            EngineerClient.logger.warn("[CULL][HOOK_BACK] frame={} chunk-cull frame hook runs again", frame)
        }
    }

    @JvmStatic
    fun onVanillaHook() {
        vanillaHooks++
    }

    @JvmStatic
    fun validated() {
        validFrame = frame
    }

    @JvmStatic
    fun fresh(): Boolean = validFrame == frame

    // Sodium's cull thread at findVisible HEAD: the mask may be from this frame or the previous one (a pass scheduled at the
    // end of one frame can start after the next frame's solve), never older.
    @JvmStatic
    fun freshForGraph(): Boolean {
        occlusionPasses.incrementAndGet()
        val ok = validFrame >= frame - 1
        if (!ok) occlusionStale.incrementAndGet()
        return ok
    }

    // Latched when Sodium is loaded but its chunk-cull frame hook stopped running: DungeonCullEngine then publishes no chunk
    // mask (entity / particle tile culling still works off its own per-frame solve). Cleared by the next frame hook.
    @JvmField var chunkHookDead = false

    // frustumCaptured: vanilla skips terrain setup while the debug frustum is frozen
    @JvmStatic
    fun endExtract(frustumCaptured: Boolean) {
        val engineActive = DungeonCullEngine.lastActive && ChunkCulling.enabled
        if (sodiumLoaded && engineActive && !frameHookThisFrame && !frustumCaptured) missedHook++ else missedHook = 0
        if (missedHook >= CullTunables.hookDeadFrames) {
            if (!chunkHookDead) {
                chunkHookDead = true
                report("chunk-cull frame hook (Sodium RenderSectionManager.prepareFrame) did not run")
            }
            if (CullState.graphMask != null || CullState.viewMask != null) {
                CullState.setMasks(null, null)
                CullState.vanillaDirty = true
            }
        }
        val active = CullState.viewMask != null || CullState.visibleTiles != 0L
        if (!active || validFrame == frame) {
            missed = 0
            return
        }
        missed++
        if (missed < CullTunables.hookDeadFrames) return
        report("no solve validated the active mask this frame")
        CullState.clear()
        CullState.vanillaDirty = true
    }

    private fun report(why: String) {
        hookDeadEvents++
        if (logged < LOG_BUDGET) {
            logged++
            EngineerClient.logger.warn("[CULL][HOOK_DEAD] frame={} reason=\"{}\" mask={} tiles=0x{} validFrame={} frameHooks={} sodium={} -> fail open",
                frame, why, CullState.viewMask != null, java.lang.Long.toHexString(CullState.visibleTiles), validFrame, frameHooks, sodiumLoaded)
        }
    }

    fun resetWorld() {
        logged = 0
        missed = 0
    }
}
