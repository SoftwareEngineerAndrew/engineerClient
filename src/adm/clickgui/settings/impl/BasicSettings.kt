package com.adm.clickgui.settings.impl

import androidx.compose.runtime.*
import com.adm.clickgui.GuiTheme; import com.adm.clickgui.settings.RenderableSetting; import com.adm.clickgui.settings.Saving; import com.adm.clickgui.settings.Setting; import com.adm.clickgui.settings.SettingState
import com.adm.clickgui.ui.*; import com.adm.events.core.SubscribeWhile; import com.adm.features.Module; import com.adm.utils.Colors; import com.adm.utils.capitalizeFirst
import com.adm.utils.render.*; import com.adm.utils.ui.animations.Easing; import com.adm.utils.ui.compose.*
import com.google.gson.Gson; import com.google.gson.JsonElement; import com.google.gson.JsonPrimitive; import com.google.gson.reflect.TypeToken
import com.mojang.blaze3d.platform.InputConstants; import net.minecraft.client.input.MouseButtonEvent; import net.minecraft.resources.Identifier
import org.lwjgl.sdl.SDLMouse; import java.lang.reflect.Type; import kotlin.math.*; import kotlin.reflect.KProperty

class ActionSetting(name: String, desc: String, override val default: () -> Unit = {}) : RenderableSetting<() -> Unit>(name, desc) {
    override var value: () -> Unit = default; var action: () -> Unit by this::value
    @Composable override fun Content() { Box { Button(name, GuiTheme.ROW_WIDTH - 6, GuiTheme.SETTING_HEIGHT - 2) { action() }.offset({ 3 }, { 1 }) }.size(GuiTheme.ROW_WIDTH, GuiTheme.SETTING_HEIGHT).tooltip(description) }
}

open class BooleanSetting(name: String, override val default: Boolean = false, desc: String) : RenderableSetting<Boolean>(name, desc), Saving {
    @JvmField var raw: Boolean = default
    private var stored: Boolean by SettingState(default)
    override open var value: Boolean get() = if (UiHost.composing == 0) raw else stored; set(v) { if (raw == v && stored == v) return; raw = v; stored = v; SubscribeWhile.changed() }
    var enabled: Boolean by this::value
    override operator fun getValue(thisRef: Module, property: KProperty<*>): Boolean = if (UiHost.composing == 0) raw else stored
    @Composable override fun Content() { SettingRow { Switch(enabled, onClick = { enabled = !enabled }) } }
    override fun write(gson: Gson): JsonElement = JsonPrimitive(enabled); override fun read(element: JsonElement, gson: Gson) { enabled = element.asBoolean }
}

class DropdownSetting(name: String, override val default: Boolean = false, desc: String) : RenderableSetting<Boolean>(name, desc) {
    private var label = name; override val shownName: String get() = label
    constructor(name: String, default: Boolean = false, desc: String, label: String) : this(name, default, desc) { this.label = label }
    override var value: Boolean by SettingState(default); private var enabled: Boolean by this::value
    @Composable override fun Content() { SettingRow(GuiTheme.DROPDOWN_HEIGHT) { hovered -> val turn = animateProgress(enabled, 200, Easing.EASE_IN_OUT); val t = { enabled = !enabled }; Icon(CHEVRON, 13, hovered = hovered, rotation = { turn.value * (PI / 2).toFloat() }, onRightClick = t, onClick = t) } }
    private companion object { val CHEVRON: Identifier = Identifier.fromNamespaceAndPath("engineerclient", "textures/chevron.png") }
}

class KeybindSetting(name: String, override val default: InputConstants.Key, desc: String) : RenderableSetting<InputConstants.Key>(name, desc), Saving {
    constructor(name: String, defaultKeyCode: Int, desc: String = "") : this(name, InputConstants.Type.KEYBOARD.getOrCreate(defaultKeyCode), desc)
    override var value: InputConstants.Key = default; val boundKey: InputConstants.Key get() = value; var onPress: (() -> Unit)? = null
    private var namedKey: InputConstants.Key? = null; private var keyName = ""
    private val boundName: String get() { val k = value; if (k !== namedKey) { namedKey = k; keyName = k.displayName.string }; return keyName }
    fun onPress(block: () -> Unit): KeybindSetting { onPress = block; return this }
    @Composable override fun Content() {
        var listening by remember { mutableStateOf(false) }
        SettingRow {
            Pill({ boundName }, color = { if (listening) Colors.MINECRAFT_YELLOW.rgba else Colors.WHITE.rgba }).pointerInput { e ->
                when { listening -> { value = InputConstants.Type.MOUSE.getOrCreate(e.button()); listening = false }; e.button() == InputConstants.MOUSE_BUTTON_LEFT -> listening = true; else -> return@pointerInput e.button() == InputConstants.MOUSE_BUTTON_RIGHT }; true
            }.onKey { e ->
                if (!listening) return@onKey false
                when (e.key) { InputConstants.KEY_ESCAPE, InputConstants.KEY_BACKSPACE -> value = InputConstants.UNKNOWN; InputConstants.KEY_RETURN -> Unit; else -> value = InputConstants.getKey(e) }
                listening = false; true
            }.onFocusChanged { if (!it) listening = false }
        }
    }
    override fun write(gson: Gson): JsonElement = JsonPrimitive(value.name); override fun read(element: JsonElement, gson: Gson) { value = element.asString?.let(InputConstants::getKey) ?: return }
    companion object {
        fun InputConstants.Key.isDown(): Boolean = this != InputConstants.UNKNOWN && when (type) {
            InputConstants.Type.KEYBOARD -> InputConstants.isKeyDown(value); InputConstants.Type.MOUSE -> SDLMouse.SDL_GetMouseState(null, null) and (1 shl (value - 1)) != 0
        }
    }
}

class ListSetting<E, T : MutableCollection<E>>(name: String, override val default: T, private val type: Type) : Setting<T>(name, description = ""), Saving {
    override var value: T = default; override fun write(gson: Gson): JsonElement = gson.toJsonTree(value)
    override fun read(element: JsonElement, gson: Gson) { element.asJsonArray?.let { val temp = gson.fromJson<T>(it, type); value.clear(); value.addAll(temp) } }
}
inline fun <reified E : Any, reified T : MutableCollection<E>> ListSetting(name: String, default: T) = ListSetting(name, default, object : TypeToken<T>() {}.type)

class MapSetting<K : Any, V : Any, T : MutableMap<K, V>>(name: String, override val default: T, private val type: Type) : Setting<T>(name, description = ""), Saving {
    override var value: T = default; override fun write(gson: Gson): JsonElement = gson.toJsonTree(value)
    override fun read(element: JsonElement, gson: Gson) { val temp = gson.fromJson<Map<K, V>>(element, type); value.clear(); value.putAll(temp) }
}
inline fun <reified K : Any, reified V : Any, reified T : MutableMap<K, V>> MapSetting(name: String, default: T) = MapSetting(name, default, object : TypeToken<T>() {}.type)

@Suppress("UNCHECKED_CAST")
class NumberSetting<E>(name: String, override val default: E = 1.0 as E, range: ClosedFloatingPointRange<Double>, increment: Number = 1, desc: String, private val unit: String = "") :
    RenderableSetting<E>(name, desc), Saving where E : Number, E : Comparable<E> {
    constructor(name: String, default: E, range: IntRange, increment: Number = 1, desc: String, unit: String = "") : this(name, default, range.first.toDouble()..range.last.toDouble(), increment, desc, unit)
    private val kind = when (default) { is Int -> 0; is Long -> 1; is Float -> 2; else -> 3 }
    private val step = increment.toDouble(); private val low = range.start; private val high = range.endInclusive
    private var stored by SettingState(default); var display: String = format(default); private set
    override var value: E get() = stored; set(value) { stored = typed((round(value.toDouble() / step) * step).coerceIn(low, high)); display = format(stored) }
    init { value = default }
    var percent: Float get() = ((value.toDouble() - low) / (high - low)).toFloat(); set(percent) { value = typed(low + percent.coerceIn(0f, 1f) * (high - low)) }
    fun nudge(steps: Int) { value = typed((value.toDouble() + steps * step).coerceIn(low, high)) }
    private fun typed(n: Double): E = when (kind) { 0 -> n.roundToInt(); 1 -> n.roundToLong(); 2 -> n.toFloat(); else -> n } as E
    private fun format(value: E): String { val n = value.toDouble(); return if (n % 1.0 == 0.0) "${n.toInt()}$unit" else "${(n * 100).roundToInt() / 100.0}$unit" }
    @Composable override fun Content() {
        Column { SettingRow(height = 15) { Text({ display }) }.clickable {}; Slider(percent, { percent = it }).size(GuiTheme.INNER_WIDTH, 11).offset({ GuiTheme.PADDING }) }
            .onKey { e -> when (e.key) { InputConstants.KEY_RIGHT, InputConstants.KEY_EQUALS -> nudge(1); InputConstants.KEY_LEFT, InputConstants.KEY_MINUS -> nudge(-1); else -> return@onKey false }; true }
    }
    override fun write(gson: Gson): JsonElement = JsonPrimitive(value); override fun read(element: JsonElement, gson: Gson) { element.asNumber?.let { value = typed(it.toDouble()) } }
}

@Composable private fun Slider(value: Float, onValueChange: (Float) -> Unit): UiNode {
    val pointer = remember { InteractionSource() }; var held by remember { mutableStateOf(false) }; val fill = remember { Animatable(value) }
    SideEffect { if (held) fill.snapTo(value) else fill.animateTo(value, 200) }
    val grow = animateProgress { held || pointer.hovered }; val seek: UiNode.(MouseButtonEvent) -> Unit = { e -> onValueChange(((e.x() - x) / width).toFloat().coerceIn(0f, 1f)) }
    return Canvas { g ->
        val top = y + (height - 6) / 2; val bottom = top + 6; g.roundedRect(x, top, right, bottom, GuiTheme.surface.rgba, TRACK_CORNERS)
        val filled = (fill.value * width).roundToInt(); if (filled > 0) g.roundedRectClipped(x, top, right, bottom, x, top, x + filled, bottom, GuiTheme.accent.rgba, TRACK_CORNERS)
        g.circle(x + filled, top + 3, 4f + 1.5f * grow.value, Colors.WHITE.rgba)
    }.hoverable(pointer).pointerInput(onDrag = { held = true; seek(it) }, onRelease = { held = false }) { e -> (e.button() == InputConstants.MOUSE_BUTTON_LEFT).also { if (it) seek(e) } }.onFocusChanged { if (!it) held = false }
}
private val TRACK_CORNERS = Corners(3f)

private val enumLabels = object : ClassValue<Array<String?>>() { override fun computeValue(type: Class<*>): Array<String?> = arrayOfNulls(type.enumConstants?.size ?: 0) }
private fun spell(c: Enum<*>) = c.toString().let { if (it != c.name) it else c.name.split('_').joinToString(" ") { w -> w.lowercase().capitalizeFirst() } }
val Enum<*>.label: String get() { val t = javaClass; val known = enumLabels.get(if (t.isEnum) t else t.superclass); return if (ordinal >= known.size) spell(this) else known[ordinal] ?: spell(this).also { known[ordinal] = it } }

class SelectorSetting<E : Enum<E>>(name: String, override val default: E, desc: String, val options: List<E> = default.declaringJavaClass.enumConstants.asList()) :
    RenderableSetting<E>(name, desc), Saving {
    override var value: E by SettingState(default)
    fun cycle() { val next = options.indexOf(value) + 1; value = options[if (next >= options.size) 0 else next] }
    @Composable override fun Content() {
        var open by remember { mutableStateOf(false) }; OnDismiss { open = false }
        Column {
            SettingRow { Pill(value.label, onClick = { open = !open }, onRightClick = ::cycle) }
            AnimatedVisibility(open) {
                Column {
                    Gap(1)
                    Column { for (i in options.indices) Choice(options[i], i == options.lastIndex) { value = options[i]; open = false } }.width(LIST_WIDTH).offset({ 4 }).drawBehind { g -> g.roundedRect(x, y, right, bottom, GuiTheme.surface.rgba, GuiTheme.RADIUS) }
                    Gap(4)
                }.width(GuiTheme.ROW_WIDTH)
            }
        }
    }
    @Composable private fun Choice(option: E, last: Boolean, onPick: () -> Unit): UiNode = Box().size(LIST_WIDTH, 16).clickable(onClick = onPick).drawBehind { g ->
        if (!last) g.fill(x + 10, bottom, right - 10, bottom + 1, Colors.MINECRAFT_DARK_GRAY.rgba)
        if (Pointer.isOver(x, y, width, height)) g.roundedOutline(x, y, right, bottom + 1, GuiTheme.accent.rgba, 1.5f, GuiTheme.RADIUS)
        g.textCentered(option.label, x, y, right, bottom)
    }
    override fun write(gson: Gson): JsonElement = JsonPrimitive(value.name)
    override fun read(element: JsonElement, gson: Gson) { val saved = element.asString ?: return; value = options.firstOrNull { it.name == saved } ?: options.firstOrNull { it.label.equals(saved, ignoreCase = true) } ?: return }
    private companion object { const val LIST_WIDTH = GuiTheme.ROW_WIDTH - 8 }
}

class StringSetting(name: String, override val default: String = "", val length: Int = 32, desc: String, private val placeholder: String) : RenderableSetting<String>(name, desc), Saving {
    private var text by SettingState(default)
    override var value: String get() = text; set(value) { if (value.length <= length) text = value }
    @Composable override fun Content() { Column { SettingRow(height = 14); TextBox(value, { value = it }, placeholder, length).size(GuiTheme.INNER_WIDTH, 20).offset({ GuiTheme.PADDING }) } }
    override fun write(gson: Gson): JsonElement = JsonPrimitive(value); override fun read(element: JsonElement, gson: Gson) { element.asString?.let { value = it } }
}
