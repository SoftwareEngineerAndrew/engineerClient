package adm.kit.menu

import adm.kit.Settings

interface Canvas {
    fun fill(x1: Int, y1: Int, x2: Int, y2: Int, colour: Int)
    fun text(s: String, x: Int, y: Int, colour: Int, shadow: Boolean = true)
    fun width(s: String): Int
    val line: Int
    val pixel: Int get() = 2

    fun push() {}
    fun pop() {}
    fun move(x: Float, y: Float) {}
    fun zoom(s: Float) {}

    fun border(x1: Int, y1: Int, x2: Int, y2: Int, colour: Int) {
        fill(x1, y1, x2, y1 + 1, colour)
        fill(x1, y2 - 1, x2, y2, colour)
        fill(x1, y1 + 1, x1 + 1, y2 - 1, colour)
        fill(x2 - 1, y1 + 1, x2, y2 - 1, colour)
    }

    fun clip(x1: Int, y1: Int, x2: Int, y2: Int) {}
    fun unclip() {}

    fun clip(x1: Int, y1: Int, x2: Int, y2: Int, draw: () -> Unit) {
        clip(x1, y1, x2, y2)
        draw()
        unclip()
    }
}

interface Menu {
    val id: String
    val label: String

    fun draw(c: Canvas, w: Int, h: Int, mx: Int, my: Int)
    fun click(x: Int, y: Int, right: Boolean) {}
    fun drag(x: Int, y: Int, right: Boolean) {}
    fun release(x: Int, y: Int, right: Boolean) {}
    fun scroll(x: Int, y: Int, amount: Double) {}
    fun mouseButton(button: Int): Boolean = false
    fun key(code: Int, ctrl: Boolean): Boolean = false
    fun char(cp: Int): Boolean = false
    fun type(s: String): Boolean {
        var used = false
        for (ch in s) if (char(ch.code)) used = true
        return used
    }
    fun open() {}
    fun close() {}
}

object ClassicMenu : Menu {
    override val id = "engineerclient"
    override val label = "EngineerClient"
    override fun draw(c: Canvas, w: Int, h: Int, mx: Int, my: Int) {}
}

object MenuHost {
    var tabs = listOf<Layout.Tab>()
    var theme = MenuTheme()
    val menus: MutableList<Menu> = mutableListOf(ColumnsMenu, Panel, ClassicMenu)
    val editors = HashMap<String, Menu>()
    private val stack = ArrayList<Menu>()
    var active: Menu = ColumnsMenu
        private set
    var onSwitch: ((String) -> Unit)? = null

    val current: Menu get() = stack.lastOrNull() ?: active

    fun createScreen(): net.minecraft.client.gui.screens.Screen =
        if (active === ClassicMenu) com.engineerclient.gui.AdmClickGui else MenuScreen()

    fun init() {
        val saved = Settings.ui.get("menu")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        if (saved != null) use(saved, save = false)
    }

    fun use(id: String, save: Boolean = true) {
        val resolved = when (id.lowercase()) {
            "classic", "legacy" -> ClassicMenu.id
            else -> id
        }
        val m = menus.firstOrNull { it.id == resolved } ?: return
        if (active === m) return
        clearStack()
        active.close()
        active = m
        active.open()
        Settings.ui.addProperty("menu", m.id)
        onSwitch?.invoke(m.id)
        if (save) {
            Settings.save()
        }
    }

    fun push(menu: Menu) {
        stack += menu
        menu.open()
    }

    fun pop(): Boolean {
        if (stack.isEmpty()) return false
        stack.removeAt(stack.size - 1).close()
        return true
    }

    fun clearStack() {
        while (stack.isNotEmpty()) stack.removeAt(stack.size - 1).close()
    }

    fun cycle() {
        if (menus.size <= 1) return
        val idx = (menus.indexOf(active) + 1) % menus.size
        use(menus[idx].id)
    }
}
