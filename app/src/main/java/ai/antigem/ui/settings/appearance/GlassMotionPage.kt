package ai.antigem.ui.settings.appearance

import ai.antigem.i18n.L
import ai.antigem.theme.GlassStrength
import ai.antigem.theme.LiquidGlass
import ai.antigem.theme.LocalUiSurfaceConfig
import ai.antigem.theme.ModernUi
import ai.antigem.ui.settings.LocalSettingsPresented
import ai.antigem.ui.settings.SettingsSection
import ai.antigem.ui.settings.components.*
import ai.antigem.ui.settings.search.SearchableSetting
import ai.antigem.ui.settings.search.searchDependency
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private enum class GlassDetail { BLUR, SATURATION, REFRACTION, TINT }

@Composable
internal fun GlassMotionPage() {
    val config = LocalUiSurfaceConfig.current
    val enabled = config.live
    val liquid = config.liquid
    var confirm by remember(enabled, LocalSettingsPresented.current) { mutableStateOf(false) }
    var blurPercent by remember(enabled, config.blurPercent) { mutableIntStateOf(config.blurPercent) }
    var draft by remember(liquid) { mutableStateOf(liquid ?: LiquidGlass()) }
    var detail by remember(liquid != null) {
        mutableStateOf(if (liquid == null) GlassDetail.BLUR else GlassDetail.REFRACTION)
    }
    searchDependency(!enabled, "settings.eta.effects", L.settings.eta.effects) {
        it == "settings.alpha.strength" || it.startsWith("settings.glass.")
    }
    searchDependency(enabled && liquid == null, "settings.glass.liquid", L.settings.glass.liquid) {
        it == "settings.glass.saturation" || it == "settings.glass.refraction" || it == "settings.glass.tint"
    }
    SettingsForm {
        part("material", "switch", "settings.eta.effects", "settings.glass.liquid") {
            SettingsCardRow {
                SearchableSetting(SettingsSection.GLASS_MOTION, L.settings.eta.effects, hint = L.settings.eta.effectsHint,
                    keywords = "glass blur liquid frosted solid") {
                    SettingsSwitch(L.settings.eta.effects, enabled, ModernUi::useEffects,
                        enabled = config.effectsAvailable,
                        hint = if (config.effectsAvailable) null else L.settings.eta.unavailable)
                }
                if (enabled) {
                    SettingsRule()
                    SearchableSetting(SettingsSection.GLASS_MOTION, L.settings.glass.liquid,
                        hint = L.settings.glass.cost, keywords = "pure liquid glass lens refraction") {
                        SettingsSwitch(L.settings.glass.liquid, liquid != null, {
                            if (it) confirm = true else ModernUi.disableLiquid()
                        }, hint = L.settings.glass.cost)
                    }
                }
            }
        }
        part("preview", "sample", "settings.alpha.preview") {
            SettingsCardRow {
                SearchableSetting(SettingsSection.GLASS_MOTION, L.settings.alpha.preview, keywords = "glass compare") {
                    Column {
                        SettingsGroupLabel(L.settings.alpha.preview)
                        // A drag updates only this sample. Commit the real surfaces once on release.
                        CompositionLocalProvider(LocalUiSurfaceConfig provides config.copy(
                            blurPercent = blurPercent,
                            liquid = if (liquid != null) draft else null
                        )) {
                            GlassPreview(L.settings.shell.percent(blurPercent))
                        }
                        if (enabled) Text(
                            when (detail) {
                                GlassDetail.BLUR -> L.settings.glass.blurSample
                                GlassDetail.SATURATION -> L.settings.glass.saturationSample
                                GlassDetail.REFRACTION -> L.settings.glass.refractionSample
                                GlassDetail.TINT -> L.settings.glass.tintSample
                            },
                            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                            minLines = 2, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        if (enabled) part("adjustments", "sliders", "settings.alpha.strength", "settings.glass.saturation",
            "settings.glass.refraction", "settings.glass.tint", "settings.glass.reset") {
            SettingsCardRow {
                SearchableSetting(SettingsSection.GLASS_MOTION, L.settings.alpha.strength, keywords = "glass blur radius percent") {
                    GlassSlider(L.settings.alpha.strength, blurPercent, GlassStrength.STRONG.percent,
                        { L.settings.shell.percent(it) }, {
                            detail = GlassDetail.BLUR
                            blurPercent = it
                        }, { ModernUi.useBlurPercent(blurPercent) })
                }
                if (liquid != null) {
                    val commit = { ModernUi.adjustLiquid(draft) }
                    SettingsRule()
                    SearchableSetting(SettingsSection.GLASS_MOTION, L.settings.glass.saturation, keywords = "glass color intensity") {
                        GlassSlider(L.settings.glass.saturation, draft.saturation, LiquidGlass.MAX_SATURATION,
                            { L.settings.shell.percent(it) }, {
                                detail = GlassDetail.SATURATION
                                draft = draft.copy(saturation = it)
                            }, commit)
                    }
                    SettingsRule()
                    SearchableSetting(SettingsSection.GLASS_MOTION, L.settings.glass.refraction, keywords = "glass bend lens distortion") {
                        GlassSlider(L.settings.glass.refraction, draft.refractionDp, LiquidGlass.MAX_REFRACTION,
                            { L.settings.glass.distance(it) }, {
                                detail = GlassDetail.REFRACTION
                                draft = draft.copy(refractionDp = it)
                            }, commit)
                    }
                    SettingsRule()
                    SearchableSetting(SettingsSection.GLASS_MOTION, L.settings.glass.tint, keywords = "glass surface opacity") {
                        GlassSlider(L.settings.glass.tint, draft.tint, LiquidGlass.MAX_TINT,
                            { L.settings.shell.percent(it) }, {
                                detail = GlassDetail.TINT
                                draft = draft.copy(tint = it)
                            }, commit)
                    }
                }
                SettingsRule()
                SearchableSetting(SettingsSection.GLASS_MOTION, L.settings.glass.reset, keywords = "blur liquid glass defaults") {
                    TextButton({
                        ModernUi.useBlurPercent(GlassStrength.STANDARD.percent)
                        if (liquid != null) ModernUi.adjustLiquid(LiquidGlass())
                    }, Modifier.fillMaxWidth(),
                        enabled = blurPercent != GlassStrength.STANDARD.percent || draft != LiquidGlass()) {
                        Text(L.settings.glass.reset)
                    }
                }
            }
        }
        part("motion", "switch", "settings.alpha.motion", "settings.alpha.tryMenu") {
            SettingsCardRow {
                SearchableSetting(SettingsSection.GLASS_MOTION, L.settings.alpha.motion, keywords = "dropdown popup transitions") {
                    SettingsSwitch(L.settings.alpha.motion, config.motionSupported && config.menuMotion, ModernUi::animateMenus,
                        enabled = config.motionSupported, hint = if (config.motionSupported) null else L.settings.alpha.motionUnavailable)
                }
                SettingsRule()
                var trial by remember { mutableStateOf("SYSTEM") }
                SearchableSetting(SettingsSection.GLASS_MOTION, L.settings.alpha.tryMenu) {
                    SettingsChoice(L.settings.alpha.tryMenu, trial, listOf("SYSTEM" to L.settings.eta.system,
                        "LIGHT" to L.settings.themeQuick.light, "DARK" to L.settings.themeQuick.dark)) { trial = it }
                }
            }
        }
        // The glass blurs the whole window every frame at full resolution; halving the
        // radius is the one lever that keeps the effect and drops most of its cost.
        part("performance", "switch", "settings.alpha.performance") {
            SettingsCardRow {
                SearchableSetting(SettingsSection.GLASS_MOTION, L.settings.alpha.performance,
                    hint = L.settings.alpha.performanceHint, keywords = "lag jank fps frame drop stutter smooth") {
                    SettingsSwitch(L.settings.alpha.performance, ModernUi.performanceMode, ModernUi::usePerformanceMode,
                        hint = L.settings.alpha.performanceHint)
                }
            }
        }
    }
    if (confirm && enabled && liquid == null && LocalSettingsPresented.current) {
        LiquidConfirmation { confirm = false }
    }
}

@Composable
private fun GlassSlider(
    title: String, value: Int, maximum: Int, format: (Int) -> String,
    change: (Int) -> Unit, finish: () -> Unit
) {
    Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        SettingsSlider(title, value.toFloat(), 0f..maximum.toFloat(), maximum - 1,
            { format(it.roundToInt()) }, { change(it.roundToInt()) }, onFinished = finish,
            adjustment = 1f, numericButtons = true)
    }
}

@Composable
private fun LiquidConfirmation(dismiss: () -> Unit) {
    var entry by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(L.settings.glass.warningTitle) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(L.settings.glass.warning)
                Text(ModernUi.LIQUID_CONFIRMATION, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                OutlinedTextField(
                    value = entry, onValueChange = { entry = it }, modifier = Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text(L.settings.glass.phrase) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false)
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                ModernUi.enableLiquid(entry)
                dismiss()
            }, enabled = entry == ModernUi.LIQUID_CONFIRMATION) { Text(L.settings.glass.enable) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(L.common.cancel) } }
    )
}
