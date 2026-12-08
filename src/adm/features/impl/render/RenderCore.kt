package com.adm.features.impl.render

import com.adm.clickgui.*
import com.adm.clickgui.settings.AlwaysActive
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.clickgui.settings.impl.KeybindSetting.Companion.isDown
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.*
import com.adm.features.impl.dungeon.map.DungeonMap
import com.adm.utils.*
import com.adm.utils.skyblock.LocationUtils
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.CameraType
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket
import net.minecraft.world.entity.*
import kotlin.math.*

@AlwaysActive
object ClickGUIModule : Module(name = "Click GUI", description = "Allows you to customize the UI.", key = InputConstants.KEY_RSHIFT) {
    val hudSnap by NumberSetting("HUD Snap Distance", 5, 0..20, 1, desc = "How close a dragged HUD has to be to another to snap to it; 0 is off.", unit = "px")
    val timerPrefixes by BooleanSetting("Timer Prefixes", true, desc = "Labels like \"Rag:\" in front of timers; off hides them all, on leaves each timer's own toggle.")
    val clickGuiScale by NumberSetting("Click GUI Size", 2f, 1.0..4.0, 0.25, desc = "GUI scale the Click GUI is drawn at, whatever the video setting says.")
    val enableNotification by BooleanSetting("Chat notifications", true, desc = "Sends a message when you toggle a module with a keybind")
    val clickGUIColor by ColorSetting("Color", Color(50, 150, 220), desc = "The color of the Click GUI.")
    private val action by ActionSetting("Open HUD Editor", desc = "Opens the HUD editor when clicked.") { mc.setScreenAndShow(HudManager) }
    val hypixelApiUrl by StringSetting("API url", "https://hypixel.odtheking.com/", 128, "The Hypixel API server to connect to.", placeholder = "https://hypixel.odtheking.com/").hide()
    val pvTiming by BooleanSetting("PV timing log", false, desc = "Logs profile viewer load times.").hide()
    val webSocketUrl by StringSetting("Socket URL", "wss://ws.odtheking.com/", 128, "The Websocket server to connect to.", placeholder = "wss://ws.odtheking.com/").hide()
    val devMessage by BooleanSetting("Developer Message", false, desc = "Sends development related messages to the chat.")
    val dungeonCoresLogging by BooleanSetting("Core loggings", false, desc = "")
    val favoriteColors by MapSetting("Favorite Colors", mutableMapOf<Int, Color>())
    val panelSetting by MapSetting("Panel Data", mutableMapOf<String, PanelData>())
    data class PanelData(var x: Int, var y: Int, var extended: Boolean = true)

    init {
        on<SecretsUpdateEvent> { DungeonMap.sendSync(room) }
        on<FloorEnterEvent> { LocationUtils.lobbyId?.let { DungeonMap.syncSocket.connect("${webSocketUrl}$it") } ?: devMessage("Failed to connect to dungeon websocket, lobbyId is null.") }
        on<RoomEnterEvent> { if (room == null) DungeonMap.syncSocket.shutdown() else DungeonMap.sendSync(room) }
        on<LevelEvent.Load> { DungeonMap.syncSocket.shutdown() }
    }
    override fun onKeybind() { mc.setScreenAndShow(ClickGUI) }
    override fun onEnable() { mc.setScreenAndShow(ClickGUI); super.onEnable(); toggle() }
    fun resetPositions() = Category.categories.forEach { (k, c) -> panelSetting.getOrPut(k) { PanelData(0, 0) }.apply { x = c.x; y = c.y; extended = true } }
}

object Camera : Module(name = "Camera", description = "Every camera setting in one place.") {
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

    private var wasFast = false; private var zooming = false; private var smoothBefore = false
    private var shownFactor = 1.0; private var scrollMul = 1.0; private var lastFrame = 0L

    init {
        SubscribeWhile.watch { if (instantSneak && fastSneak) { if (wasFast) fastSneak = false else instantSneak = false }; wasFast = fastSneak }
        on<TickEvent.End> {
            val now = enabled && zoom && mc.gui.screen() == null && zoomKey.isDown()
            if (now != zooming) {
                zooming = now
                if (now) { smoothBefore = mc.options.smoothCamera; if (cinematicZoom) mc.options.smoothCamera = true }
                else { mc.options.smoothCamera = smoothBefore; scrollMul = 1.0 }
            }
            if (noFrontCamera && mc.options.cameraType == CameraType.THIRD_PERSON_FRONT) mc.options.cameraType = CameraType.FIRST_PERSON
        }
        onReceive<ClientboundSetEntityDataPacket> {
            if (doubleSneakFix && id == mc.player?.id) runCatching { packedItems.removeIf { it.id == 6 && (it.value == Pose.CROUCHING || it.value == Pose.STANDING) } }
        }
    }

    @JvmStatic fun onZoomScroll(amount: Double): Boolean {
        if (!zooming || !scrollZoom || amount == 0.0) return false
        scrollMul = (scrollMul * (if (amount > 0) 1.25 else 0.8)).coerceIn(1.0 / zoomFactor, 50.0 / zoomFactor); return true
    }
    @JvmStatic fun zoomFov(fov: Float): Float {
        val target = if (zooming) zoomFactor * scrollMul else 1.0; val now = System.nanoTime(); val dt = (now - lastFrame) / 1e9; lastFrame = now
        shownFactor = if (!smoothZoom || dt > 0.5) target else target + (shownFactor - target) * exp(-dt / 0.06)
        if (abs(shownFactor - target) < 1e-3) shownFactor = target; return (fov / shownFactor).toFloat()
    }
    @JvmStatic fun zoomTurnScale(): Double = if (slowZoomTurn && shownFactor > 1.0) 1.0 / shownFactor else 1.0
    @JvmStatic fun offsetBlocks(): Float = if (enabled) offset.toFloat() else 0f
    @JvmStatic fun instantSneak() = enabled && instantSneak
    @JvmStatic fun fastSneak() = enabled && fastSneak
    @JvmStatic fun legacySneakHeight() = legacySneak
    @JvmStatic fun noHurtCamera() = enabled && noHurtCamera
    @JvmStatic fun usesLiveRideAngles(viewer: Entity) = enabled && fixRidingCamera && viewer.isPassenger && viewer === mc.player
    @JvmStatic fun onPassengerTurned(passenger: Entity, vehicleYaw: Float) {
        if (enabled && ridingInputFix && passenger === mc.player) { passenger.setYBodyRot(vehicleYaw); passenger.setYHeadRot(passenger.yRot) }
    }
}
