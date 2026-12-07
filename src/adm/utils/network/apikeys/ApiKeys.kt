package com.adm.utils.network.apikeys

import com.adm.utils.network.WebUtils.InputStreamException
import net.fabricmc.loader.api.FabricLoader
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.URLEncoder
import java.net.http.HttpTimeoutException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * Process-wide API key ring.
 *
 * Keys come from `config/engineerclient/api-keys.json` (or `EC_API_KEYS_JSON` / `EC_API_KEYS_FILE`
 * for development). With no keys configured the mod behaves exactly as it did before: [withKey]
 * calls the block once with a null lease and the request goes out unkeyed.
 *
 * Call sites wrap a keyed request in [withKey]; on a transport failure the key is cooled down and
 * the request is retried on the next key from [ApiKeyPool], so a 429 or a dead key never surfaces
 * to the player as long as another key still has capacity.
 */
object ApiKeys {
    private val logger = LoggerFactory.getLogger("engineerclient")

    @Volatile
    private var pool: ApiKeyPool = ApiKeyPool(emptyList())

    @Volatile
    var placement: KeyPlacement = KeyPlacement.HEADER
        private set

    @Volatile
    var headerName: String = "X-API-Key"
        private set

    @Volatile
    var queryName: String = "key"
        private set

    val configured: Boolean get() = pool.size > 0
    val keyCount: Int get() = pool.size

    fun init() {
        val override = System.getenv("EC_API_KEYS_FILE")?.trim()?.takeIf { it.isNotEmpty() }?.let { Path.of(it) }
        val file = override ?: FabricLoader.getInstance().configDir.resolve("engineerclient").resolve("api-keys.json")
        load(file)
    }

    fun load(file: Path) {
        val text = try {
            if (Files.exists(file)) Files.readString(file) else System.getenv("EC_API_KEYS_JSON")
        } catch (t: Throwable) {
            logger.warn("[api] could not read API keys from $file; running without them", t)
            return
        }
        if (text.isNullOrBlank()) {
            logger.info("[api] no API keys at $file (and EC_API_KEYS_JSON is unset); requests run unkeyed as before")
            install(emptyList())
            return
        }

        val parsed = try {
            parseApiKeyFile(text)
        } catch (t: Throwable) {
            logger.warn("[api] $file is not valid JSON; running without API keys", t)
            return
        }

        val keys = parsed.keys.orEmpty().mapNotNull { entry ->
            val id = entry.id?.trim().orEmpty()
            val secret = entry.key?.trim().orEmpty()
            if (id.isEmpty() || secret.isEmpty() || secret.startsWith("REPLACE", ignoreCase = true)) {
                logger.warn("[api] ignoring incomplete or placeholder key entry id=${id.ifEmpty { "?" }}")
                null
            } else {
                ApiKeyConfig(
                    id = id,
                    owner = entry.owner?.trim()?.takeIf { it.isNotEmpty() } ?: id,
                    secret = secret,
                    priority = entry.priority ?: 0,
                    capacityPerMinute = entry.capacityPerMinute ?: ApiKeyConfig.DEFAULT_CAPACITY,
                )
            }
        }.distinctBy { it.id }

        placement = KeyPlacement.parse(parsed.placement)
        parsed.header?.trim()?.takeIf { it.isNotEmpty() }?.let { headerName = it }
        parsed.queryParam?.trim()?.takeIf { it.isNotEmpty() }?.let { queryName = it }
        install(keys)

        val source = if (Files.exists(file)) file.toString() else "EC_API_KEYS_JSON"
        logger.info("[api] loaded ${keys.size} key(s) from $source (placement=$placement, header=$headerName)")
        if (keys.isNotEmpty()) logger.info("[api] key owners: ${keys.map { it.owner }.distinct().joinToString(", ")}")
    }

    fun install(
        keys: List<ApiKeyConfig>,
        keyPlacement: KeyPlacement? = null,
        header: String? = null,
        queryParam: String? = null,
    ) {
        if (keyPlacement != null) placement = keyPlacement
        if (!header.isNullOrBlank()) headerName = header
        if (!queryParam.isNullOrBlank()) queryName = queryParam
        pool = ApiKeyPool(keys)
    }

    /**
     * Runs [block] with a key from the pool, retrying on another key when the call fails for a
     * reason that another key might not hit (rate limit, 5xx, network, timeout).
     *
     * [estimatedCalls] is how many provider calls this request is expected to cost; it only affects
     * which key is picked, never how many times [block] runs.
     */
    suspend fun <T> withKey(
        estimatedCalls: Int = 1,
        attempts: Int = 0,
        block: suspend (Lease?) -> Result<T>,
    ): Result<T> {
        val current = pool
        if (current.isEmpty) return block(null)

        val maxAttempts = if (attempts > 0) attempts else current.size
        var last: Throwable? = null

        for (attempt in 0 until maxAttempts) {
            val lease = current.acquire(estimatedCalls) ?: break
            val started = System.nanoTime()
            val result = try {
                block(lease)
            } catch (t: Throwable) {
                Result.failure(t)
            }
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

            val error = result.exceptionOrNull()
            if (error == null) {
                current.succeeded(lease, elapsedMs)
                return result
            }

            val failure = classifyFailure(error)
            current.failed(lease, failure.first, failure.second)
            last = error
            if (!isRetryable(failure.first)) break
        }

        return Result.failure(
            last ?: IllegalStateException(
                current.nextAvailableInMs()?.let { "All API keys are cooling down (next free in ${it / 1000}s)" }
                    ?: "Every API key is disabled"
            )
        )
    }

    /** Adds the key to the URL when configured as a query parameter; otherwise returns [url]. */
    fun decorate(url: String, lease: Lease?): String {
        if (lease == null || placement != KeyPlacement.QUERY) return url
        val separator = if ('?' in url) '&' else '?'
        return url + separator + queryName + '=' + URLEncoder.encode(lease.secret, Charsets.UTF_8)
    }

    /** Headers that carry the key. Empty for [KeyPlacement.QUERY] and for an unkeyed request. */
    fun headersFor(lease: Lease?): Map<String, String> {
        if (lease == null) return emptyMap()
        return when (placement) {
            KeyPlacement.HEADER -> mapOf(headerName to lease.secret)
            KeyPlacement.BEARER -> mapOf("Authorization" to "Bearer ${lease.secret}")
            KeyPlacement.QUERY -> emptyMap()
        }
    }

    fun statuses(): List<KeyStatus> = pool.statuses()

    /** One line per key for `/adm apikeys`; never contains a secret. */
    fun statusLine(): String {
        val current = pool
        if (current.isEmpty) return "API keys: none configured (requests run unkeyed)"
        return current.statuses().joinToString(" | ") { status ->
            val state = when {
                status.disabled -> "disabled"
                status.cooldownRemainingMs > 0 -> "cooling ${(status.cooldownRemainingMs / 1000).coerceAtLeast(1)}s"
                else -> "ok"
            }
            "${status.owner}: $state, ${status.callsThisWindow}/${status.capacityPerMinute} this min, ${status.inFlight} in flight"
        }
    }

    internal fun classifyFailure(error: Throwable): Pair<FailureKind, Long?> = when (error) {
        is InputStreamException -> when (error.status) {
            401 -> FailureKind.UNAUTHORIZED to null
            403 -> FailureKind.FORBIDDEN to null
            408 -> FailureKind.TIMEOUT to null
            429 -> FailureKind.RATE_LIMIT to error.retryAfterMs
            in 400..499 -> FailureKind.CLIENT to null
            in 500..599 -> FailureKind.SERVER to null
            else -> FailureKind.OTHER to null
        }
        is HttpTimeoutException -> FailureKind.TIMEOUT to null
        is IOException -> FailureKind.NETWORK to null
        else -> FailureKind.OTHER to null
    }

    internal fun isRetryable(kind: FailureKind): Boolean =
        kind != FailureKind.UNAUTHORIZED && kind != FailureKind.CLIENT
}
