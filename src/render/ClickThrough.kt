package com.engineerclient.render

import com.engineerclient.dungeon.GhostMobs
import net.minecraft.world.entity.Entity
import java.util.function.Predicate

/**
 * Red click-through toggles (Visibility > Cleanup, default off): the crosshair pick (LocalPlayer.pick / raycastHitResult, via
 * GhostMobPickMixin's CAN_BE_PICKED hook) skips hidden entities whose click-through is on. With every red toggle off the
 * vanilla predicate is returned untouched, so the pick is exactly vanilla (AGENTS.md "Server Invisibility").
 */
object ClickThrough {
    private var cachedOriginal: Predicate<Entity>? = null
    private var cachedPick: Predicate<Entity>? = null
    @JvmField var skipped = 0L

    @JvmStatic
    fun active(): Boolean = Visibility.clickThroughMask() != 0 || ghosts()

    private fun ghosts(): Boolean = Visibility.clickThroughGhostMobs && GhostMobs.hideActive()

    @JvmStatic
    fun skips(e: Entity): Boolean {
        val skip = VisHide.hidden(e, Visibility.clickThroughMask()) || ghosts() && GhostMobs.hides(e)
        if (skip) skipped++
        return skip
    }

    @JvmStatic
    fun pickPredicate(original: Predicate<Entity>): Predicate<Entity> {
        if (!active()) return original
        if (original !== cachedOriginal) {
            cachedOriginal = original
            cachedPick = original.and { e -> !skips(e) }
        }
        return cachedPick!!
    }
}
