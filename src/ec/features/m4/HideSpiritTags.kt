package adm.ec.features.m4

import adm.ec.features.Category
import adm.ec.features.Module
import net.minecraft.world.entity.Entity

object HideSpiritTags : Module(
    name = "Hide Spirit Tags",
    category = Category.BOSS,
    description = "Hides floating nametag armor stands on spirit mobs in F4/M4.",
) {
    init {
        M4State.ensureInstalled()
    }

    fun shouldHide(entity: Entity): Boolean {
        if (!enabled || !M4State.inF4Boss) return false
        return M4State.isSpiritTag(entity)
    }
}
