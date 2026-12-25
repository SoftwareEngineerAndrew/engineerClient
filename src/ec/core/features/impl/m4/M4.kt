@file:Suppress("unused")

package adm.ec.features.impl.m4

import net.minecraft.world.entity.Entity

object M4 {
    fun hidesActive(): Boolean = false
    fun hidesTag(entity: Entity): Boolean = false
    fun hidesMob(entity: Entity): Boolean = false
}
