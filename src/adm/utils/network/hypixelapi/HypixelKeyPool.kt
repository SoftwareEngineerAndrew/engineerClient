package com.adm.utils.network.hypixelapi

// Direct-api.hypixel.net fallback for when Odin's proxy caps. Keys are the user's own, supplied via config.
// Priority queue by estimated remaining calls in the rolling-minute window; a failed call cools the key and the
// next-best one is chosen. Keys never leave the client; never logged, never committed.
class HypixelKeyPool(
    keys: List<String>,
    private val perMinute: Int = 120,
    private val windowMs: Long = 60_000L,
    private val cooldownMs: Long = 60_000L,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Key(val value: String) {
        var windowStart = 0L
        var used = 0
        var disabledUntil = 0L
    }

    private val keys = keys.filter { it.isNotBlank() }.distinct().map(::Key)
    private val lock = Any()

    val size get() = keys.size

    private fun Key.roll(t: Long) {
        if (t - windowStart >= windowMs) { windowStart = t; used = 0 }
    }

    private fun Key.remaining(t: Long): Int {
        if (t < disabledUntil) return -1
        // Off a park (cooldown or a reported reset) the real limit has cleared, so start a fresh estimate window.
        if (disabledUntil != 0L) { disabledUntil = 0L; windowStart = t; used = 0 }
        roll(t)
        return perMinute - used
    }

    // Highest estimated remaining capacity, pre-counting the call so concurrent callers spread across keys.
    fun acquire(): String? = synchronized(lock) {
        val t = now()
        val best = keys.filter { it.remaining(t) > 0 }.maxByOrNull { it.remaining(t) } ?: return null
        best.used++
        best.value
    }

    // Reconcile the estimate with the real RateLimit headers when the response carries them.
    fun onSuccess(key: String, remaining: Int? = null, resetSeconds: Int? = null): Unit = synchronized(lock) {
        val k = keys.firstOrNull { it.value == key } ?: return
        val t = now()
        k.roll(t)
        if (remaining != null) {
            k.used = (perMinute - remaining).coerceIn(0, perMinute)
            if (remaining <= 0 && resetSeconds != null) k.disabledUntil = t + resetSeconds * 1000L
        }
    }

    // Cap or error: park the key until its reset (or the default cooldown) so acquire rotates off it.
    fun onFailure(key: String, retryAfterMs: Long? = null): Unit = synchronized(lock) {
        val k = keys.firstOrNull { it.value == key } ?: return
        k.disabledUntil = now() + (retryAfterMs ?: cooldownMs)
    }
}
