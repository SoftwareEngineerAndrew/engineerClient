package adm.ec.settings.impl

import adm.ec.AdmMod
import adm.ec.events.core.SubscribeWhile
import adm.ec.settings.RenderableSetting
import adm.ec.settings.Saving
import adm.ec.utils.Color
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.reflect.TypeToken
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.GuiGraphicsExtractor
import java.lang.reflect.Type

private val gson = Gson()

open class BooleanSetting(
    name: String,
    override val default: Boolean = false,
    hidden: Boolean = false,
    desc: String = "",
) : RenderableSetting<Boolean>(name, hidden, desc), Saving {

    constructor(name: String, default: Boolean, desc: String) : this(name, default, false, desc)

    @JvmField
    var raw: Boolean = default

    @JvmField
    var abOverride: Int = AB_NONE

    var enabled: Boolean
        get() = value
        set(v) { value = v }

    override var value: Boolean
        get() = if (abOverride != AB_NONE) abOverride != 0 else raw
        set(v) {
            if (raw == v) return
            raw = v
            onChangeListeners.forEach { it(v) }
            SubscribeWhile.changed()
        }

    companion object {
        @JvmField
        val AB_NONE: Int = -1
    }

    private val onChangeListeners = ArrayList<(Boolean) -> Unit>()

    fun onChange(listener: (Boolean) -> Unit): BooleanSetting {
        onChangeListeners += listener
        return this
    }

    fun toggle(): Boolean {
        value = !value
        return value
    }

    override fun write(): JsonElement = JsonPrimitive(value)
    override fun read(element: JsonElement) {
        if (!element.isJsonPrimitive) return
        val p = element.asJsonPrimitive
        when {
            p.isBoolean -> value = p.asBoolean
            p.isString -> when (p.asString.trim().lowercase()) {
                "true" -> value = true
                "false" -> value = false
            }
        }
    }
}

open class NumberSetting<T>(
    name: String,
    override val default: T,
    val min: Double,
    val max: Double,
    val increment: Double = 1.0,
    val unit: String = "",
    hidden: Boolean = false,
    desc: String = "",
) : RenderableSetting<T>(name, hidden, desc), Saving where T : Number, T : Comparable<T> {

    constructor(
        name: String,
        default: T,
        range: ClosedRange<T>,
        increment: T,
        desc: String = "",
        unit: String = "",
        hidden: Boolean = false,
    ) : this(
        name = name,
        default = default,
        min = range.start.toDouble(),
        max = range.endInclusive.toDouble(),
        increment = increment.toDouble(),
        unit = unit,
        hidden = hidden,
        desc = desc,
    )

    companion object {
        @Suppress("UNCHECKED_CAST")
        @JvmName("floatDoubleRange")
        operator fun invoke(
            name: String,
            default: Float,
            range: ClosedFloatingPointRange<Double>,
            increment: Double,
            desc: String = "",
            unit: String = "",
            hidden: Boolean = false,
        ): NumberSetting<Float> = NumberSetting(name, default, range.start, range.endInclusive, increment, unit, hidden, desc)

        @JvmName("floatDoubleRangeFloatInc")
        operator fun invoke(
            name: String,
            default: Float,
            range: ClosedFloatingPointRange<Double>,
            increment: Float,
            desc: String = "",
            unit: String = "",
            hidden: Boolean = false,
        ): NumberSetting<Float> = NumberSetting(name, default, range.start, range.endInclusive, increment.toDouble(), unit, hidden, desc)

        @JvmName("floatIntRangeFloatInc")
        operator fun invoke(
            name: String,
            default: Float,
            range: IntRange,
            increment: Float,
            desc: String = "",
            unit: String = "",
            hidden: Boolean = false,
        ): NumberSetting<Float> = NumberSetting(name, default, range.first.toDouble(), range.last.toDouble(), increment.toDouble(), unit, hidden, desc)

        @JvmName("doubleIntRange")
        operator fun invoke(
            name: String,
            default: Double,
            range: IntRange,
            increment: Double,
            desc: String = "",
            unit: String = "",
            hidden: Boolean = false,
        ): NumberSetting<Double> = NumberSetting(name, default, range.first.toDouble(), range.last.toDouble(), increment, unit, hidden, desc)

        @JvmName("intFloatInc")
        operator fun invoke(
            name: String,
            default: Int,
            range: IntRange,
            increment: Int,
            desc: String = "",
            unit: String = "",
            hidden: Boolean = false,
        ): NumberSetting<Int> = NumberSetting(name, default, range.first.toDouble(), range.last.toDouble(), increment.toDouble(), unit, hidden, desc)

        @JvmName("floatIntRange")
        operator fun invoke(
            name: String,
            default: Float,
            range: IntRange,
            increment: Double,
            desc: String = "",
            unit: String = "",
            hidden: Boolean = false,
        ): NumberSetting<Float> = NumberSetting(name, default, range.first.toDouble(), range.last.toDouble(), increment, unit, hidden, desc)
    }

    override var value: T = default
        set(v) {
            val snapped = coerce(v.toDouble())
            if (field == snapped) return
            field = snapped
            SubscribeWhile.changed()
        }

    val valueDouble: Double get() = value.toDouble()
    val percent: Double get() = if (max > min) ((valueDouble - min) / (max - min)).coerceIn(0.0, 1.0) else 0.0
    val display: String get() = value.toString() + unit

    @Suppress("UNCHECKED_CAST")
    fun coerce(raw: Double): T {
        val clamped = raw.coerceIn(min, max)
        val stepped = if (increment > 0.0) {
            min + Math.round((clamped - min) / increment) * increment
        } else {
            clamped
        }
        val finalD = stepped.coerceIn(min, max)
        return when (default) {
            is Int -> Math.round(finalD).toInt() as T
            is Long -> Math.round(finalD) as T
            is Float -> finalD.toFloat() as T
            is Short -> Math.round(finalD).toInt().toShort() as T
            is Byte -> Math.round(finalD).toInt().toByte() as T
            else -> (Math.round(finalD * 1e6) / 1e6) as T
        }
    }

    fun setFromDouble(d: Double) {
        value = coerce(d)
    }

    override fun write(): JsonElement = JsonPrimitive(value)
    override fun read(element: JsonElement) {
        if (element.isJsonPrimitive && element.asJsonPrimitive.isNumber) {
            value = coerce(element.asDouble)
        }
    }
}

class SelectorSetting<T : Enum<T>>(
    name: String,
    override val default: T,
    val options: List<T>,
    hidden: Boolean = false,
    desc: String = "",
) : RenderableSetting<T>(name, hidden, desc), Saving {

    constructor(
        name: String,
        default: T,
        desc: String = "",
        hidden: Boolean = false,
    ) : this(
        name = name,
        default = default,
        options = default.javaClass.enumConstants.toList(),
        hidden = hidden,
        desc = desc,
    )

    override var value: T = default
        set(v) {
            if (field == v) return
            field = v
            SubscribeWhile.changed()
        }

    var index: Int
        get() = options.indexOf(value).coerceAtLeast(0)
        set(i) {
            if (options.isNotEmpty()) value = options[i.mod(options.size)]
        }

    fun step(delta: Int = 1) {
        if (options.isNotEmpty()) value = options[(index + delta).mod(options.size)]
    }

    val selectedName: String get() = value.name

    override fun write(): JsonElement = JsonPrimitive(value.name)
    override fun read(element: JsonElement) {
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) return
        val s = element.asString
        val norm = s.lowercase().filter(Char::isLetterOrDigit)
        val singular = norm.removeSuffix("s")
        val match = options.firstOrNull { it.name.equals(s, ignoreCase = true) }
            ?: options.firstOrNull { it.toString().equals(s, ignoreCase = true) }
            ?: options.firstOrNull { it.name.lowercase().filter(Char::isLetterOrDigit) == norm }
            ?: options.firstOrNull { it.toString().lowercase().filter(Char::isLetterOrDigit) == norm }
            ?: options.firstOrNull {
                val optNorm = it.name.lowercase().filter(Char::isLetterOrDigit)
                optNorm == singular || optNorm.removeSuffix("s") == norm
            }
        match?.let { value = it }
    }
}

open class StringSelectorSetting(
    name: String,
    override val default: String,
    val options: List<String>,
    hidden: Boolean = false,
    desc: String = "",
) : RenderableSetting<String>(name, hidden, desc), Saving {

    override var value: String = default
        set(v) {
            if (v !in options || field == v) return
            field = v
            SubscribeWhile.changed()
        }

    var index: Int
        get() = options.indexOf(value).coerceAtLeast(0)
        set(i) {
            if (options.isNotEmpty()) value = options[i.mod(options.size)]
        }

    fun step(delta: Int = 1) {
        if (options.isNotEmpty()) value = options[(index + delta).mod(options.size)]
    }

    override fun write(): JsonElement = JsonPrimitive(value)
    override fun read(element: JsonElement) {
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) return
        val s = element.asString
        val norm = s.lowercase().filter(Char::isLetterOrDigit)
        val match = options.firstOrNull { it == s }
            ?: options.firstOrNull { it.equals(s, ignoreCase = true) }
            ?: options.firstOrNull { it.lowercase().filter(Char::isLetterOrDigit) == norm }
        match?.let { value = it }
    }
}

open class ColorSetting(
    name: String,
    override val default: Color,
    val allowAlpha: Boolean = false,
    hidden: Boolean = false,
    desc: String = "",
) : RenderableSetting<Color>(name, hidden, desc), Saving {

    override var value: Color = default
        set(v) {
            if (field == v) return
            field = if (allowAlpha) v else v.withAlpha(1f)
            SubscribeWhile.changed()
        }

    override fun write(): JsonElement = JsonPrimitive(value.hex)
    override fun read(element: JsonElement) {
        if (!element.isJsonPrimitive) return
        val p = element.asJsonPrimitive
        value = if (p.isString) Color(p.asString) else Color(p.asInt)
    }
}

open class StringSetting(
    name: String,
    override val default: String = "",
    val length: Int = 64,
    var placeholder: String = "",
    hidden: Boolean = false,
    desc: String = "",
) : RenderableSetting<String>(name, hidden, desc), Saving {

    override var value: String = default.take(length)
        set(v) {
            val trimmed = v.take(length)
            if (field == trimmed) return
            field = trimmed
            SubscribeWhile.changed()
        }

    override fun write(): JsonElement = JsonPrimitive(value)
    override fun read(element: JsonElement) {
        if (element.isJsonPrimitive && element.asJsonPrimitive.isString) value = element.asString
    }
}

class KeybindSetting(
    name: String,
    override val default: InputConstants.Key,
    desc: String = "",
    hidden: Boolean = false,
) : RenderableSetting<InputConstants.Key>(name, hidden, desc), Saving {

    constructor(
        name: String,
        defaultKeyCode: Int,
        desc: String = "",
        hidden: Boolean = false,
    ) : this(
        name = name,
        default = if (defaultKeyCode == InputConstants.UNKNOWN.value) InputConstants.UNKNOWN else InputConstants.Type.KEYBOARD.getOrCreate(defaultKeyCode),
        desc = desc,
        hidden = hidden,
    )

    override var value: InputConstants.Key = default

    private var onPressFn: (() -> Unit)? = null

    fun onPress(fn: () -> Unit): KeybindSetting {
        onPressFn = fn
        return this
    }

    fun triggerPress() {
        onPressFn?.invoke()
    }

    fun isPressed(): Boolean {
        val code = value.value
        if (code == InputConstants.UNKNOWN.value) return false
        return runCatching { InputConstants.isKeyDown(code) }.getOrDefault(false)
    }

    fun isDown(): Boolean = isPressed()

    override fun write(): JsonElement = JsonPrimitive(value.name)
    override fun read(element: JsonElement) {
        if (!element.isJsonPrimitive) return
        val s = element.asString
        value = runCatching { InputConstants.getKey(s) }.getOrDefault(default)
    }

    companion object {
        fun KeybindSetting.isDown(): Boolean = isPressed()
    }
}

fun InputConstants.Key.isDown(): Boolean {
    val code = value
    if (code == InputConstants.UNKNOWN.value) return false
    return runCatching { InputConstants.isKeyDown(code) }.getOrDefault(false)
}

class HudElement(
    var x: Int = 10,
    var y: Int = 10,
    var scale: Float = 1f,
    var enabled: Boolean = true,
    val render: HudElement.(GuiGraphicsExtractor, Boolean) -> Pair<Int, Int> = { _, _ -> 0 to 0 },
) {
    var width: Int = 0
    var height: Int = 0
    var phases: Int = 0
    var laidX: Int = x
    var laidY: Int = y
    val defaultX: Int = x
    val defaultY: Int = y
    val defaultScale: Float = scale

    fun draw(graphics: GuiGraphicsExtractor, example: Boolean = false): Pair<Int, Int> {
        val dim = render(this, graphics, example)
        width = dim.first
        height = dim.second
        return dim
    }

    fun reset() {
        x = defaultX
        y = defaultY
        scale = defaultScale
    }
}

inline fun GuiGraphicsExtractor.drawAtHud(element: HudElement, block: GuiGraphicsExtractor.() -> Unit) {
    pose().pushMatrix()
    pose().translate(element.x.toFloat(), element.y.toFloat())
    pose().scale(element.scale, element.scale)
    try {
        block()
    } finally {
        pose().popMatrix()
    }
}

class HUDSetting(
    name: String,
    override val default: HudElement,
    val toggleable: Boolean = true,
    desc: String = "",
    hidden: Boolean = false,
) : RenderableSetting<HudElement>(name, hidden, desc), Saving {

    override var value: HudElement = default
    val hud: HudElement get() = value
    @JvmField internal var ownerModule: adm.ec.features.Module? = null

    var stateHash: (() -> Long)? = null
        private set

    var activeWhen: (() -> Boolean)? = null
        private set

    var hudPhase: adm.kit.HudPhase = adm.kit.HudPhase.BOTH
        private set

    fun withStateHash(fn: () -> Long): HUDSetting {
        stateHash = fn
        return this
    }

    fun withStateHash(hash: com.engineerclient.hud.StateHash): HUDSetting {
        stateHash = { hash.hash() }
        return this
    }

    fun withActiveWhen(fn: () -> Boolean): HUDSetting {
        activeWhen = fn
        return this
    }

    fun withPhase(phase: adm.kit.HudPhase): HUDSetting {
        hudPhase = phase
        return this
    }

    override fun write(): JsonElement = JsonObject().apply {
        addProperty("x", value.x)
        addProperty("y", value.y)
        addProperty("scale", value.scale)
        addProperty("enabled", value.enabled)
    }

    override fun read(element: JsonElement) {
        val o = element.takeIf { it.isJsonObject }?.asJsonObject ?: return
        o.get("x")?.takeIf { it.isJsonPrimitive }?.let { value.x = it.asInt }
        o.get("y")?.takeIf { it.isJsonPrimitive }?.let { value.y = it.asInt }
        o.get("scale")?.takeIf { it.isJsonPrimitive }?.let { value.scale = it.asFloat.coerceIn(0.25f, 6f) }
        o.get("enabled")?.takeIf { it.isJsonPrimitive }?.let { value.enabled = it.asBoolean }
    }
}

class ActionSetting(
    name: String,
    desc: String = "",
    hidden: Boolean = false,
    val action: () -> Unit,
) : RenderableSetting<() -> Unit>(name, hidden, desc) {
    override val default: () -> Unit = action
    override var value: () -> Unit = action

    fun invoke() {
        runCatching { action() }.onFailure { AdmMod.logger.error("ActionSetting '{}' failed", name, it) }
    }
}

class DropdownSetting(
    name: String,
    override val default: Boolean = false,
    hidden: Boolean = false,
    desc: String = "",
) : RenderableSetting<Boolean>(name, hidden, desc), Saving {

    override var value: Boolean = default
        set(v) {
            if (field == v) return
            field = v
            SubscribeWhile.changed()
        }

    var extended: Boolean
        get() = value
        set(v) { value = v }

    val children: MutableList<adm.ec.settings.Setting<*>> = ArrayList()

    fun toggle(): Boolean {
        value = !value
        return value
    }

    override fun write(): JsonElement = JsonPrimitive(value)
    override fun read(element: JsonElement) {
        if (!element.isJsonPrimitive) return
        val p = element.asJsonPrimitive
        when {
            p.isBoolean -> value = p.asBoolean
            p.isString -> when (p.asString.trim().lowercase()) {
                "true" -> value = true
                "false" -> value = false
            }
        }
    }
}

class ListSetting<T>(
    name: String,
    override val default: MutableList<T> = mutableListOf(),
    private val elementType: Type? = null,
    hidden: Boolean = false,
    desc: String = "",
) : RenderableSetting<MutableList<T>>(name, hidden, desc), Saving {

    override var value: MutableList<T> = default.toMutableList()

    override fun write(): JsonElement = gson.toJsonTree(value)

    @Suppress("UNCHECKED_CAST")
    override fun read(element: JsonElement) {
        if (!element.isJsonArray) return
        val arr = element.asJsonArray
        val type = elementType ?: object : TypeToken<MutableList<T>>() {}.type
        val parsed = runCatching { gson.fromJson<MutableList<T>>(arr, type) }.getOrNull() ?: return
        value = parsed
    }
}

class MapSetting<K, V>(
    name: String,
    override val default: MutableMap<K, V> = mutableMapOf(),
    private val mapType: Type? = null,
    hidden: Boolean = false,
    desc: String = "",
) : RenderableSetting<MutableMap<K, V>>(name, hidden, desc), Saving {

    override var value: MutableMap<K, V> = default.toMutableMap()

    override fun write(): JsonElement = gson.toJsonTree(value)

    override fun read(element: JsonElement) {
        if (!element.isJsonObject) return
        val type = mapType ?: object : TypeToken<MutableMap<K, V>>() {}.type
        val parsed = runCatching { gson.fromJson<MutableMap<K, V>>(element, type) }.getOrNull() ?: return
        value = parsed
    }
}
