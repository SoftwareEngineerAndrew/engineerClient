@file:Suppress("unused")

package adm.ec.features.impl.boss

import net.minecraft.world.entity.Entity

object LividSolver {
    @JvmField var enabled: Boolean = false
    fun hidesWrong(entity: Entity): Boolean = false
}
