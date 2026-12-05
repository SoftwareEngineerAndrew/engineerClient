package com.engineerclient.misc

import com.adm.features.impl.dungeon.LeapMenu

// ADM Leap Menu's private getScale() via reflection; 1 if unreadable.
object LeapScale {
    private val scaleGetter by lazy {
        runCatching { LeapMenu::class.java.getDeclaredMethod("getScale").apply { isAccessible = true } }.getOrNull()
    }

    fun get(): Float =
        runCatching { scaleGetter?.invoke(LeapMenu) as? Float }.getOrNull() ?: 1f
}
