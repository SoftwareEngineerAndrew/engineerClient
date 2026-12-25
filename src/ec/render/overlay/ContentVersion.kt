package com.engineerclient.render.overlay

/**
 * Content version of an overlay owner's drawn state: bumped by the code that changes the state, at the write (same frame), and
 * mixed into the owner's retained layer key. Replaces identity-hash keys (System.identityHashCode of a box/list), which collide,
 * miss in-place edits and say nothing about content. Writers on the client/render thread; @Volatile so a reader on another thread
 * (diagnostics) never sees a torn/stale value forever.
 */
class ContentVersion {
    @Volatile var value = 0
        private set

    fun bump() { value++ }
}

/**
 * Version of a value that is replaced (never edited in place) by its producer: bumped whenever [observe] sees a different
 * instance than last time. For producers that publish immutable snapshots (MapPrediction.certainDoors: a new list per prediction
 * pass, read on the client thread from the worker's single volatile publish).
 */
class ObservedVersion {
    @Volatile var value = 0
        private set
    private var last: Any? = UNSET

    fun observe(current: Any?): Int {
        if (current !== last) {
            last = current
            value++
        }
        return value
    }

    private companion object {
        val UNSET = Any()
    }
}
