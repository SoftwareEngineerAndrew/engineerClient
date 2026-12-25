@file:Suppress("unused")

package adm.ec.features.impl.dungeon

import net.minecraft.world.entity.Entity

object Mimic {
    object Tw {
        @JvmField var events: Boolean = true
        @JvmField var shadow: Boolean = false
        @JvmField var scans: Long = 0L
        @JvmField var skipped: Long = 0L
        @JvmField var mismatches: Long = 0L
    }
}

object Highlight {
    @JvmField var enabled: Boolean = false
    fun hidesNonStarred(): Boolean = false
    fun hidesTag(entity: Entity): Boolean = false
    @JvmStatic fun hidesTeammateName(entity: Entity): Boolean = false
}

object DoorHighlight {
    @JvmField var sourceChanges: Long = 0L
}
