package com.adm.features.impl.dungeon

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.BlockClickEvent
import com.adm.events.LevelEvent
import com.adm.events.MessageEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.SecretPickupEvent
import com.adm.events.core.on
import com.adm.features.Module
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.Colors
import com.adm.utils.createSoundSettings
import com.adm.utils.getBlockBounds
import com.adm.utils.handlers.schedule
import com.adm.utils.playSoundSettings
import com.adm.utils.render.BoxStyle
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import java.util.concurrent.CopyOnWriteArrayList

object SecretClicked : Module(
    name = "Secrets",
    description = "Clicked secret boxes and chime, secret waypoints, dropped item boxes and chest closing.",
    key = null
) {
    private val clickedDropdown by DropdownSetting("Clicked", desc = "Boxes and a chime for clicked secrets.")
    private val boxes by BooleanSetting("Secret Boxes", true, desc = "Whether or not to render boxes around clicked secrets.").withDependency { clickedDropdown }
    private val style by SelectorSetting("Box style", BoxStyle.FILLED_OUTLINE, desc = "The style of the box.").withDependency { clickedDropdown && boxes }
    private val color by ColorSetting("Box color", Colors.MINECRAFT_GOLD.withAlpha(.8f), true, desc = "The color of the box.").withDependency { clickedDropdown && boxes }
    private val depthCheck by BooleanSetting("Depth check", false, desc = "Walls hide the boxes.").withDependency { clickedDropdown && boxes }
    private val lockedColor by ColorSetting("Locked Color", Colors.MINECRAFT_RED.withAlpha(.8f), true, desc = "The color of the box when the chest is locked.").withDependency { clickedDropdown && boxes }
    private val timeToStay by NumberSetting("Time To Stay", 7, 1..120, 0.5, desc = "The time the chests should remain highlighted.", unit = "s").withDependency { clickedDropdown && boxes }
    private val boxInBoss by BooleanSetting("Box In Boss", false, desc = "Highlight clicks in boss.").withDependency { clickedDropdown && boxes }
    private val toggleItems by BooleanSetting("Item Boxes", true, desc = "Render boxes for collected items.").withDependency { clickedDropdown && boxes }

    private val chime by BooleanSetting("Secret Chime", true, desc = "Whether or not to play a sound when a secret is clicked.").withDependency { clickedDropdown }
    private val soundSettings = createSoundSettings("Chime Sound", "entity.blaze.hurt") { clickedDropdown && chime }
    private val chimeInBoss by BooleanSetting("Chime In Boss", false, desc = "Also plays the sound in the boss room.").withDependency { clickedDropdown && chime }
    private val lockedSound by BooleanSetting("Locked Sound", false, desc = "Plays a sound when a chest is locked.").withDependency { clickedDropdown }
    private val lockedSoundSettings = createSoundSettings("Locked Chest Sound", "entity.villager.no") { clickedDropdown && lockedSound }

    // Not data class: removal by identity, not equality with a later run's box.
    private class Secret(val aabb: AABB, var locked: Boolean = false)
    private val clickedSecretsList = CopyOnWriteArrayList<Secret>()
    // bumped on every add / expiry / lock: the retained boxes layer's content version
    private var secretsVer = 0L
    private val layer = OverlayLayer(OverlayOwner.SECRET_BOXES, "clicked")
    private var lastInteract: BlockPos? = null
    private var chimedThisClick = false

    init {
        on<BlockClickEvent> { chimedThisClick = false }

        on<SecretPickupEvent.Interact> {
            secretBox(blockPos)
            lastInteract = blockPos
            // Posted once per hand per click.
            if (chimedThisClick) return@on
            chimedThisClick = true
            secretChime()
        }

        on<SecretPickupEvent.Bat> {
            secretBox(BlockPos(packet.x.toInt(), packet.y.toInt(), packet.z.toInt()))
            secretChime()
        }

        on<SecretPickupEvent.Item> {
            if (toggleItems) secretBox(entity.blockPosition())
            if (!com.engineerclient.misc.InstantChime.alreadyChimed(entity)) secretChime()
        }

        on<MessageEvent.Chat>(chat = com.adm.events.core.ChatKeys.exact("That chest is locked!")) {
            if (message != "That chest is locked!") return@on
            val pos = lastInteract
            (pos?.let { p -> clickedSecretsList.lastOrNull { it.aabb.intersects(p) } } ?: clickedSecretsList.lastOrNull())?.let { if (!it.locked) { it.locked = true; secretsVer++ } }
            if (lockedSound && DungeonUtils.inDungeons) playSoundSettings(lockedSoundSettings())
        }

        on<RenderExtractEvent>(gate = com.adm.events.core.GateState.DUNGEON) { // gate: returns at once unless inDungeons
            if (!boxes || !DungeonUtils.inDungeons || (DungeonUtils.inBoss && !boxInBoss) || clickedSecretsList.isEmpty()) return@on

            val key = OverlayKeys.versioned(
                OverlayKeys.L_SECRETS, secretsVer, OverlayKeys.pack(color.rgba, lockedColor.rgba), style.ordinal.toLong(), OverlayKeys.bits(depthCheck),
            )
            layer.draw(this, key) { batch ->
                clickedSecretsList.forEach { secret -> batch.styled(secret.aabb, if (secret.locked) lockedColor else color, style, depthCheck) }
            }
        }

        on<LevelEvent.Load> {
            clickedSecretsList.clear()
            secretsVer++
        }
    }

    private fun secretChime() {
        if (!chime || (DungeonUtils.inBoss && !chimeInBoss)) return
        playSoundSettings(soundSettings())
    }

    private fun secretBox(pos: BlockPos) {
        if (!boxes || (DungeonUtils.inBoss && !boxInBoss) || clickedSecretsList.any { it.aabb.intersects(pos) }) return
        val secret = Secret(pos.getBlockBounds()?.move(pos) ?: AABB(pos))
        clickedSecretsList.add(secret)
        secretsVer++
        schedule(timeToStay * 20) { if (clickedSecretsList.remove(secret)) secretsVer++ }
    }
}