package com.engineerclient.misc

import com.engineerclient.EngineerClient
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.events.LevelEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.SubscribeWhile
import adm.ec.events.core.on
import adm.ec.features.dungeon.SecretClicked
import com.engineerclient.secretping.EarlyPickup
import net.minecraft.world.entity.item.ItemEntity

object InstantChime {

    private val instant = BooleanSetting("Instant Item Chime", false, desc = "Secret items chime as soon as they can be picked up, not when the server confirms it. Added by ADM.").withDependency {
        (SecretClicked.settings.firstOrNull { it.name == "Clicked" } as? DropdownSetting)?.value == true && (SecretClicked.settings.firstOrNull { it.name == "Secret Chime" } as? BooleanSetting)?.value == true
    }

    private val chimed = HashSet<Int>()

    private fun chimeOn(): Boolean = SecretClicked.isChimeEnabled()

    @JvmStatic
    fun alreadyChimed(item: ItemEntity): Boolean = item.id in chimed

    fun install() {
        SecretClicked.registerSetting(instant)
        on<LevelEvent.Load> { chimed.clear() }
        on<TickEvent.End> {
            if (!adm.ec.skyblock.DungeonUtils.inClear) return@on
            val level = adm.ec.AdmMod.mc.level ?: return@on
            com.engineerclient.performance.EntityIndex.forEachItem(level) { entity ->
                if (entity.isRemoved || entity.id in chimed) return@forEachItem
                if (!ItemHighlight.wanted(entity) || !EarlyPickup.due(entity)) return@forEachItem
                chimed.add(entity.id)
                SecretClicked.playChime()
            }
        }
        SubscribeWhile.add(this, { chimed.clear() }) { instant.value && chimeOn() }
    }
}
