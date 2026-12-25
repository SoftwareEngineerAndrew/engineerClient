package com.engineerclient.render.overlay

import com.engineerclient.render.overlay.BoxBatchKeys.mix

/**
 * Change keys of every retained overlay layer: pure functions of exactly the inputs that layer's geometry depends on (zero-alloc,
 * like HUD stateHash). Each starts from its own seed so two layers never share a key space. Pinned by OverlayKeysTest (every
 * input changes the key; same inputs, same key); runtime shadow verify catches an input that is missing here.
 */
object OverlayKeys {
    private fun seed(id: Int): Long = mix(0x6A09E667F3BCC909L, id.toLong())

    // layer ids for versioned()
    const val L_SECRETS = 1
    const val L_MIMIC = 2
    const val L_ROOM_WAYPOINTS = 3
    const val L_WAYPOINT_CURSOR = 4
    const val L_TEAM_TP_MAZE = 5
    const val L_BR_SHAPES = 6
    const val L_BR_MARKERS = 7
    const val L_DRAGONS = 8
    const val L_MAGE_BEAM = 9
    const val L_BEAMS = 10
    const val L_TP_MAZE_SOLVER = 11
    const val L_ICE_PATH = 12
    const val L_ICE_FILL = 13
    const val L_WEIRDOS = 14
    const val L_BOULDER = 15
    const val L_QUIZ = 16
    const val L_BLAZE = 17
    const val L_BLAZE_SPOT = 18
    const val L_SECRET_WAYPOINTS = 19
    const val L_BOSS_WAYPOINTS = 20
    const val L_CHAT_WAYPOINTS = 21
    const val L_MAP_INFO = 22
    const val L_RELICS = 23
    const val L_EE_SPOTS = 24
    const val L_DEV_ARROWS = 25
    const val L_DEV_SIMON_SAYS = 26
    const val L_GYRO_WAND = 27
    const val L_POSITIONAL = 28
    const val L_TIC_TAC_TOE = 29

    // every versioned() layer id (OverlayEngineTest: unique, every input matters)
    @JvmField val ALL_LAYER_IDS = intArrayOf(
        L_SECRETS, L_MIMIC, L_ROOM_WAYPOINTS, L_WAYPOINT_CURSOR, L_TEAM_TP_MAZE, L_BR_SHAPES, L_BR_MARKERS, L_DRAGONS, L_MAGE_BEAM, L_BEAMS,
        L_TP_MAZE_SOLVER, L_ICE_PATH, L_ICE_FILL, L_WEIRDOS, L_BOULDER, L_QUIZ, L_BLAZE, L_BLAZE_SPOT, L_SECRET_WAYPOINTS, L_BOSS_WAYPOINTS,
        L_CHAT_WAYPOINTS, L_MAP_INFO, L_RELICS, L_EE_SPOTS, L_DEV_ARROWS, L_DEV_SIMON_SAYS, L_GYRO_WAND, L_POSITIONAL, L_TIC_TAC_TOE,
    )

    // DoorHighlight: locked/openable wither + blood doors (scanned + predicted). doorsVersion = DoorEdits.version (scanned door set /
    // types), predictedVersion = MapPrediction.certainDoorsVersion (prediction snapshot); both bumped where the state changes.
    fun doors(
        witherKeys: Int, bloodKey: Boolean, bloodOpened: Boolean, predicted: Boolean, style: Int, lockedRgba: Int, openableRgba: Int, locksEpoch: Int,
        doorsVersion: Int, predictedVersion: Int,
    ): Long {
        var k = seed(1)
        k = mix(k, witherKeys); k = mix(k, bloodKey); k = mix(k, bloodOpened); k = mix(k, predicted); k = mix(k, style)
        k = mix(k, lockedRgba); k = mix(k, openableRgba); k = mix(k, locksEpoch); k = mix(k, doorsVersion); k = mix(k, predictedVersion)
        return k
    }

    // DoorHighlight: unlocked exits of the current room (exitsKey = findExits' own change key)
    fun exits(exitsKey: Long, locksEpoch: Int, bloodOpened: Boolean, rgba: Int): Long {
        var k = seed(2)
        k = mix(k, exitsKey); k = mix(k, locksEpoch); k = mix(k, bloodOpened); k = mix(k, rgba)
        return k
    }

    // owners that keep their own content version (bumped where their state changes) + the settings they draw with
    fun versioned(layerId: Int, version: Long, a: Long = 0L, b: Long = 0L, c: Long = 0L, d: Long = 0L): Long {
        var k = seed(100 + layerId)
        k = mix(k, version); k = mix(k, a); k = mix(k, b); k = mix(k, c); k = mix(k, d)
        return k
    }

    // two ints / booleans packed into one versioned() slot
    fun pack(hi: Int, lo: Int): Long = (hi.toLong() shl 32) or (lo.toLong() and 0xFFFFFFFFL)
    fun bits(vararg0: Boolean, vararg1: Boolean = false, vararg2: Boolean = false, vararg3: Boolean = false): Long =
        (if (vararg0) 1L else 0L) or (if (vararg1) 2L else 0L) or (if (vararg2) 4L else 0L) or (if (vararg3) 8L else 0L)

    // BlockOverlay: looked-at block shape (shapeVer: bumped whenever state or position is re-cached) and the drawing settings
    fun blockOverlay(stateId: Int, pos: Long, mode: Int, fillRgba: Int, outlineRgba: Int, width: Double, phase: Boolean): Long {
        var k = seed(3)
        k = mix(k, stateId); k = mix(k, pos); k = mix(k, mode); k = mix(k, fillRgba); k = mix(k, outlineRgba); k = mix(k, width); k = mix(k, phase)
        return k
    }

    // Etherwarp: guessed landing block + its box and look
    fun etherwarp(
        pos: Long, succeeded: Boolean, fullBlock: Boolean, shapeHash: Long, rgba: Int, style: Int, fillOpacity: Int, outlineOpacity: Int,
        thickness: Float, depth: Boolean,
    ): Long {
        var k = seed(4)
        k = mix(k, pos); k = mix(k, succeeded); k = mix(k, fullBlock); k = mix(k, shapeHash); k = mix(k, rgba); k = mix(k, style)
        k = mix(k, fillOpacity); k = mix(k, outlineOpacity); k = mix(k, thickness); k = mix(k, depth)
        return k
    }
}
