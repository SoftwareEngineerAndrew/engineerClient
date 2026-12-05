package com.engineerclient.render

import java.util.function.BooleanSupplier

// BadOptimizations redraws lightmap only on sky change -> Fullbright toggle must request it.
class FullbrightLightmapHook : BooleanSupplier {
    override fun getAsBoolean(): Boolean {
        val on = Visibility.fullbright()
        if (on == last) return false
        last = on
        return true
    }

    private companion object {
        var last = false
    }
}
