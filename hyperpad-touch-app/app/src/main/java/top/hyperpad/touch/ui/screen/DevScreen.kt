package top.hyperpad.touch.ui.screen

import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.hyperpad.touch.R
import top.hyperpad.touch.data.AlgoSettings
import top.hyperpad.touch.data.DevStore
import top.hyperpad.touch.data.LogSettings
import top.hyperpad.touch.data.SystemProbe
import top.hyperpad.touch.ui.component.ConfirmDialog
import top.hyperpad.touch.ui.component.GlassLazyPageScaffold
import top.hyperpad.touch.ui.component.SectionTitleMargin
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.SliderDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import kotlin.math.roundToInt

/** 开发者选项：日志开关（log.conf）与规则权重调参（algo.conf，SIGHUP 热重载）。 */
@Composable
fun DevScreen(
    activity: ComponentActivity,
    state: MainUiState,
    onBack: () -> Unit,
    onPreviewNotices: () -> Unit,
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    var logs by remember { mutableStateOf(LogSettings()) }
    var algo by remember { mutableStateOf(AlgoSettings.DEFAULT) }
    var baseline by remember { mutableStateOf(AlgoSettings.DEFAULT) }
    var busy by remember { mutableStateOf(false) }
    var showResetDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching { DevStore.readLog() to DevStore.readAlgo() }
                .getOrDefault(LogSettings() to AlgoSettings.DEFAULT)
        }
        logs = loaded.first
        algo = loaded.second
        baseline = loaded.second
    }

    val dirty = algo != baseline
    val hasCustom = algo != AlgoSettings.DEFAULT || baseline != AlgoSettings.DEFAULT

    fun toast(res: Int) {
        Toast.makeText(activity, res, Toast.LENGTH_SHORT).show()
    }

    fun persistLogs(next: LogSettings, restartPalmdOnChange: Boolean = false) {
        logs = next
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { DevStore.writeLog(next) }.getOrDefault(false)
            }
            var restarted = false
            if (ok && restartPalmdOnChange) {
                val probe = state.probe
                val canRestart = probe != null && probe.rootOk && probe.moduleInstalled &&
                    !probe.moduleDisabled && !probe.halUnsupported
                if (canRestart) {
                    restarted = withContext(Dispatchers.IO) {
                        runCatching { SystemProbe.restartService("palmd") }.getOrDefault(false)
                    }
                    if (restarted) state.refresh()
                }
            }
            when {
                !ok -> toast(R.string.dev_toast_failed)
                restartPalmdOnChange && restarted -> toast(R.string.dev_toast_stroke_applied)
                else -> toast(R.string.dev_toast_log_saved)
            }
        }
    }

    fun persistAlgo(apply: suspend () -> Boolean, successToast: Int, after: () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { apply() }.getOrDefault(false)
            }
            busy = false
            if (ok) {
                after()
                toast(successToast)
            } else {
                toast(R.string.dev_toast_failed)
            }
        }
    }

    GlassLazyPageScaffold(
        title = stringResource(R.string.dev_title),
        listState = listState,
        includeNavBarBottomInset = true,
        navigationIcon = { TopBackButton(onClick = onBack) },
    ) { contentPadding, _ ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxHeight()
                .scrollEndHaptic()
                .overScrollVertical(),
            contentPadding = contentPadding,
            overscrollEffect = null,
        ) {
            item {
                Card(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    ArrowPreference(
                        title = stringResource(R.string.dev_preview_notices),
                        onClick = onPreviewNotices,
                    )
                }
            }

            item {
                SmallTitle(
                    text = stringResource(R.string.dev_section_logs),
                    insideMargin = SectionTitleMargin,
                )
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column {
                        SwitchPreference(
                            title = stringResource(R.string.dev_log_work_title),
                            summary = stringResource(R.string.dev_log_work_summary),
                            checked = logs.worklog,
                            enabled = !busy,
                            onCheckedChange = { persistLogs(logs.copy(worklog = it)) },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = colorScheme.dividerLine,
                        )
                        SwitchPreference(
                            title = stringResource(R.string.dev_log_stroke_title),
                            summary = stringResource(R.string.dev_log_stroke_summary),
                            checked = logs.strokelog,
                            enabled = !busy,
                            onCheckedChange = { persistLogs(logs.copy(strokelog = it), restartPalmdOnChange = true) },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = colorScheme.dividerLine,
                        )
                        Text(
                            text = stringResource(R.string.dev_log_hint),
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }
            }

            item {
                SmallTitle(
                    text = stringResource(R.string.dev_section_weights),
                    insideMargin = SectionTitleMargin,
                )
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column {
                        WeightSlider(
                            title = stringResource(R.string.dev_param_zone_r_min),
                            valueText = zoneRadiusText(algo.zoneRMin),
                            value = algo.zoneRMin,
                            min = 12000,
                            max = 36000,
                            step = 1000,
                            enabled = !busy,
                            onValueChange = { if (it != algo.zoneRMin) algo = algo.copy(zoneRMin = it) },
                        )
                        WeightSlider(
                            title = stringResource(R.string.dev_param_zone_r_max),
                            valueText = zoneRadiusText(algo.zoneRMax),
                            value = algo.zoneRMax,
                            min = 40000,
                            max = 100000,
                            step = 2500,
                            enabled = !busy,
                            onValueChange = { if (it != algo.zoneRMax) algo = algo.copy(zoneRMax = it) },
                        )
                        WeightSlider(
                            title = stringResource(R.string.dev_param_w_fringe),
                            valueText = weightText(algo.wFringe),
                            value = algo.wFringe,
                            min = 20,
                            max = 280,
                            step = 10,
                            enabled = !busy,
                            onValueChange = { if (it != algo.wFringe) algo = algo.copy(wFringe = it) },
                        )
                        WeightSlider(
                            title = stringResource(R.string.dev_param_w_core),
                            valueText = weightText(algo.wCore),
                            value = algo.wCore,
                            min = 300,
                            max = 900,
                            step = 25,
                            enabled = !busy,
                            onValueChange = { if (it != algo.wCore) algo = algo.copy(wCore = it) },
                        )
                        WeightSlider(
                            title = stringResource(R.string.dev_param_decay),
                            valueText = msText(algo.weightDecayMs),
                            value = algo.weightDecayMs,
                            min = 100,
                            max = 1200,
                            step = 50,
                            enabled = !busy,
                            onValueChange = { if (it != algo.weightDecayMs) algo = algo.copy(weightDecayMs = it) },
                        )
                        WeightSlider(
                            title = stringResource(R.string.dev_param_hold),
                            valueText = msText(algo.palmHoldMs),
                            value = algo.palmHoldMs,
                            min = 100,
                            max = 1000,
                            step = 50,
                            enabled = !busy,
                            onValueChange = { if (it != algo.palmHoldMs) algo = algo.copy(palmHoldMs = it) },
                        )
                        WeightSlider(
                            title = stringResource(R.string.dev_param_edge_band),
                            valueText = edgeBandText(algo.edgeBand),
                            value = algo.edgeBand,
                            min = 0,
                            max = 20000,
                            step = 1000,
                            enabled = !busy,
                            onValueChange = { if (it != algo.edgeBand) algo = algo.copy(edgeBand = it) },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = colorScheme.dividerLine,
                        )
                        Text(
                            text = stringResource(R.string.dev_weights_hint),
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = {
                            if (dirty) {
                                val snapshot = algo
                                persistAlgo(
                                    apply = { DevStore.writeAlgo(snapshot) },
                                    successToast = R.string.dev_toast_saved,
                                    after = { baseline = snapshot },
                                )
                            }
                        },
                        modifier = Modifier.weight(1f),
                        enabled = !busy && dirty,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(
                            text = stringResource(R.string.dev_save_apply),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Button(
                        onClick = { if (hasCustom) showResetDialog = true },
                        modifier = Modifier.weight(1f),
                        enabled = !busy && hasCustom,
                        colors = ButtonDefaults.buttonColors(),
                    ) {
                        Text(
                            text = stringResource(R.string.dev_reset_defaults),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }

    ConfirmDialog(
        show = showResetDialog,
        title = stringResource(R.string.dev_reset_confirm_title),
        confirmText = stringResource(R.string.dev_reset_confirm_ok),
        dismissText = stringResource(R.string.dev_reset_confirm_cancel),
        onDismiss = { showResetDialog = false },
        onConfirm = {
            showResetDialog = false
            persistAlgo(
                apply = { DevStore.resetAlgo() },
                successToast = R.string.dev_toast_reset,
                after = {
                    algo = AlgoSettings.DEFAULT
                    baseline = AlgoSettings.DEFAULT
                },
            )
        },
    )
}

private fun snapToStep(raw: Float, min: Int, max: Int, step: Int): Int =
    ((raw / step).roundToInt() * step).coerceIn(min, max)

private fun zoneRadiusText(v: Int): String = "$v（≈${v / 100} px）"
private fun weightText(v: Int): String = "$v（权重）"
private fun msText(v: Int): String = "$v ms"
private fun edgeBandText(v: Int): String =
    if (v == 0) "0（关闭）" else "$v（≈${v / 100} px）"

/** 数值滑块行：标题左对齐、当前值右对齐（带单位），下方为 Miuix 滑块。 */
@Composable
private fun WeightSlider(
    title: String,
    valueText: String,
    value: Int,
    min: Int,
    max: Int,
    step: Int,
    enabled: Boolean,
    onValueChange: (Int) -> Unit,
) {
    val steps = ((max - min) / step) - 1
    SliderPreference(
        value = value.toFloat(),
        onValueChange = { raw -> onValueChange(snapToStep(raw, min, max, step)) },
        title = title,
        valueText = valueText,
        enabled = enabled,
        valueRange = min.toFloat()..max.toFloat(),
        steps = steps,
        hapticEffect = SliderDefaults.SliderHapticEffect.Step,
    )
}
