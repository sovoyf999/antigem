package ai.antigem.theme

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Shared by the main chat, floating chat and settings. Persist names so adding options won't change a choice. */
internal object ModernUi {
    var blurPercent by mutableStateOf(GlassStrength.STANDARD.percent)
        private set
    private var liquidEnabled by mutableStateOf(false)
    private var liquid by mutableStateOf(LiquidGlass())
    const val LIQUID_CONFIRMATION = "iknowitmaycauselag"

    fun enableLiquid(confirmation: String) {
        if (!effects || confirmation != LIQUID_CONFIRMATION) return
        liquidEnabled = true
        prefs.edit().putBoolean("liquid_glass", true).apply()
    }

    fun disableLiquid() {
        liquidEnabled = false
        prefs.edit().putBoolean("liquid_glass", false).apply()
    }

    fun adjustLiquid(value: LiquidGlass) {
        liquid = value
        prefs.edit()
            .putInt("liquid_saturation", value.saturation)
            .putInt("liquid_refraction_dp", value.refractionDp)
            .putInt("liquid_tint", value.tint)
            .apply()
    }

    var menuMotion by mutableStateOf(false)
        private set

    /** Halves the glass blur radius: the library blurs the whole window per frame at full resolution. */
    var performanceMode by mutableStateOf(false)
        private set

    fun usePerformanceMode(value: Boolean) {
        performanceMode = value
        prefs.edit().putBoolean("glass_performance_mode", value).apply()
    }
    val motionSupported get() = shadersAvailable()

    fun useBlurPercent(percent: Int) {
        blurPercent = percent.coerceIn(0, GlassStrength.STRONG.percent)
        prefs.edit().putString("glass_strength", blurPercent.toString()).apply()
    }

    fun animateMenus(value: Boolean) {
        menuMotion = value
        prefs.edit().putBoolean("menu_motion", value).apply()
    }

    enum class Marker { MONO, COLOR, NAME, HIDDEN }

    private lateinit var prefs: SharedPreferences
    var effects by mutableStateOf(false)
        private set
    var marker by mutableStateOf(Marker.HIDDEN)
        private set
    var monochromeFilters by mutableStateOf(false)
        private set
    var compact by mutableStateOf(true)
        private set
    var economical = false
        private set

    fun init(context: Context) {
        prefs = context.getSharedPreferences("anti_gem_sync_prefs", Context.MODE_PRIVATE)
        economical = Build.VERSION.SDK_INT < 29 || context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true
        // The old wallpaper blur is unrelated. Only migrate the chat surface choice once.
        effects = if (prefs.contains("chat_effects")) prefs.getBoolean("chat_effects", false)
        else {
            val initial = !economical && shadersAvailable() && prefs.getString("chat_material", "LIQUID") == "LIQUID"
            prefs.edit().putBoolean("chat_effects", initial).apply()
            initial
        }
        blurPercent = readBlurPercent(prefs.getString("glass_strength", null))
        // Off by default: a capable phone keeps the full glass. A phone that drops
        // frames can turn it on and keep the effect at half the blur radius.
        performanceMode = prefs.getBoolean("glass_performance_mode", false)
        // The legacy LIQUID migration above authorizes standard blur only.
        liquidEnabled = effects && prefs.getBoolean("liquid_glass", false)
        val defaults = LiquidGlass()
        liquid = LiquidGlass(
            prefs.getInt("liquid_saturation", defaults.saturation).coerceIn(0, LiquidGlass.MAX_SATURATION),
            prefs.getInt("liquid_refraction_dp", defaults.refractionDp).coerceIn(0, LiquidGlass.MAX_REFRACTION),
            prefs.getInt("liquid_tint", defaults.tint).coerceIn(0, LiquidGlass.MAX_TINT),
        )
        menuMotion = prefs.getBoolean("menu_motion", Build.VERSION.SDK_INT >= 35 && !economical && motionSupported)
        val savedMarker = prefs.getString("chat_agent_marker", null)
        marker = Marker.entries.firstOrNull { it.name == savedMarker } ?: Marker.HIDDEN
        monochromeFilters = prefs.getBoolean("chat_monochrome_filters", false)
        compact = prefs.getBoolean("chat_compact_agents", true)
    }

    fun useEffects(value: Boolean) {
        effects = value
        val edit = prefs.edit().putBoolean("chat_effects", value)
        if (!value) {
            liquidEnabled = false
            edit.putBoolean("liquid_glass", false)
        }
        edit.apply()
    }

    private fun shadersAvailable(view: View? = null) = chatEffectsAvailable(
        Build.VERSION.SDK_INT, accelerated = view?.isHardwareAccelerated ?: true, preview = view?.isInEditMode == true
    ) { top.yukonga.miuix.kmp.material.isRuntimeShaderSupported() }

    fun effectsAvailable(view: View) = shadersAvailable(view)

    fun surfaceConfig(available: Boolean): UiSurfaceConfig = UiSurfaceConfig(
        effects = effects,
        effectsAvailable = available,
        // Every glass surface reads this one value: the performance mode is applied
        // here so no call site can forget it.
        blurPercent = effectiveBlurPercent(blurPercent, performanceMode),
        menuMotion = menuMotion,
        motionSupported = motionSupported,
        liquid = if (effects && available && liquidEnabled) liquid else null,
    )

    fun chooseMarker(value: Marker) {
        marker = value
        prefs.edit().putString("chat_agent_marker", value.name).apply()
    }

    fun useMonochromeFilters(value: Boolean) {
        monochromeFilters = value
        prefs.edit().putBoolean("chat_monochrome_filters", value).apply()
    }

    fun useCompactPicker(value: Boolean) {
        compact = value
        prefs.edit().putBoolean("chat_compact_agents", value).apply()
    }
}
