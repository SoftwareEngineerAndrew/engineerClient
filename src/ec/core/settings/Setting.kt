package adm.ec.settings

import adm.ec.events.core.SubscribeWhile
import adm.ec.features.Module
import com.google.gson.JsonElement
import kotlin.properties.PropertyDelegateProvider
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

interface Saving {
    fun write(): JsonElement
    fun read(element: JsonElement)
}

abstract class Setting<T>(
    val name: String,
    var hidden: Boolean = false,
    val description: String = "",
) : ReadWriteProperty<Module, T>, PropertyDelegateProvider<Module, Setting<T>> {

    abstract val default: T
    abstract var value: T

    open val isVisible: Boolean get() = !hidden

    open fun reset() {
        value = default
    }

    override fun getValue(thisRef: Module, property: KProperty<*>): T = value

    override fun setValue(thisRef: Module, property: KProperty<*>, value: T) {
        if (this.value == value) return
        this.value = value
        onValueChanged(value)
        SubscribeWhile.changed()
    }

    protected open fun onValueChanged(newValue: T) {}

    override fun provideDelegate(thisRef: Module, property: KProperty<*>): Setting<T> {
        thisRef.registerSetting(this)
        return this
    }
}

abstract class RenderableSetting<T>(
    name: String,
    hidden: Boolean = false,
    description: String = "",
) : Setting<T>(name, hidden, description) {

    var dependency: (() -> Boolean)? = null
        protected set

    var labelColor: Int? = null
        protected set

    override val isVisible: Boolean
        get() = !hidden && (dependency?.invoke() ?: true)

    fun hide(): RenderableSetting<T> {
        hidden = true
        return this
    }

    companion object {
        fun <S : RenderableSetting<*>> S.withDependency(predicate: () -> Boolean): S {
            this.dependency = predicate
            return this
        }

        fun <S : RenderableSetting<*>> S.red(): S {
            this.labelColor = 0xFFFF5555.toInt()
            return this
        }
    }
}

@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class AlwaysActive
