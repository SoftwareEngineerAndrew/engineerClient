package adm.features.etherwarp

import adm.kit.Feature
import adm.kit.WorldRender
import adm.line.Encoder
import adm.line.TextPlain
import net.minecraft.client.Minecraft
import net.minecraft.core.component.DataComponents
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult

object Etherwarp : Feature("etherwarp") {
    val showGuess by toggle("Show guess", true)
    val showWhenFailed by toggle("Show when failed", false)
    val boxStyle by choice("Box style", listOf("filled_outline", "filled", "outline"), "filled_outline")
    val successColor = colourVal("successColor", "Success color", 0xFF00FF00.toInt(), visible = true)
    val failColor = colourVal("failColor", "Fail color", 0xFFFF5555.toInt(), visible = true)
    val fillOpacity = numVal("fillOpacity", "Fill opacity %", 50.0, 0.0, 100.0, 5.0, visible = true)
    val outlineOpacity = numVal("outlineOpacity", "Outline opacity %", 100.0, 0.0, 100.0, 5.0, visible = true)
    val outlineThickness = numVal("outlineThickness", "Outline thickness", 3.0, 1.0, 8.0, 0.5, visible = true)
    val fullBlock by toggle("Full block", true)
    val depth by toggle("Depth check", false)
    val onlySneaking by toggle("Only while sneaking", true)
    val range = numVal("range", "Range", 61.0, 57.0, 61.0, 1.0, visible = true)

    fun isValidLanding(solidBelow: Boolean, feetAir: Boolean, headAir: Boolean): Boolean =
        solidBelow && feetAir && headAir

    fun applyOpacity(argb: Int, pct: Double): Int {
        val alpha = ((pct.coerceIn(0.0, 100.0) / 100.0) * 255.0).toInt().coerceIn(0, 255)
        return (alpha shl 24) or (argb and 0x00FFFFFF)
    }

    private fun isPassable(level: net.minecraft.world.level.BlockGetter, pos: net.minecraft.core.BlockPos): Boolean {
        val s = level.getBlockState(pos)
        return s.isAir || s.getCollisionShape(level, pos).isEmpty
    }

    private fun holdingEtherwarpItem(): Boolean {
        val stack = Minecraft.getInstance().player?.mainHandItem ?: return false
        if (stack.isEmpty) return false
        val name = TextPlain.strip(stack.hoverName.string)
        if (name.contains("Aspect of the Void", ignoreCase = true)) return true
        if (!name.contains("Aspect of the End", ignoreCase = true)) return false
        val lore = stack.get(DataComponents.LORE) ?: return false
        return lore.lines().any { TextPlain.strip(it.string).contains("Ether Transmission", ignoreCase = true) }
    }

    init {
        WorldRender.register(this) { ctx ->
            if (!showGuess || !Encoder.live || ecOn("etherwarp")) return@register
            val mc = Minecraft.getInstance()
            val player = mc.player ?: return@register
            val level = mc.level ?: return@register
            if (onlySneaking && !player.isShiftKeyDown) return@register
            if (!holdingEtherwarpItem()) return@register

            val zpewCam = runCatching { com.engineerclient.misc.Zpew.cameraPos() }.getOrNull()
            val start = if (zpewCam != null) {
                net.minecraft.world.phys.Vec3(zpewCam.x, zpewCam.y + player.getEyeHeight(player.pose), zpewCam.z)
            } else {
                player.getEyePosition(1f)
            }
            val look = player.getViewVector(1f)
            val end = start.add(look.scale(range.value))
            val hit = level.clip(ClipContext(start, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
            if (hit.type != HitResult.Type.BLOCK) return@register

            val bp = hit.blockPos
            val state = level.getBlockState(bp)
            val solid = !state.isAir && !state.getShape(level, bp).isEmpty
            val feetPassable = isPassable(level, bp.above(1))
            val headPassable = isPassable(level, bp.above(2))
            val valid = isValidLanding(solid, feetPassable, headPassable)
            if (!valid && !showWhenFailed) return@register

            val base = if (valid) successColor.value else failColor.value
            val minX: Double
            val minY: Double
            val minZ: Double
            val maxX: Double
            val maxY: Double
            val maxZ: Double
            if (fullBlock) {
                minX = bp.x.toDouble(); minY = bp.y.toDouble(); minZ = bp.z.toDouble()
                maxX = bp.x + 1.0; maxY = bp.y + 1.0; maxZ = bp.z + 1.0
            } else {
                val shape = state.getShape(level, bp)
                if (shape.isEmpty) {
                    minX = bp.x.toDouble(); minY = bp.y.toDouble(); minZ = bp.z.toDouble()
                    maxX = bp.x + 1.0; maxY = bp.y + 1.0; maxZ = bp.z + 1.0
                } else {
                    val b = shape.bounds()
                    minX = bp.x + b.minX; minY = bp.y + b.minY; minZ = bp.z + b.minZ
                    maxX = bp.x + b.maxX; maxY = bp.y + b.maxY; maxZ = bp.z + b.maxZ
                }
            }

            val pad = 0.002
            if (boxStyle == "filled" || boxStyle == "filled_outline") {
                val fill = applyOpacity(base, fillOpacity.value)
                if ((fill ushr 24) > 0) {
                    ctx.filledBox(minX - pad, minY - pad, minZ - pad, maxX + pad, maxY + pad, maxZ + pad, fill, depth = depth)
                }
            }
            if (boxStyle == "outline" || boxStyle == "filled_outline") {
                val line = applyOpacity(base, outlineOpacity.value)
                if ((line ushr 24) > 0) {
                    ctx.outlineBox(minX - pad, minY - pad, minZ - pad, maxX + pad, maxY + pad, maxZ + pad, line, outlineThickness.value.toFloat(), depth = depth)
                }
            }
        }
    }
}
