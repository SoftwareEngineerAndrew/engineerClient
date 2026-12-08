package com.adm.clickgui

import androidx.compose.runtime.*
import com.adm.AdmMod.mc
import com.adm.clickgui.ui.Panel
import com.adm.clickgui.ui.TextBox
import com.adm.features.Category
import com.adm.features.ModuleManager
import com.adm.features.impl.render.ClickGUIModule
import com.adm.utils.Color
import com.adm.utils.Colors
import com.adm.utils.ui.compose.*
import com.mojang.blaze3d.platform.InputConstants
import com.terraformersmc.modmenu.api.ConfigScreenFactory
import com.terraformersmc.modmenu.api.ModMenuApi
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import net.minecraft.util.ARGB
import java.awt.Color.HSBtoRGB

abstract class AdmScreen(title: Component) : Screen(title) {
    protected abstract val ui: UiHost
    protected open val guiScale: Float get() = 1f
    override fun init() = ui.settle()
    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean) = ui.click(local(event), doubleClick) || super.mouseClicked(event, doubleClick)
    override fun mouseDragged(event: MouseButtonEvent, dragX: Double, dragY: Double) = ui.drag(local(event)) || super.mouseDragged(event, dragX, dragY)
    override fun mouseReleased(event: MouseButtonEvent) = ui.release(local(event)) || super.mouseReleased(event)
    override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double) = guiScale.let { s -> ui.scroll(mouseX / s, mouseY / s, verticalAmount) } || super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
    override fun charTyped(event: CharacterEvent) = ui.char(event) || super.charTyped(event)
    override fun keyPressed(event: KeyEvent) = ui.key(event) || super.keyPressed(event)
    override fun isPauseScreen() = false
    override fun onClose() { ui.dismiss(); ModuleManager.saveConfigurations(); super.onClose() }
    private fun local(e: MouseButtonEvent) = guiScale.let { s -> if (s == 1f) e else MouseButtonEvent(e.x() / s, e.y() / s, e.buttonInfo()) }
}

object ClickGUI : AdmScreen(Component.literal("Click GUI")) {
    var searchString by mutableStateOf(""); private set
    private val searchFocus = FocusRequester()
    private val stack = mutableStateListOf<Category>()
    private var zoom = 1f
    override val guiScale: Float get() = zoom
    val virtualWidth get() = (mc.window.guiScaledWidth / zoom).toInt()
    val virtualHeight get() = (mc.window.guiScaledHeight / zoom).toInt()

    override val ui by lazy {
        if (Category.categories.keys.any { ClickGUIModule.panelSetting[it] == null }) ClickGUIModule.resetPositions()
        stack.addAll(Category.categories.values); UiHost { Contents() }
    }

    @Composable private fun Contents() {
        TextBox(searchString, { searchString = it }, placeholder = "Search...", maxLength = 18, centered = true, radius = 6f, focusRequester = searchFocus)
            .size(120, 20).offset({ virtualWidth / 2 - 60 }, { virtualHeight - 45 })
        for (category in stack) key(category) { Panel(category) { if (stack.last() != category) { stack.remove(category); stack.add(category) } } }
    }

    override fun init() { super.init(); zoom = ClickGUIModule.clickGuiScale / mc.window.guiScale; ui.focus(searchFocus) }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        val pose = graphics.pose(); pose.pushMatrix(); pose.scale(zoom, zoom)
        ui.render(graphics, virtualWidth, virtualHeight, (mouseX / zoom).toInt(), (mouseY / zoom).toInt())
        pose.popMatrix(); super.extractRenderState(graphics, mouseX, mouseY, partialTick)
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        if (event.key != InputConstants.KEYCODE_F || !event.hasControlDownWithQuirk()) return super.keyPressed(event)
        ui.focus(searchFocus); return true
    }
}

object GuiTheme {
    const val ROW_WIDTH = 160; const val ROW_HEIGHT = 21; const val SETTING_HEIGHT = 19; const val MODULE_HEIGHT = 19
    const val DROPDOWN_HEIGHT = 17; const val RADIUS = 5f; const val CAP = 5; const val PADDING = 6
    const val INNER_WIDTH = ROW_WIDTH - PADDING * 2; const val PANEL_BLUR = 12f
    val background: Color get() = Colors.gray26; val surface: Color get() = Colors.gray38
    val accent: Color get() = ClickGUIModule.clickGUIColor; val shadow: Color = Color(0, 0, 0, 0.4f)
}

fun blend(from: Int, to: Int, progress: Float): Int = ARGB.srgbLerp(progress, from, to)
fun Color.hoverTint(hover: Float, factor: Float = 1.3f): Int = if (hover <= 0f) rgba else blend(rgba, lighter(factor), hover)
internal fun Color.lighter(factor: Float): Int = packHsb(hue, saturation, (brightness * factor.coerceAtLeast(1f)).coerceAtMost(1f), alphaFloat)
internal fun Color.dimmer(factor: Float): Int = packHsb(hue, saturation, brightness * factor, alphaFloat)
internal fun Color.fullHue(): Int = packHsb(hue, 1f, 1f, 1f)
private fun packHsb(hue: Float, saturation: Float, brightness: Float, alpha: Float): Int = (HSBtoRGB(hue, saturation, brightness) and 0x00FFFFFF) or ((alpha * 255).toInt() shl 24)

class ModMenuIntegration : ModMenuApi {
    override fun getModConfigScreenFactory(): ConfigScreenFactory<*> = ConfigScreenFactory { ClickGUI }
}
