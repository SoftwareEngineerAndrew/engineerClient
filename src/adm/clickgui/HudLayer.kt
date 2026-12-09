package com.adm.clickgui

import androidx.compose.runtime.*
import com.adm.AdmMod.mc
import com.adm.clickgui.settings.impl.HUDSetting
import com.adm.clickgui.settings.impl.HudElement
import com.adm.features.ModuleManager.hudSettingsCache
import com.adm.utils.Colors
import com.adm.utils.render.pushPixelSnap
import com.adm.utils.render.roundedOutline
import com.adm.utils.ui.compose.*
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.roundToInt

object HudLayer {

    private var editing by mutableStateOf(false)
    private var composed: UiHost? = null
    private var activeTierFilter: Int? = null

    var lastSlowestWidget: String = ""
        private set
    var lastSlowestWidgetNs: Long = 0L
        private set

    fun renderFiltered(graphics: GuiGraphicsExtractor, example: Boolean, mouseX: Int, mouseY: Int, staticPass: Boolean) {
        renderFiltered(
            graphics,
            example,
            mouseX,
            mouseY,
            if (staticPass) com.engineerclient.hud.EngineerHudCache.TIER_STATIC else com.engineerclient.hud.EngineerHudCache.TIER_FAST
        )
    }

    fun renderFiltered(graphics: GuiGraphicsExtractor, example: Boolean, mouseX: Int, mouseY: Int, tier: Int) {
        val prev = activeTierFilter
        activeTierFilter = tier
        lastSlowestWidget = ""
        lastSlowestWidgetNs = 0L
        try {
            render(graphics, example, mouseX, mouseY)
        } finally {
            activeTierFilter = prev
        }
    }

    // play (example=false): nothing while the HUD editor is open (it draws its own examples); HUDs drawn clamped on screen
    // (OnScreen) without moving their saved positions.
    fun render(graphics: GuiGraphicsExtractor, example: Boolean, mouseX: Int, mouseY: Int) {
        if (!example && com.engineerclient.hud.HudEditor.isOpen()) return
        val screenW = mc.window.guiScaledWidth
        val screenH = mc.window.guiScaledHeight
        val legacyMove = !example && !com.engineerclient.misc.OnScreen.clampAtDraw
        if (legacyMove) com.engineerclient.misc.OnScreen.legacyMoveIn()
        try {
            renderAll(graphics, example, mouseX, mouseY, screenW, screenH)
        } finally {
            if (legacyMove) com.engineerclient.misc.OnScreen.legacyRestore()
        }
    }

    private fun renderAll(graphics: GuiGraphicsExtractor, example: Boolean, mouseX: Int, mouseY: Int, screenW: Int, screenH: Int) {
        val filterTier = activeTierFilter
        if (screenW <= 0 || screenH <= 0) return
        clampW = screenW; clampH = screenH
        clamping = !example && com.engineerclient.misc.OnScreen.clampAtDraw

        val snapped = graphics.pushPixelSnap(0, 0, screenW, screenH)
        var needsCompose = false
        val profActive = io.github.aeterna.prof.AeternaProfiler.active
        val measureWidgets = filterTier != null || profActive
        val list = hudSettingsCache
        for (i in list.indices) {
            if (filterTier != null && !com.engineerclient.hud.EngineerHudCache.shouldRenderHudInTier(i, filterTier)) {
                continue
            }
            val setting = list[i]
            val draw = setting.drawer
            if (draw == null) { if (setting.isEnabled && (filterTier == null || filterTier == com.engineerclient.hud.EngineerHudCache.TIER_FAST)) needsCompose = true }
            else if (setting.isEnabled) {
                val t0 = if (measureWidgets) System.nanoTime() else 0L
                paint(graphics, setting.hud, draw, example, mouseX, mouseY)
                if (t0 != 0L) {
                    val dt = System.nanoTime() - t0
                    if (profActive) io.github.aeterna.prof.AeternaProfiler.recordModuleNs(setting.module.javaClass, dt, false)
                    if (dt > lastSlowestWidgetNs) {
                        lastSlowestWidgetNs = dt
                        lastSlowestWidget = setting.name
                    }
                }
            }
        }
        if (snapped) graphics.pose().popMatrix()

        if (needsCompose) {
            editing = example
            val t0 = if (filterTier != null) System.nanoTime() else 0L
            val host = composed ?: UiHost { ComposedHuds() }.also { composed = it }
            host.render(graphics, screenW, screenH, mouseX, mouseY)
            if (t0 != 0L) {
                val dt = System.nanoTime() - t0
                if (dt > lastSlowestWidgetNs) {
                    lastSlowestWidgetNs = dt
                    lastSlowestWidget = "ComposeHuds"
                }
            }
        }
    }

    // set per render pass: play draws clamp on screen (OnScreen), editor/example draws use saved positions
    private var clamping = false
    private var clampW = 0
    private var clampH = 0

    private fun drawX(hud: HudElement): Int {
        if (!clamping) return hud.x
        val x = com.engineerclient.misc.OnScreen.drawX(hud, clampW)
        com.engineerclient.performance.HookStats.hudClampChecks++
        if (x != hud.x) com.engineerclient.performance.HookStats.hudClampMoved++
        return x
    }

    private fun drawY(hud: HudElement): Int = if (clamping) com.engineerclient.misc.OnScreen.drawY(hud, clampH) else hud.y

    fun hovered(mouseX: Int, mouseY: Int): HUDSetting? {
        val list = hudSettingsCache
        for (i in list.indices.reversed()) {
            val setting = list[i]
            if (!setting.isEnabled) continue
            val hud = setting.hud
            val w = hud.scaledWidth
            val h = hud.scaledHeight
            if (w <= 0 || h <= 0) continue
            val x = hud.x
            val y = hud.y
            if (mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h) return setting
        }
        return null
    }

    // Scale about centre, shift back by rounded half growth, snap each box to device px: HUD lands on same px editor shows.
    private fun paint(
        graphics: GuiGraphicsExtractor,
        hud: HudElement,
        draw: GuiGraphicsExtractor.(Boolean) -> Pair<Int, Int>,
        example: Boolean,
        mouseX: Int,
        mouseY: Int,
    ) {
        val boxW = hud.width.coerceAtLeast(1)
        val boxH = hud.height.coerceAtLeast(1)
        val frameW = if (example) hud.scaledWidth else 0
        val frameH = if (example) hud.scaledHeight else 0
        val left = drawX(hud)
        val top = drawY(hud)
        val factor = hud.scale
        val boxX = left + ((factor - 1f) * boxW / 2f).roundToInt()
        val boxY = top + ((factor - 1f) * boxH / 2f).roundToInt()

        val pose = graphics.pose()
        val outerSnap = graphics.pushPixelSnap(left, top, maxOf(boxW, frameW), maxOf(boxH, frameH))

        val boxSnap = graphics.pushPixelSnap(boxX, boxY, boxW, boxH)
        if (factor != 1f) {
            val pivotX = boxX + boxW / 2f
            val pivotY = boxY + boxH / 2f
            pose.pushMatrix()
            pose.translate(pivotX, pivotY)
            pose.scale(factor, factor)
            pose.translate(-pivotX, -pivotY)
        }
        val innerSnap = graphics.pushPixelSnap(boxX, boxY, boxW, boxH)
        pose.pushMatrix()
        pose.translate((boxX + hud.centerOffsetAt(left)).toFloat(), boxY.toFloat())
        val (w, h) = graphics.draw(example)
        pose.popMatrix()
        hud.onMeasured(w, h, example)
        if (innerSnap) pose.popMatrix()
        if (factor != 1f) pose.popMatrix()
        if (boxSnap) pose.popMatrix()

        if (frameW > 0 && frameH > 0) {
            val over = mouseX >= left && mouseX < left + frameW && mouseY >= top && mouseY < top + frameH
            val frameSnap = graphics.pushPixelSnap(left, top, frameW, frameH)
            graphics.roundedOutline(left - 1, top - 1, left + frameW + 1, top + frameH + 1, Colors.WHITE.rgba, if (over) 1.5f else 1f, 3f)
            if (frameSnap) pose.popMatrix()
        }

        if (outerSnap) pose.popMatrix()
    }

    @Composable
    private fun ComposedHuds() {
        for (setting in hudSettingsCache) key(setting) {
            if (setting.drawer == null && setting.isEnabled) ComposedHud(setting)
        }
    }

    @Composable
    private fun ComposedHud(setting: HUDSetting) {
        val hud = setting.hud
        CompositionLocalProvider(LocalTextShadow provides true) {
            Box {
                val inner = Box { setting.content(editing) }
                inner.scale { hud.scale }
                    .offset({ ((hud.scale - 1f) * inner.width / 2f).roundToInt() }, { ((hud.scale - 1f) * inner.height / 2f).roundToInt() })
                if (editing) {
                    val pointer = remember { InteractionSource() }
                    Canvas(size = { hud.scaledWidth to hud.scaledHeight }) {}
                        .hoverable(pointer)
                        .drawBehind { graphics ->
                            graphics.roundedOutline(x - 1, y - 1, right + 1, bottom + 1, Colors.WHITE.rgba, if (pointer.hovered) 1.5f else 1f, 3f)
                        }
                }
            }.offset({ drawX(hud) }, { drawY(hud) })
        }
    }
}
