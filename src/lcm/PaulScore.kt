package com.engineerclient.lcm

import com.engineerclient.dungeon.ClearInfo

// ADM 0.3.6+ goes by the mayor alone; PaulScoreMixin overrides it at DungeonListener.getPaul, which every Paul check uses.
object PaulScore {

    enum class Mode(private val label: String) {
        AUTO("Auto"), ON("On"), OFF("Off");
        override fun toString() = label
    }

    @JvmStatic
    fun label(): String = ClearInfo.paulScore.toString()

    private val paulField by lazy {
        runCatching {
            Class.forName("com.adm.utils.skyblock.dungeon.DungeonListener").getDeclaredField("paul").apply { isAccessible = true }
        }.getOrNull()
    }

    // Read from ADM's field so the override is left out.
    @JvmStatic
    fun real(): Boolean? = runCatching { paulField?.getBoolean(null) }.getOrNull()

    @JvmStatic
    fun forced(): Boolean? = when (ClearInfo.paulScore) {
        Mode.ON -> true
        Mode.OFF -> false
        else -> null
    }
}
