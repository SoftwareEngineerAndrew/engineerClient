package com.engineerclient.culling

import java.util.Locale

// Guessed dungeon-culling numbers (not derived from DungeonFrame / captures), in one place. DEF_* = value shipped before
// they were surfaced (pinned by CullTunablesTest); live fields written from Chunk Culling > Tuning, shown on the Culling HUD.
object CullTunables {
    // PortalRule: doorway hops past the camera's room, padding (blocks) around each doorway box, extra FOV (deg),
    // camera height above which nothing is culled, FOV clamp, aspect floor, near-plane depth (blocks).
    const val DEF_MAX_STEPS = 5
    const val DEF_MARGIN = 1.5
    const val DEF_ANGLE_MARGIN_DEG = 15.0
    const val DEF_ROOF_Y = 105.0
    const val DEF_FOV_MIN = 30.0
    const val DEF_FOV_MAX = 150.0
    const val DEF_ASPECT_FLOOR = 0.5
    const val DEF_DEPTH_EPSILON = 0.1
    // Top of the box a wall-less join / broken wall is projected with (bottom 0).
    const val DEF_JOIN_TOP_Y = 140.0
    // TileRule: Hypixel rooms <= 4 tiles; a bigger joined room = singleplayer world -> cull nothing.
    const val DEF_MAX_ROOM = 8
    // DungeonCullEngine: camera rotation / FOV change (deg) that re-solves the portal BFS.
    const val DEF_RESOLVE_ANGLE_DEG = 0.25f
    const val DEF_RESOLVE_FOV_DEG = 0.5f
    // DungeonCullEngine link cache: how long a read GAP / door / UNKNOWN link is trusted (ms) and per-slot stagger (ms).
    const val DEF_LINK_GAP_MS = 1000L
    const val DEF_LINK_OPEN_MS = 10_000L
    const val DEF_LINK_UNKNOWN_MS = 100L
    const val DEF_LINK_STAGGER_MS = 16L
    // PovCull (POV Previews): doorway hops through the shared portal BFS (PortalBfs). Was PovCull.MAX_STEPS ("rooms this far
    // apart in a line exceed any view distance"); kept separate from maxSteps so unifying the solver changed no answer.
    const val DEF_POV_MAX_STEPS = 6
    // Event-driven doorway links: "[CULL][LINK_SHADOW]" mismatch lines logged per world (all are counted).
    const val DEF_SHADOW_LOG_BUDGET = 50

    @JvmField var povMaxSteps = DEF_POV_MAX_STEPS
    @JvmField var shadowLogBudget = DEF_SHADOW_LOG_BUDGET

    @JvmField var maxSteps = DEF_MAX_STEPS
    @JvmField var margin = DEF_MARGIN
    @JvmField var angleMarginDeg = DEF_ANGLE_MARGIN_DEG
    @JvmField var roofY = DEF_ROOF_Y
    @JvmField var fovMin = DEF_FOV_MIN
    @JvmField var fovMax = DEF_FOV_MAX
    @JvmField var aspectFloor = DEF_ASPECT_FLOOR
    @JvmField var depthEpsilon = DEF_DEPTH_EPSILON
    @JvmField var joinTopY = DEF_JOIN_TOP_Y
    @JvmField var maxRoom = DEF_MAX_ROOM
    @JvmField var resolveAngleDeg = DEF_RESOLVE_ANGLE_DEG
    @JvmField var resolveFovDeg = DEF_RESOLVE_FOV_DEG
    @JvmField var linkGapMs = DEF_LINK_GAP_MS
    @JvmField var linkOpenMs = DEF_LINK_OPEN_MS
    @JvmField var linkUnknownMs = DEF_LINK_UNKNOWN_MS
    @JvmField var linkStaggerMs = DEF_LINK_STAGGER_MS

    // Exact View (default) projects through the frame's rendered view and re-solves on any camera change: margin,
    // angleMarginDeg, fovMin/Max, aspectFloor, depthEpsilon, resolve*Deg and maxSteps above apply with it off only.
    // Ray tripwire (debug): one sample every N frames, M rays each, D blocks long; FALSE_CULL lines logged per world.
    const val DEF_RAY_SAMPLE_FRAMES = 30
    const val DEF_RAY_COUNT = 64
    const val DEF_RAY_MAX_DIST = 192.0
    const val DEF_RAY_LOG_BUDGET = 40
    // Particle Culling "Keep Nearby" radius (blocks; was the literal 16.0 = 4 squared).
    const val DEF_PARTICLE_KEEP_NEAR = 4.0
    // Consecutive frames without the Sodium frame hook (or with a mask no solve validated) before [CULL][HOOK_DEAD] and
    // fail-open. Vanilla skips terrain setup on exactly one frame after a renderer reload (shouldInvalidateCompiledGeometry).
    const val DEF_HOOK_DEAD_FRAMES = 2

    @JvmField var raySampleFrames = DEF_RAY_SAMPLE_FRAMES
    @JvmField var rayCount = DEF_RAY_COUNT
    @JvmField var rayMaxDist = DEF_RAY_MAX_DIST
    @JvmField var rayLogBudget = DEF_RAY_LOG_BUDGET
    @JvmField var particleKeepNear = DEF_PARTICLE_KEEP_NEAR
    @JvmField var hookDeadFrames = DEF_HOOK_DEAD_FRAMES

    fun describeView(): String = String.format(
        Locale.ROOT,
        "rays every %d frames x%d to %.0f (log %d) | ptc keep %.1f | hook dead after %d",
        raySampleFrames, rayCount, rayMaxDist, rayLogBudget, particleKeepNear, hookDeadFrames,
    )


    // Bumped on any change so the engine re-solves with the new numbers instead of waiting for a camera move.
    @JvmField var version = 0

    fun describe(): String = String.format(
        Locale.ROOT,
        "Tun steps %d (pov %d) margin %.1f +%.0fdeg roof %.0f fov %.0f..%.0f asp>=%.1f depth %.2f joinTop %.0f | room<=%d | resolve %.2f/%.2fdeg | link %d/%d/%d+%dms | shadow log %d",
        maxSteps, povMaxSteps, margin, angleMarginDeg, roofY, fovMin, fovMax, aspectFloor, depthEpsilon, joinTopY, maxRoom, resolveAngleDeg, resolveFovDeg,
        linkGapMs, linkOpenMs, linkUnknownMs, linkStaggerMs, shadowLogBudget,
    )
}
