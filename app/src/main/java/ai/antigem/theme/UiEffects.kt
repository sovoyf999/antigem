package ai.antigem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassMaterial
import top.yukonga.miuix.kmp.material.GlassStyle

// Desktop still offers these presets. Android also reads their names from older installs.
internal enum class GlassStrength(val percent: Int) { LIGHT(45), STANDARD(100), STRONG(160) }

internal fun readBlurPercent(saved: String?): Int =
    saved?.toIntOrNull()?.coerceIn(0, GlassStrength.STRONG.percent)
        ?: GlassStrength.entries.firstOrNull { it.name == saved }?.percent
        ?: GlassStrength.STANDARD.percent

internal enum class SessionMarker { MONO, COLOR, NAME, HIDDEN }

// Keep the library call lazy. The blur AAR targets API 33 even when the app runs on API 24.
internal inline fun chatEffectsAvailable(
    sdk: Int, accelerated: Boolean, preview: Boolean, shaderSupported: () -> Boolean
): Boolean = sdk >= 33 && accelerated && !preview && shaderSupported()

internal fun GlassMaterial.adjustBlur(percent: Int): GlassMaterial =
    if (percent == GlassStrength.STANDARD.percent) this else copy(blurRadius = blurRadius * (percent / 100f))

/**
 * The blur radius the glass actually samples at, given the user's strength and the performance mode.
 *
 * The miuix glass pipeline blurs the whole window at full resolution
 * (`GlassPipeline.configureEffects` calls `blurWithFullBackdrop`, and it never
 * sets `BackdropEffectScope.downscaleFactor`, which stays at 1.0). The cost of
 * that pass grows with the radius, so a lower radius is the one lever an app
 * has without forking the library. Performance mode halves it: the surface
 * still reads as frosted glass, and the per-frame blur pass gets materially
 * cheaper.
 */
internal const val PERFORMANCE_BLUR_PERCENT = 50

internal fun effectiveBlurPercent(strength: Int, performanceMode: Boolean): Int =
    if (!performanceMode) strength.coerceIn(0, GlassStrength.STRONG.percent)
    else (strength.coerceIn(0, GlassStrength.STRONG.percent) * PERFORMANCE_BLUR_PERCENT / 100)
        .coerceAtLeast(1)

@Immutable
internal data class LiquidGlass(
    val saturation: Int = 120,
    val refractionDp: Int = 19,
    val tint: Int = 20,
) {
    companion object {
        const val MAX_SATURATION = 200
        const val MAX_REFRACTION = 32
        const val MAX_TINT = 80
    }

    fun style(base: GlassStyle, surface: Color): GlassStyle = base.copy(
        blend = base.blend.copy(saturation = saturation / 100f, brightness = 0f),
        // Use the shader's final mix so tint has the same meaning in light and dark mode.
        inner = base.inner.copy(tint = surface, tintStrength = 0f, colorMix = 0f, colorPow = 1f),
        background = base.background.copy(unShade = tint / 100f),
        // Miuix subtracts the rim width from thickness at the silhouette. A wider
        // rim would bend the image backwards at the low end of the slider.
        edge = base.edge.copy(
            width = minOf(base.edge.width, refractionDp.coerceAtLeast(1) * GlassDefaults.SourceDensity),
            thickness = refractionDp * GlassDefaults.SourceDensity,
        ),
        // Thickness alone leaves the curved edge displacing pixels at zero.
        refract = if (refractionDp == 0) base.refract.copy(ior = 1f) else base.refract,
    )
}

/** Platform-provided glass/blur and menu motion state read by shared surfaces and overlays. */
@Immutable
internal data class UiSurfaceConfig(
    val effects: Boolean = false,
    val effectsAvailable: Boolean = false,
    val blurPercent: Int = GlassStrength.STANDARD.percent,
    val menuMotion: Boolean = false,
    val motionSupported: Boolean = false,
    val liquid: LiquidGlass? = null,
) {
    val live: Boolean get() = effects && effectsAvailable
}

internal val LocalUiSurfaceConfig = compositionLocalOf { UiSurfaceConfig() }
