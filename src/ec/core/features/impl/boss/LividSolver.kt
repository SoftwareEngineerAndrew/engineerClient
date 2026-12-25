@file:Suppress("unused")

package adm.ec.features.impl.boss

import net.minecraft.world.entity.Entity

object LividSolver {
    val enabled: Boolean get() = adm.ec.features.boss.LividSolver.enabled
    fun hidesWrong(entity: Entity): Boolean = adm.ec.features.boss.LividSolver.shouldHide(entity)
}
