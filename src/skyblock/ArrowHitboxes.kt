package com.engineerclient.skyblock

import com.adm.AdmMod.mc
import com.adm.events.EntityEvent
import com.adm.events.LevelEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.core.on
import com.adm.utils.render.BoxBatch
import com.engineerclient.render.overlay.OverlayDynamic
import com.engineerclient.render.overlay.OverlayOwner
import com.adm.utils.renderBoundingBox
import com.engineerclient.mixin.ArrowInGroundInvoker
import net.minecraft.world.entity.projectile.arrow.AbstractArrow

object ArrowHitboxes {
    private val arrows = ArrayList<AbstractArrow>()
    // flying arrows move every frame: instanced boxes (World Overlays)
    private val boxes = BoxBatch()
    private val dynamic = OverlayDynamic(OverlayOwner.ARROW_HITBOXES, "arrows")

    init {
        on<EntityEvent.Add> { (entity as? AbstractArrow)?.let(arrows::add) }
        on<EntityEvent.Remove> { if (entity is AbstractArrow) arrows.remove(entity) }
        on<LevelEvent.Load> { arrows.clear() }
        on<RenderExtractEvent> {
            if (arrows.isEmpty()) return@on
            val color = Arrows.hitboxColor
            arrows.removeIf { it.isRemoved }
            boxes.clear()
            for (i in arrows.indices) {
                val arrow = arrows[i]
                if (!(arrow as ArrowInGroundInvoker).`ec$isInGround`()) boxes.outline(arrow.renderBoundingBox, color, 2f, true)
            }
            dynamic.draw(this, boxes)
        }
    }

    fun start() {
        arrows.clear()
        mc.level?.entitiesForRendering()?.forEach { if (it is AbstractArrow) arrows += it }
    }

    fun stop() = arrows.clear()
}
