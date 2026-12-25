@file:Suppress("unused")

package adm.ec.features.impl.m4

import net.minecraft.world.entity.Entity

object M4 {
    fun hidesActive(): Boolean =
        adm.ec.features.m4.HideCrowd.enabled ||
            adm.ec.features.m4.HideSpiritTags.enabled ||
            adm.ec.features.m4.M4Highlight.enabled
    fun hidesTag(entity: Entity): Boolean = adm.ec.features.m4.HideSpiritTags.shouldHide(entity)
    fun hidesMob(entity: Entity): Boolean =
        adm.ec.features.m4.HideCrowd.shouldHide(entity) || adm.ec.features.m4.M4Highlight.shouldHide(entity)
}
