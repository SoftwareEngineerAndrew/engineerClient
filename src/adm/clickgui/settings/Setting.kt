package com.adm.clickgui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import com.adm.features.Module
import com.adm.utils.ui.compose.UiHost
import kotlin.properties.PropertyDelegateProvider
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

abstract class Setting<T>(
    val name: String,
    var description: String
) : ReadWriteProperty<Module, T>, PropertyDelegateProvider<Module, ReadWriteProperty<Module, T>> {

    abstract val default: T
    abstract var value: T

    fun reset() {
        value = default
    }

    override operator fun provideDelegate(thisRef: Module, property: KProperty<*>): ReadWriteProperty<Module, T> =
        thisRef.registerSetting(this)

    override operator fun getValue(thisRef: Module, property: KProperty<*>): T = value

    override operator fun setValue(thisRef: Module, property: KProperty<*>, value: T) {
        this.value = value
    }
}

// game code reads plain field (no snapshot lookup); only composition reads state -> GUI still recomposes.
// onChange runs only when the value really changes (equals), never on an equal write.
class SettingState<T>(initial: T, private val onChange: (() -> Unit)? = null) : ReadWriteProperty<Any?, T> {
    @Volatile
    private var plain = initial
    private val state = mutableStateOf(initial)

    override fun getValue(thisRef: Any?, property: KProperty<*>): T = if (UiHost.composing > 0) state.value else plain

    override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
        val changed = plain != value
        plain = value
        state.value = value
        if (changed) onChange?.invoke()
    }
}

// Every setting type reports a real value change here: it bumps HudVersions.settings (part of every Engineer HUD layer key,
// so a HUD that draws a setting redraws once, in the first HUD pass after the write) and re-runs SubscribeWhile's gates.
fun settingChanged() = com.adm.events.core.SubscribeWhile.changed()

abstract class RenderableSetting<T>(name: String, description: String) : Setting<T>(name, description) {
    var hidden: Boolean = false
    // Red name: an opt-in (default off) toggle that changes what the server can see (click-through, very minor packet
    // adjustments). Everything else in the performance / visual modules must be server-invisible (AGENTS.md).
    var red: Boolean = false
    open val shownName: String get() = name
    var visibilityDependency: (() -> Boolean)? = null

    val isVisible: Boolean
        get() = !hidden && visibilityDependency?.invoke() != false

    fun hide(): Setting<T> {
        hidden = true
        return this
    }

    @Composable
    abstract fun Content()

    companion object {
        fun <K : RenderableSetting<*>> K.withDependency(dependency: () -> Boolean): K {
            visibilityDependency = dependency
            return this
        }

        fun <K : RenderableSetting<*>> K.red(): K {
            red = true
            return this
        }
    }
}