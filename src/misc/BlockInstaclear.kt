package com.engineerclient.misc

import com.engineerclient.EngineerClient
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.ActionSetting
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.clickgui.settings.impl.StringSetting
import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.utils.alert
import com.adm.utils.playSoundSettings
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.ambient.Bat
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult

// Hypixel spawns room mobs 0-11t after a player stands in tile in front; wither door opened before -> room clears instantly, mobs still
// spawn, key never drops, rush restarts (tools/instaclear, 1708 doors). Let through once: mob (entity or "✯ Name 1.2M❤" stand) loaded
// behind (0/772 instacleared) or teammate (incl. self) stood in front tile waitTicks (<15t: 2.7-59%; 15+t: 0.2%). Combined: would hold
// 24/25 instaclears, 3/788 safe opens. Fairy/blood doors never held. Hypixel opens a door on a swing aimed at it (no block click in
// 450/701 own opens, ~6 blocks) or right click -> aim = own raycast to REACH (game reach shorter). Cancelled before game sends.
object BlockInstaclear : Module(
    name = "Block Instaclear",
    key = null,
    category = Category.custom("Engineer Client", 860, 10),
    description = "Blood rush: stops a left or right click on a wither door until the room behind has its mobs, so it can't instaclear (room white at once, no key).",
    toggled = true,
) {
    private val waitTicks by NumberSetting("Door Tile Wait", 15, 0..40, 1, desc = "With no mob seen in the room behind, the door opens once a teammate has stood this long in the tile in front of it.", unit = " ticks")
    private val showAlert by BooleanSetting("Alert", true, desc = "Show a title when a door click is held back.")
    private val alertText by StringSetting("Alert Text", "&cRoom not loaded!", 64, desc = "The title shown. & codes work.", placeholder = "").withDependency { showAlert }
    private val playSound by BooleanSetting("Sound", true, desc = "Play a sound when a door click is held back.")
    private val soundId = +StringSetting("Sound Id", "block.note_block.bass", 64, desc = "Sound id, as /playsound takes it.", placeholder = "").withDependency { playSound }
    private val soundPitch = +NumberSetting("Sound Pitch", 0.5f, 0.1..2.0, 0.01f, desc = "Pitch.").withDependency { playSound }
    private val soundVolume = +NumberSetting("Sound Volume", 1f, 0.1..1.0, 0.01f, desc = "Volume.").withDependency { playSound }
    init {
        +ActionSetting("Play Sound", desc = "Plays it.") { playSoundSettings(sound()) }.withDependency { playSound }
    }

    private fun sound() = Triple(soundId.value, soundVolume.value, soundPitch.value)

    // Hypixel answered door swings up to ~6 blocks.
    private const val REACH = 6.5
    // One alert per click burst.
    private const val ALERT_GAP = 10

    private var ticks = 0
    // Per tile (x + z*6): t a teammate first stood in it; -1 never.
    private val firstIn = IntArray(36) { -1 }
    private var lastAlert = Int.MIN_VALUE / 2

    init {
        on<LevelEvent.Load> { firstIn.fill(-1); ticks = 0; lastAlert = Int.MIN_VALUE / 2 }
        on<TickEvent.End> {
            ticks++
            if (!DungeonUtils.inDungeons || DungeonUtils.inBoss) return@on
            EngineerClient.safely("block instaclear tiles") {
                val mates = DungeonUtils.dungeonTeammates
                for (p in level.players()) {
                    if (p !== mc.player && !isMate(mates, p.gameProfile.name())) continue
                    val t = tileAt(p.x, p.z) ?: continue
                    if (firstIn[t] < 0) firstIn[t] = ticks
                }
            }
        }
    }

    private fun isMate(mates: List<com.adm.utils.skyblock.dungeon.DungeonPlayer>, name: String): Boolean {
        for (i in mates.indices) if (mates[i].name == name) return true
        return false
    }

    private class Door(val near: Int, val behind: Int)

    // Minecraft.startAttack / continueAttack / startUseItem mixins; true = cancel.
    @JvmStatic
    fun onAttack(): Boolean = hold(alert = true)

    @JvmStatic
    fun blocksContinueAttack(): Boolean = hold(alert = false)

    @JvmStatic
    fun onUse(): Boolean = hold(alert = true)

    private fun hold(alert: Boolean): Boolean {
        if (!enabled || !DungeonUtils.inDungeons || DungeonUtils.inBoss) return false
        var held = false
        EngineerClient.safely("block instaclear") {
            val door = aimedDoor() ?: return@safely
            if (safe(door)) return@safely
            held = true
            if (alert && ticks - lastAlert >= ALERT_GAP) {
                lastAlert = ticks
                if (showAlert) alert(alertText.replace('&', '§'), false)
                if (playSound) playSoundSettings(sound())
            }
        }
        return held
    }

    private fun aimedDoor(): Door? {
        val player = mc.player ?: return null
        val level = mc.level ?: return null
        val eye = player.eyePosition
        val end = eye.add(player.getViewVector(1f).scale(REACH))
        val hit = level.clip(ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
        if (hit.type != HitResult.Type.BLOCK) return null
        val pos = (hit as BlockHitResult).blockPos
        if (level.getBlockState(pos).block != Blocks.COAL_BLOCK) return null
        return doorAt(pos, player)
    }

    // Wither door 3x3, 4 high from y69, centred on door spot (gap -169+32t, mid-tile -185+32t). Behind = side away from viewer.
    private fun doorAt(pos: BlockPos, viewer: Entity): Door? {
        if (pos.y !in 68..73) return null
        val gx = Math.floorDiv(pos.x + 169 + 16, 32); val gz = Math.floorDiv(pos.z + 169 + 16, 32)
        val cx = Math.floorDiv(pos.x + 185 + 16, 32); val cz = Math.floorDiv(pos.z + 185 + 16, 32)
        val gapX = -169 + 32 * gx; val gapZ = -169 + 32 * gz
        val midX = -185 + 32 * cx; val midZ = -185 + 32 * cz
        return when {
            // Gap running N-S: tiles W and E.
            kotlin.math.abs(pos.x - gapX) <= 1 && kotlin.math.abs(pos.z - midZ) <= 1 -> {
                val west = index(gx, cz) ?: return null; val east = index(gx + 1, cz) ?: return null
                if (viewer.x < gapX + 0.5) Door(west, east) else Door(east, west)
            }
            kotlin.math.abs(pos.z - gapZ) <= 1 && kotlin.math.abs(pos.x - midX) <= 1 -> {
                val north = index(cx, gz) ?: return null; val south = index(cx, gz + 1) ?: return null
                if (viewer.z < gapZ + 0.5) Door(north, south) else Door(south, north)
            }
            else -> null
        }
    }

    private fun safe(door: Door): Boolean {
        val room = DungeonScan.tiles.getOrNull(door.behind)?.room
        if (room != null && room.type in setOf(RoomType.FAIRY, RoomType.BLOOD, RoomType.ENTRANCE)) return true
        val since = firstIn[door.near]
        if (since >= 0 && ticks - since >= waitTicks) return true
        val tiles = if (room == null) listOf(door.behind) else (0 until 36).filter { DungeonScan.tiles.getOrNull(it)?.room === room }.ifEmpty { listOf(door.behind) }
        val level = mc.level ?: return true
        for (e in level.entitiesForRendering()) {
            val mob = when (e) {
                is ArmorStand -> e.customName?.string?.contains('❤') == true
                is Bat -> false // secret bats
                is Mob -> e.isAlive
                else -> false
            }
            if (mob && tileAt(e.x, e.z)?.let { it in tiles } == true) return true
        }
        return false
    }

    private fun tileAt(x: Double, z: Double): Int? {
        val ox = Math.floorMod(Math.floor(x).toInt() + 200, 32); val oz = Math.floorMod(Math.floor(z).toInt() + 200, 32)
        if (ox > 30 || oz > 30) return null
        return index(Math.floorDiv(Math.floor(x).toInt() + 200, 32), Math.floorDiv(Math.floor(z).toInt() + 200, 32))
    }

    private fun index(tx: Int, tz: Int): Int? = if (tx in 0..5 && tz in 0..5) tx + tz * 6 else null
}
