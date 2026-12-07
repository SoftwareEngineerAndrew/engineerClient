package com.adm.utils.network.apikeys

import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** How a key is attached to a request. */
enum class KeyPlacement {
    HEADER, // X-API-Key: <key>
    BEARER, // Authorization: Bearer <key>
    QUERY;  // ?key=<key>

    companion object {
        fun parse(value: String?): KeyPlacement = when (value?.trim()?.lowercase()) {
            "bearer", "authorization", "auth" -> BEARER
            "query", "url", "param" -> QUERY
            else -> HEADER
        }
    }
}

/**
 * One key in the pool.
 *
 * [capacityPerMinute] is the estimated number of calls this key can serve per minute before the
 * provider starts answering 429. It does not have to be exact: the pool only uses it to spread
 * load, and any key that still gets rate-limited is cooled down automatically.
 *
 * [secret] must never be logged; [toString] redacts it.
 */
data class ApiKeyConfig(
    val id: String,
    val owner: String = id,
    val secret: String,
    val priority: Int = 0,
    val capacityPerMinute: Int = DEFAULT_CAPACITY,
) {
    override fun toString(): String =
        "ApiKeyConfig(id=$id, owner=$owner, priority=$priority, capacityPerMinute=$capacityPerMinute, secret=***)"

    companion object {
        const val DEFAULT_CAPACITY = 120
    }
}

enum class FailureKind {
    /** 429, or the provider asked us to back off. */
    RATE_LIMIT,

    /** 401: the key is invalid/revoked. Disabled for the rest of the session. */
    UNAUTHORIZED,

    /** 403: the key exists but is not allowed to do this. Long cooldown, try the next key. */
    FORBIDDEN,

    /** Other 4xx: the key is fine, the request is not. Do not retry or punish the key. */
    CLIENT,

    /** 5xx. */
    SERVER,

    /** Socket/connection failure. */
    NETWORK,

    /** Timeout (connect or response). */
    TIMEOUT,

    /** Anything else (malformed body, unexpected exception). */
    OTHER,
}

/**
 * A reserved slice of one key's capacity. Exactly one of [ApiKeyPool.succeeded],
 * [ApiKeyPool.failed] or [ApiKeyPool.release] must be called; the first call settles the lease and
 * any later call is ignored, so a cancelled request can never leak capacity.
 */
class Lease internal constructor(
    val keyId: String,
    val owner: String,
    internal val secret: String,
    internal val estimatedCalls: Int,
) {
    private val settled = AtomicBoolean(false)

    internal fun settle(): Boolean = settled.compareAndSet(false, true)

    override fun toString(): String = "Lease(keyId=$keyId, owner=$owner, estimatedCalls=$estimatedCalls)"
}

/** Redacted, read-only view of a key for `/adm apikeys` or a future settings screen. */
data class KeyStatus(
    val id: String,
    val owner: String,
    val priority: Int,
    val capacityPerMinute: Int,
    val inFlight: Int,
    val callsThisWindow: Int,
    val consecutiveFailures: Int,
    val cooldownRemainingMs: Long,
    val disabled: Boolean,
    val latencyEwmaMs: Double,
)

/**
 * Thread-safe pool of API keys.
 *
 * Selection is a priority queue: keys are grouped into [ApiKeyConfig.priority] tiers (highest
 * first), and inside a tier the least-loaded key wins, where load is
 * `(calls this minute + in-flight requests + this request) / capacityPerMinute`. A tier is skipped
 * once every key in it is projected at or over its estimated capacity, so the pool spills onto the
 * next tier instead of overrunning the premium keys. If every key is saturated, the least-loaded
 * key overall is still returned: sending a request that has a chance is better than dropping it.
 *
 * Failures are handled by the caller through [failed]: the key gets a cooldown (with exponential
 * backoff), so the next [acquire] automatically picks the next key. A success resets the key's
 * failure streak.
 */
class ApiKeyPool(
    configs: List<ApiKeyConfig>,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class KeyRuntime(val config: ApiKeyConfig) {
        var inFlight = 0
        var windowStart = Long.MIN_VALUE
        var windowCalls = 0
        var failures = 0
        var cooldownUntil = 0L
        var disabled = false
        var latencyEwma = 0.0
        var lastUsed = 0L

        fun refresh(now: Long) {
            if (windowStart == Long.MIN_VALUE) {
                windowStart = now
                return
            }
            if (now - windowStart >= WINDOW_MS) {
                windowStart = now
                windowCalls = 0
            }
        }

        fun isAvailable(now: Long): Boolean = !disabled && now >= cooldownUntil
    }

    private val lock = ReentrantLock()
    private val runtimes: List<KeyRuntime> = configs.map(::KeyRuntime)
    private val byId: Map<String, KeyRuntime> = runtimes.associateBy { it.config.id }

    init {
        val duplicateIds = configs.groupingBy { it.id }.eachCount().filterValues { it > 1 }.keys
        require(duplicateIds.isEmpty()) { "Duplicate API key ids: $duplicateIds" }
    }

    val size: Int get() = runtimes.size
    val isEmpty: Boolean get() = runtimes.isEmpty()

    /**
     * Reserves capacity on the best available key, or returns null when no key is configured or
     * every key is cooling down / disabled.
     */
    fun acquire(estimatedCalls: Int = 1): Lease? {
        if (runtimes.isEmpty()) return null
        require(estimatedCalls > 0) { "estimatedCalls must be positive" }
        lock.withLock {
            val now = clock()
            runtimes.forEach { it.refresh(now) }
            val live = runtimes.filter { it.isAvailable(now) }
            if (live.isEmpty()) return null
            val picked = pick(live, estimatedCalls)
            picked.inFlight += estimatedCalls
            picked.lastUsed = now
            return Lease(picked.config.id, picked.config.owner, picked.config.secret, estimatedCalls)
        }
    }

    fun succeeded(lease: Lease, latencyMs: Long) {
        if (!lease.settle()) return
        lock.withLock {
            val runtime = byId[lease.keyId] ?: return
            runtime.inFlight = (runtime.inFlight - lease.estimatedCalls).coerceAtLeast(0)
            val now = clock()
            runtime.refresh(now)
            runtime.windowCalls += lease.estimatedCalls
            runtime.failures = 0
            runtime.cooldownUntil = 0
            runtime.latencyEwma =
                if (runtime.latencyEwma <= 0.0) latencyMs.toDouble()
                else runtime.latencyEwma * 0.8 + latencyMs * 0.2
        }
    }

    /** The request was cancelled before it produced a result; just give the capacity back. */
    fun release(lease: Lease) {
        if (!lease.settle()) return
        lock.withLock {
            val runtime = byId[lease.keyId] ?: return
            runtime.inFlight = (runtime.inFlight - lease.estimatedCalls).coerceAtLeast(0)
        }
    }

    fun failed(lease: Lease, kind: FailureKind, retryAfterMs: Long? = null) {
        if (!lease.settle()) return
        lock.withLock {
            val runtime = byId[lease.keyId] ?: return
            runtime.inFlight = (runtime.inFlight - lease.estimatedCalls).coerceAtLeast(0)
            val now = clock()
            runtime.refresh(now)

            if (kind == FailureKind.CLIENT) {
                // Bad request, not a bad key: leave the key healthy so it keeps getting chosen.
                return
            }

            runtime.failures++
            when (kind) {
                FailureKind.UNAUTHORIZED -> {
                    runtime.disabled = true
                    runtime.cooldownUntil = Long.MAX_VALUE
                }
                FailureKind.FORBIDDEN -> {
                    runtime.cooldownUntil = now + backoff(FORBIDDEN_BASE_MS, runtime.failures, FORBIDDEN_MAX_MS)
                }
                FailureKind.RATE_LIMIT -> {
                    val wait = retryAfterMs?.coerceAtLeast(MIN_COOLDOWN_MS)
                        ?: backoff(RATE_LIMIT_BASE_MS, runtime.failures, RATE_LIMIT_MAX_MS)
                    runtime.cooldownUntil = now + wait.coerceIn(MIN_COOLDOWN_MS, RATE_LIMIT_MAX_MS)
                }
                FailureKind.SERVER, FailureKind.NETWORK, FailureKind.TIMEOUT -> {
                    runtime.cooldownUntil = now + backoff(TRANSIENT_BASE_MS, runtime.failures, TRANSIENT_MAX_MS)
                }
                FailureKind.OTHER -> {
                    runtime.cooldownUntil = now + backoff(OTHER_BASE_MS, runtime.failures, OTHER_MAX_MS)
                }
                FailureKind.CLIENT -> Unit
            }
        }
    }

    fun statuses(): List<KeyStatus> = lock.withLock {
        val now = clock()
        runtimes.map { runtime ->
            runtime.refresh(now)
            KeyStatus(
                id = runtime.config.id,
                owner = runtime.config.owner,
                priority = runtime.config.priority,
                capacityPerMinute = runtime.config.capacityPerMinute,
                inFlight = runtime.inFlight,
                callsThisWindow = runtime.windowCalls,
                consecutiveFailures = runtime.failures,
                cooldownRemainingMs =
                    if (runtime.disabled) Long.MAX_VALUE
                    else (runtime.cooldownUntil - now).coerceAtLeast(0),
                disabled = runtime.disabled,
                latencyEwmaMs = runtime.latencyEwma,
            )
        }
    }

    fun hasUsableKey(): Boolean = lock.withLock {
        val now = clock()
        runtimes.any { it.isAvailable(now) }
    }

    /** Milliseconds until the soonest cooling key is usable again, or null if all are disabled. */
    fun nextAvailableInMs(): Long? = lock.withLock {
        val now = clock()
        runtimes.filter { !it.disabled }
            .map { (it.cooldownUntil - now).coerceAtLeast(0) }
            .minOrNull()
    }

    private fun pick(live: List<KeyRuntime>, estimatedCalls: Int): KeyRuntime {
        val tiers = live.groupBy { it.config.priority }.toSortedMap(reverseOrder())
        for (tier in tiers.values) {
            val withHeadroom = tier.filter { headroom(it) > 0 }
            if (withHeadroom.isNotEmpty()) return leastLoaded(withHeadroom, estimatedCalls)
        }
        return leastLoaded(live, estimatedCalls)
    }

    private fun headroom(runtime: KeyRuntime): Int =
        runtime.config.capacityPerMinute - (runtime.windowCalls + runtime.inFlight)

    private fun leastLoaded(candidates: List<KeyRuntime>, estimatedCalls: Int): KeyRuntime {
        val queue = PriorityQueue<KeyRuntime>(
            compareBy<KeyRuntime>(
                { projected(it, estimatedCalls) },
                { it.latencyEwma },
                { it.lastUsed },
                { it.config.id },
            )
        )
        queue.addAll(candidates)
        return queue.peek()
    }

    private fun projected(runtime: KeyRuntime, estimatedCalls: Int): Double =
        (runtime.windowCalls + runtime.inFlight + estimatedCalls).toDouble() /
            runtime.config.capacityPerMinute.coerceAtLeast(1)

    private fun backoff(baseMs: Long, failures: Int, maxMs: Long): Long =
        (baseMs shl (failures - 1).coerceIn(0, 20)).coerceAtMost(maxMs)

    companion object {
        private const val WINDOW_MS = 60_000L
        private const val MIN_COOLDOWN_MS = 1_000L
        private const val RATE_LIMIT_BASE_MS = 30_000L
        private const val RATE_LIMIT_MAX_MS = 60 * 60_000L
        private const val FORBIDDEN_BASE_MS = 5 * 60_000L
        private const val FORBIDDEN_MAX_MS = 60 * 60_000L
        private const val TRANSIENT_BASE_MS = 2_000L
        private const val TRANSIENT_MAX_MS = 60_000L
        private const val OTHER_BASE_MS = 5_000L
        private const val OTHER_MAX_MS = 5 * 60_000L
    }
}
