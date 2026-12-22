package ai.antigem.data.agent.pi

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pi choices the app remembers: the model and thinking level for new chats.
 *
 * A model is "provider/model" as Pi reports it (`local/trae-cn/deepseek-v4.1-flash-max`), because provider ids never
 * hold a "/" while model ids may. Blank means Pi's own default route.
 */
class PiPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("pi_prefs", Context.MODE_PRIVATE)

    private val _model = MutableStateFlow(prefs.getString(KEY_MODEL, "").orEmpty())
    val model: StateFlow<String> = _model.asStateFlow()

    private val _thinking = MutableStateFlow(prefs.getString(KEY_THINKING, "").orEmpty())
    /** Thinking level ("off", "low", "medium", "high", …); blank = the model's default. */
    val thinking: StateFlow<String> = _thinking.asStateFlow()

    fun setModel(id: String) {
        prefs.edit().putString(KEY_MODEL, id).apply()
        _model.value = id
    }

    fun setThinking(level: String) {
        prefs.edit().putString(KEY_THINKING, level).apply()
        _thinking.value = level
    }

    companion object {
        private const val KEY_MODEL = "model"
        private const val KEY_THINKING = "thinking"

        /** "provider" + "model" → "provider/model" ("" when either is missing). */
        fun join(provider: String?, model: String?): String =
            if (provider.isNullOrBlank() || model.isNullOrBlank()) "" else "$provider/$model"

        /** "provider/model" → provider (the first segment; model ids may carry more). */
        fun providerOf(id: String): String = id.substringBefore('/', "")

        /** "provider/model" → model. */
        fun modelOf(id: String): String = id.substringAfter('/', id)
    }
}
