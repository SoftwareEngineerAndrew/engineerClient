package com.engineerclient.skyblock

import adm.ec.AdmMod.mc
import adm.ec.events.EntityEvent
import adm.ec.events.LevelEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.core.on
import adm.ec.utils.render.BoxBatch
import com.engineerclient.render.overlay.OverlayDynamic
import com.engineerclient.render.overlay.OverlayOwner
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
                if (!(arrow as ArrowInGroundInvoker).`ec$isInGround`()) boxes.outline(arrow.boundingBox, color, 2f, true)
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
