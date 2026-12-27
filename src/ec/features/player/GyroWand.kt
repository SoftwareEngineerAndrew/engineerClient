package adm.ec.features.player

import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.ParticleEvent
import adm.ec.events.core.on
import adm.ec.events.core.onSend
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.utils.Colors
import adm.ec.utils.ServerUtils
import adm.ec.utils.itemId
import adm.ec.utils.noControlCodes
import adm.ec.utils.toFixed
import adm.kit.WorldRender
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundPunchPacket
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.CollisionContext
import kotlin.math.PI
import kotlin.math.abs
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
    internal const val GRAVITY_STORM_BASE_MS = 30_000L
    private val ON_COOLDOWN_RE = Regex("""^This ability is on cooldown for (\d+(?:\.\d+)?)s\.$""", RegexOption.IGNORE_CASE)

    @Volatile private var cooldownUntilMs = 0L
    @Volatile private var lastLeftClickAt = 0L
    private var groupStart = 0L
    private var groupY = 0.0
    private var groupSize = 0

    internal fun remainingCooldownMs(nowMs: Long = System.currentTimeMillis()): Long =
        (cooldownUntilMs - nowMs).coerceAtLeast(0L)

    internal fun triggerGravityStorm(nowMs: Long = System.currentTimeMillis()) {
        val baseSec = GRAVITY_STORM_BASE_MS / 1000.0
        val sec = runCatching {
            ItemAbilityCooldown.effectiveCooldownSeconds(baseSec, mageCdrAllowed = true)
        }.getOrDefault(baseSec)
        cooldownUntilMs = nowMs + (sec * 1000.0).toLong()
        ItemAbilityCooldown.startCooldown("GYROKINETIC_WAND", sec, nowMs)
    }

    internal fun resetForTest() {
        cooldownUntilMs = 0L
        lastLeftClickAt = 0L
        groupStart = 0L
        groupY = 0.0
        groupSize = 0
    }

    internal fun handleChatLine(raw: String, holdingGyro: Boolean, nowMs: Long = System.currentTimeMillis()): Boolean {
        val clean = raw.noControlCodes.trim()
        if (clean.isEmpty()) return false
        if (clean.contains("Cells Alignment", ignoreCase = true) || clean.contains("You aligned", ignoreCase = true)) {
            return false
        }
        if (clean.contains("Used Gravity Storm", ignoreCase = true)) {
            triggerGravityStorm(nowMs)
            return true
        }
        if (holdingGyro) {
            ON_COOLDOWN_RE.matchEntire(clean)?.groupValues?.get(1)?.toDoubleOrNull()?.let { sec ->
                if (sec > 10.0 || (lastLeftClickAt > 0L && nowMs - lastLeftClickAt <= 1_000L)) {
                    cooldownUntilMs = nowMs + (sec * 1000.0).toLong()
                    ItemAbilityCooldown.syncRemaining("GYROKINETIC_WAND", sec, nowMs)
                    return true
                }
            }
        }
        return false
    }

    init {
        onSend<ServerboundPunchPacket> {
            val player = mc.player ?: return@onSend
            if (isGyroWand(player.mainHandItem)) {
                lastLeftClickAt = System.currentTimeMillis()
            }
        }
        onSend<ServerboundAttackPacket> {
            val player = mc.player ?: return@onSend
            if (isGyroWand(player.mainHandItem)) {
                lastLeftClickAt = System.currentTimeMillis()
            }
        }
        on<ParticleEvent> {
            if (type != "minecraft:witch" && particle?.type !== ParticleTypes.WITCH) return@on
            val now = System.currentTimeMillis()
            if (now < cooldownUntilMs || now - lastLeftClickAt > 350L + ServerUtils.averagePing.toLong()) return@on
            if (groupSize == 0 || now - groupStart > 150L || abs(y - groupY) > 0.05) {
                groupStart = now
                groupY = y
                groupSize = 1
            } else if (++groupSize >= 5) {
                triggerGravityStorm(now)
                groupSize = 0
            }
        }
        on<MessageEvent.Chat> {
            val holding = mc.player?.mainHandItem?.let(::isGyroWand) == true
            handleChatLine(text, holding)
        }

        on<LevelEvent.Load> { resetForTest() }
        on<LevelEvent.Unload> { resetForTest() }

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
