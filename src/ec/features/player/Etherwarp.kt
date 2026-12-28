package adm.ec.features.player

import adm.ec.events.LevelEvent
import adm.ec.events.PacketEvent
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.events.core.onSend
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.features.impl.render.Etherwarp as EtherwarpBridge
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.ActionSetting
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.isEtherwarpItem
import adm.ec.utils.playSoundSettings
import adm.ec.utils.render.BoxStyle
import adm.kit.WorldRender
import com.engineerclient.misc.TeleportLaw
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.CollisionContext
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sign

/**
 * Predicts and renders the Etherwarp destination block using Freshgineer's WorldRender pipelines.
 */
object Etherwarp : Module(
    name = "Etherwarp",
    category = Category.RENDER,
    description = "Highlights the predicted Etherwarp destination block and optionally customizes teleport sounds.",
) {
    val showGuess by BooleanSetting("Show Guess", true, desc = "Render a highlight box at the predicted Etherwarp target.")
    val successColor by ColorSetting("Success Color", Colors.GREEN, allowAlpha = false, desc = "Highlight color for a valid Etherwarp landing.")
        .withDependency { showGuess }
    val showWhenFailed by BooleanSetting("Show when failed", true, desc = "Still display a highlight when the landing spot is blocked or out of range.")
        .withDependency { showGuess }
    val failColor by ColorSetting("Fail Color", Colors.RED, allowAlpha = false, desc = "Highlight color when the Etherwarp target is invalid.")
        .withDependency { showGuess && showWhenFailed }
    val boxStyle by SelectorSetting("Box Style", BoxStyle.FILLED_OUTLINE, desc = "Geometry style for the target block box.")
        .withDependency { showGuess }
    val fillOpacity by NumberSetting("Fill Opacity", 30.0, 0.0..100.0, 5.0, unit = "%", desc = "Opacity for filled faces.")
        .withDependency { showGuess && boxStyle != BoxStyle.OUTLINE }
    val outlineOpacity by NumberSetting("Outline Opacity", 100.0, 0.0..100.0, 5.0, unit = "%", desc = "Opacity for outline edges.")
        .withDependency { showGuess && boxStyle != BoxStyle.FILLED }
    val outlineThickness by NumberSetting("Outline Thickness", 2.0f, 0.5..8.0, 0.25, desc = "Line width for outline edges.")
        .withDependency { showGuess && boxStyle != BoxStyle.FILLED }
    val useServerPosition by BooleanSetting("Use Server Position", false, desc = "Ray-march from the last position sent to the server.")
        .withDependency { showGuess }
    val fullBlock by BooleanSetting("Full Block", false, desc = "Render a full 1x1x1 cube instead of the block's collision shape bounds.")
        .withDependency { showGuess }
    val depth by BooleanSetting("Depth", false, desc = "Depth-test the highlight against world geometry (off = visible through walls).")
        .withDependency { showGuess }

    val sounds by DropdownSetting("Sounds", false, desc = "Audio customization options for Etherwarp.")
    val customSounds by BooleanSetting("Custom Sounds", false, desc = "Replace the default Etherwarp teleport sound with a custom sound.")
        .withDependency { sounds }
    val etherwarpSound by StringSetting("Etherwarp Sound", "entity.experience_orb.pickup", length = 128, desc = "Sound event ID played on Etherwarp.")
        .withDependency { sounds && customSounds }
    val etherwarpSoundVolume by NumberSetting("Etherwarp Sound Volume", 1.0, 0.0..4.0, 0.05, desc = "Volume for the custom Etherwarp sound.")
        .withDependency { sounds && customSounds }
    val etherwarpSoundPitch by NumberSetting("Etherwarp Sound Pitch", 1.0, 0.5..2.0, 0.05, desc = "Pitch for the custom Etherwarp sound.")
        .withDependency { sounds && customSounds }
    val playEtherwarpSound by ActionSetting("Play Etherwarp Sound", desc = "Test the custom Etherwarp sound.") {
        playSoundSettings(customSoundSettings())
    }.withDependency { sounds && customSounds }

    fun customSoundsEnabled(): Boolean = enabled && customSounds

    fun customSoundSettings(): Triple<String, Float, Float> =
        Triple(etherwarpSound, etherwarpSoundVolume.toFloat(), etherwarpSoundPitch.toFloat())

    internal fun handleSoundPacket(packet: ClientboundSoundPacket): Pair<Boolean, Boolean> {
        val s = packet.sound.value()
        if (s != SoundEvents.ENDER_DRAGON_HURT || kotlin.math.abs(packet.pitch - 34f / 63f) > 0.05f) {
            return false to false
        }
        val alreadyPlayed = com.engineerclient.misc.EtherSound.swallow(packet)
        return true to !alreadyPlayed
    }

    private const val MAX_DISTANCE = 61.0
    private const val SNEAK_EYE_OFFSET = TeleportLaw.SNEAK_EYE
    private const val STAND_EYE_OFFSET = TeleportLaw.STAND_EYE
    private const val FILL_PAD = 0.002
    private const val LINE_PAD = 0.003

    internal fun opacityToAlpha(raw: Double): Float = (raw / 100.0).toFloat().coerceIn(0f, 1f)

    @Volatile private var serverX = Double.NaN
    @Volatile private var serverY = Double.NaN
    @Volatile private var serverZ = Double.NaN
    @Volatile private var serverYaw = Float.NaN
    @Volatile private var serverPitch = Float.NaN
    @Volatile private var serverSneak = false

    private data class WarpResult(val pos: BlockPos, val valid: Boolean)

    init {
        WorldRender.register(bridgeFeature) { ctx ->
            if (!showGuess) return@register
            val player = mc.player ?: return@register
            val level = mc.level ?: return@register
            if (!player.isShiftKeyDown && !(useServerPosition && serverSneak)) return@register
            val held = player.mainHandItem
            if (held.isEmpty || !held.isEtherwarpItem) return@register

            val result = raycastEtherwarp(level, player) ?: return@register
            if (!result.valid && !showWhenFailed) return@register

            val baseColor = if (result.valid) successColor else failColor
            val box = computeBox(level, result.pos)
            val fillAlpha = opacityToAlpha(fillOpacity)
            val lineAlpha = opacityToAlpha(outlineOpacity)

            if ((boxStyle == BoxStyle.FILLED || boxStyle == BoxStyle.FILLED_OUTLINE) && fillAlpha > 0f) {
                val fillArgb = baseColor.withAlpha(fillAlpha).rgba
                ctx.filledBox(
                    box.minX - FILL_PAD, box.minY - FILL_PAD, box.minZ - FILL_PAD,
                    box.maxX + FILL_PAD, box.maxY + FILL_PAD, box.maxZ + FILL_PAD,
                    fillArgb, depth,
                )
            }
            if ((boxStyle == BoxStyle.OUTLINE || boxStyle == BoxStyle.FILLED_OUTLINE) && lineAlpha > 0f) {
                val lineArgb = baseColor.withAlpha(lineAlpha).rgba
                ctx.outlineBox(
                    box.minX - LINE_PAD, box.minY - LINE_PAD, box.minZ - LINE_PAD,
                    box.maxX + LINE_PAD, box.maxY + LINE_PAD, box.maxZ + LINE_PAD,
                    lineArgb, outlineThickness, depth,
                )
            }
        }

        onSend<ServerboundMovePlayerPacket> {
            if (hasPosition()) {
                serverX = getX(serverX)
                serverY = getY(serverY)
                serverZ = getZ(serverZ)
            }
            if (hasRotation()) {
                serverYaw = getYRot(serverYaw)
                serverPitch = getXRot(serverPitch)
            }
            serverSneak = mc.player?.isShiftKeyDown == true
        }

        onReceive<ClientboundSoundPacket> { ev: PacketEvent.Receive ->
            if (!customSounds) return@onReceive
            val (cancel, playCustom) = handleSoundPacket(this)
            if (cancel) ev.cancel()
            if (playCustom) playSoundSettings(customSoundSettings())
        }

        on<LevelEvent.Load> {
            serverX = Double.NaN
            serverY = Double.NaN
            serverZ = Double.NaN
            serverYaw = Float.NaN
            serverPitch = Float.NaN
            serverSneak = false
        }
        on<LevelEvent.Unload> {
            serverX = Double.NaN
            serverY = Double.NaN
            serverZ = Double.NaN
            serverYaw = Float.NaN
            serverPitch = Float.NaN
            serverSneak = false
        }
    }

    override fun onEnable() {
        EtherwarpBridge.enabledOverlay = true
    }

    override fun onDisable() {
        EtherwarpBridge.enabledOverlay = false
    }

    private fun blockPath(state: net.minecraft.world.level.block.state.BlockState): String =
        BuiltInRegistries.BLOCK.getKey(state.block).path

    private fun isRaycastStop(level: net.minecraft.world.level.Level, pos: BlockPos): Boolean {
        val state = level.getBlockState(pos)
        if (state.isAir) return false
        if (!state.getCollisionShape(level, pos, CollisionContext.empty()).isEmpty) return true
        return TeleportLaw.isSolid(blockPath(state))
    }

    private fun isHeadroomPassable(level: net.minecraft.world.level.Level, pos: BlockPos): Boolean {
        val state = level.getBlockState(pos)
        if (state.isAir) return true
        if (!TeleportLaw.isSolid(blockPath(state))) return true
        return state.getCollisionShape(level, pos, CollisionContext.empty()).isEmpty
    }

    private fun computeBox(level: net.minecraft.world.level.Level, pos: BlockPos): AABB {
        if (fullBlock) {
            return AABB(
                pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble(),
                pos.x + 1.0, pos.y + 1.0, pos.z + 1.0,
            )
        }
        val shape = level.getBlockState(pos).getShape(level, pos, CollisionContext.empty())
        if (shape.isEmpty) {
            return AABB(
                pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble(),
                pos.x + 1.0, pos.y + 1.0, pos.z + 1.0,
            )
        }
        val b = shape.bounds()
        return AABB(
            pos.x + b.minX, pos.y + b.minY, pos.z + b.minZ,
            pos.x + b.maxX, pos.y + b.maxY, pos.z + b.maxZ,
        )
    }

    private fun raycastEtherwarp(
        level: net.minecraft.world.level.Level,
        player: net.minecraft.client.player.LocalPlayer,
    ): WarpResult? {
        val useSrv = useServerPosition && !serverX.isNaN() && !serverYaw.isNaN()
        val eyeYOffset = if ((useSrv && serverSneak) || (!useSrv && player.isShiftKeyDown)) SNEAK_EYE_OFFSET else STAND_EYE_OFFSET
        val zpewCam = runCatching { com.engineerclient.misc.Zpew.cameraPos() }.getOrNull()
        val start = when {
            zpewCam != null -> Vec3(zpewCam.x, zpewCam.y + eyeYOffset, zpewCam.z)
            useSrv -> Vec3(serverX, serverY + eyeYOffset, serverZ)
            else -> player.eyePosition
        }
        val dir = if (useSrv) {
            Vec3.directionFromRotation(serverPitch, serverYaw)
        } else {
            player.lookAngle
        }
        val end = start.add(dir.scale(MAX_DISTANCE))

        // Clean-room 3D DDA voxel traversal from start to end
        var x = floor(start.x).toInt()
        var y = floor(start.y).toInt()
        var z = floor(start.z).toInt()
        val endX = floor(end.x).toInt()
        val endY = floor(end.y).toInt()
        val endZ = floor(end.z).toInt()

        val dx = end.x - start.x
        val dy = end.y - start.y
        val dz = end.z - start.z

        val stepX = sign(dx).toInt()
        val stepY = sign(dy).toInt()
        val stepZ = sign(dz).toInt()

        val tDeltaX = if (stepX == 0) Double.POSITIVE_INFINITY else abs(1.0 / dx)
        val tDeltaY = if (stepY == 0) Double.POSITIVE_INFINITY else abs(1.0 / dy)
        val tDeltaZ = if (stepZ == 0) Double.POSITIVE_INFINITY else abs(1.0 / dz)

        var tMaxX = when {
            stepX > 0 -> (x + 1.0 - start.x) * tDeltaX
            stepX < 0 -> (start.x - x) * tDeltaX
            else -> Double.POSITIVE_INFINITY
        }
        var tMaxY = when {
            stepY > 0 -> (y + 1.0 - start.y) * tDeltaY
            stepY < 0 -> (start.y - y) * tDeltaY
            else -> Double.POSITIVE_INFINITY
        }
        var tMaxZ = when {
            stepZ > 0 -> (z + 1.0 - start.z) * tDeltaZ
            stepZ < 0 -> (start.z - z) * tDeltaZ
            else -> Double.POSITIVE_INFINITY
        }

        val cursor = BlockPos.MutableBlockPos()
        var steps = 0
        while (steps++ < 256) {
            cursor.set(x, y, z)
            if (isRaycastStop(level, cursor)) {
                val hit = cursor.immutable()
                val headroomOk = isHeadroomPassable(level, hit.above()) && isHeadroomPassable(level, hit.above(2))
                return WarpResult(hit, headroomOk)
            }
            if (x == endX && y == endY && z == endZ) break
            when {
                tMaxX <= tMaxY && tMaxX <= tMaxZ -> {
                    x += stepX
                    tMaxX += tDeltaX
                }
                tMaxY <= tMaxZ -> {
                    y += stepY
                    tMaxY += tDeltaY
                }
                else -> {
                    z += stepZ
                    tMaxZ += tDeltaZ
                }
            }
        }
        return null
    }
}
