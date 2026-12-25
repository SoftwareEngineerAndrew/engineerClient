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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object WebUtils {
    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    class InputStreamException(val statusCode: Int, message: String) : IOException(message)

    suspend fun fetchString(url: String, headers: Map<String, String> = emptyMap()): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .header("User-Agent", "EngineerClient")
                    .GET()
                headers.forEach { (k, v) -> builder.header(k, v) }
                val resp = client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
                if (resp.statusCode() !in 200..299) {
                    throw InputStreamException(resp.statusCode(), "HTTP ${resp.statusCode()} for $url")
                }
                resp.body()
            }
        }

    suspend fun fetchJson(url: String, headers: Map<String, String> = emptyMap()): Result<JsonElement> =
        fetchString(url, headers).mapCatching { JsonParser.parseString(it) }

    suspend fun fetchReader(url: String, headers: Map<String, String> = emptyMap()): Result<Reader> =
        fetchString(url, headers).map { it.reader() }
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
