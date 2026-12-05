package com.engineerclient.waypoints

import com.engineerclient.EngineerClient
import com.engineerclient.adr.ADR
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean

// BR Roles boxes, edited on site (undonecoffee.com/brroles); read-only here. One shared doc { rooms, lastId, updatedAt }, read whole. Callbacks get JSON off game thread.
object BoxSync {

    private const val URL = "https://${ADR.SITE}/adr/api/brboxes"
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

    fun pull(done: (String) -> Unit) {
        if (!pulling.compareAndSet(false, true)) return
        Thread.ofVirtual().name("brboxes-pull").start {
            try {
                runCatching {
                    val res = http.send(HttpRequest.newBuilder(URI.create(URL)).timeout(Duration.ofSeconds(20)).GET().build(), HttpResponse.BodyHandlers.ofString())
                    EngineerClient.logger.info("[ec] brboxes pull: HTTP ${res.statusCode()}, ${res.body().length} chars")
                    if (res.statusCode() == 200) done(res.body())
                }.onFailure { EngineerClient.logger.warn("[ec] brboxes pull failed: ${it.message}") }
            } finally {
                pulling.set(false)
            }
        }
    }

    private val pulling = AtomicBoolean(false)

    private const val ROLES_URL = "https://${ADR.SITE}/adr/api/brroles"
    private val pullingRoles = AtomicBoolean(false)

    fun pullRoles(done: (String) -> Unit) {
        if (!pullingRoles.compareAndSet(false, true)) return
        Thread.ofVirtual().name("brroles-pull").start {
            try {
                runCatching {
                    val res = http.send(HttpRequest.newBuilder(URI.create(ROLES_URL)).timeout(Duration.ofSeconds(20)).GET().build(), HttpResponse.BodyHandlers.ofString())
                    if (res.statusCode() == 200) done(res.body())
                }.onFailure { EngineerClient.logger.warn("[ec] brroles pull failed: ${it.message}") }
            } finally {
                pullingRoles.set(false)
            }
        }
    }
}
