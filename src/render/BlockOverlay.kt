package com.engineerclient.render

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.events.RenderExtractEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Color
import com.adm.utils.isEtherwarpItem
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.engineerclient.render.overlay.WorldOverlays
import net.minecraft.core.BlockPos
import net.minecraft.world.item.Item
import net.minecraft.world.level.block.LightBlock
import net.minecraft.world.level.block.ScaffoldingBlock
import net.minecraft.world.level.block.ShulkerBoxBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.shapes.BooleanOp
import net.minecraft.world.phys.shapes.CollisionContext
import net.minecraft.world.phys.shapes.Shapes
import net.minecraft.world.phys.shapes.VoxelShape

object BlockOverlay : Module(
    name = "Block Overlay",
    category = Category.RENDER,
    description = "Replaces the block outline with a custom box.",
    key = null,
) {
    private enum class Mode { OUTLINE, FILL, FILLED_OUTLINE }

    private val mode by SelectorSetting("Mode", Mode.FILLED_OUTLINE, desc = "How the looked at block is drawn.")
    private val fillColor by ColorSetting("Fill Color", Color(0, 255, 255, 0.2f), true, desc = "Inside of the box.").withDependency { mode != Mode.OUTLINE }
    private val outlineColor by ColorSetting("Outline Color", Color(0, 255, 255, 1f), true, desc = "Edges of the block's shape.").withDependency { mode != Mode.FILL }
    private val lineWidth by NumberSetting("Line Width", 2.5, 1.0..10.0, 0.1, desc = "Thickness of the edges.").withDependency { mode != Mode.FILL }
    private val phase by BooleanSetting("Phase", false, desc = "Drawn through walls.")
    private val hideWithEtherwarp by BooleanSetting("Hide With Etherwarp", false, desc = "Hidden while sneaking with an etherwarp item.")

    fun replacesOutline() = enabled

    init {
        on<RenderExtractEvent> {
            // cold start (7.5 ms max-frame finding): first draws timed as a whole, shape lookup included, logged with context
            val t0 = WorldOverlays.coldHandlerBegin(OverlayOwner.BLOCK_OVERLAY)
            if (mc.gui.hud.isHidden) return@on
            val player = mc.player ?: return@on
            val level = mc.level ?: return@on
            val hit = mc.hitResult as? BlockHitResult ?: return@on
            if (hit.type != HitResult.Type.BLOCK) return@on
            if (hideWithEtherwarp && player.isShiftKeyDown && player.mainHandItem.isEtherwarpItem() != null) return@on
            val pos = hit.blockPos
            val state = level.getBlockState(pos)
            val block = state.block
            // the only outline shapes that read the context: held item (scaffolding, light) and the box's open animation (shulker)
            val held = if (block is ScaffoldingBlock || block is LightBlock) player.mainHandItem.item else null
            var recached = state !== cachedState || pos != cachedPos || held !== cachedHeld
            if (recached) cache(state, state.getShape(level, pos, CollisionContext.of(player)), pos, held)
            else if (block is ShulkerBoxBlock) {
                val shape = state.getShape(level, pos, CollisionContext.of(player))
                if (Shapes.joinIsNotEmpty(shape, cachedShape, BooleanOp.NOT_SAME)) { cache(state, shape, pos, held); recached = true }
            }
            if (edgeCount == 0) {
                if (t0 != 0L) WorldOverlays.coldHandler(OverlayOwner.BLOCK_OVERLAY, "handler", t0, "empty shape recached=$recached")
                return@on
            }
            val depth = !phase
            val key = OverlayKeys.blockOverlay(shapeVer, cachedPos.asLong(), mode.ordinal, fillColor.rgba, outlineColor.rgba, lineWidth, phase)
            layer.draw(this, key) { batch ->
                if (mode != Mode.OUTLINE) for (box in boxes) batch.filled(box, fillColor, depth)
                if (mode != Mode.FILL) {
                    val rgba = outlineColor.rgba
                    val w = lineWidth.toFloat()
                    var i = 0
                    while (i + 5 < edgeCount) {
                        batch.segment(edges[i], edges[i + 1], edges[i + 2], edges[i + 3], edges[i + 4], edges[i + 5], rgba, rgba, w, depth)
                        i += 6
                    }
                }
            }
            if (t0 != 0L) WorldOverlays.coldHandler(OverlayOwner.BLOCK_OVERLAY, "handler", t0, "boxes=${boxes.size} edges=${edgeCount / 6} recached=$recached")
        }
    }

    // shape's own boxes+edges -> stairs/fences/hoppers outlined as-is
    private var cachedState: BlockState? = null
    private val cachedPos = BlockPos.MutableBlockPos()
    private var cachedHeld: Item? = null
    private var cachedShape: VoxelShape = Shapes.empty()
    private var boxes: List<AABB> = emptyList()
    private var edges = DoubleArray(0)
    private var edgeCount = 0
    // bumped by cache(): the retained box/edges layer's content version (shape + position)
    private var shapeVer = 0
    private val layer = OverlayLayer(OverlayOwner.BLOCK_OVERLAY, "target")

    private fun cache(state: BlockState, shape: VoxelShape, pos: BlockPos, held: Item?) {
        shapeVer++
        cachedState = state
        cachedPos.set(pos)
        cachedHeld = held
        cachedShape = shape
        if (shape.isEmpty) { boxes = emptyList(); edgeCount = 0; return }
        boxes = shape.toAabbs().map { it.move(pos) }
        val out = ArrayList<Double>()
        val x = pos.x.toDouble(); val y = pos.y.toDouble(); val z = pos.z.toDouble()
        shape.forAllEdges { x1, y1, z1, x2, y2, z2 -> out.add(x1 + x); out.add(y1 + y); out.add(z1 + z); out.add(x2 + x); out.add(y2 + y); out.add(z2 + z) }
        edges = out.toDoubleArray()
        edgeCount = edges.size
    }
}
