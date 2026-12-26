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

    override fun init() {
        EditorUi.copy = { minecraft.keyboardHandler.setClipboard(it) }
        MenuHost.active.open()
        initial?.let(MenuHost::push)
    }

    override fun extractBackground(g: GuiGraphicsExtractor, mx: Int, my: Int, delta: Float) {}

    private fun redirectIfClassic(): Boolean {
        if (MenuHost.current === ClassicMenu) {
            minecraft.gui.setScreen(com.engineerclient.gui.AdmClickGui)
            return true
        }
        return false
    }

    override fun extractRenderState(g: GuiGraphicsExtractor, mx: Int, my: Int, delta: Float) {
        if (MenuHost.current === ClassicMenu) return
        this.g = g
        MenuHost.current.draw(canvas, width, height, mx, my)
        this.g = null
    }

    override fun mouseClicked(e: MouseButtonEvent, doubleClick: Boolean): Boolean {
        EditorUi.shift = e.hasShiftDown()
        EditorUi.ctrl = e.hasControlDown()
        if (MenuHost.current.mouseButton(e.button())) return true
        MenuHost.current.click(e.x().toInt(), e.y().toInt(), e.button() == InputConstants.MOUSE_BUTTON_RIGHT)
        redirectIfClassic()
        return true
    }

    override fun mouseDragged(e: MouseButtonEvent, dragX: Double, dragY: Double): Boolean {
        MenuHost.current.drag(e.x().toInt(), e.y().toInt(), e.button() == InputConstants.MOUSE_BUTTON_RIGHT)
        return true
    }

    override fun mouseReleased(e: MouseButtonEvent): Boolean {
        MenuHost.current.release(e.x().toInt(), e.y().toInt(), e.button() == InputConstants.MOUSE_BUTTON_RIGHT)
        return true
    }

    override fun mouseScrolled(x: Double, y: Double, h: Double, v: Double): Boolean {
        MenuHost.current.scroll(x.toInt(), y.toInt(), v)
        return true
    }

    override fun keyPressed(e: KeyEvent): Boolean {
        EditorUi.shift = e.hasShiftDown()
        EditorUi.ctrl = e.hasControlDown()
        if (e.isPaste && MenuHost.current.type(minecraft.keyboardHandler.clipboard)) return true
        val ctrl = e.hasControlDown()
        if (MenuHost.current.key(e.key(), ctrl)) {
            redirectIfClassic()
            return true
        }
        if (e.isEscape && MenuHost.pop()) {
            redirectIfClassic()
            return true
        }
        return super.keyPressed(e)
    }

    override fun charTyped(e: CharacterEvent): Boolean {
        return MenuHost.current.type(Character.toString(e.codepoint())) || super.charTyped(e)
    }

    // MC 26.3 only delivers charTyped while text input is active on the screen.
    override fun tick() {
        if (redirectIfClassic()) return
        minecraft.textInputManager().startTextInput(this)
    }
    override fun isInputCaptured() = true
    override fun isPauseScreen() = false

    override fun removed() {
        minecraft.textInputManager().stopTextInput(this)
        MenuHost.clearStack()
        MenuHost.active.close()
        adm.ec.features.ModuleManager.saveConfig()
        Settings.save()
    }
}
