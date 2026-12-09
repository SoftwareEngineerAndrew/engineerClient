package io.github.aeterna.culling

import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.world.entity.EntityDimensions
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.decoration.ArmorStand
import kotlin.test.Test
import kotlin.test.assertEquals

// The LOS armor stand heights are derived from vanilla's own dimensions; they must equal the literals they replaced.
class ArmorStandHeightsTest {
    @Test
    fun derivedHeightsEqualOldLiterals() {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        assertEquals(1.975f, EntityTypes.ARMOR_STAND.dimensions.height())
        val f = ArmorStand::class.java.getDeclaredField("BABY_DIMENSIONS").apply { isAccessible = true }
        assertEquals(0.9875f, (f.get(null) as EntityDimensions).height())
    }
}
