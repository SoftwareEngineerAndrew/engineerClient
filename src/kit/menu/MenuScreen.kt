package adm.kit.menu

import adm.kit.Settings
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component

class MenuScreen(private val initial: Menu? = null) : Screen(Component.literal("ADM")) {
    private var g: GuiGraphicsExtractor? = null
    private var lockedScale: Float? = null
    private val canvas = object : Canvas {
        override fun fill(x1: Int, y1: Int, x2: Int, y2: Int, colour: Int) = g!!.fill(x1, y1, x2, y2, colour)
        override fun text(s: String, x: Int, y: Int, colour: Int, shadow: Boolean) = g!!.text(font, s, x, y, colour, shadow && !com.engineerclient.render.Visibility.noTextShadow())
        override fun width(s: String) = font.width(s)
        override val line get() = font.lineHeight
        override val pixel get() = minecraft.window.guiScale.coerceAtLeast(1)
        override fun push() { g!!.pose().pushMatrix() }
        override fun pop() { g!!.pose().popMatrix() }
        override fun move(x: Float, y: Float) { g!!.pose().translate(x, y) }
        override fun zoom(s: Float) { g!!.pose().scale(s, s) }
        override fun clip(x1: Int, y1: Int, x2: Int, y2: Int) = g!!.enableScissor(x1, y1, x2, y2)
        override fun unclip() = g!!.disableScissor()
    }

    private fun activeScale(): Float {
        if (MenuHost.current !== ColumnsMenu) {
            lockedScale = null
            return 1f
        }
        if (InlineSettings.draggingKitNum === adm.features.admmeta.MenuSettings.columnsScale) {
            val s = lockedScale ?: adm.features.admmeta.MenuSettings.columnsScaleFactor()
            lockedScale = s
            return s
        }
        lockedScale = null
        return adm.features.admmeta.MenuSettings.columnsScaleFactor()
    }

    override fun init() {
        EditorUi.copy = { minecraft.keyboardHandler.setClipboard(it) }
        MenuHost.active.open()
        initial?.let(MenuHost::push)
    }

    override fun extractBackground(g: GuiGraphicsExtractor, mx: Int, my: Int, delta: Float) {}

    override fun extractRenderState(g: GuiGraphicsExtractor, mx: Int, my: Int, delta: Float) {
        this.g = g
        val s = activeScale()
        val vw = (width / s).toInt().coerceAtLeast(1)
        val vh = (height / s).toInt().coerceAtLeast(1)
        val vmx = (mx / s).toInt()
        val vmy = (my / s).toInt()
        if (s != 1f) {
            g.pose().pushMatrix()
            try {
                g.pose().scale(s, s)
                MenuHost.current.draw(canvas, vw, vh, vmx, vmy)
            } finally {
                g.pose().popMatrix()
            }
        } else {
            MenuHost.current.draw(canvas, width, height, mx, my)
        }
        this.g = null
    }

    override fun mouseClicked(e: MouseButtonEvent, doubleClick: Boolean): Boolean {
        EditorUi.shift = e.hasShiftDown()
        EditorUi.ctrl = e.hasControlDown()
        if (MenuHost.current.mouseButton(e.button())) return true
        val s = activeScale()
        MenuHost.current.click((e.x() / s).toInt(), (e.y() / s).toInt(), e.button() == InputConstants.MOUSE_BUTTON_RIGHT)
        return true
    }

    override fun mouseDragged(e: MouseButtonEvent, dragX: Double, dragY: Double): Boolean {
        val s = activeScale()
        MenuHost.current.drag((e.x() / s).toInt(), (e.y() / s).toInt(), e.button() == InputConstants.MOUSE_BUTTON_RIGHT)
        return true
    }

    override fun mouseReleased(e: MouseButtonEvent): Boolean {
        val s = activeScale()
        MenuHost.current.release((e.x() / s).toInt(), (e.y() / s).toInt(), e.button() == InputConstants.MOUSE_BUTTON_RIGHT)
        lockedScale = null
        return true
    }

    override fun mouseScrolled(x: Double, y: Double, h: Double, v: Double): Boolean {
        val s = activeScale()
        MenuHost.current.scroll((x / s).toInt(), (y / s).toInt(), v)
        return true
    }

    override fun keyPressed(e: KeyEvent): Boolean {
        EditorUi.shift = e.hasShiftDown()
        EditorUi.ctrl = e.hasControlDown()
        if (e.isPaste && MenuHost.current.type(minecraft.keyboardHandler.clipboard)) return true
        val ctrl = e.hasControlDown()
        if (MenuHost.current.key(e.key(), ctrl)) {
            return true
        }
        if (e.isEscape && MenuHost.pop()) {
            return true
        }
        return super.keyPressed(e)
    }

    override fun charTyped(e: CharacterEvent): Boolean {
        return MenuHost.current.type(Character.toString(e.codepoint())) || super.charTyped(e)
    }

    // MC 26.3 only delivers charTyped while text input is active on the screen.
    override fun tick() {
        minecraft.textInputManager().startTextInput(this)
    }
    override fun isInputCaptured() = true
    override fun isPauseScreen() = false

    override fun removed() {
        minecraft.textInputManager().stopTextInput(this)
        lockedScale = null
        com.engineerclient.practice.LeapHighlightLook.clearPreviews()
        MenuHost.clearStack()
        MenuHost.active.close()
        adm.ec.features.ModuleManager.saveConfig()
        Settings.save()
    }
}
