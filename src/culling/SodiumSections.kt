package com.engineerclient.culling

import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer

// Only touched once Sodium's frame hook ran (CullState.sodiumHook), so Sodium is on the class path.
object SodiumSections {
    fun visible(): Int = SodiumWorldRenderer.instanceNullable()?.visibleChunkCount ?: -1
}
