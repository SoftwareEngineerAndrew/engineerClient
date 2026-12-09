package com.adm.features.impl.dungeon

import com.engineerclient.party.PartyChat
import com.engineerclient.dungeon.SecretWaypoints
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.events.LevelEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.TickEvent
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.dungeon.map.tile.RoomRotation
import com.adm.features.impl.dungeon.map.tile.RoomShape
import com.adm.utils.Color
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import com.adm.events.MessageEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.features.Module
import com.adm.utils.skyblock.dungeon.DungeonListener
import com.adm.utils.skyblock.dungeon.DungeonUtils
import java.util.IdentityHashMap
import java.lang.ref.WeakReference
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.sounds.SoundEvents

object Mimic : Module(
    name = "Mimic",
    description = "Detects and announces Mimic, Prince and Bat kills in dungeons."
) {
    private val mimicMessageToggle by BooleanSetting("Send Mimic Message", true, desc = "Toggles the mimic killed message.")
    private val princeMessageToggle by BooleanSetting("Send Prince Message", true, desc = "Toggles the prince killed message.")
    private val batMessageToggle by BooleanSetting("Send Bat Message", true, desc = "Toggles the bat killed message.")
    private val chestHighlight by BooleanSetting("Mimic Chest Highlight", true, desc = "Colors a trapped chest standing where a secret chest belongs.")
    val chestHighlightOn get() = enabled && chestHighlight
    private val chestColor by ColorSetting("Mimic Chest Color", Color(255, 0, 0, 0.75f), true, desc = "Color of the mimic chest.").withDependency { chestHighlight }

    private const val BAT_LINE = "A Bat has been slain. +1 Bonus Score"

    private val chests = HashMap<BlockPos, AABB>()
    // bumped wherever chests can change (findChests, BE arrival, world load): the retained chest boxes' content version
    private var chestsVer = 0L
    private val layer = OverlayLayer(OverlayOwner.MIMIC, "chests")
    // boxed on BE arrival, before room chest spots can confirm secret
    private val unconfirmed = HashSet<BlockPos>()
    private class RoomSpots(val tiles: Int, val rotation: RoomRotation?, val clay: BlockPos?, val spots: List<BlockPos>)
    private val roomSpots: MutableMap<DungeonRoom, RoomSpots> = IdentityHashMap()
    // spots already scanned while loaded; later trapped chest here comes via BE hook
    private val checked = HashSet<BlockPos>()
    // all rooms' spots scanned -> only BE-hook arrivals left to confirm
    private var settled = false
    private var ticks = 0
    private var batX = 0.0
    private var batY = 0.0
    private var batZ = 0.0
    private var batAt = 0L
    private var batLineAt = 0L

    // chest highlight listeners only while it is on
    private object ChestWatch {
        private var offIn = WeakReference<Any?>(null)

        init {
            on<LevelEvent.Load> { clearChests() }

            on<TickEvent.End> {
                if (!DungeonUtils.inClear || DungeonUtils.mimicKilled) return@on
                if (!Tw.events) {
                    if (++ticks % 10 != 0) return@on
                    findChests()
                } else if (inputsChanged()) {
                    Tw.scans++
                    findChests()
                } else if (Tw.shadow && ++ticks % 10 == 0) {
                    // old 10t poll: any change it makes was missed by the triggers
                    val before = HashSet(chests.keys)
                    val unconfirmedBefore = unconfirmed.size
                    findChests()
                    if (before != chests.keys || unconfirmedBefore != unconfirmed.size) {
                        Tw.mismatches++
                        if (Tw.mismatches <= 20) com.engineerclient.EngineerClient.logger.warn("[TickWave][MimicShadow] 10t poll changed chests {} -> {} with no trigger", before.size, chests.size)
                    }
                } else Tw.skipped++
            }

            // Event triggers for findChests(): its inputs are the chests' / spots' block states (BlockUpdateEvent; whole
            // chunks via ChunkEvent load/unload - an unloaded chest reads as air and drops, as before), rooms + their spots
            // (DungeonRoom.version, rooms pack) and trapped chest block entities arriving (trappedChestLoaded).
            // Missed while off: turning on unsettles, which re-dirties.
            on<com.adm.events.BlockUpdateEvent>(gate = com.adm.events.core.GateState.CLEAR) {
                if (pos in chests || old.`is`(Blocks.TRAPPED_CHEST) || updated.`is`(Blocks.TRAPPED_CHEST)) worldDirty = true
            }
            on<com.adm.events.ChunkEvent.Load>(gate = com.adm.events.core.GateState.CLEAR) { worldDirty = true }
            on<com.adm.events.ChunkEvent.Unload>(gate = com.adm.events.core.GateState.CLEAR) { worldDirty = true }

            on<RenderExtractEvent>(gate = com.adm.events.core.GateState.CLEAR) {
                if (chests.isEmpty() || !DungeonUtils.inClear || DungeonUtils.mimicKilled) return@on
                layer.draw(this, OverlayKeys.versioned(OverlayKeys.L_MIMIC, chestsVer, chestColor.rgba.toLong())) { batch ->
                    for (box in chests.values) batch.filled(box, chestColor, depth = true)
                }
            }
            // back on after a world load missed while off -> cleared as that load would have
            SubscribeWhile.add(this, { if (offIn.get() !== mc.level) clearChests() }, { unsettle(); offIn = WeakReference(mc.level) }) { chestHighlightOn }
        }
    }

    private fun clearChests() {
        chests.clear()
        chestsVer++
        unconfirmed.clear()
        unsettle()
    }

    init {
        ChestWatch
        com.adm.events.core.GateState.onOpened(com.adm.events.core.GateState.CLEAR) { worldDirty = true }

        onReceive<ClientboundSoundPacket> {
            if (!isSecretBat(this) || sound.value() != SoundEvents.BAT_DEATH) return@onReceive
            val x = x; val y = y; val z = z
            mc.execute { batX = x; batY = y; batZ = z; batAt = System.currentTimeMillis() }
        }

        on<MessageEvent.Chat>(gate = com.adm.events.core.GateState.CLEAR, chat = com.adm.events.core.ChatKeys.exact(BAT_LINE)) {
            if (!DungeonUtils.inClear) return@on
            if (message == BAT_LINE) {
                if (batMessageToggle && !DungeonListener.dungeonStats.batKilled) PartyChat.say("Bat Killed!")
                batKiller()?.let { DungeonListener.dungeonStats.batKillers.add(it) }
                batLineAt = System.currentTimeMillis()
                DungeonListener.dungeonStats.batKilled = true
                DungeonUtils.updateScore()
            }
        }
    }

    // secret bats squeak at 0.1x usual volume
    fun isSecretBat(p: ClientboundSoundPacket): Boolean {
        if (p.volume != 0.1f) return false
        val sound = p.sound.value()
        return sound == SoundEvents.BAT_HURT || sound == SoundEvents.BAT_DEATH
    }

    // own "Bat Killed!" echo: its bat already credited from the line
    fun ownBatCall(name: String): Boolean =
        enabled && System.currentTimeMillis() - batLineAt < 5000 && name == mc.player?.gameProfile?.name

    // line omits killer -> credit player nearest last dead bat
    private fun batKiller(): String? {
        if (System.currentTimeMillis() - batAt > 3000) return null
        val me = mc.player ?: return null
        val myName = me.gameProfile.name
        var best: String? = null
        var bestSq = 12.0 * 12.0
        for (p in DungeonUtils.dungeonTeammates) {
            if (p.isDead) continue
            val e = (if (p.name == myName) me else p.entity) ?: continue
            val d = e.distanceToSqr(batX, batY, batZ)
            if (d < bestSq) { bestSq = d; best = p.name }
        }
        return best
    }

    fun announcePrince() {
        if (enabled && princeMessageToggle) PartyChat.say("Prince Killed!")
    }

    fun announceMimic() {
        if (enabled && mimicMessageToggle) PartyChat.say("Mimic Killed!")
    }

    @JvmStatic
    fun trappedChestLoaded(pos: BlockPos) {
        if (!enabled || !chestHighlight || !DungeonUtils.inClear || DungeonUtils.mimicKilled || pos in chests) return
        val p = pos.immutable()
        chests[p] = boxOf(p)
        chestsVer++
        unconfirmed += p
        worldDirty = true
    }

    override fun onEnable() {
        super.onEnable()
        unsettle()
    }

    private fun unsettle() {
        settled = false
        roomSpots.clear()
        checked.clear()
        seenRooms = -1; seenPack = null; worldDirty = true
    }

    // Tick wave: findChests on input changes, not every 10 t (A/B: events off = old poll).
    object Tw {
        @JvmField @Volatile var events = true
        @JvmField @Volatile var shadow = false
        @JvmField var scans = 0L
        @JvmField var skipped = 0L
        @JvmField var mismatches = 0L
    }

    private var seenRooms = -1
    private var seenPack: Any? = null
    @Volatile private var worldDirty = true

    private fun inputsChanged(): Boolean {
        val v = com.adm.features.impl.dungeon.map.tile.DungeonRoom.version
        // no pack yet: .pack starts its load; arriving = identity change
        val p = SecretWaypoints.packRef() ?: SecretWaypoints.pack
        val changed = v != seenRooms || p !== seenPack || worldDirty
        seenRooms = v; seenPack = p; worldDirty = false
        return changed
    }

    private fun findChests() {
        val level = mc.level ?: return
        if (chests.isNotEmpty()) {
            val it = chests.keys.iterator()
            while (it.hasNext()) if (!level.getBlockState(it.next()).`is`(Blocks.TRAPPED_CHEST)) { it.remove(); chestsVer++ }
            unconfirmed.retainAll(chests.keys)
        }
        if (!settled) scanSpots(level)
        if (unconfirmed.isEmpty()) return
        val it = unconfirmed.iterator()
        while (it.hasNext()) {
            val pos = it.next()
            val room = roomAt(pos) ?: continue
            if (room.data == null) continue
            val spots = spotsOf(room)
            if (spots.isEmpty()) continue
            it.remove()
            if (pos !in spots && chests.remove(pos) != null) chestsVer++
        }
    }

    private fun scanSpots(level: Level) {
        var done = true
        var packKnown = false
        for (room in DungeonScan.rooms) {
            val spots = spotsOf(room)
            if (spots.isNotEmpty()) packKnown = true
            for (pos in spots) {
                unconfirmed.remove(pos)
                if (pos in checked) continue
                if (!level.isLoaded(pos)) { done = false; continue }
                checked += pos
                if (pos !in chests && level.getBlockState(pos).`is`(Blocks.TRAPPED_CHEST)) { chests[pos] = boxOf(pos); chestsVer++ }
            }
            if (spots.isEmpty() && !identified(room)) done = false
        }
        if (done && packKnown && DungeonScan.rooms.isNotEmpty()) {
            settled = true
            roomSpots.clear()
            checked.clear()
        }
    }

    // empty spot list = no secret chests only once room+rotation known
    private fun identified(room: DungeonRoom): Boolean =
        room.data != null && room.rotation != null && (room.shape != RoomShape.OneByOne || room.clayPos != null || room.data?.name == "Fairy")

    private fun spotsOf(room: DungeonRoom): List<BlockPos> {
        val cached = roomSpots[room]
        if (cached != null && cached.spots.isNotEmpty() && cached.tiles == room.tiles.size && cached.rotation == room.rotation && cached.clay == room.clayPos) return cached.spots
        val spots = SecretWaypoints.chestSpots(room)
        if (!settled) roomSpots[room] = RoomSpots(room.tiles.size, room.rotation, room.clayPos, spots)
        return spots
    }

    private fun roomAt(pos: BlockPos): DungeonRoom? {
        val col = Math.floorDiv(pos.x + 200, 32)
        val row = Math.floorDiv(pos.z + 200, 32)
        if (col !in 0..5 || row !in 0..5) return null
        return DungeonScan.tiles.getOrNull(row * 6 + col)?.room
    }

    private fun boxOf(pos: BlockPos) = AABB(pos.x + 0.06, pos.y.toDouble(), pos.z + 0.06, pos.x + 0.94, pos.y + 0.88, pos.z + 0.94)
}
