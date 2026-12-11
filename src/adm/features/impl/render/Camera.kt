package com.adm.features.impl.render

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.KeybindSetting
import com.adm.clickgui.settings.impl.KeybindSetting.Companion.isDown
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.features.Module
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.CameraType
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.Pose

object Camera : Module(
    name = "Camera",
    description = "Every camera setting in one place."
) {
    private val noFrontCamera by BooleanSetting("No Front Camera", true, desc = "Skips the front-facing third person view.")
    private val offset by NumberSetting("Offset", 0.0, -1.0..1.0, 0.05, desc = "First person camera, in blocks: + forward, - back.")
    private var instantSneak by BooleanSetting("Instant Sneak", false, desc = "The camera snaps to sneak height instead of sliding.")
    private var fastSneak by BooleanSetting("Fast Sneak", false, desc = "The camera slides to sneak height in one tick. Turns Instant Sneak off.")
    private val legacySneak by BooleanSetting("Legacy Sneak Height", false, desc = "Sneaking lowers the camera only to 1.8's height.").withDependency { instantSneak }
    private val noHurtCamera by BooleanSetting("No Hurt Camera", false, desc = "No camera shake when you take damage.")
    private val fixRidingCamera by BooleanSetting("Fix Riding Camera", false, desc = "The camera no longer lags behind while riding (MC-259512).")
    private val ridingInputFix by BooleanSetting("Riding Input Delay Fix", false, desc = "No mouse input delay while riding (MC-206540).")
    private val doubleSneakFix by BooleanSetting("Double Sneak Fix", false, desc = "The server can't change your own sneak pose.")
    private val zoom by BooleanSetting("Zoom", true, desc = "Holding the Zoom Key zooms in, like OptiFine's zoom.")
    private val zoomKey by KeybindSetting("Zoom Key", InputConstants.KEY_C, "Hold to zoom in.").withDependency { zoom }
    private val zoomFactor by NumberSetting("Zoom Factor", 4.0, 2.0..10.0, 0.5, desc = "How many times closer the zoom brings things.").withDependency { zoom }
    private val smoothZoom by BooleanSetting("Smooth Zoom", true, desc = "The zoom eases in and out instead of snapping.").withDependency { zoom }
    private val scrollZoom by BooleanSetting("Scroll To Zoom", true, desc = "While zoomed, the scroll wheel zooms further in and out instead of changing slots.").withDependency { zoom }
    private val slowZoomTurn by BooleanSetting("Slow Movement", true, desc = "Mouse turns slower by the zoom, so aiming feels the same as unzoomed.").withDependency { zoom }
    private val cinematicZoom by BooleanSetting("Cinematic Camera", true, desc = "Cinematic camera while zoomed, as OptiFine does.").withDependency { zoom }

    private var wasFast = false
    private var zooming = false
    private var smoothBefore = false

    private const val POSE_ID = 6

    init {
        // F5 (vanilla's tick and FramePerspective's frame start) skips the front view inside the cycle
        io.github.aeterna.latency.FramePerspective.skipFront = java.util.function.BooleanSupplier { enabled && noFrontCamera }
        // last-enabled one stays on
        SubscribeWhile.watch {
            if (instantSneak && fastSneak) { if (wasFast) fastSneak = false else instantSneak = false }
            wasFast = fastSneak
        }

        on<TickEvent.End> {
            val now = enabled && zoom && mc.gui.screen() == null && zoomKey.isDown()
            if (now != zooming) {
                zooming = now
                if (now) { smoothBefore = mc.options.smoothCamera; if (cinematicZoom) mc.options.smoothCamera = true }
                else { mc.options.smoothCamera = smoothBefore; scrollMul = 1.0 }
            }
            if (noFrontCamera && mc.options.cameraType == CameraType.THIRD_PERSON_FRONT)
                mc.options.cameraType = CameraType.FIRST_PERSON
        }

        onReceive<ClientboundSetEntityDataPacket> {
            if (!doubleSneakFix || id != mc.player?.id) return@onReceive
            runCatching { packedItems.removeIf { it.id == POSE_ID && (it.value == Pose.CROUCHING || it.value == Pose.STANDING) } }
        }
    }

    override fun onDisable() {
        super.onDisable()
        if (zooming) {
            zooming = false
            mc.options.smoothCamera = smoothBefore
            scrollMul = 1.0
        }
    }

    @JvmField val ease = ZoomEase(
        { System.nanoTime() },
        { io.github.aeterna.FrameClock.frameStartNs() },
        { io.github.aeterna.FrameClock.prevFrameStartNs() },
    )
    private var scrollMul = 1.0

    // true = wheel step consumed by zoom; hotbar doesn't scroll
    @JvmStatic fun onZoomScroll(amount: Double): Boolean {
        if (!zooming || !scrollZoom || amount == 0.0) return false
        // step / max: guessed (Tunables, Render Engine > Tuning, Hook Engine HUD)
        val step = if (amount > 0) io.github.aeterna.Tunables.zoomScrollStep else 1.0 / io.github.aeterna.Tunables.zoomScrollStep
        scrollMul = (scrollMul * step).coerceIn(1.0 / zoomFactor, io.github.aeterna.Tunables.zoomScrollMax / zoomFactor)
        return true
    }
    // eases to target, Tunables.zoomEaseTimeConstS time const (60 ms default), once/frame (ZoomEase: converged frames return without clock/exp)
    @JvmStatic fun zoomFov(fov: Float): Float = ease.fov(fov, if (zooming) zoomFactor * scrollMul else 1.0, smoothZoom)

    @JvmStatic fun zoomTurnScale(): Double { val s = ease.shown; return if (slowZoomTurn && s > 1.0) 1.0 / s else 1.0 }

    @JvmStatic fun offsetBlocks(): Float = if (enabled) offset.toFloat() else 0f
    @JvmStatic fun instantSneak() = enabled && instantSneak
    @JvmStatic fun fastSneak() = enabled && fastSneak
    @JvmStatic fun legacySneakHeight() = legacySneak
    @JvmStatic fun noHurtCamera() = enabled && noHurtCamera
    @JvmStatic fun usesLiveRideAngles(viewer: Entity) = enabled && fixRidingCamera && viewer.isPassenger && viewer === mc.player

    @JvmStatic
    fun onPassengerTurned(passenger: Entity, vehicleYaw: Float) {
        if (!enabled || !ridingInputFix || passenger !== mc.player) return
        passenger.setYBodyRot(vehicleYaw)
        passenger.setYHeadRot(passenger.yRot)
    }
}
