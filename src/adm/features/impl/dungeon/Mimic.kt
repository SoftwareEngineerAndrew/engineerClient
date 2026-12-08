package com.adm.features.impl.dungeon

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.Module
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.utils.Color
import com.adm.utils.render.drawFilledBox
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.dungeon.SecretWaypoints
import com.engineerclient.party.PartyChat
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import java.util.IdentityHashMap

object Mimic : Module("Mimic", description = "Detects and announces Mimic, Prince and Bat kills in dungeons.") {
    private val mimicMessageToggle by BooleanSetting("Send Mimic Message", true, desc = "Toggles the mimic killed message.")
    private val princeMessageToggle by BooleanSetting("Send Prince Message", true, desc = "Toggles the prince killed message.")
    private val batMessageToggle by BooleanSetting("Send Bat Message", true, desc = "Toggles the bat killed message.")
    private val chestHighlight by BooleanSetting("Mimic Chest Highlight", true, desc = "Colors a trapped chest standing where a secret chest belongs.")
    val chestHighlightOn get() = enabled && chestHighlight
    private val chestColor by ColorSetting("Mimic Chest Color", Color(255, 0, 0, 0.75f), true, desc = "Color of the mimic chest.").withDependency { chestHighlight }

    private val chests = HashMap<BlockPos, AABB>(); private val unconfirmed = HashSet<BlockPos>()
    private class RoomSpots(val tiles: Int, val rotation: RoomRotation?, val clay: BlockPos?, val spots: List<BlockPos>)
    private val roomSpots: MutableMap<DungeonRoom, RoomSpots> = IdentityHashMap(); private val checked = HashSet<BlockPos>()
    private var settled = false; private var ticks = 0; private var batX = 0.0; private var batY = 0.0; private var batZ = 0.0; private var batAt = 0L; private var batLineAt = 0L

    init {
        on<LevelEvent.Load> { chests.clear(); unconfirmed.clear(); unsettle() }
        on<TickEvent.End> {
            if (!chestHighlight) { if (settled || roomSpots.isNotEmpty()) unsettle(); return@on }
            if (DungeonUtils.inClear && !DungeonUtils.mimicKilled && ++ticks % 10 == 0) findChests()
        }
        on<RenderExtractEvent> { if (chests.isNotEmpty() && chestHighlight && DungeonUtils.inClear && !DungeonUtils.mimicKilled) for (b in chests.values) drawFilledBox(b, chestColor, depth = true) }
        onReceive<ClientboundSoundPacket> { if (isSecretBat(this) && sound.value() == SoundEvents.BAT_DEATH) { val x = x; val y = y; val z = z; mc.execute { batX = x; batY = y; batZ = z; batAt = System.currentTimeMillis() } } }
        on<MessageEvent.Chat> {
            if (!DungeonUtils.inClear || message != "A Bat has been slain. +1 Bonus Score") return@on
            if (batMessageToggle && !DungeonListener.dungeonStats.batKilled) PartyChat.say("Bat Killed!")
            batKiller()?.let { DungeonListener.dungeonStats.batKillers.add(it) }
            batLineAt = System.currentTimeMillis(); DungeonListener.dungeonStats.batKilled = true; DungeonUtils.updateScore()
        }
    }

    fun isSecretBat(p: ClientboundSoundPacket) = p.volume == 0.1f && (p.sound.value() == SoundEvents.BAT_HURT || p.sound.value() == SoundEvents.BAT_DEATH)
    fun ownBatCall(name: String) = enabled && System.currentTimeMillis() - batLineAt < 5000 && name == mc.player?.gameProfile?.name
    fun announcePrince() { if (enabled && princeMessageToggle) PartyChat.say("Prince Killed!") }
    fun announceMimic() { if (enabled && mimicMessageToggle) PartyChat.say("Mimic Killed!") }
    @JvmStatic fun trappedChestLoaded(pos: BlockPos) {
        if (!enabled || !chestHighlight || !DungeonUtils.inClear || DungeonUtils.mimicKilled || pos in chests) return
        val p = pos.immutable(); chests[p] = boxOf(p); unconfirmed += p
    }
    override fun onEnable() { super.onEnable(); unsettle() }
    private fun unsettle() { settled = false; roomSpots.clear(); checked.clear() }
    private fun boxOf(pos: BlockPos) = AABB(pos.x + 0.06, pos.y.toDouble(), pos.z + 0.06, pos.x + 0.94, pos.y + 0.88, pos.z + 0.94)

    private fun batKiller(): String? {
        if (System.currentTimeMillis() - batAt > 3000) return null
        val me = mc.player ?: return null; val myName = me.gameProfile.name; var best: String? = null; var bestSq = 144.0
        for (p in DungeonUtils.dungeonTeammates) if (!p.isDead) (if (p.name == myName) me else p.entity)?.distanceToSqr(batX, batY, batZ)?.let { if (it < bestSq) { bestSq = it; best = p.name } }
        return best
    }

    private fun findChests() {
        val level = mc.level ?: return
        if (chests.isNotEmpty()) { chests.keys.removeIf { !level.getBlockState(it).`is`(Blocks.TRAPPED_CHEST) }; unconfirmed.retainAll(chests.keys) }
        if (!settled) scanSpots(level)
        if (unconfirmed.isEmpty()) return
        val it = unconfirmed.iterator()
        while (it.hasNext()) {
            val pos = it.next(); val col = Math.floorDiv(pos.x + 200, 32); val row = Math.floorDiv(pos.z + 200, 32)
            val room = (if (col in 0..5 && row in 0..5) DungeonScan.tiles.getOrNull(row * 6 + col)?.room else null) ?: continue
            if (room.data == null) continue; val spots = spotsOf(room).ifEmpty { continue }; it.remove(); if (pos !in spots) chests.remove(pos)
        }
    }

    private fun scanSpots(level: Level) {
        var done = true; var packKnown = false
        for (room in DungeonScan.rooms) {
            val spots = spotsOf(room); if (spots.isNotEmpty()) packKnown = true
            for (pos in spots) {
                unconfirmed.remove(pos); if (pos in checked) continue
                if (!level.isLoaded(pos)) { done = false; continue }
                checked += pos; if (pos !in chests && level.getBlockState(pos).`is`(Blocks.TRAPPED_CHEST)) chests[pos] = boxOf(pos)
            }
            if (spots.isEmpty() && !(room.data != null && room.rotation != null && (room.shape != RoomShape.OneByOne || room.clayPos != null || room.data?.name == "Fairy"))) done = false
        }
        if (done && packKnown && DungeonScan.rooms.isNotEmpty()) { settled = true; roomSpots.clear(); checked.clear() }
    }

    private fun spotsOf(room: DungeonRoom): List<BlockPos> {
        roomSpots[room]?.let { if (it.spots.isNotEmpty() && it.tiles == room.tiles.size && it.rotation == room.rotation && it.clay == room.clayPos) return it.spots }
        return SecretWaypoints.chestSpots(room).also { if (!settled) roomSpots[room] = RoomSpots(room.tiles.size, room.rotation, room.clayPos, it) }
    }
}
