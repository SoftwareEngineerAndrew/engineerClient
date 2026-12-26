package adm.ec.features.player

import adm.ec.events.LevelEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.features.impl.render.Camera as CameraBridge
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.KeybindSetting
import adm.ec.settings.impl.NumberSetting
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.CameraType
import net.minecraft.world.entity.Pose
import kotlin.math.exp

/**
 * Camera adjustments, sneak behavior toggles, riding camera fixes, and smooth zoom controls.
 */
object Camera : Module(
    name = "Camera",
    category = Category.RENDER,
    description = "Perspective tweaks, sneak smoothing, hurt-cam toggle, and zoom controls.",
) {
    val noFrontCamera by BooleanSetting("No Front Camera", false, desc = "Skip third-person front view when cycling camera perspective.")
    val offset by NumberSetting("Offset", 0f, -5.0..5.0, 0.1, desc = "Third-person camera distance offset in blocks.")
    val instantSneak by BooleanSetting("Instant Sneak", false, desc = "Snap eye height immediately when sneaking or standing.")
    val fastSneak by BooleanSetting("Fast Sneak", false, desc = "Speed up eye-height interpolation when sneaking.")
    val legacySneakHeight by BooleanSetting("Legacy Sneak Height", false, desc = "Use 1.8 crouching eye height (1.54 blocks).")
        .withDependency { instantSneak }
    val noHurtCamera by BooleanSetting("No Hurt Camera", false, desc = "Disable camera tilt shake when taking damage.")
    val fixRidingCamera by BooleanSetting("Fix Riding Camera", false, desc = "Keep camera orientation stable while mounted.")
    val ridingInputDelayFix by BooleanSetting("Riding Input Delay Fix", false, desc = "Reduce input lag when turning while riding entities.")
    val doubleSneakFix by BooleanSetting("Double Sneak Fix", false, desc = "Suppress spurious double-sneak transitions on server sync.")

    val zoom by BooleanSetting("Zoom", false, desc = "Enable hold-to-zoom camera magnification.")
    val zoomKey by KeybindSetting("Zoom Key", InputConstants.KEY_C, desc = "Key held to activate zoom.")
        .withDependency { zoom }
    val zoomFactor by NumberSetting("Zoom Factor", 4f, 1.5..12.0, 0.25, desc = "Base magnification factor while zooming.")
        .withDependency { zoom }
    val smoothZoom by BooleanSetting("Smooth Zoom", true, desc = "Ease FOV smoothly into and out of zoom.")
        .withDependency { zoom }
    val scrollToZoom by BooleanSetting("Scroll To Zoom", true, desc = "Adjust zoom level with the mouse wheel while holding Zoom Key.")
        .withDependency { zoom }
    val slowMovement by BooleanSetting("Slow Movement", true, desc = "Scale mouse sensitivity proportionally while zoomed.")
        .withDependency { zoom }
    val cinematicCamera by BooleanSetting("Cinematic Camera", false, desc = "Enable vanilla smooth camera motion while zooming.")
        .withDependency { zoom }

    private var currentZoomScale = 1f
    private var scrollMultiplier = 1f
    private var lastFrameNanos = 0L
    private var prevCinematic: Boolean? = null
    private var wasZooming = false
    private var lastCameraType: CameraType? = null
    private var lastSneakDown = false
    private var sneakDebounceTicks = 0

    init {
        on<TickEvent.End> {
            syncBridge()
            handlePerspectiveCycle()
            handleDoubleSneakFix()
            updateZoomState()
        }
        on<LevelEvent.Load> {
            resetZoomState()
            lastCameraType = null
            sneakDebounceTicks = 0
        }
        on<LevelEvent.Unload> {
            resetZoomState()
            lastCameraType = null
            sneakDebounceTicks = 0
        }
    }

    override fun onEnable() {
        syncBridge()
    }

    override fun onDisable() {
        resetZoomState()
        CameraBridge.enabled = false
        CameraBridge.fastSneak = false
        CameraBridge.instantSneak = false
        CameraBridge.legacySneakHeight = false
        CameraBridge.noHurtCamera = false
        CameraBridge.fixRidingCamera = false
        CameraBridge.ridingInputDelayFix = false
        CameraBridge.offsetBlocks = 0f
    }

    private fun syncBridge() {
        CameraBridge.enabled = enabled
        CameraBridge.fastSneak = enabled && fastSneak
        CameraBridge.instantSneak = enabled && instantSneak
        CameraBridge.legacySneakHeight = enabled && instantSneak && legacySneakHeight
        CameraBridge.noHurtCamera = enabled && noHurtCamera
        CameraBridge.fixRidingCamera = enabled && fixRidingCamera
        CameraBridge.ridingInputDelayFix = enabled && ridingInputDelayFix
        CameraBridge.offsetBlocks = if (enabled) offset else 0f
    }

    private fun handlePerspectiveCycle() {
        if (!noFrontCamera) {
            lastCameraType = null
            return
        }
        val opts = mc.options ?: return
        val cur = opts.cameraType
        if (cur == CameraType.THIRD_PERSON_FRONT) {
            val next = if (lastCameraType == CameraType.THIRD_PERSON_BACK) {
                CameraType.FIRST_PERSON
            } else {
                CameraType.THIRD_PERSON_BACK
            }
            opts.setCameraType(next)
            lastCameraType = next
        } else {
            lastCameraType = cur
        }
    }

    private fun handleDoubleSneakFix() {
        if (!doubleSneakFix) {
            sneakDebounceTicks = 0
            return
        }
        val player = mc.player ?: return
        val down = mc.options.keyShift.isDown
        if (down != lastSneakDown) {
            if (!down && sneakDebounceTicks > 0 && player.pose == Pose.CROUCHING) {
                player.isShiftKeyDown = true
            }
            lastSneakDown = down
            sneakDebounceTicks = 2
        } else if (sneakDebounceTicks > 0) {
            sneakDebounceTicks--
        }
    }

    private fun isZoomHeld(): Boolean {
        if (!enabled || !zoom || mc.gui.screen() != null || mc.player == null) return false
        val code = zoomKey.value
        if (code == InputConstants.UNKNOWN.value) return false
        return runCatching { InputConstants.isKeyDown(code) }.getOrDefault(false)
    }

    private fun updateZoomState() {
        val active = isZoomHeld()
        if (active && !wasZooming) {
            scrollMultiplier = 1f
            if (cinematicCamera) {
                prevCinematic = mc.options.smoothCamera
                mc.options.smoothCamera = true
            }
        } else if (!active && wasZooming) {
            scrollMultiplier = 1f
            prevCinematic?.let { mc.options.smoothCamera = it }
            prevCinematic = null
        }
        wasZooming = active
    }

    private fun resetZoomState() {
        currentZoomScale = 1f
        scrollMultiplier = 1f
        lastFrameNanos = 0L
        if (wasZooming) {
            prevCinematic?.let { mc.options.smoothCamera = it }
            prevCinematic = null
            wasZooming = false
        }
    }

    /** Computes the FOV adjusted for zoom state, easing exponentially when Smooth Zoom is enabled. */
    fun computeZoomFov(baseFov: Float): Float {
        if (!enabled || !zoom) return baseFov
        val now = System.nanoTime()
        val dtSec = if (lastFrameNanos == 0L) 0.016f else ((now - lastFrameNanos) / 1e9f).coerceIn(0.001f, 0.25f)
        lastFrameNanos = now

        val target = if (isZoomHeld()) (zoomFactor * scrollMultiplier).coerceIn(1.25f, 32f) else 1f
        currentZoomScale = if (smoothZoom) {
            val alpha = 1f - exp(-14f * dtSec)
            currentZoomScale + (target - currentZoomScale) * alpha
        } else {
            target
        }
        return if (currentZoomScale > 1.001f) baseFov / currentZoomScale else baseFov
    }

    /** Handles mouse-wheel adjustment while zooming; returns true if the scroll event was consumed. */
    fun handleZoomScroll(verticalOffset: Double): Boolean {
        if (!enabled || !zoom || !scrollToZoom || !isZoomHeld()) return false
        if (verticalOffset == 0.0) return false
        val factor = if (verticalOffset > 0.0) 1.2f else (1f / 1.2f)
        scrollMultiplier = (scrollMultiplier * factor).coerceIn(0.4f, 8f)
        return true
    }

    /** Returns the mouse turn multiplier applied while zoomed in. */
    fun turnScale(): Double {
        if (!enabled || !zoom || !slowMovement || currentZoomScale <= 1.01f) return 1.0
        return 1.0 / currentZoomScale.toDouble()
    }
}
