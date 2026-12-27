package adm.ec.utils.network

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

object WebUtils {
    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(12))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    class InputStreamException(val statusCode: Int, message: String) : IOException(message)

    private fun buildRequest(url: String, headers: Map<String, String>): HttpRequest {
        val builder = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(Duration.ofSeconds(25))
            .header("User-Agent", "EngineerClient/26.3")
            .header("Accept-Encoding", "gzip")
            .GET()
        headers.forEach { (k, v) -> builder.header(k, v) }
        return builder.build()
    }

    private fun decodeStream(resp: HttpResponse<InputStream>): InputStream {
        val enc = resp.headers().firstValue("Content-Encoding").orElse("")
        val body = resp.body()
        return if (enc.contains("gzip", ignoreCase = true)) GZIPInputStream(body) else body
    }

    private fun isRetryableStatus(code: Int): Boolean =
        code == 429 || code == 500 || code == 502 || code == 503 || code == 504

    private suspend fun sendStreamWithRetry(url: String, headers: Map<String, String>): HttpResponse<InputStream> {
        var lastError: Throwable? = null
        for (attempt in 0..1) {
            try {
                val resp = client.send(buildRequest(url, headers), HttpResponse.BodyHandlers.ofInputStream())
                val code = resp.statusCode()
                if (code in 200..299) return resp
                runCatching { resp.body().close() }
                val err = InputStreamException(code, "HTTP $code for $url")
                if (attempt == 0 && isRetryableStatus(code)) {
                    lastError = err
                    delay(400L)
                    continue
                }
                throw err
            } catch (e: InputStreamException) {
                throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt == 0) {
                    delay(400L)
                    continue
                }
                throw e
            }
        }
        throw lastError ?: IOException("Request failed for $url")
    }

    suspend fun fetchString(url: String, headers: Map<String, String> = emptyMap()): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val resp = sendStreamWithRetry(url, headers)
                decodeStream(resp).bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
        }

    suspend fun fetchJson(url: String, headers: Map<String, String> = emptyMap()): Result<JsonElement> =
        fetchString(url, headers).mapCatching { JsonParser.parseString(it) }

    suspend fun fetchReader(url: String, headers: Map<String, String> = emptyMap()): Result<Reader> =
        withContext(Dispatchers.IO) {
            runCatching {
                val resp = sendStreamWithRetry(url, headers)
                InputStreamReader(decodeStream(resp), Charsets.UTF_8)
            }
        }
}

interface WebSocketConnection {
    fun send(text: String)
    fun close()
    val isOpen: Boolean
}

fun webSocket(
    url: String,
    onMessage: (String) -> Unit = {},
    onOpen: () -> Unit = {},
    onClose: (Int, String) -> Unit = { _, _ -> },
    onError: (Throwable) -> Unit = {},
): WebSocketConnection = object : WebSocketConnection {
    override val isOpen: Boolean = false
    override fun send(text: String) {}
    override fun close() {}
}
