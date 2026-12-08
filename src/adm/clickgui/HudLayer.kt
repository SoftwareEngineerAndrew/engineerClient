package com.adm.clickgui

import androidx.compose.runtime.*; import com.adm.AdmMod.mc; import com.adm.clickgui.settings.impl.HUDSetting; import com.adm.clickgui.settings.impl.HudElement
import com.adm.features.ModuleManager; import com.adm.features.ModuleManager.hudSettingsCache; import com.adm.utils.Colors
import com.adm.utils.render.pushPixelSnap; import com.adm.utils.render.roundedOutline; import com.adm.utils.ui.compose.*
import com.mojang.blaze3d.platform.InputConstants; import net.minecraft.client.gui.GuiGraphicsExtractor; import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent; import net.minecraft.client.input.MouseButtonEvent; import net.minecraft.network.chat.Component; import kotlin.math.roundToInt; import kotlin.math.sign

private inline fun GuiGraphicsExtractor.withSnap(x: Int, y: Int, w: Int, h: Int, block: () -> Unit) {
    val s = pushPixelSnap(x, y, w, h); try { block() } finally { if (s) pose().popMatrix() }
}

object HudLayer {
    private var editing by mutableStateOf(false); private var composed: UiHost? = null; private var activeTierFilter: Int? = null
    var lastSlowestWidget: String = ""; private set; var lastSlowestWidgetNs: Long = 0L; private set

    fun renderFiltered(graphics: GuiGraphicsExtractor, example: Boolean, mouseX: Int, mouseY: Int, staticPass: Boolean) =
        renderFiltered(graphics, example, mouseX, mouseY, if (staticPass) com.engineerclient.hud.EngineerHudCache.TIER_STATIC else com.engineerclient.hud.EngineerHudCache.TIER_FAST)

    fun renderFiltered(graphics: GuiGraphicsExtractor, example: Boolean, mouseX: Int, mouseY: Int, tier: Int) {
        val prev = activeTierFilter; activeTierFilter = tier; lastSlowestWidget = ""; lastSlowestWidgetNs = 0L
        try { render(graphics, example, mouseX, mouseY) } finally { activeTierFilter = prev }
    }

    fun render(graphics: GuiGraphicsExtractor, example: Boolean, mouseX: Int, mouseY: Int) {
        val filterTier = activeTierFilter; val screenW = mc.window.guiScaledWidth; val screenH = mc.window.guiScaledHeight; if (screenW <= 0 || screenH <= 0) return
        var needsCompose = false; val profActive = io.github.aeterna.prof.AeternaProfiler.active; val measureWidgets = filterTier != null || profActive; val list = hudSettingsCache
        graphics.withSnap(0, 0, screenW, screenH) {
            for (i in list.indices) {
                if (filterTier != null && !com.engineerclient.hud.EngineerHudCache.shouldRenderHudInTier(i, filterTier)) continue
                val s = list[i]; val d = s.drawer
                if (d == null) { if (s.isEnabled && (filterTier == null || filterTier == com.engineerclient.hud.EngineerHudCache.TIER_FAST)) needsCompose = true }
                else if (s.isEnabled) {
                    val t0 = if (measureWidgets) System.nanoTime() else 0L
                    paint(graphics, s.hud, d, example, mouseX, mouseY)
                    if (t0 != 0L) {
                        val dt = System.nanoTime() - t0
                        if (profActive) io.github.aeterna.prof.AeternaProfiler.recordModuleNs(s.module.javaClass, dt, false)
                        if (dt > lastSlowestWidgetNs) { lastSlowestWidgetNs = dt; lastSlowestWidget = s.name }
                    }
                }
            }
        }
        if (needsCompose) {
            editing = example; val t0 = if (filterTier != null) System.nanoTime() else 0L
            (composed ?: UiHost { ComposedHuds() }.also { composed = it }).render(graphics, screenW, screenH, mouseX, mouseY)
            if (t0 != 0L) { val dt = System.nanoTime() - t0; if (dt > lastSlowestWidgetNs) { lastSlowestWidgetNs = dt; lastSlowestWidget = "ComposeHuds" } }
        }
    }

    fun hovered(mouseX: Int, mouseY: Int): HUDSetting? {
        for (i in hudSettingsCache.indices.reversed()) {
            val s = hudSettingsCache[i]; if (!s.isEnabled) continue; val h = s.hud; val sw = h.scaledWidth; val sh = h.scaledHeight
            if (sw > 0 && sh > 0 && mouseX in h.x until (h.x + sw) && mouseY in h.y until (h.y + sh)) return s
        }
        return null
    }

    private fun paint(graphics: GuiGraphicsExtractor, hud: HudElement, draw: GuiGraphicsExtractor.(Boolean) -> Pair<Int, Int>, example: Boolean, mouseX: Int, mouseY: Int) {
        val boxW = hud.width.coerceAtLeast(1); val boxH = hud.height.coerceAtLeast(1)
        val frameW = if (example) hud.scaledWidth else 0; val frameH = if (example) hud.scaledHeight else 0
        val left = hud.x; val top = hud.y; val factor = hud.scale; val boxX = left + ((factor - 1f) * boxW / 2f).roundToInt(); val boxY = top + ((factor - 1f) * boxH / 2f).roundToInt(); val pose = graphics.pose()
        graphics.withSnap(left, top, maxOf(boxW, frameW), maxOf(boxH, frameH)) {
            graphics.withSnap(boxX, boxY, boxW, boxH) {
                if (factor != 1f) { val px = boxX + boxW / 2f; val py = boxY + boxH / 2f; pose.pushMatrix(); pose.translate(px, py); pose.scale(factor, factor); pose.translate(-px, -py) }
                graphics.withSnap(boxX, boxY, boxW, boxH) { pose.pushMatrix(); pose.translate((boxX + hud.centerOffset).toFloat(), boxY.toFloat()); val (w, h) = graphics.draw(example); pose.popMatrix(); hud.onMeasured(w, h, example) }
                if (factor != 1f) pose.popMatrix()
            }
            if (frameW > 0 && frameH > 0) graphics.withSnap(left, top, frameW, frameH) {
                graphics.roundedOutline(left - 1, top - 1, left + frameW + 1, top + frameH + 1, Colors.WHITE.rgba, if (mouseX in left until (left + frameW) && mouseY in top until (top + frameH)) 1.5f else 1f, 3f)
            }
        }
    }

    @Composable private fun ComposedHuds() { for (s in hudSettingsCache) key(s) { if (s.drawer == null && s.isEnabled) ComposedHud(s) } }
    @Composable private fun ComposedHud(setting: HUDSetting) {
        val hud = setting.hud
        CompositionLocalProvider(LocalTextShadow provides true) {
            Box {
                val inner = Box { setting.content(editing) }
                inner.scale { hud.scale }.offset({ ((hud.scale - 1f) * inner.width / 2f).roundToInt() }, { ((hud.scale - 1f) * inner.height / 2f).roundToInt() })
                if (editing) {
                    val pointer = remember { InteractionSource() }
                    Canvas(size = { hud.scaledWidth to hud.scaledHeight }) {}.hoverable(pointer).drawBehind { g -> g.roundedOutline(x - 1, y - 1, right + 1, bottom + 1, Colors.WHITE.rgba, if (pointer.hovered) 1.5f else 1f, 3f) }
                }
            }.offset({ hud.x }, { hud.y })
        }
    }
}

object HudManager : Screen(Component.literal("HUD Manager")) {
    private var held: HUDSetting? = null; private var offsetX = 0; private var offsetY = 0
    override fun init() { for (s in hudSettingsCache) if (s.isEnabled) s.hud.clampToScreen() }

    override fun extractRenderState(guiGraphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, deltaTicks: Float) {
        super.extractRenderState(guiGraphics, mouseX, mouseY, deltaTicks); HudLayer.render(guiGraphics, example = true, mouseX, mouseY)
        val s = HudLayer.hovered(mouseX, mouseY) ?: return; val hud = s.hud; val textX = hud.x + hud.scaledWidth + 10
        guiGraphics.text(font, s.name, textX, hud.y, Colors.WHITE.rgba, true); guiGraphics.textWithWordWrap(font, Component.literal(s.description), textX, hud.y + font.lineHeight + 1, 150, Colors.WHITE.rgba)
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        val s = HudLayer.hovered(event.x().toInt(), event.y().toInt()) ?: return super.mouseClicked(event, doubleClick)
        held = s; offsetX = event.x().toInt() - s.hud.x; offsetY = event.y().toInt() - s.hud.y; return true
    }
    override fun mouseDragged(event: MouseButtonEvent, dragX: Double, dragY: Double): Boolean {
        val hud = held?.hud ?: return super.mouseDragged(event, dragX, dragY); hud.x = event.x().toInt() - offsetX; hud.y = event.y().toInt() - offsetY; hud.clampToScreen(); return true
    }
    override fun mouseReleased(event: MouseButtonEvent) = if (held == null) super.mouseReleased(event) else { held = null; true }
    override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
        val s = HudLayer.hovered(mouseX.toInt(), mouseY.toInt()) ?: return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
        resize(s.hud, verticalAmount.sign.toFloat() * 0.1f); return true
    }
    override fun keyPressed(event: KeyEvent): Boolean {
        val scale = mc.window.guiScale.coerceAtLeast(1)
        val hud = HudLayer.hovered((mc.mouseHandler.xpos() / scale).toInt(), (mc.mouseHandler.ypos() / scale).toInt())?.hud ?: return super.keyPressed(event)
        when (event.key) {
            InputConstants.KEY_EQUALS -> resize(hud, 0.1f); InputConstants.KEY_MINUS -> resize(hud, -0.1f)
            InputConstants.KEY_RIGHT -> hud.x += 5; InputConstants.KEY_LEFT -> hud.x -= 5; InputConstants.KEY_UP -> hud.y -= 5; InputConstants.KEY_DOWN -> hud.y += 5; else -> return super.keyPressed(event)
        }
        hud.clampToScreen(); return true
    }
    override fun onClose() { held = null; ModuleManager.saveConfigurations(); super.onClose() }; override fun isPauseScreen() = false
    fun resetHUDS() { for (s in hudSettingsCache) s.hud.unlink(); for (s in hudSettingsCache) s.hud.apply { x = 10; y = 10; scale = 1f } }
    private fun resize(hud: HudElement, amount: Float) { hud.scale = (hud.scale + amount).coerceIn(HudElement.MIN_SCALE, HudElement.MAX_SCALE); hud.clampToScreen() }
}
