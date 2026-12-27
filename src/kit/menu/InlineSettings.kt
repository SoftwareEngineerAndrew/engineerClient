package adm.kit.menu

import adm.ec.features.EcModuleEditor
import adm.ec.features.ModuleManager
import adm.ec.settings.Setting as EcSetting
import adm.ec.settings.impl.ActionSetting
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.HUDSetting
import adm.ec.settings.impl.KeybindSetting
import adm.ec.settings.impl.ListSetting
import adm.ec.settings.impl.MapSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.settings.impl.StringSelectorSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.utils.Color
import adm.features.admmeta.MenuSettings
import adm.kit.Choice
import adm.kit.Colour
import adm.kit.Feature
import adm.kit.Num
import adm.kit.Setting as KitSetting
import adm.kit.Settings
import com.mojang.blaze3d.platform.InputConstants

/**
 * Shared inline settings renderer & input handler used by both ColumnsMenu and Panel
 * so EC modules and Freshgineer features expand directly without an extra "Advanced >" click.
 */
object InlineSettings {
    sealed class Row {
        class Ec(val setting: EcSetting<*>) : Row()
        class Kit(val setting: KitSetting<*>) : Row()
        object MenuKey : Row()
        class CustomEditor(val editor: Menu) : Row()
    }

    var draggingEcNum: NumberSetting<*>? = null
    var draggingKitNum: Num? = null
    var dragBarX: Int = 0
    var dragBarW: Int = 1
    var editingEcString: StringSetting? = null
    var stringBuffer: String = ""
    var bindingEcKey: KeybindSetting? = null
    var bindingMenuKey: Boolean = false

    val isCapturingInput: Boolean
        get() = bindingEcKey != null || bindingMenuKey || editingEcString != null

    fun clearInteraction() {
        draggingEcNum = null
        draggingKitNum = null
        editingEcString = null
        bindingEcKey = null
        bindingMenuKey = false
    }

    fun customEditorFor(f: Feature?): Menu? {
        if (f == null) return null
        val ed = MenuHost.editors[f.id] ?: return null
        return if (ed is EcModuleEditor || ed is FeatureEditor) null else ed
    }

    fun rowsFor(f: Feature?): List<Row> {
        if (f == null) return emptyList()
        val out = ArrayList<Row>()
        val ecMod = ModuleManager.moduleForFeature(f)
        if (ecMod != null) {
            for (s in ecMod.settings) {
                if (s.isVisible) out += Row.Ec(s)
            }
        } else {
            if (f === MenuSettings) {
                out += Row.MenuKey
            }
            for (s in f.settings.values) {
                if (s.visible && (s.default is Boolean || s.options.isNotEmpty() || s is Colour || s is Num)) {
                    out += Row.Kit(s)
                }
            }
        }
        customEditorFor(f)?.let { out += Row.CustomEditor(it) }
        return out
    }

    fun isExpandable(f: Feature?): Boolean = rowsFor(f).isNotEmpty()

    fun titleOf(row: Row): String = when (row) {
        is Row.Ec -> row.setting.name
        is Row.Kit -> row.setting.label
        is Row.MenuKey -> "Menu Key"
        is Row.CustomEditor -> row.editor.label
    }

    fun descriptionOf(row: Row): String = when (row) {
        is Row.Ec -> row.setting.description
        is Row.Kit -> row.setting.label
        is Row.MenuKey -> "Keybind that opens the ADM / EngineerClient menu (Backspace/Esc to unbind)."
        is Row.CustomEditor -> "Open ${row.editor.label} editor."
    }

    fun drawTooltip(c: Canvas, title: String, desc: String, mx: Int, my: Int, screenW: Int, screenH: Int, th: MenuTheme) {
        if (title.isEmpty() && desc.isEmpty()) return
        val maxLineW = minOf(220, (screenW - 24).coerceAtLeast(100))
        val lines = ArrayList<Pair<String, Int>>(6)
        if (title.isNotEmpty()) lines += title to th.text
        val cleanDesc = desc.trim()
        if (cleanDesc.isNotEmpty() && !cleanDesc.equals(title, ignoreCase = true)) {
            val words = cleanDesc.split(Regex("\\s+"))
            val cur = StringBuilder()
            for (word in words) {
                val cand = if (cur.isEmpty()) word else "$cur $word"
                if (cur.isNotEmpty() && c.width(cand) > maxLineW) {
                    lines += cur.toString() to th.muted
                    cur.clear()
                    cur.append(word)
                } else {
                    if (cur.isNotEmpty()) cur.append(' ')
                    cur.append(word)
                }
            }
            if (cur.isNotEmpty()) lines += cur.toString() to th.muted
        }
        if (lines.isEmpty()) return
        val padX = 5
        val padY = 4
        val lineStep = c.line + 1
        var boxW = 0
        for ((ln, _) in lines) boxW = maxOf(boxW, c.width(ln))
        boxW += padX * 2
        val boxH = lines.size * lineStep + padY * 2 - 1
        var tx = mx + 10
        var ty = my + 10
        if (tx + boxW + 4 > screenW) tx = (mx - boxW - 8).coerceAtLeast(4)
        if (ty + boxH + 4 > screenH) ty = (screenH - boxH - 4).coerceAtLeast(4)
        c.fill(tx, ty, tx + boxW, ty + boxH, 0xF0101018.toInt())
        c.border(tx, ty, tx + boxW, ty + boxH, th.accent)
        var ly = ty + padY
        for ((ln, col) in lines) {
            c.text(ln, tx + padX, ly, col)
            ly += lineStep
        }
    }

    fun drawRow(
        c: Canvas,
        row: Row,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        hovered: Boolean,
        th: MenuTheme,
        compact: Boolean,
        highlighted: Boolean = false,
    ) {
        c.fill(x, y, x + w, y + h, if (row is Row.Ec && row.setting is DropdownSetting) th.surface else th.header)
        if (highlighted) c.fill(x, y, x + 2, y + h, th.accent)
        if (hovered) c.fill(x, y, x + w, y + h, th.hover)

        val pad = if (compact) 4 else 6
        val ty = y + (h - c.line) / 2 + 1
        when (row) {
            is Row.CustomEditor -> {
                c.text(fit(c, row.editor.label, w - pad * 2 - 10), x + pad, ty, th.accent)
                c.text(">", x + w - pad - c.width(">"), ty, th.muted)
            }
            is Row.MenuKey -> {
                val valStr = if (bindingMenuKey) "[Key...]" else MenuSettings.menuKeyName()
                val vw = c.width(valStr)
                c.text(fit(c, "Menu Key", w - pad * 2 - vw - 4), x + pad, ty, th.muted)
                c.text(valStr, x + w - pad - vw, ty, if (bindingMenuKey) th.accent else th.text)
            }
            is Row.Kit -> drawKitRow(c, row.setting, x, y, w, h, ty, pad, th, compact)
            is Row.Ec -> drawEcRow(c, row.setting, x, y, w, h, ty, pad, th, compact)
        }
    }

    private fun drawKitRow(
        c: Canvas,
        s: KitSetting<*>,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        ty: Int,
        pad: Int,
        th: MenuTheme,
        compact: Boolean,
    ) {
        when {
            s.default is Boolean -> {
                val v = s.value as Boolean
                val bx = x + pad
                val by = y + (h - 7) / 2
                c.border(bx, by, bx + 7, by + 7, if (v) th.accent else th.dim)
                if (v) c.fill(bx + 2, by + 2, bx + 5, by + 5, th.accent)
                c.text(fit(c, s.label, w - pad * 2 - 11), bx + 10, ty, if (v) th.text else th.muted)
            }
            s is Colour -> {
                val sw = if (compact) 8 else 10
                val sx = x + w - pad - sw
                val sy = y + (h - sw) / 2
                c.text(fit(c, s.label, w - pad * 2 - sw - 6), x + pad, ty, th.muted)
                c.fill(sx, sy, sx + sw, sy + sw, s.value)
                c.border(sx, sy, sx + sw, sy + sw, th.border)
            }
            s is Num -> {
                val valStr = EditorUi.number(s.value)
                val barW = if (compact) 32 else 72
                val barX = x + w - pad - barW
                val barY = y + h / 2 - 1
                val vw = c.width(valStr)
                val labelMax = (barX - vw - x - pad - 6).coerceAtLeast(18)
                c.text(fit(c, s.label, labelMax), x + pad, ty, th.muted)
                c.text(valStr, barX - vw - 3, ty, th.text)
                val frac = if (s.barMax > s.barMin) ((s.value - s.barMin) / (s.barMax - s.barMin)).coerceIn(0.0, 1.0) else 0.0
                c.fill(barX, barY, barX + barW, barY + 2, th.border)
                val fillW = (barW * frac).toInt()
                c.fill(barX, barY, barX + fillW, barY + 2, th.accent)
                val thumbX = (barX + fillW - 1).coerceIn(barX, barX + barW - 2)
                c.fill(thumbX, barY - 2, thumbX + 2, barY + 4, th.text)
            }
            else -> {
                val v = s.value.toString()
                val vw = c.width(v)
                c.text(fit(c, s.label, w - pad * 2 - vw - 4), x + pad, ty, th.muted)
                c.text(v, x + w - pad - vw, ty, th.accent)
            }
        }
    }

    private fun drawEcRow(
        c: Canvas,
        s: EcSetting<*>,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        ty: Int,
        pad: Int,
        th: MenuTheme,
        compact: Boolean,
    ) {
        when (s) {
            is DropdownSetting -> {
                val arrow = if (s.value) "v" else ">"
                c.text(fit(c, "$arrow ${s.name}", w - pad * 2), x + pad, ty, if (s.value) th.accent else th.text)
            }
            is BooleanSetting -> {
                val bx = x + pad
                val by = y + (h - 7) / 2
                c.border(bx, by, bx + 7, by + 7, if (s.value) th.accent else th.dim)
                if (s.value) c.fill(bx + 2, by + 2, bx + 5, by + 5, th.accent)
                c.text(fit(c, s.name, w - pad * 2 - 11), bx + 10, ty, if (s.value) th.text else th.muted)
            }
            is HUDSetting -> {
                val bx = x + pad
                val by = y + (h - 7) / 2
                val on = s.value.enabled
                c.border(bx, by, bx + 7, by + 7, if (on) th.accent else th.dim)
                if (on) c.fill(bx + 2, by + 2, bx + 5, by + 5, th.accent)
                c.text(fit(c, s.name, w - pad * 2 - 11), bx + 10, ty, if (on) th.text else th.muted)
            }
            is NumberSetting<*> -> {
                val valStr = EditorUi.number(s.valueDouble) + s.unit
                val barW = if (compact) 32 else 72
                val barX = x + w - pad - barW
                val barY = y + h / 2 - 1
                val vw = c.width(valStr)
                val labelMax = (barX - vw - x - pad - 6).coerceAtLeast(18)
                c.text(fit(c, s.name, labelMax), x + pad, ty, th.muted)
                c.text(valStr, barX - vw - 3, ty, th.text)
                val frac = if (s.max > s.min) ((s.valueDouble - s.min) / (s.max - s.min)).coerceIn(0.0, 1.0) else 0.0
                c.fill(barX, barY, barX + barW, barY + 2, th.border)
                val fillW = (barW * frac).toInt()
                c.fill(barX, barY, barX + fillW, barY + 2, th.accent)
                val thumbX = (barX + fillW - 1).coerceIn(barX, barX + barW - 2)
                c.fill(thumbX, barY - 2, thumbX + 2, barY + 4, th.text)
            }
            is ColorSetting -> {
                val sw = if (compact) 8 else 10
                val sx = x + w - pad - sw
                val sy = y + (h - sw) / 2
                c.text(fit(c, s.name, w - pad * 2 - sw - 6), x + pad, ty, th.muted)
                c.fill(sx, sy, sx + sw, sy + sw, s.value.rgba)
                c.border(sx, sy, sx + sw, sy + sw, th.border)
            }
            is SelectorSetting<*> -> {
                val v = fit(c, s.selectedName, if (compact) w / 2 - 6 else w / 2)
                val vw = c.width(v)
                c.text(fit(c, s.name, w - pad * 2 - vw - 4), x + pad, ty, th.muted)
                c.text(v, x + w - pad - vw, ty, th.accent)
            }
            is StringSelectorSetting -> {
                val v = fit(c, s.value, if (compact) w / 2 - 6 else w / 2)
                val vw = c.width(v)
                c.text(fit(c, s.name, w - pad * 2 - vw - 4), x + pad, ty, th.muted)
                c.text(v, x + w - pad - vw, ty, th.accent)
            }
            is StringSetting -> {
                val shown = if (editingEcString === s) stringBuffer + "_" else s.value.ifEmpty { s.placeholder.ifEmpty { "..." } }
                val v = fit(c, shown, if (compact) w / 2 - 8 else w / 2)
                val vw = c.width(v)
                c.text(fit(c, s.name, w - pad * 2 - vw - 4), x + pad, ty, th.muted)
                c.text(v, x + w - pad - vw, ty, if (editingEcString === s) th.accent else th.text)
            }
            is KeybindSetting -> {
                val v = if (bindingEcKey === s) "[Key...]" else fit(c, s.value.displayName.string, if (compact) 46 else 80)
                val vw = c.width(v)
                c.text(fit(c, s.name, w - pad * 2 - vw - 4), x + pad, ty, th.muted)
                c.text(v, x + w - pad - vw, ty, if (bindingEcKey === s) th.accent else th.text)
            }
            is ActionSetting -> {
                val runTxt = if (compact) "[>]" else "[Run]"
                val rw = c.width(runTxt)
                c.text(fit(c, s.name, w - pad * 2 - rw - 4), x + pad, ty, th.accent)
                c.text(runTxt, x + w - pad - rw, ty, th.text)
            }
            is ListSetting<*> -> {
                val v = "${s.value.size}"
                val vw = c.width(v)
                c.text(fit(c, s.name, w - pad * 2 - vw - 4), x + pad, ty, th.muted)
                c.text(v, x + w - pad - vw, ty, th.dim)
            }
            is MapSetting<*, *> -> {
                val v = "${s.value.size}"
                val vw = c.width(v)
                c.text(fit(c, s.name, w - pad * 2 - vw - 4), x + pad, ty, th.muted)
                c.text(v, x + w - pad - vw, ty, th.dim)
            }
            else -> {
                val v = fit(c, s.value.toString(), w / 3)
                val vw = c.width(v)
                c.text(fit(c, s.name, w - pad * 2 - vw - 4), x + pad, ty, th.muted)
                c.text(v, x + w - pad - vw, ty, th.dim)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun clickRow(row: Row, clickX: Int, rowX: Int, rowW: Int, right: Boolean, compact: Boolean) {
        if (editingEcString != null && !(row is Row.Ec && row.setting === editingEcString)) {
            editingEcString?.value = stringBuffer
            editingEcString = null
            ModuleManager.saveConfig()
        }
        val pad = if (compact) 4 else 6
        when (row) {
            is Row.CustomEditor -> MenuHost.push(row.editor)
            is Row.MenuKey -> {
                if (right) {
                    MenuSettings.setMenuKey(0)
                    bindingMenuKey = false
                } else {
                    bindingEcKey = null
                    bindingMenuKey = true
                }
            }
            is Row.Kit -> {
                val s = row.setting
                when {
                    s.default is Boolean -> {
                        val b = s as KitSetting<Boolean>
                        b.value = !b.value
                    }
                    s is Colour -> {
                        MenuHost.push(
                            ColorPickerMenu(
                                title = s.label,
                                allowAlpha = true,
                                defaultArgb = s.default,
                                getColor = { s.value },
                                setColor = { s.value = it },
                                onSave = { Settings.save() },
                            )
                        )
                    }
                    s is Num -> {
                        val barW = if (compact) 32 else 72
                        val barX = rowX + rowW - pad - barW
                        if (clickX >= barX - 4) {
                            draggingKitNum = s
                            dragBarX = barX
                            dragBarW = barW
                            updateKitNum(s, clickX, barX, barW)
                        }
                    }
                    s is Choice -> s.step(if (right) -1 else 1)
                    s.options.isNotEmpty() -> {
                        val ch = s as KitSetting<String>
                        val idx = s.options.indexOf(ch.value).coerceAtLeast(0)
                        ch.value = s.options[(idx + if (right) s.options.size - 1 else 1) % s.options.size]
                    }
                }
            }
            is Row.Ec -> {
                val s = row.setting
                var changed = false
                when (s) {
                    is DropdownSetting -> { s.toggle(); changed = true }
                    is BooleanSetting -> { s.toggle(); changed = true }
                    is HUDSetting -> if (s.toggleable) { s.value.enabled = !s.value.enabled; changed = true }
                    is NumberSetting<*> -> {
                        val barW = if (compact) 32 else 72
                        val barX = rowX + rowW - pad - barW
                        if (clickX >= barX - 4) {
                            draggingEcNum = s
                            dragBarX = barX
                            dragBarW = barW
                            updateEcNum(s, clickX, barX, barW)
                            changed = true
                        }
                    }
                    is ColorSetting -> {
                        MenuHost.push(
                            ColorPickerMenu(
                                title = s.name,
                                allowAlpha = s.allowAlpha,
                                defaultArgb = s.default.rgba,
                                getColor = { s.value.rgba },
                                setColor = { s.value = Color(it) },
                                onSave = { ModuleManager.saveConfig() },
                            )
                        )
                    }
                    is SelectorSetting<*> -> { s.step(if (right) -1 else 1); changed = true }
                    is StringSelectorSetting -> { s.step(if (right) -1 else 1); changed = true }
                    is StringSetting -> {
                        editingEcString = s
                        stringBuffer = s.value
                    }
                    is KeybindSetting -> {
                        if (right) {
                            s.value = InputConstants.UNKNOWN
                            changed = true
                        } else {
                            bindingMenuKey = false
                            bindingEcKey = s
                        }
                    }
                    is ActionSetting -> { s.invoke(); changed = true }
                }
                if (changed) ModuleManager.saveConfig()
            }
        }
    }

    fun drag(mx: Int) {
        draggingEcNum?.let { updateEcNum(it, mx, dragBarX, dragBarW) }
        draggingKitNum?.let { updateKitNum(it, mx, dragBarX, dragBarW) }
    }

    fun release() {
        if (draggingEcNum != null) {
            draggingEcNum = null
            ModuleManager.saveConfig()
        }
        if (draggingKitNum != null) {
            draggingKitNum = null
            Settings.save()
        }
    }

    fun mouseButton(button: Int): Boolean {
        val kb = bindingEcKey ?: return false
        kb.value = InputConstants.Type.MOUSE.getOrCreate(button)
        bindingEcKey = null
        ModuleManager.saveConfig()
        return true
    }

    fun key(code: Int, ctrl: Boolean): Boolean {
        if (bindingMenuKey) {
            val newCode = if (
                code == InputConstants.KEY_ESCAPE ||
                code == InputConstants.KEY_BACKSPACE ||
                code == InputConstants.KEY_DELETE
            ) 0 else code
            MenuSettings.setMenuKey(newCode)
            bindingMenuKey = false
            return true
        }
        bindingEcKey?.let { kb ->
            kb.value = if (
                code == InputConstants.KEY_ESCAPE ||
                code == InputConstants.KEY_BACKSPACE ||
                code == InputConstants.KEY_DELETE
            ) InputConstants.UNKNOWN
            else InputConstants.Type.KEYBOARD.getOrCreate(code)
            bindingEcKey = null
            ModuleManager.saveConfig()
            return true
        }
        editingEcString?.let { st ->
            when (code) {
                InputConstants.KEY_ESCAPE -> { editingEcString = null; return true }
                InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> {
                    st.value = stringBuffer
                    editingEcString = null
                    ModuleManager.saveConfig()
                    return true
                }
                InputConstants.KEY_BACKSPACE -> {
                    stringBuffer = if (ctrl) "" else stringBuffer.dropLast(1)
                    return true
                }
                else -> return false
            }
        }
        return false
    }

    fun char(cp: Int): Boolean {
        editingEcString?.let { st ->
            if (cp < 32 || cp == 127 || stringBuffer.length >= st.length) return false
            stringBuffer += cp.toChar()
            return true
        }
        return false
    }

    private fun updateEcNum(s: NumberSetting<*>, mx: Int, barX: Int, barW: Int) {
        val frac = ((mx - barX).toDouble() / barW.toDouble()).coerceIn(0.0, 1.0)
        s.setFromDouble(s.min + frac * (s.max - s.min))
    }

    private fun updateKitNum(s: Num, mx: Int, barX: Int, barW: Int) {
        val frac = ((mx - barX).toDouble() / barW.toDouble()).coerceIn(0.0, 1.0)
        val raw = s.barMin + frac * (s.barMax - s.barMin)
        val snapped = if (s.barStep > 0.0) s.barMin + Math.round((raw - s.barMin) / s.barStep) * s.barStep else raw
        s.value = snapped.coerceIn(s.min, s.max)
    }

    internal fun fit(c: Canvas, s: String, maxW: Int): String {
        if (maxW <= 4) return ""
        if (c.width(s) <= maxW) return s
        var t = s
        while (t.isNotEmpty() && c.width("$t..") > maxW) t = t.dropLast(1)
        return if (t.isEmpty()) s.take(1) else "$t.."
    }
}
