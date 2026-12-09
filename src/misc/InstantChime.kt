package com.engineerclient.misc

import com.engineerclient.EngineerClient
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.features.impl.dungeon.SecretClicked
import com.adm.utils.playSoundSettings
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.secretping.EarlyPickup
import net.minecraft.world.entity.item.ItemEntity

object InstantChime {

    private val instant = BooleanSetting("Instant Item Chime", false, desc = "Secret items chime as soon as they can be picked up, not when the server confirms it. Added by ADM.").withDependency {
        (SecretClicked.settings["Clicked"] as? DropdownSetting)?.value == true && (SecretClicked.settings["Secret Chime"] as? BooleanSetting)?.value == true
    }

    private val chimed = HashSet<Int>()

    @Suppress("UNCHECKED_CAST")
    private val soundSettings by lazy {
        SecretClicked::class.java.getDeclaredField("soundSettings").apply { isAccessible = true }.get(null) as () -> Triple<String, Float, Float>
    }

    private fun chimeOn(): Boolean =
        SecretClicked.enabled && (SecretClicked.settings["Secret Chime"] as? BooleanSetting)?.value == true

    @JvmStatic
    fun alreadyChimed(item: ItemEntity): Boolean = item.id in chimed

    fun install() {
        SecretClicked.registerSetting(instant)
        on<LevelEvent.Load> { chimed.clear() }
        on<TickEvent.End> {
            if (!DungeonUtils.inClear) return@on
            val level = EngineerClient.mc.level ?: return@on
            com.engineerclient.performance.EntityIndex.forEachItem(level) { entity ->
                if (entity.isRemoved || entity.id in chimed) return@forEachItem
                if (!ItemHighlight.wanted(entity) || !EarlyPickup.due(entity)) return@forEachItem
                chimed.add(entity.id)
                playSoundSettings(soundSettings())
            }
        }
        SubscribeWhile.add(this, { chimed.clear() }) { instant.value && chimeOn() }
    }
}
