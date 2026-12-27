package adm.ec.features.dungeon

import adm.ec.events.BlockInteractEvent
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.SecretPickupEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.ActionSetting
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.Color
import adm.ec.utils.noControlCodes
import adm.ec.utils.playSoundSettings
import adm.ec.utils.sendCommand
import adm.ec.utils.render.BoxStyle
import adm.ec.utils.render.renderBoundingBox
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.SkullBlockEntity
import net.minecraft.world.phys.AABB
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

object SecretClicked : Module(
    name = "Secret Clicked",
    category = Category.DUNGEON,
    description = "Highlights clicked dungeon secrets and plays customizable chimes for secrets and locked chests.",
) {
    private val clickedGroup = +DropdownSetting("Clicked", default = true, desc = "Settings for secret highlight boxes and chimes.")
    private val secretBoxes = +BooleanSetting("Secret Boxes", true, desc = "Draws a box around clicked secret blocks.").withDependency { clickedGroup.value }
    private val boxStyle = +SelectorSetting("Box style", BoxStyle.FILLED_OUTLINE, desc = "Style of rendered secret highlight boxes.").withDependency { clickedGroup.value && secretBoxes.value }
    private val boxColor = +ColorSetting("Box color", Color(85, 255, 85, 0.7f), allowAlpha = true, desc = "Color for unlocked secret boxes.").withDependency { clickedGroup.value && secretBoxes.value }
    private val depthCheck = +BooleanSetting("Depth check", false, desc = "Hides secret boxes behind walls when enabled.").withDependency { clickedGroup.value && secretBoxes.value }
    private val lockedColor = +ColorSetting("Locked Color", Color(255, 85, 85, 0.8f), allowAlpha = true, desc = "Color used when a secret chest is locked.").withDependency { clickedGroup.value && secretBoxes.value }
    private val timeToStay = +NumberSetting("Time To Stay", 2.0f, 0.5..10.0, 0.5, desc = "How long clicked secret boxes remain visible.", unit = "s").withDependency { clickedGroup.value && secretBoxes.value }
    private val boxInBoss = +BooleanSetting("Box In Boss", false, desc = "Allows rendering secret boxes during the boss fight.").withDependency { clickedGroup.value && secretBoxes.value }
    private val itemBoxes = +BooleanSetting("Item Boxes", true, desc = "Shows a brief box when picking up an item secret.").withDependency { clickedGroup.value && secretBoxes.value }
    private val secretChime = +BooleanSetting("Secret Chime", true, desc = "Plays a chime sound when clicking a secret.").withDependency { clickedGroup.value }
    private val chimeSound = +StringSetting("Chime Sound", "entity.experience_orb.pickup", length = 128, desc = "Sound event ID played when collecting a secret.").withDependency { clickedGroup.value && secretChime.value }
    private val chimeVolume = +NumberSetting("Chime Volume", 1.0, 0.0..4.0, 0.05, desc = "Volume for the secret chime sound.").withDependency { clickedGroup.value && secretChime.value }
    private val chimePitch = +NumberSetting("Chime Pitch", 1.35, 0.5..2.0, 0.05, desc = "Pitch for the secret chime sound.").withDependency { clickedGroup.value && secretChime.value }
    private val playChimeSound = +ActionSetting("Play Chime Sound", desc = "Test the secret chime sound.") {
        playSoundSettings(chimeSoundSettings())
    }.withDependency { clickedGroup.value && secretChime.value }
    private val chimeInBoss = +BooleanSetting("Chime In Boss", false, desc = "Allows secret chimes during the boss fight.").withDependency { clickedGroup.value && secretChime.value }
    private val lockedSound = +BooleanSetting("Locked Sound", true, desc = "Plays a distinct alert sound when clicking a locked chest.").withDependency { clickedGroup.value }
    private val lockedSoundId = +StringSetting("Locked Chest Sound", "entity.villager.no", length = 128, desc = "Sound event ID played when clicking a locked chest.").withDependency { clickedGroup.value && lockedSound.value }
    private val lockedSoundVolume = +NumberSetting("Locked Chest Volume", 1.0, 0.0..4.0, 0.05, desc = "Volume for the locked chest sound.").withDependency { clickedGroup.value && lockedSound.value }
    private val lockedSoundPitch = +NumberSetting("Locked Chest Pitch", 1.0, 0.5..2.0, 0.05, desc = "Pitch for the locked chest sound.").withDependency { clickedGroup.value && lockedSound.value }
    private val playLockedSound = +ActionSetting("Play Locked Sound", desc = "Test the locked chest sound.") {
        playSoundSettings(lockedSoundSettings())
    }.withDependency { clickedGroup.value && lockedSound.value }
    private val announceBat = +BooleanSetting("Announce Bat Killed", true, desc = "Sends a party chat message when a secret bat is killed.").withDependency { clickedGroup.value }
    private val batMessage = +StringSetting("Bat Message", "Bat Killed!", length = 64, desc = "Party chat message sent when a secret bat dies.").withDependency { clickedGroup.value && announceBat.value }

    private data class HighlightEntry(
        val pos: BlockPos,
        var locked: Boolean,
        val createdAtMs: Long,
        val box: AABB,
    )

    private val active = CopyOnWriteArrayList<HighlightEntry>()
    private var lastClickedPos: BlockPos? = null
    private var lastClickedAt = 0L
    private var lastBatAnnounceAt = 0L

    fun isChimeEnabled(): Boolean = enabled && secretChime.value

    fun chimeSoundSettings(): Triple<String, Float, Float> =
        Triple(chimeSound.value, chimeVolume.value.toFloat(), chimePitch.value.toFloat())

    fun lockedSoundSettings(): Triple<String, Float, Float> =
        Triple(lockedSoundId.value, lockedSoundVolume.value.toFloat(), lockedSoundPitch.value.toFloat())

    init {
        on<LevelEvent.Load> {
            active.clear()
            lastClickedPos = null
        }
        on<LevelEvent.Unload> {
            active.clear()
            lastClickedPos = null
        }

        on<BlockInteractEvent> {
            if (!DungeonUtils.inDungeons) return@on
            val allowBoss = !DungeonUtils.inBoss || boxInBoss.value || chimeInBoss.value
            if (!allowBoss) return@on
            val state = this.state ?: mc.level?.getBlockState(pos) ?: return@on
            if (!isSecretBlock(pos, state)) return@on
            val imm = pos.immutable()
            recordSecretClick(imm, locked = false)
            adm.ec.events.core.EventBus.post(SecretPickupEvent.Interact(imm, state))
        }

        on<SecretPickupEvent.Interact> {
            if (!DungeonUtils.inDungeons) return@on
            recordSecretClick(blockPos.immutable(), locked = false)
        }

        on<SecretPickupEvent.Item> {
            if (!DungeonUtils.inDungeons) return@on
            val chimeAllowed = (entity as? net.minecraft.world.entity.item.ItemEntity)?.let {
                !com.engineerclient.misc.InstantChime.alreadyChimed(it)
            } ?: true
            if (itemBoxes.value) {
                val e = entity
                if (e != null) {
                    recordSecretClick(e.blockPosition().immutable(), locked = false, chime = chimeAllowed)
                    return@on
                }
            }
            if (chimeAllowed) playChime()
        }

        on<SecretPickupEvent.Bat> {
            if (!DungeonUtils.inDungeons) return@on
            playChime()
            if (announceBat.value && batMessage.value.isNotBlank()) {
                val now = System.currentTimeMillis()
                if (now - lastBatAnnounceAt > 3000L) {
                    lastBatAnnounceAt = now
                    sendCommand("pc ${batMessage.value}")
                }
            }
        }

        on<MessageEvent> {
            if (!DungeonUtils.inDungeons) return@on
            val clean = text.noControlCodes
            if (clean.contains("That chest is locked!", ignoreCase = true)) {
                val now = System.currentTimeMillis()
                val recentPos = lastClickedPos
                if (recentPos != null && now - lastClickedAt <= 1500L) {
                    val entry = active.firstOrNull { it.pos == recentPos }
                    if (entry != null) entry.locked = true
                    else active.add(HighlightEntry(recentPos, true, now, blockBox(recentPos)))
                }
                if (lockedSound.value) {
                    playSoundSettings(lockedSoundSettings())
                }
            }
        }

        on<RenderExtractEvent> {
            if (!secretBoxes.value || active.isEmpty()) return@on
            if (DungeonUtils.inBoss && !boxInBoss.value) return@on
            val now = System.currentTimeMillis()
            val ttlMs = (timeToStay.value * 1000f).toLong().coerceAtLeast(100L)
            val style = boxStyle.value
            val depth = depthCheck.value
            val expired = ArrayList<HighlightEntry>()

            for (entry in active) {
                val age = now - entry.createdAtMs
                if (age >= ttlMs) {
                    expired.add(entry)
                    continue
                }
                val base = if (entry.locked) lockedColor.value else boxColor.value
                val fade = (1f - (age.toFloat() / ttlMs.toFloat()) * 0.5f).coerceIn(0.15f, 1f)
                renderBoundingBox(entry.box, base.multiplyAlpha(fade), style, lineWidth = 2f, depth = depth)
            }
            if (expired.isNotEmpty()) active.removeAll(expired.toSet())
        }
    }

    private fun recordSecretClick(pos: BlockPos, locked: Boolean, chime: Boolean = true) {
        val now = System.currentTimeMillis()
        lastClickedPos = pos
        lastClickedAt = now
        val existing = active.firstOrNull { it.pos == pos && now - it.createdAtMs < 350L }
        if (existing != null) return

        if (secretBoxes.value && (!DungeonUtils.inBoss || boxInBoss.value)) {
            active.removeAll { it.pos == pos }
            active.add(HighlightEntry(pos, locked, now, blockBox(pos)))
        }
        if (chime) playChime()
    }

    fun playChime() {
        if (!enabled || !secretChime.value) return
        if (DungeonUtils.inBoss && !chimeInBoss.value) return
        playSoundSettings(chimeSoundSettings())
    }

    private fun blockBox(pos: BlockPos): AABB = AABB(
        pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble(),
        pos.x + 1.0, pos.y + 1.0, pos.z + 1.0,
    )

    private val SECRET_SKULL_UUIDS = setOf(
        UUID.fromString("2865274b-3097-394e-8149-ec629c72d850"), // Wither Essence
        UUID.fromString("fed95410-aba1-39df-9b95-1d4f361eb66e"), // Redstone Key
    )

    private fun isSecretBlock(pos: BlockPos, state: net.minecraft.world.level.block.state.BlockState): Boolean {
        if (state.`is`(Blocks.CHEST) || state.`is`(Blocks.TRAPPED_CHEST) || state.`is`(Blocks.LEVER)) return true
        if (state.`is`(Blocks.PLAYER_HEAD) || state.`is`(Blocks.PLAYER_WALL_HEAD)) {
            val be = mc.level?.getBlockEntity(pos) as? SkullBlockEntity ?: return false
            val id = runCatching { be.ownerProfile?.partialProfile()?.id }.getOrNull() ?: return false
            return id in SECRET_SKULL_UUIDS
        }
        return false
    }

    override fun onDisable() {
        active.clear()
        lastClickedPos = null
    }
}
