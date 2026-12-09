package com.engineerclient.render.overlay

import com.adm.utils.render.BoxBatch

/**
 * The CPU half of a retained overlay, free of GPU/game state (unit-tested): the owner's BoxBatch, rebuilt only when the
 * owner's zero-alloc key changes. [update] returns what happened this draw:
 *  - a REBUILD_* reason: the batch was (re)built (first draw, key change, shadow mismatch)
 *  - NONE: key unchanged, cached batch reused, no owner code ran
 *  - SHADOW_OK: key unchanged, the owner rebuilt into [shadow] for verification and it matched
 */
class RetainedBatch {
    val batch = BoxBatch()
    var key = 0L
    var built = false
    var hash = 0L
    // reason of the last content change (RB_*); what the GPU copy is rebuilt for
    var reason = RB_FIRST
    var draws = 0L
    var builds = 0L
    var shadowChecks = 0L
    var shadowMismatches = 0L
    var lastShadowItems = 0
    // variants the batch uses (BoxBatch.variantMask), computed on content change, not per frame
    var mask = 0

    fun invalidate() { built = false }

    inline fun update(key: Long, shadow: BoxBatch?, build: (BoxBatch) -> Unit): Int {
        draws++
        if (!built || key != this.key) {
            val r = if (builds == 0L) RB_FIRST else RB_KEY
            batch.clear()
            build(batch)
            this.key = key
            built = true
            changed(r)
            return r
        }
        if (shadow == null) return NONE
        shadow.clear()
        build(shadow)
        return verify(shadow)
    }

    /**
     * Content-keyed update (OverlayLayer.drawContent): [fill] writes into [scratch] every call (array writes only); the key is the
     * scratch's content hash, so the batch is rebuilt (copied) exactly when the geometry changed and no input can be missed.
     */
    inline fun updateContent(scratch: BoxBatch, fill: (BoxBatch) -> Unit): Int {
        scratch.clear()
        fill(scratch)
        return adopt(scratch)
    }

    // the copy has the scratch's content hash: computed once
    @PublishedApi internal fun adopt(scratch: BoxBatch): Int {
        draws++
        val h = scratch.contentHash()
        if (built && h == key) return NONE
        val r = if (builds == 0L) RB_FIRST else RB_KEY
        batch.clear()
        batch.addAll(scratch)
        key = h
        built = true
        changed(r, h)
        return r
    }

    @PublishedApi internal fun changed(r: Int, h: Long = batch.contentHash()) {
        hash = h
        mask = batch.variantMask()
        reason = r
        builds++
    }

    @PublishedApi internal fun verify(shadow: BoxBatch): Int {
        shadowChecks++
        lastShadowItems = shadow.count
        if (shadow.contentHash() == hash) return SHADOW_OK
        shadowMismatches++
        batch.clear()
        batch.addAll(shadow)
        changed(RB_SHADOW)
        return RB_SHADOW
    }

    companion object {
        const val NONE = -1
        const val SHADOW_OK = -2
        const val RB_FIRST = 0
        const val RB_KEY = 1
        const val RB_SHADOW = 2
        const val RB_WORLD_SWAP = 3
        const val RB_EVICTED = 4
        const val RB_COUNT = 5
        val RB_NAMES = arrayOf("first", "key", "shadow", "worldSwap", "evicted")

        // consecutive content-changing draws of a layer: update() result >= 0 = rebuilt this draw
        fun nextStreak(streak: Int, result: Int): Int = if (result >= 0) streak + 1 else 0

        // per-frame content (WorldOverlays.C_VOLATILE): changed on [limit] draws in a row; limit 0 = rule off
        fun isVolatile(limit: Int, streak: Int): Boolean = limit in 1..streak
    }
}
