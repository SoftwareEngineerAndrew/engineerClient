package com.engineerclient.misc

import com.engineerclient.EngineerClient.mc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.events.LevelEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.features.impl.dungeon.SecretClicked
import com.adm.utils.Color
import com.adm.utils.NameMemo
import com.adm.utils.renderX
import com.adm.utils.renderY
import com.adm.utils.renderZ
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.Collections
import java.util.IdentityHashMap

// Secrets > Items: dropped dungeon items drawn as box through walls instead of item. red out of reach, gold too fresh, green pickable; none past 20 blocks.
// mixin.OwnArrowsHideMixin calls hides()
object ItemHighlight {
    private val dropdown = DropdownSetting("Items", desc = "Boxes dropped secret items.")
    private val on = BooleanSetting("Item Highlight", false, desc = "Boxes keys, revive stones, leaps and other dropped dungeon items through walls.").withDependency { dropdown.value }
    private val farColor = ColorSetting("Far Color", Color(255, 85, 85, 1f), true, desc = "More than 3.5 blocks away.").withDependency { dropdown.value && on.value }
    private val freshColor = ColorSetting("Fresh Color", Color(255, 170, 0, 1f), true, desc = "Within 3.5 blocks but not pickable yet.").withDependency { dropdown.value && on.value }
    private val readyColor = ColorSetting("Ready Color", Color(85, 255, 85, 1f), true, desc = "Within 3.5 blocks and pickable.").withDependency { dropdown.value && on.value }

    private val secretItems = hashSetOf(
        "Revive Stone", "Trap", "Decoy", "Inflatable Jerry", "Defuse Kit", "Dungeon Chest Key",
        "Treasure Talisman", "Architect's First Draft", "Spirit Leap", "Healing VIII Splash Potion",
        "Training Weights", "Candycomb",
    )
    private val secretNamed = NameMemo { it.string in secretItems }

    private val boxed: MutableSet<ItemEntity> = Collections.newSetFromMap(IdentityHashMap())
    // retained item boxes (World Overlays): content-keyed (colour by distance / pickup delay; items hold still once landed)
    private val layer = OverlayLayer(OverlayOwner.ITEM_HIGHLIGHT, "items")

    private fun active() = SecretClicked.enabled && on.value

    fun isHideEnabled(): Boolean = active()

    fun hides(item: ItemEntity): Boolean = active() && item in boxed

    fun wanted(item: ItemEntity): Boolean = DungeonUtils.inClear && secretNamed[item, item.item.hoverName]

    fun install() {
        for (s in listOf(dropdown, on, farColor, freshColor, readyColor)) SecretClicked.registerSetting(s)

        on<TickEvent.End> {
            if (!active()) {
                if (boxed.isNotEmpty()) boxed.clear()
                return@on
            }
            val level = mc.level ?: return@on
            boxed.removeIf { it.isRemoved }
            if (!DungeonUtils.inClear) return@on
            com.engineerclient.performance.EntityIndex.forEachItem(level) { e ->
                if (e in boxed || !wanted(e)) return@forEachItem
                boxed.add(e)
                // no drop animation: box at spawn pos, no fly-out/bounce
                e.deltaMovement = Vec3.ZERO
            }
        }

        on<LevelEvent.Load> { boxed.clear() }

        on<RenderExtractEvent> {
            if (!active() || boxed.isEmpty()) return@on
            val me = mc.player ?: return@on
            layer.drawContent(this) { boxes -> for (item in boxed) {
                val dist = item.position().distanceTo(me.position())
                if (dist > 20.0) continue
                val color = when {
                    dist > 3.5 -> farColor.value
                    // secret items: 5t pickup delay, not usual 10
                    item.tickCount > 6 -> readyColor.value
                    else -> freshColor.value
                }
                val size = item.getDimensions(item.pose)
                val half = size.width() / 2f
                val x = item.renderX
                val y = item.renderY
                val z = item.renderZ
                boxes.filled(
                    AABB(x - half - 0.1, y - 0.1 + 0.05, z - half - 0.1, x + half + 0.1, y + size.height() + 0.1 + 0.05, z + half + 0.1),
                    color, depth = false,
                )
            } }
        }
        SubscribeWhile.add(this, { boxed.clear() }) { SecretClicked.enabled && on.value }
    }
}
