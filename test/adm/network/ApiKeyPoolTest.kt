package com.adm.network

import com.adm.utils.network.WebUtils.InputStreamException
import com.adm.utils.network.apikeys.ApiKeyConfig
import com.adm.utils.network.apikeys.ApiKeyPool
import com.adm.utils.network.apikeys.ApiKeys
import com.adm.utils.network.apikeys.FailureKind
import com.adm.utils.network.apikeys.KeyPlacement
import com.adm.utils.network.apikeys.parseApiKeyFile
import kotlinx.coroutines.runBlocking
import java.net.ConnectException
import java.net.http.HttpTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApiKeyPoolTest {
    private class Clock {
        var now = 1_000_000L
        fun advance(ms: Long) {
            now += ms
        }
    }

    private fun key(id: String, priority: Int = 0, capacity: Int = 120) =
        ApiKeyConfig(id = id, owner = id, secret = "secret-$id", priority = priority, capacityPerMinute = capacity)

    private fun pool(clock: Clock, vararg keys: ApiKeyConfig) = ApiKeyPool(keys.toList()) { clock.now }

    @Test
    fun picksHighestPriorityTierFirst() {
        val clock = Clock()
        val pool = pool(clock, key("low", priority = 0), key("high", priority = 10))
        assertEquals("high", pool.acquire()!!.keyId)
        assertEquals("high", pool.acquire()!!.keyId)
    }

    @Test
    fun spillsToNextTierWhenTheTopTierIsAtCapacity() {
        val clock = Clock()
        val pool = pool(clock, key("premium", priority = 10, capacity = 1), key("backup", priority = 0, capacity = 120))
        assertEquals("premium", pool.acquire()!!.keyId)
        assertEquals("backup", pool.acquire()!!.keyId)
    }

    @Test
    fun spreadsLoadWithinATier() {
        val clock = Clock()
        val pool = pool(clock, key("a"), key("b"))
        assertEquals(listOf("a", "b", "a", "b"), (1..4).map { pool.acquire()!!.keyId })
    }

    @Test
    fun rateLimitCoolsTheKeyDownAndMovesToTheNextOne() {
        val clock = Clock()
        val pool = pool(clock, key("a"), key("b"))
        val first = pool.acquire()!!
        assertEquals("a", first.keyId)
        pool.failed(first, FailureKind.RATE_LIMIT)
        assertEquals("b", pool.acquire()!!.keyId)
    }

    @Test
    fun retryAfterIsHonoured() {
        val clock = Clock()
        val pool = pool(clock, key("a"), key("b"))
        pool.failed(pool.acquire()!!, FailureKind.RATE_LIMIT, retryAfterMs = 5_000)
        pool.acquire() // reserves "b"
        clock.advance(4_999)
        assertNull(pool.acquire()?.takeIf { it.keyId == "a" })
        clock.advance(1)
        assertEquals("a", pool.acquire()!!.keyId)
    }

    @Test
    fun unauthorizedDisablesTheKeyForTheSession() {
        val clock = Clock()
        val pool = pool(clock, key("bad"), key("good"))
        pool.failed(pool.acquire()!!, FailureKind.UNAUTHORIZED)
        assertTrue(pool.statuses().first { it.id == "bad" }.disabled)
        repeat(5) { assertEquals("good", pool.acquire()!!.keyId) }
    }

    @Test
    fun successClearsTheFailureStreakAndCountsTheCall() {
        val clock = Clock()
        val pool = pool(clock, key("a"))
        pool.failed(pool.acquire()!!, FailureKind.SERVER)
        clock.advance(2_000)
        pool.succeeded(pool.acquire()!!, latencyMs = 12)
        val status = pool.statuses().single()
        assertEquals(0, status.consecutiveFailures)
        assertEquals(0, status.cooldownRemainingMs)
        assertEquals(1, status.callsThisWindow)
        assertEquals(0, status.inFlight)
    }

    @Test
    fun releaseReturnsCapacityAndDoubleSettleIsIgnored() {
        val clock = Clock()
        val pool = pool(clock, key("a"))
        val lease = pool.acquire(estimatedCalls = 3)!!
        assertEquals(3, pool.statuses().single().inFlight)
        pool.release(lease)
        pool.release(lease)
        assertEquals(0, pool.statuses().single().inFlight)
    }

    @Test
    fun noLeaseWhenEveryKeyIsCooling() {
        val clock = Clock()
        val pool = pool(clock, key("a"))
        pool.failed(pool.acquire()!!, FailureKind.RATE_LIMIT)
        assertNull(pool.acquire())
        clock.advance(30_000)
        assertNotNull(pool.acquire())
    }

    @Test
    fun emptyPoolHasNoLease() {
        val pool = ApiKeyPool(emptyList())
        assertEquals(0, pool.size)
        assertNull(pool.acquire())
    }

    @Test
    fun secretsNeverAppearInToString() {
        val config = ApiKeyConfig(id = "a", owner = "andrew", secret = "super-secret-value")
        assertFalse(config.toString().contains("super-secret-value"))
        val lease = ApiKeyPool(listOf(config)).acquire()!!
        assertFalse(lease.toString().contains("super-secret-value"))
    }

    @Test
    fun parsesTheConfigFile() {
        val file = parseApiKeyFile(
            """{"placement":"query","header":"X-Key","queryParam":"api_key","keys":[
               {"id":"a","owner":"andrew","key":"value","priority":7,"capacityPerMinute":60}
            ]}"""
        )
        assertEquals("query", file.placement)
        assertEquals("api_key", file.queryParam)
        val entry = file.keys!!.single()
        assertEquals("a", entry.id)
        assertEquals("andrew", entry.owner)
        assertEquals(7, entry.priority)
        assertEquals(60, entry.capacityPerMinute)
    }

    @Test
    fun placementParserFallsBackToHeader() {
        assertEquals(KeyPlacement.HEADER, KeyPlacement.parse(null))
        assertEquals(KeyPlacement.HEADER, KeyPlacement.parse("nonsense"))
        assertEquals(KeyPlacement.BEARER, KeyPlacement.parse("bearer"))
        assertEquals(KeyPlacement.QUERY, KeyPlacement.parse("QUERY"))
    }

    @Test
    fun classifiesTransportFailures() {
        assertEquals(FailureKind.RATE_LIMIT to 7_000L, ApiKeys.classifyFailure(InputStreamException("", "u", 429, 7_000L)))
        assertEquals(FailureKind.UNAUTHORIZED, ApiKeys.classifyFailure(InputStreamException("", "u", 401)).first)
        assertEquals(FailureKind.FORBIDDEN, ApiKeys.classifyFailure(InputStreamException("", "u", 403)).first)
        assertEquals(FailureKind.CLIENT, ApiKeys.classifyFailure(InputStreamException("", "u", 404)).first)
        assertEquals(FailureKind.SERVER, ApiKeys.classifyFailure(InputStreamException("", "u", 503)).first)
        assertEquals(FailureKind.NETWORK, ApiKeys.classifyFailure(ConnectException()).first)
        assertEquals(FailureKind.TIMEOUT, ApiKeys.classifyFailure(HttpTimeoutException("slow")).first)
    }

    @Test
    fun retriesOnlyWhenAnotherKeyCouldHelp() {
        assertTrue(ApiKeys.isRetryable(FailureKind.RATE_LIMIT))
        assertTrue(ApiKeys.isRetryable(FailureKind.SERVER))
        assertTrue(ApiKeys.isRetryable(FailureKind.FORBIDDEN))
        assertTrue(ApiKeys.isRetryable(FailureKind.NETWORK))
        assertFalse(ApiKeys.isRetryable(FailureKind.UNAUTHORIZED))
        assertFalse(ApiKeys.isRetryable(FailureKind.CLIENT))
    }

    @Test
    fun withKeyFailsOverToTheNextKey() = runBlocking {
        ApiKeys.install(listOf(key("a"), key("b")))
        try {
            val seen = mutableListOf<String>()
            val result = ApiKeys.withKey { lease ->
                seen += lease!!.keyId
                if (lease.keyId == "a") Result.failure(InputStreamException("", "u", 429))
                else Result.success(42)
            }
            assertEquals(42, result.getOrNull())
            assertEquals(listOf("a", "b"), seen)
        } finally {
            ApiKeys.install(emptyList())
        }
    }
}
