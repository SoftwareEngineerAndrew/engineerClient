package adm.features.keybinds

import adm.kit.Feature
import adm.kit.Setting
import adm.kit.Settings
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.Minecraft

data class CommandBind(
    var command: String = "",
    var code: Int = NONE,
    var mouse: Boolean = false,
) {
    companion object {
        const val NONE = -1
    }
}

object Keybinds : Feature("keybinds") {
    val commands by toggle("commands", true)
    val loadout by toggle("loadout", false)
    val leapMenu by toggle("leap menu", false)
    val pets by toggle("pets", false)

    val commandBinds = ArrayList<CommandBind>()

    private var persisting = false

    private val bindsStore = object : Setting<String>("commandBinds", "commandBinds", "", visible = false) {
        override fun changed(old: String) {
            if (!persisting) decode(value)
        }
        override fun read(s: String): String {
            decode(s)
            return s
        }
        override fun write(): String = encode()
    }.also { settings[it.id] = it }

    init {
        editor(KeybindsEditor)
    }

    fun persist() {
        persisting = true
        try {
            bindsStore.value = encode()
        } finally {
            persisting = false
        }
        Settings.touch()
        Settings.save()
    }

    @JvmStatic
    fun onKeyPress(code: Int, action: Int) {
        if (action != InputConstants.PRESS) return
        dispatch(code, mouse = false)
    }

    @JvmStatic
    fun onMousePress(button: Int, action: Int) {
        if (action != InputConstants.PRESS) return
        dispatch(button, mouse = true)
    }

    private fun dispatch(code: Int, mouse: Boolean) {
        if (!enabled || !commands || code == CommandBind.NONE) return
        val mc = Minecraft.getInstance()
        if (mc.gui.screen() != null || mc.level == null || mc.player == null) return
        val conn = mc.connection ?: return
        for (bind in commandBinds) {
            if (bind.code != code || bind.mouse != mouse) continue
            val raw = bind.command.trim()
            if (raw.isEmpty()) continue
            val cmd = if (raw.startsWith("/")) raw.substring(1).trim() else raw
            if (cmd.isNotEmpty()) conn.sendCommand(cmd)
        }
    }

    fun keyLabel(code: Int, mouse: Boolean): String {
        if (code == CommandBind.NONE) return "None"
        if (mouse) {
            return when (code) {
                InputConstants.MOUSE_BUTTON_LEFT -> "LMB"
                InputConstants.MOUSE_BUTTON_RIGHT -> "RMB"
                InputConstants.MOUSE_BUTTON_MIDDLE -> "MMB"
                else -> "M${code + 1}"
            }
        }
        val raw = runCatching {
            InputConstants.Type.KEYBOARD.getOrCreate(code).displayName.string
        }.getOrDefault("")
        if (raw.isEmpty()) return "K$code"
        return when (raw) {
            "Left Shift" -> "LShift"
            "Right Shift" -> "RShift"
            "Left Control" -> "LCtrl"
            "Right Control" -> "RCtrl"
            "Left Alt" -> "LAlt"
            "Right Alt" -> "RAlt"
            "Caps Lock" -> "Caps"
            "Backspace" -> "Bksp"
            "Page Up" -> "PgUp"
            "Page Down" -> "PgDn"
            "Insert" -> "Ins"
            "Delete" -> "Del"
            "Keypad Enter" -> "NPEnt"
            else -> if (raw.startsWith("Keypad ")) "NP${raw.removePrefix("Keypad ")}"
            else if (raw.length <= 7) raw
            else raw.take(7)
        }
    }

    private fun encode(): String = commandBinds.joinToString("\u001E") { b ->
        val kind = if (b.mouse) "M" else "K"
        val clean = b.command.replace("\u001E", "").replace("\u001F", "").replace("\n", "").replace("\r", "")
        "$kind\u001F${b.code}\u001F$clean"
    }

    private fun decode(s: String) {
        commandBinds.clear()
        if (s.isEmpty()) return
        for (part in s.split('\u001E')) {
            if (part.isEmpty()) continue
            val fields = part.split('\u001F')
            if (fields.size < 3) continue
            val mouse = fields[0] == "M"
            val code = fields[1].toIntOrNull() ?: CommandBind.NONE
            val cmd = fields[2]
            commandBinds.add(CommandBind(cmd, code, mouse))
        }
    }
}
