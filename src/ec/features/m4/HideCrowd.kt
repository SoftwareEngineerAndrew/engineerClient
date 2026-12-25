package adm.ec.features.m4

import adm.ec.features.Category
import adm.ec.features.Module
import net.minecraft.world.entity.Entity

object HideCrowd : Module(
    name = "Hide Crowd",
    category = Category.BOSS,
    description = "Hides spectator crowd entities in the F4/M4 Thorn arena.",
) {
    init {
        M4State.ensureInstalled()
    }

    fun shouldHide(entity: Entity): Boolean {
        if (!enabled || !M4State.inF4Boss) return false
        return M4State.isCrowd(entity)
    }
}
