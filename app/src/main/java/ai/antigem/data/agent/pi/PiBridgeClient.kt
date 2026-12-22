package ai.antigem.data.agent.pi

import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.AgyBridgeService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/** Pi's protocol keeps growing; unknown fields are ignored rather than failing a parse. */
internal val PiJson = Json { ignoreUnknownKeys = true; explicitNulls = false; isLenient = true }

/** Pi is turned off on the bridge (`--no-pi`), or the bridge predates Pi support. */
class PiUnavailableException(message: String, val disabled: Boolean = false, val outdated: Boolean = false) : Exception(message)

/** The bridge answered, but Pi rejected the command or could not run it. */
class PiRpcException(message: String, val notInstalled: Boolean = false) : Exception(message)

/** `GET /api/pi/status`. */
@Serializable
data class PiStatus(
    val running: Boolean = false,
    val installed: Boolean = false,
    val bin: String = "",
    val error: String = "",
    val started_at: Long = 0,
    val last_seq: Long = 0,
)

/** One session event as the bridge numbers it. [type] is Pi's own event type (`agent_start`, `message_update`, …). */
@Serializable
data class PiEvent(
    val seq: Long = 0,
    val type: String = "",
    /** The whole original record, so a newer Pi field reaches the app without a bridge change. */
    val data: JsonElement? = null,
    val at: Long = 0,
)

/**
 * Talks to Pi through the bridge (`/api/pi/`).
 *
 * Pi runs in RPC mode on the bridge's side: one command in, one response out, plus a stream of session events. This
 * client owns the HTTP shape of that, so [PiChatBackend] deals in commands and events rather than URLs.
 */
class PiBridgeClient(private val baseUrl: String = "") {

    private val client = AgyBridgeService.instance.client

    private fun base(): String = (baseUrl.ifBlank { AuthPreferences.currentBridgeHttpUrl }).trimEnd('/')

    /** `GET /api/pi/status`; null when the bridge has no Pi support (an older bridge answers 404). */
    suspend fun status(): PiStatus? = withContext(Dispatchers.IO) {
        val resp = get("/api/pi/status") ?: return@withContext null
        resp.use {
            if (it.code == 404) return@use null
            if (!it.isSuccessful) throw unavailable(it)
            PiJson.decodeFromString(PiStatus.serializer(), it.body?.string().orEmpty())
        }
    }

    /**
     * Runs one RPC command and returns its `data`. [command] is Pi's own shape
     * (`{"type":"prompt","message":"…"}`), so a new Pi command needs no change here.
     */
    suspend fun rpc(command: JsonObject): JsonElement = withContext(Dispatchers.IO) {
        val body = PiJson.encodeToString(JsonObject.serializer(), command)
        val request = Request.Builder()
            .url(base() + "/api/pi/rpc")
            .post(body.toRequestBody(JSON))
            .build()
        client.newCall(request).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (resp.code == 404) throw PiUnavailableException("The bridge has no Pi support", outdated = true)
            val parsed = runCatching { PiJson.parseToJsonElement(text) as? JsonObject }.getOrNull()
            val success = (parsed?.get("success") as? kotlinx.serialization.json.JsonPrimitive)?.content == "true"
            if (!success) {
                val error = (parsed?.get("error") as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?: "Pi rejected the command (${resp.code})"
                if (resp.code == 503 && error.contains("not installed", ignoreCase = true)) {
                    throw PiRpcException(error, notInstalled = true)
                }
                throw PiRpcException(error)
            }
            parsed?.get("data") ?: kotlinx.serialization.json.JsonNull
        }
    }

    /** Switches the process to a saved chat. An empty [sessionId] starts a new one. */
    suspend fun switchSession(sessionId: String) {
        rpc(buildJsonObject {
            put("type", "switch_session")
            if (sessionId.isNotEmpty()) put("sessionId", sessionId)
        })
    }

    suspend fun abort() {
        runCatching { rpc(buildJsonObject { put("type", "abort") }) }
    }

    /** The event stream, replaying from [since]. Reconnects on a dropped socket. */
    fun events(since: Long = 0): Flow<PiEvent> = callbackFlow {
        var lastSeq = since
        var socket: WebSocket? = null

        fun open() {
            val request = Request.Builder()
                .url(base() + "/api/pi/ws?since=$lastSeq")
                .build()
            socket = client.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).build()
                .newWebSocket(request, object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val event = runCatching { PiJson.decodeFromString(PiEvent.serializer(), text) }.getOrNull()
                            ?: return
                        if (event.seq > lastSeq) lastSeq = event.seq
                        trySendBlocking(event)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        close()
                    }
                })
        }
        open()
        awaitClose { socket?.close(1000, "client closing") }
    }.buffer(256)

    private fun get(path: String): Response? = runCatching {
        client.newCall(Request.Builder().url(base() + path).build()).execute()
    }.getOrNull()

    private fun unavailable(resp: Response): PiUnavailableException =
        if (resp.code == 404) PiUnavailableException("The bridge has no Pi support", outdated = true)
        else PiUnavailableException("Pi is unavailable (${resp.code})", disabled = resp.code == 503)

    private companion object {
        val JSON = "application/json".toMediaType()
    }
}
