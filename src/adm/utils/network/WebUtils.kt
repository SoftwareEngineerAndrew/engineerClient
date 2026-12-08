package com.adm.utils.network

import com.adm.AdmMod; import com.adm.AdmMod.logger; import com.google.gson.Gson; import com.google.gson.GsonBuilder; import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers; import kotlinx.coroutines.future.await; import kotlinx.coroutines.suspendCancellableCoroutine; import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream; import java.io.Reader; import java.net.URI; import java.net.http.HttpClient; import java.net.http.HttpRequest
import java.net.http.HttpResponse; import java.net.http.HttpResponse.BodyHandler; import java.net.http.HttpResponse.BodySubscribers; import java.net.http.WebSocket
import java.nio.ByteBuffer; import java.nio.charset.StandardCharsets; import java.time.Duration; import java.util.concurrent.CompletionStage
import java.util.concurrent.Executors; import java.util.concurrent.TimeUnit; import java.util.concurrent.atomic.AtomicInteger; import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPInputStream; import kotlin.coroutines.resume

object WebUtils {
    private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    val gson: Gson = GsonBuilder().create()
    private val httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NORMAL).build()
    private val gzipAwareString = BodyHandler { info ->
        val gz = info.headers().firstValue("Content-Encoding").orElse("").equals("gzip", ignoreCase = true)
        BodySubscribers.mapping(BodySubscribers.ofByteArray()) { bytes -> (if (gz) GZIPInputStream(bytes.inputStream()).use { it.readBytes() } else bytes).toString(Charsets.UTF_8) }
    }

    suspend inline fun <reified T> fetchJson(url: String, json: Gson = gson): Result<T> = runCatching { json.fromJson<T>(fetchString(url).getOrElse { return Result.failure(it) }, T::class.java) }
    suspend fun fetchString(url: String): Result<String> = executeRequest(createGetRequest(url)).mapCatching { it.body() }.onFailure { logger.warn("Failed to fetch from $url: ${it.message} ${it.cause}") }
    suspend fun <T> fetchReader(url: String, read: (Reader) -> T): Result<T> = runCatching {
        val req = createGetRequest(url); logger.info("Making request to ${req.uri()}")
        val res = httpClient.sendAsync(req, HttpResponse.BodyHandlers.ofInputStream()).await()
        withContext(Dispatchers.IO) {
            val gz = res.headers().firstValue("Content-Encoding").orElse("").equals("gzip", ignoreCase = true)
            (if (gz) GZIPInputStream(res.body()) else res.body()).bufferedReader(Charsets.UTF_8).use { r -> if (res.statusCode() !in 200..299) throw InputStreamException(r.readText(), url, res.statusCode()); read(r) }
        }
    }.onFailure { logger.warn("Failed to fetch from $url: ${it.message} ${it.cause}") }

    suspend fun postData(url: String, body: String): Result<String> = executeRequest(
        HttpRequest.newBuilder().uri(URI.create(url)).header("Accept", "application/json").header("User-Agent", USER_AGENT)
            .header("Content-Type", "application/json; charset=utf-8").POST(HttpRequest.BodyPublishers.ofString(body)).timeout(Duration.ofSeconds(10)).build()
    ).mapCatching { it.body() }.onFailure { logger.warn("Failed to post data to $url: ${it.message}") }

    private fun createGetRequest(url: String): HttpRequest = HttpRequest.newBuilder().uri(URI.create(url)).header("Accept", "application/json")
        .header("User-Agent", USER_AGENT).header("X-Mod-Version", AdmMod.version.friendlyString).header("Accept-Encoding", "gzip").GET().timeout(Duration.ofSeconds(10)).build()

    private suspend fun executeRequest(request: HttpRequest): Result<HttpResponse<String>> = suspendCancellableCoroutine { cont ->
        logger.info("Making request to ${request.uri()}"); val future = httpClient.sendAsync(request, gzipAwareString)
        cont.invokeOnCancellation { logger.info("Cancelling request to ${request.uri()}"); future.cancel(true) }
        future.whenComplete { res, err ->
            if (!cont.isActive) return@whenComplete
            when { err != null -> { logger.warn("Request failed for ${request.uri()}: ${err.message}"); cont.resume(Result.failure(err)) }; res.statusCode() in 200..299 -> cont.resume(Result.success(res)); else -> { cont.resume(Result.failure(InputStreamException(res.body(), request.uri().toString(), res.statusCode()))); logger.error("Request to ${request.uri()} failed with status code ${res.statusCode()}: $res") } }
        }
    }

    suspend fun hasBonusPaulScore(): Boolean {
        val mayor = fetchJson<JsonObject>("https://api.hypixel.net/resources/skyblock/election").getOrNull()?.getAsJsonObject("mayor") ?: return false
        return mayor.get("name")?.asString == "Paul" && mayor.getAsJsonArray("perks")?.any { it.asJsonObject.get("name")?.asString == "EZPZ" } == true
    }
    class InputStreamException(body: String, link: String, val status: Int = 0) : Exception("$body : $link")
}

fun webSocket(func: WebSocketConnection.() -> Unit) = WebSocketConnection().apply(func)

class WebSocketConnection {
    private val _webSocket = AtomicReference<WebSocket?>(null); private val generation = AtomicInteger()
    private val httpClient by lazy { HttpClient.newHttpClient() }; private val executor = Executors.newSingleThreadExecutor { Thread(it, "Odin-WebSocket").apply { isDaemon = true } }
    private var onMessageFunc: (String) -> Unit = {}; fun onMessage(func: (String) -> Unit) { onMessageFunc = func }
    val connected get() = _webSocket.get() != null; var bridge: ((String) -> Boolean)? = null
    fun receive(message: String) = onMessageFunc(message); fun send(message: String) = bridge?.invoke(message) == true || sendSocket(message)

    fun sendSocket(message: String): Boolean {
        val ws = _webSocket.get() ?: run { logger.warn("Cannot send message: WebSocket not connected"); return false }
        executor.execute { try { ws.sendText(message, true).get(10, TimeUnit.SECONDS) } catch (e: Exception) { logger.error("Failed to send WebSocket message: ${e.message}", e) } }; return true
    }
    private fun deliver(message: String) { try { onMessageFunc(message) } catch (e: Exception) { logger.error("WebSocket message handler failed: ${e.message}", e) } }
    fun connect(url: String) { val gen = generation.incrementAndGet(); executor.execute { open(url, gen) } }

    private fun open(url: String, gen: Int) {
        if (generation.get() != gen) return; _webSocket.getAndSet(null)?.sendClose(1000, "Reconnecting")
        val listener = object : WebSocket.Listener {
            private val messageBuilder = StringBuilder(); private val binaryBuffer = ByteArrayOutputStream()
            override fun onOpen(ws: WebSocket) {
                val old = synchronized(generation) { if (generation.get() != gen) null.also { ws.sendClose(1000, "Superseded") } else _webSocket.getAndSet(ws) ?: ws } ?: return
                if (old !== ws) old.sendClose(1000, "Superseded"); logger.info("WebSocket connected to $url"); ws.request(1)
            }
            override fun onText(ws: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? { messageBuilder.append(data); if (last) { val msg = messageBuilder.toString(); messageBuilder.clear(); if (_webSocket.get() === ws) deliver(msg) }; ws.request(1); return null }
            override fun onBinary(ws: WebSocket, data: ByteBuffer, last: Boolean): CompletionStage<*>? { val b = ByteArray(data.remaining()); data.get(b); binaryBuffer.write(b); if (last) { val t = String(binaryBuffer.toByteArray(), StandardCharsets.UTF_8); binaryBuffer.reset(); if (_webSocket.get() === ws) deliver(t) }; ws.request(1); return null }
            override fun onClose(ws: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? { logger.info("WebSocket closed: $statusCode / $reason"); _webSocket.compareAndSet(ws, null); return null }
            override fun onError(ws: WebSocket, error: Throwable) { logger.error("WebSocket error: ${error.message}", error); _webSocket.compareAndSet(ws, null) }
        }
        httpClient.newWebSocketBuilder().header("X-Mod-Version", AdmMod.version.friendlyString).buildAsync(URI.create(url), listener).exceptionally { logger.error("Failed to connect WebSocket: ${it.message}", it); null }
    }
    fun shutdown() { val ws = synchronized(generation) { generation.incrementAndGet(); _webSocket.getAndSet(null) } ?: return; executor.execute { ws.sendClose(1000, "Client shutdown") } }
}
