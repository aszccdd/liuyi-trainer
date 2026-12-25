package com.liuyi.trainer.ui

import android.os.SystemClock
import android.speech.tts.TextToSpeech
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.liuyi.trainer.model.CUSTOM_MAX_REPS
import com.liuyi.trainer.model.CUSTOM_MAX_REST_SECONDS
import com.liuyi.trainer.model.CUSTOM_MAX_SETS
import com.liuyi.trainer.model.CUSTOM_MIN_REPS
import com.liuyi.trainer.model.CUSTOM_MIN_REST_SECONDS
import com.liuyi.trainer.model.CadencePhase
import com.liuyi.trainer.model.CadenceProfile
import com.liuyi.trainer.model.CustomTrainingPlan
import com.liuyi.trainer.model.CustomTrainingSetConfig
import com.liuyi.trainer.model.DeviceVoiceOption
import com.liuyi.trainer.model.VoiceGuideMode
import com.liuyi.trainer.model.WorkoutSetResult
import com.liuyi.trainer.model.trackLiveCadence
import kotlinx.coroutines.delay
import java.time.Instant
import java.util.Locale

private const val CUSTOM_TICK_MS = 100L
private const val CUSTOM_PREP_COUNTDOWN_SECONDS = 3
private const val CUSTOM_FIRST_SET_ANNOUNCE_MS = 2200L
private const val CUSTOM_NEXT_SET_ANNOUNCE_MS = 2800L

private sealed interface CustomRunStage {
    /**
     * Announcing the upcoming set before the 3-2-1 countdown starts.
     */
    data class Announcing(
        val setIndex: Int,
        val isFirstSet: Boolean,
        val durationMs: Long,
        val elapsedMs: Long = 0L,
        val queueAfterRestCountdown: Boolean = false,
    ) : CustomRunStage

    /**
     * Counting down 3 -> 2 -> 1 before entering the active cadence loop.
     */
    data class Countdown(
        val setIndex: Int,
        val remainingMs: Long = CUSTOM_PREP_COUNTDOWN_SECONDS * 1000L,
    ) : CustomRunStage

    /**
     * Active set following the existing eccentric-hold-concentric cadence loop.
     */
    data class RunningSet(
        val setIndex: Int,
        val setStartedAtUtc: Instant,
        val elapsedMs: Long = 0L,
    ) : CustomRunStage

    /**
     * Automatic rest countdown between sets.
     */
    data class Resting(
        val completedSetIndex: Int,
        val totalRestMs: Long,
        val remainingMs: Long,
    ) : CustomRunStage

    /**
     * All sets completed automatically.
     */
    data class Completed(
        val sessionEndedAtUtc: Instant,
    ) : CustomRunStage
}

/**
 * Keeps the screen awake while custom multi-set training is active.
 */
@Composable
private fun KeepScreenOnEffect(enabled: Boolean = true) {
    val view = LocalView.current
    DisposableEffect(view, enabled) {
        val previous = view.keepScreenOn
        if (enabled) {
            view.keepScreenOn = true
        }
        onDispose {
            view.keepScreenOn = previous
        }
    }
}

/**
 * Lightweight TTS speaker controller reused across the whole hands-free session
 * so announcements never suffer engine re-creation delay during transitions.
 */
private class CustomSpeechController(
    private val context: android.content.Context,
) {
    private var engine: TextToSpeech? = null
    private var ready: Boolean = false
    private var pendingText: String? = null
    private var pendingVoiceId: String = ""
    private var utteranceCounter: Long = 0L

    init {
        engine = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                applyVoice(pendingVoiceId)
                val queued = pendingText
                pendingText = null
                if (!queued.isNullOrBlank()) {
                    speakNow(queued)
                }
            }
        }
    }

    fun applyVoice(voiceId: String) {
        pendingVoiceId = voiceId
        val tts = engine ?: return
        if (!ready) return
        if (voiceId.isBlank()) {
            tts.language = Locale.SIMPLIFIED_CHINESE
        } else {
            val matched = tts.voices?.firstOrNull { it.name == voiceId }
            if (matched != null) {
                tts.voice = matched
            } else {
                tts.language = Locale.SIMPLIFIED_CHINESE
            }
        }
    }

    fun speak(text: String, enabled: Boolean, queueAdd: Boolean = false) {
        if (!enabled || text.isBlank()) return
        if (!ready) {
            pendingText = text
            return
        }
        speakNow(text, queueAdd = queueAdd)
    }

    private fun speakNow(text: String, queueAdd: Boolean = false) {
        val tts = engine ?: return
        if (pendingVoiceId.isNotBlank() && runCatching { tts.voice?.name }.getOrNull() != pendingVoiceId) {
            runCatching {
                tts.voices?.firstOrNull { it.name == pendingVoiceId }?.let { tts.voice = it }
            }
        }
        val mode = if (queueAdd) TextToSpeech.QUEUE_ADD else TextToSpeech.QUEUE_FLUSH
        utteranceCounter += 1L
        tts.speak(text, mode, null, "custom_tts_$utteranceCounter")
    }

    fun stop() {
        pendingText = null
        runCatching { engine?.stop() }
    }

    fun shutdown() {
        pendingText = null
        ready = false
        runCatching {
            engine?.stop()
            engine?.shutdown()
        }
        engine = null
    }
}

@Composable
private fun rememberCustomSpeechController(
    selectedVoiceId: String,
): CustomSpeechController {
    val context = LocalContext.current
    val controller = remember(context) { CustomSpeechController(context) }

    LaunchedEffect(controller, selectedVoiceId) {
        controller.applyVoice(selectedVoiceId)
    }

    DisposableEffect(controller) {
        onDispose {
            controller.shutdown()
        }
    }
    return controller
}

@Composable
private fun CustomScreenTopBar(
    title: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        SteelCompactButton(
            text = actionLabel,
            onClick = onAction,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun CustomPlanConfigScreen(
    context: ExerciseContext,
    plan: CustomTrainingPlan,
    eccentricSeconds: Int,
    bottomPauseSeconds: Int,
    concentricSeconds: Int,
    speechEnabled: Boolean,
    voiceGuideMode: VoiceGuideMode,
    availableVoices: List<DeviceVoiceOption> = emptyList(),
    selectedVoiceId: String = "",
    restCountdownVoiceEnabled: Boolean,
    onAddSet: () -> Unit,
    onRemoveSet: (Int) -> Unit,
    onUpdateSetReps: (Int, Int) -> Unit,
    onUpdateSetRestSeconds: (Int, Int) -> Unit,
    onUpdateEccentricSeconds: (Int) -> Unit,
    onUpdateBottomPauseSeconds: (Int) -> Unit,
    onUpdateConcentricSeconds: (Int) -> Unit,
    onUpdateSpeechEnabled: (Boolean) -> Unit,
    onUpdateVoiceGuideMode: (VoiceGuideMode) -> Unit,
    onUpdateSelectedVoice: (String) -> Unit = {},
    onUpdateRestCountdownVoiceEnabled: (Boolean) -> Unit = {},
    onBack: () -> Unit,
    onStartTraining: () -> Unit,
) {
    val rawCycleSeconds = eccentricSeconds + bottomPauseSeconds + concentricSeconds
    val effectiveCycleSeconds = rawCycleSeconds.coerceAtLeast(1)
    val estimatedSeconds = plan.estimatedDurationSeconds(effectiveCycleSeconds)

    PrisonSurface {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical)),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                CustomScreenTopBar(
                    title = "自定义循环训练",
                    actionLabel = "返回",
                    onAction = onBack,
                )

                // Overview card
                SteelPanel {
                    SectionKicker(text = "全程免手动 · 自动切换")
                    Text(
                        text = "${context.family.titleZh} · ${context.step.label}",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CustomInfoChip(text = "${plan.totalSets} 组")
                        CustomInfoChip(text = "共 ${plan.totalTargetReps} 次")
                        CustomInfoChip(text = "约 ${formatCustomDuration(estimatedSeconds.toLong())}")
                        CustomInfoChip(text = "节奏 $eccentricSeconds-$bottomPauseSeconds-$concentricSeconds")
                    }
                    MutedBody(
                        text = "点击“开始训练”后，系统将自动完成准备倒数、起落停引导、组间休息与下一组衔接，全程无需触碰屏幕。配置会自动保存。",
                    )
                }

                // Rhythm & Voice reuse card
                SteelPanel(soft = true) {
                    SteelSectionHeader(
                        title = "动作节奏与语音",
                        subtitle = "复用全局设置",
                    )
                    CustomTempoSliderRow(
                        label = "下落",
                        value = eccentricSeconds,
                        onValueChange = onUpdateEccentricSeconds,
                    )
                    CustomTempoSliderRow(
                        label = "停顿",
                        value = bottomPauseSeconds,
                        onValueChange = onUpdateBottomPauseSeconds,
                    )
                    CustomTempoSliderRow(
                        label = "起身",
                        value = concentricSeconds,
                        onValueChange = onUpdateConcentricSeconds,
                    )
                    if (rawCycleSeconds == 0) {
                        MutedBody(text = "当前三项均为 0 秒，执行时将按最小 1 秒/次循环以防异常跳过。")
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "TTS 语音播报",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            MutedBody(
                                text = if (speechEnabled) {
                                    "已开启 · 休息倒计时播报${if (restCountdownVoiceEnabled) "开启" else "关闭"}"
                                } else {
                                    "已关闭（建议开启以获得免手动体验）"
                                },
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = speechEnabled,
                            onCheckedChange = onUpdateSpeechEnabled,
                        )
                    }
                    if (speechEnabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(
                                VoiceGuideMode.Command to "起落停",
                                VoiceGuideMode.Counting to "报数",
                                VoiceGuideMode.Breathing to "呼吸",
                            ).forEach { (mode, label) ->
                                CustomModeChip(
                                    text = label,
                                    selected = voiceGuideMode == mode,
                                    onClick = { onUpdateVoiceGuideMode(mode) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }

                        CustomVoicePersonSelector(
                            voices = availableVoices,
                            selectedVoiceId = selectedVoiceId,
                            onSelect = onUpdateSelectedVoice,
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .border(
                                    width = 1.dp,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                                    shape = RoundedCornerShape(14.dp),
                                )
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.24f))
                                .clickable {
                                    onUpdateRestCountdownVoiceEnabled(!restCountdownVoiceEnabled)
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "休息末秒播报",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                )
                                MutedBody(
                                    text = if (restCountdownVoiceEnabled) {
                                        "休息最后 3 秒播报 3、2、1"
                                    } else {
                                        "休息结束时直接播报下一组开始"
                                    },
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Switch(
                                checked = restCountdownVoiceEnabled,
                                onCheckedChange = onUpdateRestCountdownVoiceEnabled,
                            )
                        }
                    }
                }

                // Per-set list card
                SteelPanel(soft = true) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "各组计划",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            MutedBody(text = "新增一组时默认沿用上一组次数与休息")
                        }
                        SteelCompactButton(
                            text = "+ 新增一组",
                            onClick = onAddSet,
                            enabled = plan.sets.size < CUSTOM_MAX_SETS,
                        )
                    }

                    plan.sets.forEachIndexed { index, setConfig ->
                        CustomSetConfigCard(
                            setNumber = index + 1,
                            isLastSet = index == plan.sets.lastIndex,
                            canDelete = plan.sets.size > 1,
                            config = setConfig,
                            onDelete = { onRemoveSet(index) },
                            onUpdateReps = { reps -> onUpdateSetReps(index, reps) },
                            onUpdateRestSeconds = { seconds -> onUpdateSetRestSeconds(index, seconds) },
                        )
                    }

                    if (plan.sets.size < CUSTOM_MAX_SETS) {
                        SteelSecondaryButton(
                            text = "＋ 添加第 ${plan.sets.size + 1} 组（沿用上一组）",
                            onClick = onAddSet,
                        )
                    }
                }
            }

            // Sticky bottom safe-area action bar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f))
                    .border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(0.85f)) {
                        Text(
                            text = "${plan.totalSets} 组 · ${plan.totalTargetReps} 次",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "预计 ${formatCustomDuration(estimatedSeconds.toLong())}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SteelPrimaryButton(
                        text = "开始训练",
                        onClick = onStartTraining,
                        modifier = Modifier.weight(1.15f),
                    )
                }
            }
        }
    }
}

@Composable
private fun CustomVoicePersonSelector(
    voices: List<DeviceVoiceOption>,
    selectedVoiceId: String,
    onSelect: (String) -> Unit,
) {
    if (voices.isEmpty()) {
        MutedBody(text = "当前设备没有返回可选语音人物，将继续使用系统默认语音。")
        return
    }

    val selectedLabel = voices.firstOrNull { it.id == selectedVoiceId }?.label
        ?: if (selectedVoiceId.isNotBlank()) selectedVoiceId else "系统默认"
    var expanded by remember(selectedVoiceId, voices.size) { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                    shape = RoundedCornerShape(14.dp),
                )
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.24f))
                .clickable { expanded = true }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "语音人物",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                )
                Text(
                    text = selectedLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "展开",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
                fontWeight = FontWeight.Bold,
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.fillMaxWidth(0.88f),
        ) {
            voices.forEach { voice ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (selectedVoiceId == voice.id) "当前: ${voice.label}" else voice.label,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelect(voice.id)
                    },
                )
            }
        }
    }
}

@Composable
private fun CustomInfoChip(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun CustomModeChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .border(
                width = 1.dp,
                color = if (selected) {
                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f)
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
                },
                shape = RoundedCornerShape(14.dp),
            )
            .background(
                if (selected) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                } else {
                    MaterialTheme.colorScheme.surface.copy(alpha = 0.24f)
                },
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CustomTempoSliderRow(
    label: String,
    value: Int,
    onValueChange: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(36.dp),
            maxLines = 1,
        )
        Slider(
            value = value.toFloat(),
            onValueChange = { onValueChange(it.toInt()) },
            valueRange = 0f..5f,
            steps = 4,
            modifier = Modifier.weight(1f),
            thumb = {
                SliderDefaults.Thumb(
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    thumbSize = DpSize(16.dp, 16.dp),
                )
            },
        )
        Text(
            text = "${value}s",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(32.dp),
            textAlign = TextAlign.End,
            maxLines = 1,
        )
    }
}

@Composable
private fun CustomSetConfigCard(
    setNumber: Int,
    isLastSet: Boolean,
    canDelete: Boolean,
    config: CustomTrainingSetConfig,
    onDelete: () -> Unit,
    onUpdateReps: (Int) -> Unit,
    onUpdateRestSeconds: (Int) -> Unit,
) {
    var repsText by remember(config.id) { mutableStateOf(config.targetReps.toString()) }
    var restText by remember(config.id) { mutableStateOf(config.restAfterSeconds.toString()) }

    LaunchedEffect(config.targetReps) {
        if (repsText.toIntOrNull() != config.targetReps) {
            repsText = config.targetReps.toString()
        }
    }
    LaunchedEffect(config.restAfterSeconds) {
        if (restText.toIntOrNull() != config.restAfterSeconds) {
            restText = config.restAfterSeconds.toString()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                shape = RoundedCornerShape(18.dp),
            )
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.32f))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.primary)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = "第 $setNumber 组",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            if (canDelete) {
                SteelCompactButton(
                    text = "删除",
                    onClick = onDelete,
                )
            }
        }

        // Target reps row - safe for narrow screens & large font
        CustomStepperRow(
            label = "目标次数",
            unitLabel = "次",
            textValue = repsText,
            onTextChange = { raw ->
                val digits = raw.filter(Char::isDigit).take(3)
                repsText = digits
                val parsed = digits.toIntOrNull()
                if (parsed != null && parsed in CUSTOM_MIN_REPS..CUSTOM_MAX_REPS) {
                    onUpdateReps(parsed)
                }
            },
            onDecrement = {
                val next = (config.targetReps - 1).coerceIn(CUSTOM_MIN_REPS, CUSTOM_MAX_REPS)
                repsText = next.toString()
                onUpdateReps(next)
            },
            onIncrement = {
                val next = (config.targetReps + 1).coerceIn(CUSTOM_MIN_REPS, CUSTOM_MAX_REPS)
                repsText = next.toString()
                onUpdateReps(next)
            },
            decrementEnabled = config.targetReps > CUSTOM_MIN_REPS,
            incrementEnabled = config.targetReps < CUSTOM_MAX_REPS,
        )

        if (!isLastSet) {
            CustomStepperRow(
                label = "组后休息",
                unitLabel = "秒",
                textValue = restText,
                onTextChange = { raw ->
                    val digits = raw.filter(Char::isDigit).take(3)
                    restText = digits
                    val parsed = digits.toIntOrNull()
                    if (parsed != null && parsed in CUSTOM_MIN_REST_SECONDS..CUSTOM_MAX_REST_SECONDS) {
                        onUpdateRestSeconds(parsed)
                    }
                },
                onDecrement = {
                    val next = (config.restAfterSeconds - 5).coerceIn(
                        CUSTOM_MIN_REST_SECONDS,
                        CUSTOM_MAX_REST_SECONDS,
                    )
                    restText = next.toString()
                    onUpdateRestSeconds(next)
                },
                onIncrement = {
                    val next = (config.restAfterSeconds + 5).coerceIn(
                        CUSTOM_MIN_REST_SECONDS,
                        CUSTOM_MAX_REST_SECONDS,
                    )
                    restText = next.toString()
                    onUpdateRestSeconds(next)
                },
                decrementEnabled = config.restAfterSeconds > CUSTOM_MIN_REST_SECONDS,
                incrementEnabled = config.restAfterSeconds < CUSTOM_MAX_REST_SECONDS,
                stepHint = "±5",
            )
        } else {
            MutedBody(text = "最后一组，完成后自动结束本次训练，无需休息。")
        }
    }
}

@Composable
private fun CustomStepperRow(
    label: String,
    unitLabel: String,
    textValue: String,
    onTextChange: (String) -> Unit,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    decrementEnabled: Boolean,
    incrementEnabled: Boolean,
    stepHint: String? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (stepHint != null) {
                Text(
                    text = "步进 $stepHint$unitLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SteelCompactButton(
                text = "−",
                onClick = onDecrement,
                enabled = decrementEnabled,
            )
            OutlinedTextField(
                value = textValue,
                onValueChange = onTextChange,
                modifier = Modifier.weight(1f),
                singleLine = true,
                textStyle = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                ),
                suffix = {
                    Text(
                        text = unitLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                shape = RoundedCornerShape(12.dp),
            )
            SteelCompactButton(
                text = "+",
                onClick = onIncrement,
                enabled = incrementEnabled,
            )
        }
    }
}

@Composable
fun CustomPlanRunScreen(
    context: ExerciseContext,
    plan: CustomTrainingPlan,
    eccentricSeconds: Int,
    bottomPauseSeconds: Int,
    concentricSeconds: Int,
    speechEnabled: Boolean,
    voiceGuideMode: VoiceGuideMode,
    selectedVoiceId: String,
    restCountdownVoiceEnabled: Boolean,
    saveMessage: String?,
    onRunningStateChanged: (Boolean) -> Unit,
    onSaveCompleted: (
        familyId: String,
        stepLevel: Int,
        restPresetSeconds: Int,
        sessionStartedAtUtc: Instant,
        sessionEndedAtUtc: Instant,
        completedSets: List<WorkoutSetResult>,
    ) -> Unit,
    onBackToConfig: () -> Unit,
    onBackHome: () -> Unit,
    onOpenHistory: () -> Unit,
) {
    val safePlan = remember(plan) { plan.normalized() }
    val cadenceProfile = remember(eccentricSeconds, bottomPauseSeconds, concentricSeconds) {
        val total = eccentricSeconds + bottomPauseSeconds + concentricSeconds
        if (total <= 0) {
            CadenceProfile(
                id = "custom_loop_fallback_1-0-0",
                label = "1-0-0 兜底节奏",
                eccentricSeconds = 1,
                bottomPauseSeconds = 0,
                concentricSeconds = 0,
                topPauseSeconds = 0,
                source = "用户自定义多组循环训练",
            )
        } else {
            CadenceProfile(
                id = "custom_loop_${eccentricSeconds}-${bottomPauseSeconds}-${concentricSeconds}",
                label = "$eccentricSeconds-$bottomPauseSeconds-$concentricSeconds 自定义节奏",
                eccentricSeconds = eccentricSeconds,
                bottomPauseSeconds = bottomPauseSeconds,
                concentricSeconds = concentricSeconds,
                topPauseSeconds = 0,
                source = "用户自定义多组循环训练",
            )
        }
    }

    val speechController = rememberCustomSpeechController(selectedVoiceId = selectedVoiceId)
    val currentSpeechEnabled by rememberUpdatedState(speechEnabled)
    val currentVoiceGuideMode by rememberUpdatedState(voiceGuideMode)
    val currentRestVoiceEnabled by rememberUpdatedState(restCountdownVoiceEnabled)

    var runEpoch by remember { mutableIntStateOf(0) }
    var sessionStartedAtUtc by remember(runEpoch) { mutableStateOf(Instant.now()) }
    var stage by remember(runEpoch) {
        mutableStateOf<CustomRunStage>(
            CustomRunStage.Announcing(
                setIndex = 0,
                isFirstSet = true,
                durationMs = CUSTOM_FIRST_SET_ANNOUNCE_MS,
            ),
        )
    }
    var isPaused by remember(runEpoch) { mutableStateOf(false) }
    var showExitConfirm by remember { mutableStateOf(false) }
    var totalActiveElapsedMs by remember(runEpoch) { mutableLongStateOf(0L) }
    val completedSets = remember(runEpoch) { mutableStateListOf<WorkoutSetResult>() }

    // Deduplication tokens for spoken cues
    var lastSpokenAnnounceKey by remember(runEpoch) { mutableStateOf<String?>(null) }
    var lastSpokenCountdownKey by remember(runEpoch) { mutableStateOf<String?>(null) }
    var lastSpokenCadenceKey by remember(runEpoch) { mutableStateOf<String?>(null) }
    var lastSpokenRestCountdownKey by remember(runEpoch) { mutableStateOf<String?>(null) }
    var didSaveSession by remember(runEpoch) { mutableStateOf(false) }

    val isLive = stage !is CustomRunStage.Completed
    KeepScreenOnEffect(enabled = isLive)

    LaunchedEffect(isLive, isPaused) {
        onRunningStateChanged(isLive && !isPaused)
    }
    DisposableEffect(Unit) {
        onDispose {
            onRunningStateChanged(false)
        }
    }

    // Immediate speech for initial announcing stage
    LaunchedEffect(stage, runEpoch) {
        when (val current = stage) {
            is CustomRunStage.Announcing -> {
                val key = "announce-${current.setIndex}-${current.isFirstSet}"
                if (lastSpokenAnnounceKey != key) {
                    lastSpokenAnnounceKey = key
                    val setNum = current.setIndex + 1
                    val text = if (current.isFirstSet) {
                        "第${setNum}组开始，准备"
                    } else {
                        "休息结束，第${setNum}组开始，准备"
                    }
                    speechController.speak(
                        text = text,
                        enabled = currentSpeechEnabled,
                        queueAdd = current.queueAfterRestCountdown,
                    )
                }
            }

            is CustomRunStage.Countdown -> {
                val sec = ((current.remainingMs + 999L) / 1000L).toInt().coerceIn(1, CUSTOM_PREP_COUNTDOWN_SECONDS)
                val key = "countdown-${current.setIndex}-$sec"
                if (lastSpokenCountdownKey != key) {
                    lastSpokenCountdownKey = key
                    speechController.speak(sec.toString(), enabled = currentSpeechEnabled)
                }
            }

            is CustomRunStage.RunningSet -> {
                val progress = trackLiveCadence(cadenceProfile, current.elapsedMs)
                val phaseSecond = ((progress.phaseElapsedMs / 1000L).toInt() + 1).coerceAtLeast(1)
                val cuePair = customBuildCadenceSpeechCue(
                    setIndex = current.setIndex,
                    phase = progress.phase,
                    phaseSecond = phaseSecond,
                    repIndex = progress.completedRepCount,
                    voiceGuideMode = currentVoiceGuideMode,
                    speechEnabled = currentSpeechEnabled,
                )
                if (cuePair != null && lastSpokenCadenceKey != cuePair.first) {
                    lastSpokenCadenceKey = cuePair.first
                    val shouldQueueAfterStart = current.elapsedMs < 500L && progress.completedRepCount == 0
                    speechController.speak(
                        cuePair.second,
                        enabled = currentSpeechEnabled,
                        queueAdd = shouldQueueAfterStart,
                    )
                }
            }

            is CustomRunStage.Resting -> {
                val remainingSec = ((current.remainingMs + 999L) / 1000L).toInt()
                if (currentRestVoiceEnabled &&
                    current.totalRestMs >= 5000L &&
                    remainingSec in 1..3
                ) {
                    val key = "rest-${current.completedSetIndex}-$remainingSec"
                    if (lastSpokenRestCountdownKey != key) {
                        lastSpokenRestCountdownKey = key
                        speechController.speak(remainingSec.toString(), enabled = currentSpeechEnabled)
                    }
                }
            }

            is CustomRunStage.Completed -> {
                if (!didSaveSession) {
                    didSaveSession = true
                    onSaveCompleted(
                        context.family.id,
                        context.step.level,
                        safePlan.sets.firstOrNull()?.restAfterSeconds ?: 30,
                        sessionStartedAtUtc,
                        current.sessionEndedAtUtc,
                        completedSets.toList(),
                    )
                }
            }
        }
    }

    // Core hands-free ticker loop (drift-free using SystemClock.elapsedRealtime)
    LaunchedEffect(runEpoch, isPaused, isLive) {
        if (!isLive || isPaused) return@LaunchedEffect
        var lastTickMs = SystemClock.elapsedRealtime()

        while (true) {
            delay(CUSTOM_TICK_MS)
            val nowMs = SystemClock.elapsedRealtime()
            val dt = (nowMs - lastTickMs).coerceIn(0L, 500L)
            lastTickMs = nowMs

            totalActiveElapsedMs += dt
            val current = stage

            stage = when (current) {
                is CustomRunStage.Announcing -> {
                    val nextElapsed = current.elapsedMs + dt
                    if (nextElapsed >= current.durationMs) {
                        CustomRunStage.Countdown(
                            setIndex = current.setIndex,
                            remainingMs = CUSTOM_PREP_COUNTDOWN_SECONDS * 1000L,
                        )
                    } else {
                        current.copy(elapsedMs = nextElapsed)
                    }
                }

                is CustomRunStage.Countdown -> {
                    val nextRemaining = (current.remainingMs - dt).coerceAtLeast(0L)
                    if (nextRemaining <= 0L) {
                        val startedAt = Instant.now()
                        if (current.setIndex == 0 && completedSets.isEmpty()) {
                            sessionStartedAtUtc = startedAt
                        }
                        speechController.speak("开始", enabled = currentSpeechEnabled)
                        CustomRunStage.RunningSet(
                            setIndex = current.setIndex,
                            setStartedAtUtc = startedAt,
                            elapsedMs = 0L,
                        )
                    } else {
                        current.copy(remainingMs = nextRemaining)
                    }
                }

                is CustomRunStage.RunningSet -> {
                    val nextElapsed = current.elapsedMs + dt
                    val setConfig = safePlan.sets.getOrNull(current.setIndex)
                    val targetReps = setConfig?.targetReps ?: 1
                    val progress = trackLiveCadence(cadenceProfile, nextElapsed)

                    if (progress.completedRepCount >= targetReps) {
                        val endedAt = Instant.now()
                        completedSets.add(
                            WorkoutSetResult(
                                familyId = context.family.id,
                                stepLevel = context.step.level,
                                startedAtUtc = current.setStartedAtUtc,
                                endedAtUtc = endedAt,
                                elapsedMs = nextElapsed,
                                cadenceProfileId = cadenceProfile.id,
                                completedRepCount = targetReps,
                                lastCompletedPhase = CadencePhase.Rising,
                            ),
                        )

                        val isLastSet = current.setIndex >= safePlan.sets.lastIndex
                        if (isLastSet) {
                            speechController.speak(
                                "本组结束，本次训练全部完成",
                                enabled = currentSpeechEnabled,
                            )
                            CustomRunStage.Completed(sessionEndedAtUtc = endedAt)
                        } else {
                            val restSeconds = setConfig?.restAfterSeconds ?: 0
                            if (restSeconds > 0) {
                                speechController.speak(
                                    "本组结束，休息${restSeconds}秒",
                                    enabled = currentSpeechEnabled,
                                )
                                CustomRunStage.Resting(
                                    completedSetIndex = current.setIndex,
                                    totalRestMs = restSeconds * 1000L,
                                    remainingMs = restSeconds * 1000L,
                                )
                            } else {
                                speechController.speak(
                                    "本组结束，第${current.setIndex + 2}组开始，准备",
                                    enabled = currentSpeechEnabled,
                                )
                                lastSpokenAnnounceKey = "announce-${current.setIndex + 1}-false"
                                CustomRunStage.Announcing(
                                    setIndex = current.setIndex + 1,
                                    isFirstSet = false,
                                    durationMs = CUSTOM_NEXT_SET_ANNOUNCE_MS,
                                )
                            }
                        }
                    } else {
                        current.copy(elapsedMs = nextElapsed)
                    }
                }

                is CustomRunStage.Resting -> {
                    val nextRemaining = (current.remainingMs - dt).coerceAtLeast(0L)
                    if (nextRemaining <= 0L) {
                        CustomRunStage.Announcing(
                            setIndex = current.completedSetIndex + 1,
                            isFirstSet = false,
                            durationMs = CUSTOM_NEXT_SET_ANNOUNCE_MS,
                            queueAfterRestCountdown = currentRestVoiceEnabled && current.totalRestMs >= 5000L,
                        )
                    } else {
                        current.copy(remainingMs = nextRemaining)
                    }
                }

                is CustomRunStage.Completed -> {
                    break
                }
            }
        }
    }

    if (showExitConfirm) {
        AlertDialog(
            onDismissRequest = { showExitConfirm = false },
            title = {
                Text(text = "退出自定义训练？", fontWeight = FontWeight.Bold)
            },
            text = {
                Text("当前训练尚未全部完成，退出后将返回配置页。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showExitConfirm = false
                        speechController.stop()
                        onBackToConfig()
                    },
                ) {
                    Text("确认退出")
                }
            },
            dismissButton = {
                TextButton(onClick = { showExitConfirm = false }) {
                    Text("继续训练")
                }
            },
        )
    }

    val currentSetIndexDisplay = when (val current = stage) {
        is CustomRunStage.Announcing -> current.setIndex + 1
        is CustomRunStage.Countdown -> current.setIndex + 1
        is CustomRunStage.RunningSet -> current.setIndex + 1
        is CustomRunStage.Resting -> current.completedSetIndex + 1
        is CustomRunStage.Completed -> safePlan.totalSets
    }

    PrisonSurface {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical)),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                CustomScreenTopBar(
                    title = when (stage) {
                        is CustomRunStage.Announcing,
                        is CustomRunStage.Countdown -> "准备开始"
                        is CustomRunStage.RunningSet -> "训练执行"
                        is CustomRunStage.Resting -> "组间休息"
                        is CustomRunStage.Completed -> "训练完成"
                    },
                    actionLabel = if (stage is CustomRunStage.Completed) "返回配置" else "退出",
                    onAction = {
                        if (stage is CustomRunStage.Completed) {
                            speechController.stop()
                            onBackToConfig()
                        } else {
                            showExitConfirm = true
                        }
                    },
                )

                // Top progress overview strip
                SteelPanel(soft = true) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${context.family.titleZh} · ${context.step.label}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        CustomInfoChip(text = "第 $currentSetIndexDisplay / ${safePlan.totalSets} 组")
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val doneReps = completedSets.sumOf { it.completedRepCount }
                        MutedBody(
                            text = "已完成 ${completedSets.size}/${safePlan.totalSets} 组 · 累计 $doneReps/${safePlan.totalTargetReps} 次 · 总计 ${formatCustomDuration(totalActiveElapsedMs / 1000L)}",
                        )
                    }
                }

                // Stage-specific main panel
                when (val current = stage) {
                    is CustomRunStage.Announcing -> {
                        val setConfig = safePlan.sets.getOrNull(current.setIndex)
                        SteelPanel {
                            SectionKicker(text = if (current.isFirstSet) "准备就绪" else "休息结束 · 衔接下一组")
                            Text(
                                text = "第 ${current.setIndex + 1} 组",
                                style = MaterialTheme.typography.displayLarge,
                                fontWeight = FontWeight.Black,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = "目标 ${setConfig?.targetReps ?: 0} 次 · 节奏 ${cadenceProfile.label}",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.secondary,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            MutedBody(text = "马上进入 3-2-1 倒计时，请保持屏幕常亮并做好起始姿势。")
                        }
                    }

                    is CustomRunStage.Countdown -> {
                        val sec = ((current.remainingMs + 999L) / 1000L).toInt().coerceIn(1, CUSTOM_PREP_COUNTDOWN_SECONDS)
                        val setConfig = safePlan.sets.getOrNull(current.setIndex)
                        SteelPanel {
                            SectionKicker(text = "第 ${current.setIndex + 1} 组倒计时")
                            Text(
                                text = sec.toString(),
                                style = MaterialTheme.typography.displayLarge,
                                fontWeight = FontWeight.Black,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = "目标 ${setConfig?.targetReps ?: 0} 次",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    is CustomRunStage.RunningSet -> {
                        val setConfig = safePlan.sets.getOrNull(current.setIndex)
                        val targetReps = setConfig?.targetReps ?: 1
                        val progress = trackLiveCadence(cadenceProfile, current.elapsedMs)
                        val phaseSecond = ((progress.phaseElapsedMs / 1000L).toInt() + 1).coerceAtLeast(1)
                        val phaseProgress = if (progress.phaseTotalMs > 0L) {
                            (progress.phaseElapsedMs.toFloat() / progress.phaseTotalMs.toFloat()).coerceIn(0f, 1f)
                        } else {
                            1f
                        }
                        val phaseColor = when (progress.phase) {
                            CadencePhase.Lowering -> Color(0xFF64B5F6)
                            CadencePhase.BottomHold -> Color(0xFFFFB74D)
                            CadencePhase.Rising -> Color(0xFF81C784)
                        }
                        val cueText = progress.phase.customCueText(voiceGuideMode, phaseSecond)
                        val currentRepNumber = (progress.completedRepCount + 1).coerceAtMost(targetReps)

                        CustomCadenceRingPanel(
                            currentRep = currentRepNumber,
                            targetReps = targetReps,
                            phaseLabel = progress.phase.customDisplayLabel(),
                            cueText = cueText,
                            phaseProgress = phaseProgress,
                            phaseColor = phaseColor,
                            isPaused = isPaused,
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CustomMetricBox(
                                modifier = Modifier.weight(1f),
                                label = "已完成",
                                value = "${progress.completedRepCount} / $targetReps",
                            )
                            CustomMetricBox(
                                modifier = Modifier.weight(1f),
                                label = "本组用时",
                                value = formatCustomDuration(current.elapsedMs / 1000L),
                            )
                        }

                        val nextSet = safePlan.sets.getOrNull(current.setIndex + 1)
                        SteelPanel(soft = true) {
                            MutedBody(
                                text = if (nextSet != null) {
                                    "本组结束后自动休息 ${setConfig?.restAfterSeconds ?: 0} 秒，然后进入第 ${current.setIndex + 2} 组（${nextSet.targetReps} 次）。"
                                } else {
                                    "当前为最后一组，完成后将自动结束本次训练并保存记录。"
                                },
                            )
                        }
                    }

                    is CustomRunStage.Resting -> {
                        val nextSetIndex = current.completedSetIndex + 1
                        val nextSet = safePlan.sets.getOrNull(nextSetIndex)
                        val remainingSec = ((current.remainingMs + 999L) / 1000L).toInt().coerceAtLeast(0)
                        val restProgress = if (current.totalRestMs > 0L) {
                            (1f - current.remainingMs.toFloat() / current.totalRestMs.toFloat()).coerceIn(0f, 1f)
                        } else {
                            1f
                        }

                        SteelPanel {
                            SectionKicker(text = if (isPaused) "休息已暂停" else "自动休息中 · 无需操作")
                            Text(
                                text = formatCustomDuration(remainingSec.toLong()),
                                style = MaterialTheme.typography.displayLarge,
                                fontWeight = FontWeight.Black,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(10.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(restProgress)
                                        .height(10.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(MaterialTheme.colorScheme.secondary),
                                )
                            }
                            Text(
                                text = "下一组：第 ${nextSetIndex + 1} 组 · ${nextSet?.targetReps ?: 0} 次",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            MutedBody(text = "倒计时结束后将自动播报并开始下一组准备倒数。")
                        }
                    }

                    is CustomRunStage.Completed -> {
                        val totalReps = completedSets.sumOf { it.completedRepCount }
                        SteelPanel {
                            SectionKicker(text = "全部完成")
                            Text(
                                text = "共 ${completedSets.size} 组 · $totalReps 次",
                                style = MaterialTheme.typography.displayMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            MutedBody(
                                text = "总耗时 ${formatCustomDuration(totalActiveElapsedMs / 1000L)} · ${saveMessage ?: "正在保存训练记录…"}",
                            )
                        }

                        SteelPanel(soft = true) {
                            SteelSectionHeader(
                                title = "各组完成明细",
                                subtitle = "${completedSets.size} 组",
                            )
                            completedSets.forEachIndexed { idx, result ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "第 ${idx + 1} 组",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        text = "${result.completedRepCount} 次 · ${formatCustomDuration(result.elapsedMs / 1000L)}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (idx != completedSets.lastIndex) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                                }
                            }
                        }
                    }
                }
            }

            // Bottom backup manual controls (always inside safe-area)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f))
                    .border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                when (val current = stage) {
                    is CustomRunStage.Completed -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                SteelPrimaryButton(
                                    text = "再练一次",
                                    onClick = {
                                        speechController.stop()
                                        runEpoch += 1
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                                SteelSecondaryButton(
                                    text = "查看历史",
                                    onClick = {
                                        speechController.stop()
                                        onOpenHistory()
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            SteelSecondaryButton(
                                text = "回到首页",
                                onClick = {
                                    speechController.stop()
                                    onBackHome()
                                },
                            )
                        }
                    }

                    is CustomRunStage.Resting -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SteelSecondaryButton(
                                text = if (isPaused) "继续休息" else "暂停",
                                onClick = { isPaused = !isPaused },
                                modifier = Modifier.weight(1f),
                            )
                            SteelPrimaryButton(
                                text = "跳过休息",
                                onClick = {
                                    isPaused = false
                                    stage = CustomRunStage.Announcing(
                                        setIndex = current.completedSetIndex + 1,
                                        isFirstSet = false,
                                        durationMs = CUSTOM_NEXT_SET_ANNOUNCE_MS,
                                    )
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    else -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SteelSecondaryButton(
                                text = if (isPaused) "继续" else "暂停",
                                onClick = { isPaused = !isPaused },
                                modifier = Modifier.weight(1f),
                            )
                            SteelSecondaryButton(
                                text = "退出训练",
                                onClick = { showExitConfirm = true },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CustomCadenceRingPanel(
    currentRep: Int,
    targetReps: Int,
    phaseLabel: String,
    cueText: String,
    phaseProgress: Float,
    phaseColor: Color,
    isPaused: Boolean,
) {
    SteelPanel {
        SectionKicker(text = if (isPaused) "已暂停" else "节奏引导中")
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(224.dp)
                    .clip(CircleShape)
                    .border(
                        width = 6.dp,
                        brush = Brush.sweepGradient(
                            listOf(
                                MaterialTheme.colorScheme.primary,
                                MaterialTheme.colorScheme.secondary,
                                MaterialTheme.colorScheme.primary,
                            ),
                        ),
                        shape = CircleShape,
                    )
                    .background(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.surfaceVariant,
                                MaterialTheme.colorScheme.background,
                            ),
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(208.dp)
                        .border(10.dp, MaterialTheme.colorScheme.surfaceVariant, CircleShape),
                )
                Canvas(modifier = Modifier.size(208.dp)) {
                    drawArc(
                        color = phaseColor,
                        startAngle = -90f,
                        sweepAngle = 360f * phaseProgress,
                        useCenter = false,
                        style = Stroke(
                            width = 10.dp.toPx(),
                            cap = StrokeCap.Round,
                        ),
                    )
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(horizontal = 16.dp),
                ) {
                    Text(
                        text = "$currentRep / $targetReps",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Black,
                        maxLines = 1,
                    )
                    Text(
                        text = phaseLabel,
                        style = MaterialTheme.typography.titleMedium,
                        color = phaseColor,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                    Text(
                        text = cueText,
                        style = MaterialTheme.typography.displaySmall,
                        fontWeight = FontWeight.Black,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun CustomMetricBox(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                shape = RoundedCornerShape(18.dp),
            )
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.92f))
            .padding(horizontal = 10.dp, vertical = 12.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun formatCustomDuration(totalSeconds: Long): String {
    val safe = totalSeconds.coerceAtLeast(0L)
    val minutes = safe / 60L
    val seconds = safe % 60L
    return "%02d:%02d".format(minutes, seconds)
}

private fun customBuildCadenceSpeechCue(
    setIndex: Int,
    phase: CadencePhase,
    phaseSecond: Int,
    repIndex: Int,
    voiceGuideMode: VoiceGuideMode,
    speechEnabled: Boolean,
): Pair<String, String>? {
    if (!speechEnabled) return null
    return when (voiceGuideMode) {
        VoiceGuideMode.Command -> {
            "cmd-$setIndex-$repIndex-${phase.name}" to phase.customVoiceCue()
        }

        VoiceGuideMode.Counting -> {
            "count-$setIndex-$repIndex-${phase.name}-$phaseSecond" to phase.customCountingCue(phaseSecond)
        }

        VoiceGuideMode.Breathing -> {
            "breath-$setIndex-$repIndex-${phase.name}" to phase.customBreathCue()
        }
    }
}

private fun CadencePhase.customDisplayLabel(): String = when (this) {
    CadencePhase.Lowering -> "下落"
    CadencePhase.BottomHold -> "停顿"
    CadencePhase.Rising -> "起身"
}

private fun CadencePhase.customVoiceCue(): String = when (this) {
    CadencePhase.Lowering -> "落"
    CadencePhase.BottomHold -> "停"
    CadencePhase.Rising -> "起"
}

private fun CadencePhase.customCountingCue(phaseSecond: Int): String = when (this) {
    CadencePhase.Lowering -> if (phaseSecond <= 1) "一" else "二"
    CadencePhase.BottomHold -> "停"
    CadencePhase.Rising -> if (phaseSecond <= 1) "一" else "二"
}

private fun CadencePhase.customBreathCue(): String = when (this) {
    CadencePhase.Lowering -> "吸气"
    CadencePhase.BottomHold -> "稳住"
    CadencePhase.Rising -> "呼气"
}

private fun CadencePhase.customCueText(
    voiceGuideMode: VoiceGuideMode,
    phaseSecond: Int,
): String = when (voiceGuideMode) {
    VoiceGuideMode.Command -> customVoiceCue()
    VoiceGuideMode.Counting -> customCountingCue(phaseSecond)
    VoiceGuideMode.Breathing -> customBreathCue()
}
