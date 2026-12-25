package adm.ec.features.player

import adm.ec.events.LevelEvent
import adm.ec.events.PacketEvent
import adm.ec.events.core.on
import adm.ec.events.core.onSend
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.itemId
import adm.ec.utils.noControlCodes
import adm.ec.utils.toFixed
import adm.kit.WorldRender
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.CollisionContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Draws a 3D ground ring previewing the Gyrokinetic Wand pull area and cooldown state.
 */
object GyroWand : Module(
    name = "GyroWand",
    category = Category.RENDER,
    description = "Renders the target ring for the Gyrokinetic Wand with optional cooldown indication.",
) {
    val color by ColorSetting("Color", Colors.GREEN, allowAlpha = true, desc = "Ring color when the wand is ready.")
    val showCooldown by BooleanSetting("Show Cooldown", true, desc = "Tint the ring and show remaining seconds while on cooldown.")
    val cooldownColor by ColorSetting("Cooldown Color", Colors.RED, allowAlpha = true, desc = "Ring color while the wand is on cooldown.")
        .withDependency { showCooldown }
    val depthCheck by BooleanSetting("Depth Check", true, desc = "Respect world depth occlusion when drawing the ring.")

    private const val RANGE = 25.0
    private const val RADIUS = 10.0
    private const val SEGMENTS = 48
    private const val COOLDOWN_MS = 10_000L

    @Volatile private var cooldownUntilMs = 0L

    init {
        onSend<ServerboundUseItemPacket> { _: PacketEvent.Send ->
            val player = mc.player ?: return@onSend
            if (isGyroWand(player.mainHandItem)) {
                val now = System.currentTimeMillis()
                if (now >= cooldownUntilMs) {
                    cooldownUntilMs = now + COOLDOWN_MS
                }
            }
        }

        on<LevelEvent.Load> {
            cooldownUntilMs = 0L
        }
        on<LevelEvent.Unload> {
            cooldownUntilMs = 0L
        }

        WorldRender.register(bridgeFeature) { ctx ->
            val player = mc.player ?: return@register
            val level = mc.level ?: return@register
            if (!isGyroWand(player.mainHandItem)) return@register

            val center = findTargetGround(level, player) ?: return@register
            val remainingMs = (cooldownUntilMs - System.currentTimeMillis()).coerceAtLeast(0L)
            val onCooldown = showCooldown && remainingMs > 0L
            val ringColor = if (onCooldown) cooldownColor else color
            val argb = ringColor.rgba

            val y = center.y + 0.05
            var prevX = center.x + RADIUS
            var prevZ = center.z
            for (i in 1..SEGMENTS) {
                val angle = (i.toDouble() / SEGMENTS) * (2.0 * PI)
                val nx = center.x + cos(angle) * RADIUS
                val nz = center.z + sin(angle) * RADIUS
                ctx.line(prevX, y, prevZ, nx, y, nz, argb, 2.5f, depthCheck)
                prevX = nx
                prevZ = nz
            }

            if (onCooldown) {
                ctx.label(center.x, y + 0.8, center.z, "§c${(remainingMs / 1000.0).toFixed(1)}s")
            }
        }
    }

    private fun isGyroWand(stack: net.minecraft.world.item.ItemStack): Boolean {
        if (stack.isEmpty) return false
        if (stack.itemId == "GYROKINETIC_WAND") return true
        return stack.hoverName.string.noControlCodes.contains("Gyrokinetic Wand", ignoreCase = true)
    }

    private fun findTargetGround(
        level: net.minecraft.world.level.Level,
        player: net.minecraft.client.player.LocalPlayer,
    ): Vec3? {
        val eye = player.eyePosition
        val look = player.lookAngle
        val step = 0.5
        val steps = (RANGE / step).toInt()
        val cursor = BlockPos.MutableBlockPos()
        for (i in 1..steps) {
            val px = eye.x + look.x * (i * step)
            val py = eye.y + look.y * (i * step)
            val pz = eye.z + look.z * (i * step)
            cursor.set(px, py, pz)
            val state = level.getBlockState(cursor)
            if (!state.isAir && !state.getCollisionShape(level, cursor, CollisionContext.empty()).isEmpty) {
                return Vec3(cursor.x + 0.5, cursor.y + 1.0, cursor.z + 0.5)
            }
        }
        return null
    }
}
