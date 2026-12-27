package adm.ec.features.dungeon

import adm.ec.events.EntityEvent
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.noControlCodes
import adm.ec.utils.render.BoxStyle
import adm.ec.utils.render.renderBoundingBox
import adm.ec.utils.sendCommand
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.monster.zombie.Zombie
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.TrappedChestBlockEntity
import net.minecraft.world.phys.AABB

object Mimic : Module(
    name = "Mimic",
    category = Category.DUNGEON,
    description = "Announces Mimic, Prince, and secret bat kills and highlights trapped mimic chests.",
) {
    private val sendMimicMessage = +BooleanSetting("Send Mimic Message", true, desc = "Sends a party message when a Mimic is killed.")
    private val sendPrinceMessage = +BooleanSetting("Send Prince Message", true, desc = "Sends a party message when a Prince is killed.")
    private val sendBatMessage = +BooleanSetting("Send Bat Message", false, desc = "Sends a party message when a secret bat is killed.")
    val mimicChestHighlight = +BooleanSetting("Mimic Chest Highlight", true, desc = "Highlights trapped chests that may contain a Mimic.")
    private val mimicChestColor = +ColorSetting(
        "Mimic Chest Color",
        Color(255, 64, 64, 0.75f),
        allowAlpha = true,
        desc = "Color used to highlight mimic trapped chests.",
    ).withDependency { mimicChestHighlight.value }

    private val mimicChests = HashSet<BlockPos>()
    private var mimicAnnounced = false
    private var princeAnnounced = false
    private var batAnnouncedAtMs = 0L
    private var scanCooldown = 0

    init {
        on<LevelEvent.Load> {
            resetState()
        }
        on<LevelEvent.Unload> {
            resetState()
        }

        on<MessageEvent> {
            if (!DungeonUtils.inDungeons) return@on
            val clean = text.noControlCodes.trim()
            if (clean.isEmpty()) return@on

            if (clean.contains("Mimic Killed!", ignoreCase = true)) {
                adm.line.DungeonScore.setCounts(mimicKilled = true)
                if (isPlayerChatLine(clean)) {
                    mimicAnnounced = true
                } else if (sendMimicMessage.value && !mimicAnnounced) {
                    mimicAnnounced = true
                    sendCommand("pc Mimic Killed!")
                }
            } else if (sendPrinceMessage.value && !princeAnnounced && clean.contains("A Prince falls.", ignoreCase = true) && !isPlayerChatLine(clean)) {
                princeAnnounced = true
                sendCommand("pc Prince Killed!")
            }
        }

        on<adm.ec.events.SecretPickupEvent.Bat> {
            if (!DungeonUtils.inDungeons || !sendBatMessage.value) return@on
            val now = System.currentTimeMillis()
            if (now - batAnnouncedAtMs >= 5_000L) {
                batAnnouncedAtMs = now
                sendCommand("pc Bat Killed!")
            }
        }

        on<EntityEvent.Remove> {
            if (!DungeonUtils.inDungeons || mimicAnnounced) return@on
            val floorNum = DungeonUtils.floor?.floorNumber ?: 0
            if (floorNum < 6) return@on
            if (entity is Zombie && isMimicEntity(entity) && entity.isDeadOrDying) {
                adm.line.DungeonScore.setCounts(mimicKilled = true)
                announceMimicKill()
            }
        }

        on<TickEvent.End> {
            if (DungeonUtils.inDungeons && !mimicAnnounced) {
                val floorNum = DungeonUtils.floor?.floorNumber ?: 0
                if (floorNum >= 6) {
                    mc.level?.entitiesForRendering()?.forEach { e ->
                        if (e is Zombie && isMimicEntity(e) && e.isDeadOrDying) {
                            adm.line.DungeonScore.setCounts(mimicKilled = true)
                            announceMimicKill()
                        }
                    }
                }
            }
            if (!DungeonUtils.inDungeons || !DungeonUtils.inClear || !mimicChestHighlight.value) {
                if (mimicChests.isNotEmpty()) mimicChests.clear()
                return@on
            }
            if (++scanCooldown < 15) return@on
            scanCooldown = 0
            scanNearbyTrappedChests()
        }

        on<RenderExtractEvent> {
            if (!DungeonUtils.inDungeons || !DungeonUtils.inClear || !mimicChestHighlight.value) return@on
            if (mimicChests.isEmpty()) return@on
            val col = mimicChestColor.value
            val level = mc.level ?: return@on
            for (pos in mimicChests) {
                val state = level.getBlockState(pos)
                if (!state.`is`(Blocks.TRAPPED_CHEST)) continue
                val box = AABB(
                    pos.x + 0.0625, pos.y.toDouble(), pos.z + 0.0625,
                    pos.x + 0.9375, pos.y + 0.875, pos.z + 0.9375,
                )
                renderBoundingBox(box, col, BoxStyle.FILLED_OUTLINE, lineWidth = 2f, depth = false)
            }
        }
    }

    private fun scanNearbyTrappedChests() {
        val player = mc.player ?: return
        val level = mc.level ?: return
        val px = player.blockX shr 4
        val pz = player.blockZ shr 4
        val next = HashSet<BlockPos>()
        for (cx in (px - 2)..(px + 2)) {
            for (cz in (pz - 2)..(pz + 2)) {
                val chunk = level.chunkSource.getChunkNow(cx, cz) ?: continue
                for ((pos, be) in chunk.blockEntities) {
                    if (be is TrappedChestBlockEntity) {
                        next.add(pos.immutable())
                    }
                }
            }
        }
        mimicChests.clear()
        mimicChests.addAll(next)
    }

    private fun isPlayerChatLine(line: String): Boolean =
        line.startsWith("Party >", ignoreCase = true) ||
            line.startsWith("Guild >", ignoreCase = true) ||
            line.startsWith("Co-op >", ignoreCase = true) ||
            line.startsWith("Officer >", ignoreCase = true) ||
            line.startsWith("From ", ignoreCase = true) ||
            line.startsWith("To ", ignoreCase = true) ||
            line.contains(": ")

    private fun isMimicEntity(entity: net.minecraft.world.entity.Entity): Boolean {
        if (entity !is Zombie || !entity.isBaby) return false
        return entity.getItemBySlot(EquipmentSlot.HEAD).isEmpty &&
            entity.getItemBySlot(EquipmentSlot.CHEST).isEmpty
    }

    private fun isBatDeathMessage(line: String): Boolean {
        val lower = line.lowercase()
        return lower.contains("bat") && (lower.contains("killed") || lower.contains("slain") || lower.contains("died"))
    }

    fun announceMimicKill() {
        if (!mimicAnnounced && sendMimicMessage.value) {
            mimicAnnounced = true
            sendCommand("pc Mimic Killed!")
        }
    }

    fun announcePrinceKill() {
        if (!princeAnnounced && sendPrinceMessage.value) {
            princeAnnounced = true
            sendCommand("pc Prince Killed!")
        }
    }

    fun resetState() {
        mimicChests.clear()
        mimicAnnounced = false
        princeAnnounced = false
        batAnnouncedAtMs = 0L
        scanCooldown = 0
    }

    override fun onDisable() {
        resetState()
    }
}
