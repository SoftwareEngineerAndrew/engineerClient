package adm.features.puzzles

import adm.kit.Alert
import adm.line.Core
import adm.line.Dungeon
import adm.line.Pose
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.resources.Identifier
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.abs
import kotlin.math.floor

object CreeperBeams {
    enum class SoundAction { PASS, MUTE, PLAY_HIT, PLAY_LAST }

    val SOUND_NAMES = listOf(
        "iron_xylophone",
        "level_up",
        "bell",
        "chime",
        "pling",
        "orb",
        "anvil",
        "amethyst",
    )

    private const val ROOM_NAME = "Creeper Beams"
    private const val TARGET_BEAMS = 4
    private const val LINK_SPREAD_TICKS = 2
    private const val REVERT_TICKS = 24

    private const val SELECT_PITCH = 88f / 63f
    private const val LINK_PITCH = 2.0f
    private const val ORB_PITCH = 50f / 63f
    private const val PITCH_EPS = 1e-3f

    private val ID_ELDER_GUARDIAN_HURT = Identifier.withDefaultNamespace("entity.elder_guardian.hurt")
    private val ID_EXPERIENCE_ORB_PICKUP = Identifier.withDefaultNamespace("entity.experience_orb.pickup")
    private val ID_CREEPER_HURT = Identifier.withDefaultNamespace("entity.creeper.hurt")
    private val ID_CREEPER_PRIMED = Identifier.withDefaultNamespace("entity.creeper.primed")
    private val ID_GENERIC_EXPLODE = Identifier.withDefaultNamespace("entity.generic.explode")

    // Canonical (x, y, z) coordinates of the 34 Creeper Beams lanterns (facing south, 31x31 room).
    private val CANON_LANTERNS: Array<IntArray> = arrayOf(
        intArrayOf(2, 71, 13),
        intArrayOf(2, 75, 16),
        intArrayOf(3, 76, 18),
        intArrayOf(4, 72, 8),
        intArrayOf(4, 75, 9),
        intArrayOf(5, 73, 24),
        intArrayOf(5, 76, 24),
        intArrayOf(6, 70, 5),
        intArrayOf(6, 74, 5),
        intArrayOf(7, 81, 20),
        intArrayOf(8, 80, 8),
        intArrayOf(9, 69, 3),
        intArrayOf(9, 81, 20),
        intArrayOf(9, 83, 17),
        intArrayOf(10, 69, 27),
        intArrayOf(10, 81, 22),
        intArrayOf(15, 74, 15),
        intArrayOf(15, 76, 27),
        intArrayOf(15, 78, 3),
        intArrayOf(15, 84, 13),
        intArrayOf(18, 71, 2),
        intArrayOf(18, 81, 21),
        intArrayOf(18, 82, 8),
        intArrayOf(21, 70, 27),
        intArrayOf(22, 80, 22),
        intArrayOf(23, 73, 4),
        intArrayOf(24, 74, 6),
        intArrayOf(24, 77, 7),
        intArrayOf(25, 72, 23),
        intArrayOf(25, 76, 23),
        intArrayOf(25, 79, 21),
        intArrayOf(26, 70, 7),
        intArrayOf(26, 78, 12),
        intArrayOf(27, 78, 14),
    )

    private val LANTERN_COUNT = CANON_LANTERNS.size

    private val canonIndex: HashMap<Long, Int> = HashMap<Long, Int>(LANTERN_COUNT * 2).apply {
        for (i in CANON_LANTERNS.indices) {
            val p = CANON_LANTERNS[i]
            put(packPos(p[0], p[1], p[2]), i)
        }
    }

    private val baseValidPairs = BooleanArray(LANTERN_COUNT * LANTERN_COUNT)
    private val validPairs = BooleanArray(LANTERN_COUNT * LANTERN_COUNT)

    private val DECOY_A = canonIndex.getValue(packPos(5, 73, 24))
    private val DECOY_B = canonIndex.getValue(packPos(8, 80, 8))

    init {
        val rawValid = arrayOf(
            intArrayOf(15, 74, 15, 15, 84, 13),
            intArrayOf(3, 76, 18, 26, 78, 12),
            intArrayOf(6, 74, 5, 25, 76, 23),
            intArrayOf(2, 75, 16, 27, 78, 14),
            intArrayOf(4, 72, 8, 22, 80, 22),
            intArrayOf(5, 76, 24, 24, 77, 7),
            intArrayOf(9, 69, 3, 18, 81, 21),
            intArrayOf(9, 81, 20, 26, 70, 7),
            intArrayOf(4, 75, 9, 25, 79, 21),
            intArrayOf(10, 69, 27, 18, 82, 8),
            intArrayOf(15, 76, 27, 15, 78, 3),
            intArrayOf(8, 80, 8, 25, 72, 23),
            intArrayOf(4, 72, 8, 25, 79, 21),
            intArrayOf(4, 75, 9, 25, 76, 23),
            intArrayOf(4, 72, 8, 25, 76, 23),
            intArrayOf(7, 81, 20, 26, 70, 7),
            intArrayOf(5, 76, 24, 24, 74, 6),
            intArrayOf(9, 81, 20, 24, 74, 6),
            intArrayOf(5, 73, 24, 24, 77, 7),
            intArrayOf(6, 70, 5, 22, 80, 22),
            intArrayOf(5, 73, 24, 24, 74, 6),
            intArrayOf(6, 74, 5, 25, 79, 21),
        )
        for (pair in rawValid) {
            val a = canonIndex.getValue(packPos(pair[0], pair[1], pair[2]))
            val b = canonIndex.getValue(packPos(pair[3], pair[4], pair[5]))
            baseValidPairs[a * LANTERN_COUNT + b] = true
            baseValidPairs[b * LANTERN_COUNT + a] = true
        }
        System.arraycopy(baseValidPairs, 0, validPairs, 0, baseValidPairs.size)
    }

    @JvmField
    var active: Boolean = false

    private var roomBaseX = 0
    private var roomBaseZ = 0
    private var roomTurn = 0
    private var roomCell = -1
    private var lastChanges = -1

    private val worldPositions = arrayOfNulls<BlockPos>(LANTERN_COUNT)
    private val worldIndex = HashMap<Long, Int>(LANTERN_COUNT * 2)

    private val isPrismarine = BooleanArray(LANTERN_COUNT)
    private val formedWith = IntArray(LANTERN_COUNT) { -1 }
    private val turnedAt = IntArray(LANTERN_COUNT) { Int.MIN_VALUE }
    private val pendingLearn = HashMap<Int, Int>()

    var validBeamsUp: Int = 0
        private set
    var finalPlayed: Boolean = false
        private set
    private var finalPlayedTick = Int.MIN_VALUE
    private var finalLanternA = -1
    private var finalLanternB = -1

    private var selectedIdx = -1
    private var pendingLinkTick = Int.MIN_VALUE

    private var lastSoundKind = 0 // 1=SELECT, 2=LINK, 3=ORB
    private var lastSoundPosKey = 0L
    private var lastSoundTick = Int.MIN_VALUE

    private var initialScanned = false

    fun resolveSound(name: String): SoundEvent = when (name) {
        "iron_xylophone" -> SoundEvents.NOTE_BLOCK_IRON_XYLOPHONE.value()
        "level_up" -> SoundEvents.PLAYER_LEVELUP
        "bell" -> SoundEvents.NOTE_BLOCK_BELL.value()
        "chime" -> SoundEvents.NOTE_BLOCK_CHIME.value()
        "pling" -> SoundEvents.NOTE_BLOCK_PLING.value()
        "orb" -> SoundEvents.EXPERIENCE_ORB_PICKUP
        "anvil" -> SoundEvents.ANVIL_LAND
        "amethyst" -> SoundEvents.AMETHYST_BLOCK_CHIME
        else -> SoundEvents.NOTE_BLOCK_IRON_XYLOPHONE.value()
    }

    fun toWorld(baseX: Int, baseZ: Int, turn: Int, cx: Int, y: Int, cz: Int): IntArray = when (turn and 3) {
        0 -> intArrayOf(baseX + cx, y, baseZ + cz)
        1 -> intArrayOf(baseX + 30 - cz, y, baseZ + cx)
        2 -> intArrayOf(baseX + 30 - cx, y, baseZ + 30 - cz)
        else -> intArrayOf(baseX + cz, y, baseZ + 30 - cx)
    }

    fun canonicalIndexOf(x: Int, y: Int, z: Int): Int = canonIndex[packPos(x, y, z)] ?: -1

    fun lanternCount(): Int = LANTERN_COUNT

    fun canonicalPos(idx: Int): IntArray = CANON_LANTERNS[idx]

    fun worldPos(idx: Int): IntArray {
        val p = CANON_LANTERNS[idx]
        return toWorld(roomBaseX, roomBaseZ, roomTurn, p[0], p[1], p[2])
    }

    private fun packPos(x: Int, y: Int, z: Int): Long =
        ((x.toLong() and 0x3FFFFFFL) shl 38) or ((z.toLong() and 0x3FFFFFFL) shl 12) or (y.toLong() and 0xFFFL)

    private fun isDecoy(a: Int, b: Int): Boolean =
        (a == DECOY_A && b == DECOY_B) || (a == DECOY_B && b == DECOY_A)

    fun isValidPair(a: Int, b: Int): Boolean {
        if (a < 0 || b < 0 || a == b || a >= LANTERN_COUNT || b >= LANTERN_COUNT) return false
        return validPairs[a * LANTERN_COUNT + b]
    }

    private fun isUsedInValidBeam(i: Int): Boolean {
        val j = formedWith[i]
        return j >= 0 && isPrismarine[i] && isPrismarine[j] && isValidPair(i, j)
    }

    private fun hasFreeValidPartner(i: Int): Boolean {
        if (i < 0 || i >= LANTERN_COUNT || isUsedInValidBeam(i)) return false
        for (j in 0 until LANTERN_COUNT) {
            if (j == i || !isValidPair(i, j) || isUsedInValidBeam(j)) continue
            if (!isPrismarine[j]) return true
        }
        return false
    }

    fun reset() {
        active = false
        roomCell = -1
        lastChanges = -1
        roomBaseX = 0
        roomBaseZ = 0
        roomTurn = 0
        worldPositions.fill(null)
        worldIndex.clear()
        isPrismarine.fill(false)
        formedWith.fill(-1)
        turnedAt.fill(Int.MIN_VALUE)
        pendingLearn.clear()
        System.arraycopy(baseValidPairs, 0, validPairs, 0, baseValidPairs.size)
        validBeamsUp = 0
        finalPlayed = false
        finalPlayedTick = Int.MIN_VALUE
        finalLanternA = -1
        finalLanternB = -1
        selectedIdx = -1
        pendingLinkTick = Int.MIN_VALUE
        lastSoundKind = 0
        lastSoundPosKey = 0L
        lastSoundTick = Int.MIN_VALUE
        initialScanned = false
    }

    fun placeRoom(baseX: Int, baseZ: Int, turn: Int, cell: Int = 0) {
        if (active && roomCell == cell && roomBaseX == baseX && roomBaseZ == baseZ && roomTurn == (turn and 3)) {
            return
        }
        reset()
        roomBaseX = baseX
        roomBaseZ = baseZ
        roomTurn = turn and 3
        roomCell = cell
        for (i in 0 until LANTERN_COUNT) {
            val c = CANON_LANTERNS[i]
            val w = toWorld(roomBaseX, roomBaseZ, roomTurn, c[0], c[1], c[2])
            worldPositions[i] = BlockPos(w[0], w[1], w[2])
            worldIndex[packPos(w[0], w[1], w[2])] = i
        }
        active = true
    }

    fun syncRoom() {
        if (!Puzzles.enabled || !Core.inDungeon) {
            if (active) reset()
            return
        }
        val ch = Dungeon.changes
        if (active && ch == lastChanges) return
        lastChanges = ch
        val room = Dungeon.rooms.firstOrNull { it.kind.name == ROOM_NAME }
        if (room == null || room.cells.isEmpty()) {
            if (active) reset()
            return
        }
        val cell = room.cells[0]
        val nwI = cell / 6
        val nwJ = cell % 6
        val baseX = -200 + 32 * nwI
        val baseZ = -200 + 32 * nwJ
        placeRoom(baseX, baseZ, room.turn, cell)
        if (!initialScanned) {
            tryInitialScan()
        }
    }

    private fun tryInitialScan() {
        val level = runCatching { Minecraft.getInstance().level }.getOrNull() ?: return
        var anyLoaded = false
        for (i in 0 until LANTERN_COUNT) {
            val bp = worldPositions[i] ?: continue
            if (!level.isLoaded(bp)) continue
            anyLoaded = true
            isPrismarine[i] = level.getBlockState(bp).block === Blocks.PRISMARINE
        }
        if (!anyLoaded) return
        initialScanned = true
        pairUnpaired()
        recomputeValidBeams()
        if (validBeamsUp >= TARGET_BEAMS) {
            finalPlayed = true
            finalPlayedTick = Core.serverTick
        }
    }

    private fun pairUnpaired() {
        fun freeValidPartners(i: Int): List<Int> {
            val out = ArrayList<Int>(4)
            for (j in 0 until LANTERN_COUNT) {
                if (j != i && isPrismarine[j] && formedWith[j] < 0 && isValidPair(i, j)) out += j
            }
            return out
        }
        for (pass in 0..1) {
            for (i in 0 until LANTERN_COUNT) {
                if (!isPrismarine[i] || formedWith[i] >= 0) continue
                val opts = freeValidPartners(i)
                if (opts.isEmpty()) continue
                if (pass == 0 && (opts.size != 1 || freeValidPartners(opts[0]).size != 1)) continue
                val j = opts[0]
                formedWith[i] = j
                formedWith[j] = i
            }
        }
        if (isPrismarine[DECOY_A] && isPrismarine[DECOY_B] && formedWith[DECOY_A] < 0 && formedWith[DECOY_B] < 0) {
            formedWith[DECOY_A] = DECOY_B
            formedWith[DECOY_B] = DECOY_A
        }
    }

    private fun recomputeValidBeams(): Int {
        var count = 0
        for (i in 0 until LANTERN_COUNT) {
            val j = formedWith[i]
            if (j > i && isPrismarine[i] && isPrismarine[j] && isValidPair(i, j)) count++
        }
        validBeamsUp = count
        return count
    }

    fun inCreeperBeamsRoom(): Boolean {
        if (!active || !Core.inDungeon) return false
        val x: Double
        val z: Double
        if (Pose.known) {
            x = Pose.x
            z = Pose.z
        } else {
            val p = runCatching { Minecraft.getInstance().player }.getOrNull() ?: return false
            x = p.x
            z = p.z
        }
        return x >= roomBaseX - 1.0 && x < roomBaseX + 32.0 && z >= roomBaseZ - 1.0 && z < roomBaseZ + 32.0
    }

    @JvmStatic
    fun onBlockChange(pos: BlockPos, newState: BlockState) {
        if (!active) return
        val block = newState.block
        val pris = block === Blocks.PRISMARINE
        val sea = block === Blocks.SEA_LANTERN
        if (!pris && !sea) return
        val completed = onBlockPosState(pos.x, pos.y, pos.z, pris, Core.serverTick)
        if (completed && Puzzles.enabled && Puzzles.creeperBeamsDing && Core.inDungeon && inCreeperBeamsRoom()) {
            playLastSound()
        }
    }

    // Pure helper for block tracking and offline testing; returns true iff this change completed the 4th valid beam.
    fun onBlockPosState(x: Int, y: Int, z: Int, toPrismarine: Boolean, serverTick: Int): Boolean {
        val i = worldIndex[packPos(x, y, z)] ?: return false
        val wasPris = isPrismarine[i]
        if (wasPris == toPrismarine) return false
        isPrismarine[i] = toPrismarine
        if (toPrismarine) {
            turnedAt[i] = serverTick
            var mate = -1
            for (j in 0 until LANTERN_COUNT) {
                if (j == i || formedWith[j] >= 0 || !isPrismarine[j]) continue
                val t = turnedAt[j]
                if (t == Int.MIN_VALUE || abs(serverTick - t) > LINK_SPREAD_TICKS) continue
                if (mate < 0 || (isValidPair(i, j) && !isValidPair(i, mate))) {
                    mate = j
                }
            }
            if (mate >= 0) {
                formedWith[i] = mate
                formedWith[mate] = i
                if (!isValidPair(i, mate) && !isDecoy(i, mate)) {
                    pendingLearn[i] = serverTick
                }
            }
            val prevBeams = validBeamsUp
            val nowBeams = recomputeValidBeams()
            if (prevBeams < TARGET_BEAMS && nowBeams >= TARGET_BEAMS && !finalPlayed) {
                finalPlayed = true
                finalPlayedTick = serverTick
                finalLanternA = i
                finalLanternB = mate
                pendingLinkTick = Int.MIN_VALUE
                return true
            }
        } else {
            turnedAt[i] = Int.MIN_VALUE
            pendingLearn.remove(i)
            val j = formedWith[i]
            formedWith[i] = -1
            if (j >= 0) {
                pendingLearn.remove(j)
                if (formedWith[j] == i) {
                    formedWith[j] = -1
                    turnedAt[j] = Int.MIN_VALUE
                }
            }
            recomputeValidBeams()
        }
        return false
    }

    fun onTick(serverTick: Int = Core.serverTick, playDeferred: (SoundAction) -> Unit = ::playAction) {
        if (!Puzzles.enabled || !Core.inDungeon) {
            if (active) reset()
            return
        }
        syncRoom()
        if (!active) return
        if (!initialScanned) tryInitialScan()

        if (pendingLinkTick != Int.MIN_VALUE && serverTick - pendingLinkTick > LINK_SPREAD_TICKS) {
            pendingLinkTick = Int.MIN_VALUE
            if (!finalPlayed) {
                playDeferred(SoundAction.PLAY_HIT)
            }
        }

        if (pendingLearn.isNotEmpty()) {
            var learned = false
            val it = pendingLearn.entries.iterator()
            while (it.hasNext()) {
                val (i, at) = it.next()
                if (serverTick - at <= REVERT_TICKS + LINK_SPREAD_TICKS) continue
                it.remove()
                val j = formedWith[i]
                if (j >= 0 && isPrismarine[i] && isPrismarine[j] && !isDecoy(i, j) && !isValidPair(i, j)) {
                    validPairs[i * LANTERN_COUNT + j] = true
                    validPairs[j * LANTERN_COUNT + i] = true
                    learned = true
                }
            }
            if (learned) {
                val prev = validBeamsUp
                val now = recomputeValidBeams()
                if (prev < TARGET_BEAMS && now >= TARGET_BEAMS && !finalPlayed) {
                    finalPlayed = true
                    finalPlayedTick = serverTick
                    pendingLinkTick = Int.MIN_VALUE
                    playDeferred(SoundAction.PLAY_LAST)
                }
            }
        }
    }

    @JvmStatic
    fun onClientSound(packet: ClientboundSoundPacket): Boolean {
        if (!Puzzles.enabled || !Puzzles.creeperBeamsDing || !Core.inDungeon || !active) return false
        if (!inCreeperBeamsRoom()) return false
        val id = packet.sound.value().location()
        val action = evaluateSound(
            soundId = id,
            pitch = packet.pitch,
            bx = floor(packet.x).toInt(),
            by = floor(packet.y).toInt(),
            bz = floor(packet.z).toInt(),
            serverTick = Core.serverTick,
            muteHurt = Puzzles.creeperMuteHurt,
            muteExplosion = Puzzles.creeperMuteExplosion,
        )
        return when (action) {
            SoundAction.PASS -> false
            SoundAction.MUTE -> true
            SoundAction.PLAY_HIT -> {
                playHitSound()
                true
            }
            SoundAction.PLAY_LAST -> {
                playLastSound()
                true
            }
        }
    }

    // Pure sound classification & state transition helper (safe to call from unit tests without Minecraft).
    fun evaluateSound(
        soundId: Identifier,
        pitch: Float,
        bx: Int,
        by: Int,
        bz: Int,
        serverTick: Int,
        muteHurt: Boolean = false,
        muteExplosion: Boolean = false,
    ): SoundAction {
        if (soundId == ID_CREEPER_HURT || soundId == ID_CREEPER_PRIMED) {
            return if (muteHurt) SoundAction.MUTE else SoundAction.PASS
        }
        if (soundId == ID_GENERIC_EXPLODE) {
            return if (muteExplosion) SoundAction.MUTE else SoundAction.PASS
        }
        val posKey = packPos(bx, by, bz)
        if (soundId == ID_ELDER_GUARDIAN_HURT) {
            if (abs(pitch - SELECT_PITCH) < PITCH_EPS) {
                if (lastSoundKind == 1 && lastSoundPosKey == posKey && lastSoundTick == serverTick) {
                    return SoundAction.MUTE
                }
                lastSoundKind = 1
                lastSoundPosKey = posKey
                lastSoundTick = serverTick
                val idx = worldIndex[posKey] ?: -1
                selectedIdx = idx
                return SoundAction.PLAY_HIT
            }
            if (abs(pitch - LINK_PITCH) < PITCH_EPS) {
                if (lastSoundKind == 2 && lastSoundPosKey == posKey && lastSoundTick == serverTick) {
                    return SoundAction.MUTE
                }
                lastSoundKind = 2
                lastSoundPosKey = posKey
                lastSoundTick = serverTick
                val hitIdx = worldIndex[posKey] ?: -1
                val sel = selectedIdx
                selectedIdx = -1

                // Block update already arrived earlier this tick and played the last sound for this pair.
                if (finalPlayed && serverTick - finalPlayedTick <= LINK_SPREAD_TICKS &&
                    (hitIdx == finalLanternA || hitIdx == finalLanternB)
                ) {
                    return SoundAction.MUTE
                }
                // Direct match: 3 valid beams up and this link connects two free valid partners.
                if (!finalPlayed && validBeamsUp == TARGET_BEAMS - 1 && sel >= 0 && hitIdx >= 0 &&
                    isValidPair(sel, hitIdx) && !isUsedInValidBeam(sel) && !isUsedInValidBeam(hitIdx)
                ) {
                    finalPlayed = true
                    finalPlayedTick = serverTick
                    finalLanternA = sel
                    finalLanternB = hitIdx
                    pendingLinkTick = Int.MIN_VALUE
                    return SoundAction.PLAY_LAST
                }
                // Unheard select (>16 blocks away): defer briefly so block updates can confirm beam 4.
                if (!finalPlayed && validBeamsUp == TARGET_BEAMS - 1 && sel == -1 && hitIdx >= 0 &&
                    hasFreeValidPartner(hitIdx)
                ) {
                    pendingLinkTick = serverTick
                    return SoundAction.MUTE
                }
                return SoundAction.PLAY_HIT
            }
            return SoundAction.PASS
        }
        if (soundId == ID_EXPERIENCE_ORB_PICKUP && abs(pitch - ORB_PITCH) < PITCH_EPS) {
            if (lastSoundKind == 3 && lastSoundPosKey == posKey && lastSoundTick == serverTick) {
                return SoundAction.MUTE
            }
            lastSoundKind = 3
            lastSoundPosKey = posKey
            lastSoundTick = serverTick
            if (finalPlayed && serverTick - finalPlayedTick <= LINK_SPREAD_TICKS) {
                return SoundAction.MUTE
            }
            return SoundAction.PLAY_HIT
        }
        return SoundAction.PASS
    }

    private fun playAction(action: SoundAction) {
        if (!Puzzles.enabled || !Puzzles.creeperBeamsDing || !Core.inDungeon || !inCreeperBeamsRoom()) return
        when (action) {
            SoundAction.PLAY_HIT -> playHitSound()
            SoundAction.PLAY_LAST -> playLastSound()
            else -> {}
        }
    }

    private fun playHitSound() {
        Alert.sound(
            resolveSound(Puzzles.creeperHitSound),
            Puzzles.creeperHitVolume.value.toFloat(),
            Puzzles.creeperHitPitch.value.toFloat(),
        )
    }

    private fun playLastSound() {
        Alert.sound(
            resolveSound(Puzzles.creeperLastSound),
            Puzzles.creeperLastVolume.value.toFloat(),
            Puzzles.creeperLastPitch.value.toFloat(),
        )
    }
}
