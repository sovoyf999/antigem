package ai.antigem.data.agent.pi

import ai.antigem.data.agent.AgentChatBackend
import ai.antigem.data.agent.ChatSessionStore
import ai.antigem.data.agent.queue.PendingMessage
import ai.antigem.data.agent.queue.QueueDelivery
import ai.antigem.data.agent.queue.QueueTurn
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.MessageRole
import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The Pi agent's chats, driven through the bridge's `/api/pi/` RPC transport.
 *
 * Pi owns its own session files on the bridge's side: this backend keeps the app's [Conversation] list and the
 * messages it has seen, switches Pi to the open chat with `switch_session`, and turns Pi's event stream
 * (`agent_start`, `message_start`/`message_update`/`message_end`, `turn_end`, `agent_end`, tool events) into
 * [ChatMessage]s.
 *
 * The protocol lives in Pi, not here: a command is a JSON object Pi documents, so a new Pi feature reaches the app by
 * sending that command — this class only maps the events it needs to draw a chat.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PiChatBackend(
    private val application: Application,
    private val backendScope: CoroutineScope,
    private val store: ChatSessionStore,
    val prefs: PiPreferences,
    val client: PiBridgeClient = PiBridgeClient(),
    /** Model and thinking level picked here become the defaults for new chats (false for Jarvis' own chats). */
    private val rememberChoices: Boolean = true,
) : AgentChatBackend {

    override val kind = AgentKind.PI

    private val worker = Dispatchers.IO

    override val conversations: StateFlow<List<Conversation>> = store.conversations.asStateFlow()
    override val currentConversation: StateFlow<Conversation?> = store.currentConversation.asStateFlow()
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    override val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()
    private val _conversationError = MutableStateFlow<String?>(null)
    override val conversationError: StateFlow<String?> = _conversationError.asStateFlow()
    private val _isStreaming = MutableStateFlow(false)
    override val isStreaming: StateFlow<Boolean> = _isStreaming.asStateFlow()
    private val _queueTurn = MutableStateFlow<QueueTurn?>(null)
    override val queueTurn: StateFlow<QueueTurn?> = _queueTurn.asStateFlow()
    private val _isLoadingConversation = MutableStateFlow(false)
    override val isLoadingConversation: StateFlow<Boolean> = _isLoadingConversation.asStateFlow()

    /** A turn of the chat on screen is running. */
    val isCurrentChatActivelyRunning: StateFlow<Boolean> = _isStreaming.asStateFlow()

    private val _status = MutableStateFlow<PiStatus?>(null)
    /** The bridge's last status answer (installed, running, log). */
    val status: StateFlow<PiStatus?> = _status.asStateFlow()

    // Members the chat screen reads across every agent; Pi has no quota or model list yet,
    // so these are the honest empty values rather than a fake list.
    private val _availableModels = MutableStateFlow<List<ai.antigem.domain.model.AiModel>>(emptyList())
    val availableModels: StateFlow<List<ai.antigem.domain.model.AiModel>> = _availableModels.asStateFlow()
    private val _isRefreshingModels = MutableStateFlow(false)
    val isRefreshingModels: StateFlow<Boolean> = _isRefreshingModels.asStateFlow()
    private val _queuedMessages = MutableStateFlow<List<ai.antigem.domain.model.QueuedMessage>>(emptyList())
    val queuedMessages: StateFlow<List<ai.antigem.domain.model.QueuedMessage>> = _queuedMessages.asStateFlow()
    private val _isCurrentChatBackgroundActive = MutableStateFlow(false)
    val isCurrentChatBackgroundActive: StateFlow<Boolean> = _isCurrentChatBackgroundActive.asStateFlow()

    private val _selectedModelId = MutableStateFlow(prefs.model.value)
    /** "provider/model" of the chat on screen (blank: Pi's default route). */
    val selectedModelId: StateFlow<String> = _selectedModelId.asStateFlow()
    private val _thinking = MutableStateFlow(prefs.thinking.value)
    /** Thinking level of the chat on screen (blank: the model's default). */
    val thinking: StateFlow<String> = _thinking.asStateFlow()

    /** The chat the event stream is describing (the app's conversation id). */
    private var attachedId: String? = null
    private var eventsJob: Job? = null
    private var lastSeq = 0L

    private fun isPi(conv: Conversation?) = conv?.agent == AgentKind.PI

    /** Opens the chat on screen in Pi and starts following its events. */
    fun ensureStarted() {
        val conv = store.currentConversation.value ?: return
        if (!isPi(conv)) return
        if (eventsJob?.isActive == true && attachedId == conv.id) return
        attachedId = conv.id
        eventsJob?.cancel()
        eventsJob = backendScope.launch(worker) {
            runCatching { client.switchSession(conv.sessionId) }
                .onFailure { _conversationError.value = it.message }
            client.events(lastSeq).collect { event ->
                lastSeq = event.seq
                handle(event)
            }
        }
        refreshStatus()
    }

    private fun refreshStatus() {
        backendScope.launch(worker) {
            runCatching { client.status() }.onSuccess { _status.value = it }
        }
    }

    /** Turns one Pi event into chat state. Unknown event types are ignored on purpose. */
    private fun handle(event: PiEvent) {
        val data = event.data?.let { runCatching { it.jsonObject }.getOrNull() } ?: return
        when (event.type) {
            "agent_start" -> _isStreaming.value = true

            "message_start" -> {
                val message = data["message"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: return
                val role = message["role"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                if (role == "assistant") {
                    upsertAssistant(streaming = true, text = "")
                }
            }

            "message_update" -> {
                val delta = data["assistantMessageEvent"]?.let { runCatching { it.jsonObject }.getOrNull() }
                val type = delta?.get("type")?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                if (type == "text_delta") {
                    val text = delta["delta"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }.orEmpty()
                    appendAssistant(text)
                }
            }

            "message_end" -> {
                val message = data["message"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: return
                val role = message["role"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                if (role == "assistant") {
                    val whole = assistantText(message)
                    if (whole.isNotEmpty()) setAssistant(whole)
                    upsertAssistant(streaming = false, text = null)
                }
            }

            "turn_end" -> upsertAssistant(streaming = false, text = null)

            "agent_end", "agent_settled" -> {
                _isStreaming.value = false
                upsertAssistant(streaming = false, text = null)
            }
        }
    }

    /** The text of one assistant message record (`content` is a string or a list of blocks). */
    private fun assistantText(message: JsonObject): String {
        val content = message["content"] ?: return ""
        return when (content) {
            is JsonPrimitive -> content.content
            is kotlinx.serialization.json.JsonArray -> content.mapNotNull { block ->
                runCatching {
                    val o = block.jsonObject
                    if (o["type"]?.jsonPrimitive?.content == "text") o["text"]?.jsonPrimitive?.content else null
                }.getOrNull()
            }.joinToString("")
            else -> ""
        }
    }

    /** Adds to (or replaces) the reply being written. */
    private fun upsertAssistant(streaming: Boolean, text: String?) {
        val conv = store.currentConversation.value ?: return
        val current = _messages.value
        val index = current.indexOfLast { it.role == MessageRole.ASSISTANT }
        if (index >= 0 && current[index].isStreaming) {
            val old = current[index]
            _messages.value = current.toMutableList().also {
                it[index] = old.copy(
                    content = text ?: old.content,
                    isStreaming = streaming,
                )
            }
        } else if (streaming) {
            _messages.value = current + ChatMessage(
                conversationId = conv.id,
                role = MessageRole.ASSISTANT,
                content = text.orEmpty(),
                isStreaming = true,
            )
        }
    }

    private fun appendAssistant(delta: String) {
        if (delta.isEmpty()) return
        val current = _messages.value
        val index = current.indexOfLast { it.role == MessageRole.ASSISTANT }
        if (index >= 0 && current[index].isStreaming) {
            val old = current[index]
            _messages.value = current.toMutableList().also { it[index] = old.copy(content = old.content + delta) }
        } else {
            upsertAssistant(streaming = true, text = delta)
        }
    }

    private fun setAssistant(text: String) {
        val current = _messages.value
        val index = current.indexOfLast { it.role == MessageRole.ASSISTANT }
        if (index >= 0) {
            _messages.value = current.toMutableList().also { it[index] = current[index].copy(content = text) }
        }
    }

    // --- AgentChatBackend ---------------------------------------------------

    override fun startNewChat(draft: Conversation?) {
        val conv = draft ?: Conversation(agent = AgentKind.PI)
        store.currentConversation.value = conv
        _messages.value = emptyList()
        attachedId = conv.id
        backendScope.launch(worker) {
            runCatching { client.switchSession(conv.sessionId) }
        }
    }

    override fun selectConversation(id: String) {
        val conv = store.conversations.value.firstOrNull { it.id == id } ?: return
        store.currentConversation.value = conv
        _messages.value = emptyList()
        attachedId = id
        ensureStarted()
    }

    override fun sendMessage(content: String, delivery: QueueDelivery?) {
        val conv = store.currentConversation.value ?: return
        val text = content.trim()
        if (text.isEmpty()) return

        _messages.value = _messages.value + ChatMessage(
            conversationId = conv.id,
            role = MessageRole.USER,
            content = text,
        )
        _isStreaming.value = true

        backendScope.launch(worker) {
            runCatching {
                client.rpc(buildJsonObject {
                    put("type", "prompt")
                    put("message", text)
                })
            }.onFailure {
                _isStreaming.value = false
                _conversationError.value = it.message
                upsertAssistant(streaming = false, text = null)
            }
        }
    }

    override fun stopStreaming() {
        backendScope.launch(worker) { runCatching { client.abort() } }
        _isStreaming.value = false
        upsertAssistant(streaming = false, text = null)
    }

    override suspend fun interruptForQueue(turn: QueueTurn, message: PendingMessage): Boolean = withContext(worker) {
        runCatching { client.abort() }.isSuccess
    }

    override fun deleteConversation(id: String) {
        if (attachedId == id) {
            attachedId = null
            _messages.value = emptyList()
        }
    }

    override fun forkConversation(id: String) = Unit
    override fun retryConnections() = refreshStatus()
    override fun onAppForegrounded() = ensureStarted()

    /** Model and thinking level chosen in the picker become the defaults for new chats. */
    fun selectModel(modelId: String) {
        _selectedModelId.value = modelId
        if (rememberChoices) prefs.setModel(modelId)
        backendScope.launch(worker) {
            runCatching {
                client.rpc(buildJsonObject {
                    put("type", "set_model")
                    put("model", PiPreferences.modelOf(modelId))
                    put("provider", PiPreferences.providerOf(modelId))
                })
            }
        }
    }

    fun selectThinking(level: String) {
        _thinking.value = level
        if (rememberChoices) prefs.setThinking(level)
        backendScope.launch(worker) {
            runCatching {
                client.rpc(buildJsonObject {
                    put("type", "set_thinking_level")
                    put("level", level)
                })
            }
        }
    }

    /** Detaches the event stream (the app went to the background). */
    fun detach() {
        eventsJob?.cancel()
        eventsJob = null
    }
}
