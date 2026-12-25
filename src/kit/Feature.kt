package adm.kit

import adm.kit.menu.Canvas
import adm.kit.menu.Menu
import adm.kit.menu.MenuHost
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.properties.PropertyDelegateProvider
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

abstract class Feature(val id: String, on: Boolean = true) {
    internal val settings = LinkedHashMap<String, Setting<*>>()

    internal var onEnabledChanged: ((Boolean) -> Unit)? = null

    var enabled = on
        set(v) {
            if (field == v) return
            field = v
            onEnabledChanged?.invoke(v)
            if (field != v) return
            Bus.rebuild()
            Settings.touch()
            if (Settings.tracks(this)) Settings.save()
        }

    internal fun ecOn(lowercaseName: String): Boolean =
        adm.ec.features.ModuleManager.getModuleByName(lowercaseName)?.enabled == true

    protected inline fun <reified T : Any> on(noinline fn: (T) -> Unit) = Bus.on(this, T::class.java, fn)
    protected fun tick(fn: () -> Unit) = Bus.tick(this, fn)
    protected fun hud(fn: (GuiGraphicsExtractor) -> Unit) = Bus.hud(this, fn)
    protected fun editor(menu: Menu) { MenuHost.editors[id] = menu }

    protected fun hudElement(
        id: String,
        label: String,
        phase: HudPhase,
        x: Int,
        y: Int,
        scale: Float = 1f,
        bossPhase: BossPhase = BossPhase.ALL,
        slot: String? = null,
        enabledWhen: () -> Boolean = { true },
        stateHash: () -> Long = { 1L },
        live: ((GuiGraphicsExtractor, HudElement) -> Unit)? = null,
        bake: (Canvas, Boolean) -> Pair<Int, Int>,
    ): HudElement = HudEngine.register(
        HudElement(this, id, label, phase, x, y, scale, bossPhase, slot, enabledWhen, stateHash, bake, live)
    )

    protected fun toggle(label: String, default: Boolean = false, moveable: Boolean = false) =
        PropertyDelegateProvider<Feature, Toggle> { f, p ->
            Toggle(p.name, label, default, visible = true, moveable = moveable).also { f.settings[p.name] = it }
        }

    protected fun choice(label: String, options: List<String>, default: String = options.first()) =
        PropertyDelegateProvider<Feature, Choice> { f, p ->
            require(options.isNotEmpty() && default in options) { "invalid choice $label" }
            Choice(p.name, label, options, default, visible = true).also { f.settings[p.name] = it }
        }

    protected fun <T : Any> setting(default: T, label: String = "", visible: Boolean = false) =
        PropertyDelegateProvider<Feature, Setting<T>> { f, p ->
            Setting(p.name, label.ifEmpty { p.name }, default, visible).also { f.settings[p.name] = it }
        }

    // Direct builders for advanced/editor-only settings (visible = false by default so /adm stays minimal).
    protected fun toggleVal(id: String, label: String, default: Boolean = false, visible: Boolean = false, vararg hints: String) =
        Toggle(id, label, default, visible, hints = hints.toSet()).also { settings[id] = it }

    protected fun choiceVal(id: String, label: String, options: List<String>, default: String = options.first(), visible: Boolean = false, vararg hints: String) =
        Choice(id, label, options, default, visible, hints = hints.toSet()).also { settings[id] = it }

    protected fun numVal(
        id: String, label: String, default: Double, min: Double, max: Double, step: Double = 0.0,
        visible: Boolean = false, vararg hints: String,
        barMin: Double = min, barMax: Double = max, barStep: Double = step,
    ) = Num(id, label, default, min, max, step, visible, hints.toSet(), barMin, barMax, barStep).also { settings[id] = it }

    protected fun pickVal(
        id: String, label: String, options: List<Double>, default: Double,
        visible: Boolean = false, min: Double = 0.0, max: Double = 0.0, step: Double = 0.0, vararg hints: String,
    ) = Pick(id, label, options, default, visible, min, max, step, hints.toSet()).also { settings[id] = it }

    protected fun colourVal(id: String, label: String, default: Int, visible: Boolean = false, vararg hints: String) =
        Colour(id, label, default, visible, hints.toSet()).also { settings[id] = it }

    protected fun textVal(id: String, label: String, default: String = "", visible: Boolean = false, vararg hints: String) =
        Text(id, label, default, visible, hints.toSet()).also { settings[id] = it }
}

open class Setting<T : Any>(
    val id: String,
    val label: String,
    val default: T,
    val visible: Boolean = false,
    val options: List<String> = emptyList(),
    val moveable: Boolean = false,
    val hints: Set<String> = emptySet(),
) : ReadWriteProperty<Feature, T> {
    private val listeners = ArrayList<(T) -> Unit>()

    val text get() = label
    var shownWhen: (() -> Boolean)? = null
    val off get() = shownWhen?.invoke() == false

    var value: T = default
        set(v) {
            if (field == v) return
            val old = field
            field = v
            Settings.touch()
            changed(old)
            for (fn in listeners) fn(v)
            Settings.save()
        }

    internal fun setSilent(v: T) {
        if (value == v) return
        val old = value
        value = v
        changed(old)
    }

    fun onChange(fn: (T) -> Unit): Setting<T> {
        listeners += fn
        return this
    }

    protected open fun changed(old: T) {}
    open fun read(s: String): T? = null
    open fun write(): String = value.toString()
    fun load(s: String) { read(s)?.let { value = it } }

    override fun getValue(thisRef: Feature, property: KProperty<*>) = value
    override fun setValue(thisRef: Feature, property: KProperty<*>, value: T) { this.value = value }
}

class Toggle(
    id: String, label: String, default: Boolean, visible: Boolean = false,
    moveable: Boolean = false, hints: Set<String> = emptySet(),
) : Setting<Boolean>(id, label, default, visible, moveable = moveable, hints = hints) {
    override fun read(s: String) = s.toBooleanStrictOrNull()
}

class Choice(
    id: String, label: String, options: List<String>, default: String = options.first(),
    visible: Boolean = false, hints: Set<String> = emptySet(),
) : Setting<String>(id, label, default, visible, options = options, hints = hints) {
    private val presets = HashMap<String, Map<Setting<*>, Any>>()

    override fun read(s: String) = s.takeIf { it in options }
    fun step(by: Int) = pick(options[(options.indexOf(value) + by).mod(options.size)])
    fun preset(option: String, vararg values: Pair<Setting<*>, Any>) { presets[option] = values.toMap() }
    fun valueIn(option: String, s: Setting<*>): Any = presets[option]?.get(s) ?: s.default

    @Suppress("UNCHECKED_CAST")
    fun pick(option: String) {
        if (option !in options) return
        value = option
        if (presets.isEmpty()) return
        val chosen = presets[option].orEmpty()
        for (s in presets.values.flatMap { it.keys }.distinct()) {
            (s as Setting<Any>).value = chosen[s] ?: s.default
        }
    }
}

class Num(
    id: String, label: String, default: Double, val min: Double, val max: Double, val step: Double = 0.0,
    visible: Boolean = false, hints: Set<String> = emptySet(),
    val barMin: Double = min, val barMax: Double = max, val barStep: Double = step,
) : Setting<Double>(id, label, default, visible, hints = hints) {
    override fun read(s: String) = s.toDoubleOrNull()?.let(::snap)
    fun snap(v: Double) = tidy((if (step > 0) stepped(v, min, step) else v).coerceIn(min, max))
}

class Pick(
    id: String, label: String, val numOptions: List<Double>, default: Double,
    visible: Boolean = false, val min: Double = 0.0, val max: Double = 0.0, val step: Double = 0.0,
    hints: Set<String> = emptySet(),
) : Setting<Double>(id, label, default, visible, hints = hints) {
    override fun read(s: String) = s.toDoubleOrNull()?.let { v ->
        if (v in numOptions) v
        else if (step > 0 && v in min..max) tidy(stepped(v, min, step))
        else null
    }
    fun step(by: Int) { value = numOptions[(numOptions.indexOf(value) + by).mod(numOptions.size)] }
}

class Colour(
    id: String, label: String, default: Int, visible: Boolean = false, hints: Set<String> = emptySet(),
) : Setting<Int>(id, label, default, visible, hints = hints) {
    override fun read(s: String) = s.removePrefix("#").let { if (it.length == 6) "ff$it" else it }.toLongOrNull(16)?.toInt()
    override fun write() = value.toUInt().toString(16).padStart(8, '0')
}

class Text(
    id: String, label: String, default: String = "", visible: Boolean = false, hints: Set<String> = emptySet(),
) : Setting<String>(id, label, default, visible, hints = hints) {
    override fun read(s: String) = s
}

fun stepped(v: Double, from: Double, step: Double) = from + Math.round((v - from) / step) * step
private fun tidy(v: Double) = Math.round(v * 1e6) / 1e6
