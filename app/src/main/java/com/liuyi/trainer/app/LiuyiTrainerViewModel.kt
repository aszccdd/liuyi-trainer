package com.liuyi.trainer.app

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.liuyi.trainer.data.TrainingSessionWithSets
import com.liuyi.trainer.data.TrainingHistoryImportMode
import com.liuyi.trainer.model.CUSTOM_MAX_REPS
import com.liuyi.trainer.model.CUSTOM_MAX_REST_SECONDS
import com.liuyi.trainer.model.CUSTOM_MAX_SETS
import com.liuyi.trainer.model.CUSTOM_MIN_REPS
import com.liuyi.trainer.model.CUSTOM_MIN_REST_SECONDS
import com.liuyi.trainer.model.CustomTrainingPlan
import com.liuyi.trainer.model.CustomTrainingPlanCodec
import com.liuyi.trainer.model.CustomTrainingSetConfig
import com.liuyi.trainer.model.DeviceVoiceOption
import com.liuyi.trainer.model.ExerciseCatalog
import com.liuyi.trainer.model.RestPreset
import com.liuyi.trainer.model.TrainingSessionState
import com.liuyi.trainer.model.VoiceGuideMode
import com.liuyi.trainer.model.WorkoutSetResult
import com.liuyi.trainer.model.completeTrainingSession
import com.liuyi.trainer.model.finishCurrentSet
import com.liuyi.trainer.model.prepareNextSet
import com.liuyi.trainer.model.prepareTrainingSession
import com.liuyi.trainer.model.updatePreparingState
import com.liuyi.trainer.model.updateRestState
import com.liuyi.trainer.ui.ExerciseContext
import com.liuyi.trainer.ui.TrainingBackgroundMusicOption
import com.liuyi.trainer.ui.defaultTrainingBackgroundMusicOption
import com.liuyi.trainer.ui.defaultExerciseContext
import com.liuyi.trainer.ui.defaultRestPreset
import com.liuyi.trainer.ui.findTrainingBackgroundMusicOption
import com.liuyi.trainer.ui.trainingBackgroundMusicOptions
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.Instant
import java.util.Locale

class LiuyiTrainerViewModel(
    application: Application,
) : AndroidViewModel(application) {
    private val selectionPreferences =
        application.getSharedPreferences(SELECTION_PREFS_NAME, Context.MODE_PRIVATE)
    private val defaultContext = defaultExerciseContext()
    private val restoredSelectionContext = resolveExerciseContext(
        familyId = selectionPreferences.getString(
            KEY_SELECTED_FAMILY_ID,
            defaultContext.family.id,
        ) ?: defaultContext.family.id,
        stepLevel = selectionPreferences.getInt(KEY_SELECTED_STEP_LEVEL, 1),
        fallback = defaultContext,
    )
    private var tickerJob: Job? = null
    private var voiceProbe: TextToSpeech? = null
    private val trainingHistoryRepository =
        (application as LiuyiTrainerApplication).trainingHistoryRepository

    var selectedFamilyId by mutableStateOf(restoredSelectionContext.family.id)
        private set

    var selectedStepLevel by mutableIntStateOf(restoredSelectionContext.step.level)
        private set

    var restPresetSeconds by mutableIntStateOf(defaultRestPreset().defaultRestSeconds)
        private set

    var sessionState by mutableStateOf<TrainingSessionState>(TrainingSessionState.Idle)
        private set

    var nowUtc by mutableStateOf(Instant.now())
        private set

    var recentSessions by mutableStateOf<List<TrainingSessionWithSets>>(emptyList())
        private set

    private val restoredVoiceId =
        selectionPreferences.getString(KEY_SELECTED_VOICE_ID, defaultVoiceOption().id)
            ?: defaultVoiceOption().id
    private val restoredVoiceLabel =
        selectionPreferences.getString(KEY_SELECTED_VOICE_LABEL, null)
            ?.takeIf(String::isNotBlank)

    var speechEnabled by mutableStateOf(
        selectionPreferences.getBoolean(KEY_SPEECH_ENABLED, true),
    )
        private set

    var voiceGuideMode by mutableStateOf(
        selectionPreferences.getString(KEY_VOICE_GUIDE_MODE, null)
            ?.let { savedName ->
                VoiceGuideMode.entries.firstOrNull { it.name == savedName }
            }
            ?: VoiceGuideMode.Command,
    )
        private set

    var availableVoices by mutableStateOf<List<DeviceVoiceOption>>(
        buildInitialVoiceList(
            savedVoiceId = restoredVoiceId,
            savedVoiceLabel = restoredVoiceLabel,
        ),
    )
        private set

    var selectedVoiceId by mutableStateOf(restoredVoiceId)
        private set

    var preparationSeconds by mutableIntStateOf(3)
        private set

    var restCountdownVoiceEnabled by mutableStateOf(
        selectionPreferences.getBoolean(KEY_REST_COUNTDOWN_VOICE_ENABLED, true),
    )
        private set

    var backgroundMusicEnabled by mutableStateOf(true)
        private set

    var selectedBackgroundMusicId by mutableStateOf(defaultTrainingBackgroundMusicOption().id)
        private set

    var lastSpokenCueToken by mutableStateOf<String?>(null)
        private set

    var lastPlayedWhistleCueToken by mutableStateOf<String?>(null)
        private set

    var lastPlayedWhistleCompletedAtMs by mutableLongStateOf(0L)
        private set

    var summaryRepDrafts by mutableStateOf<List<String>>(emptyList())
        private set

    var summarySaved by mutableStateOf(false)
        private set

    var selectedHistorySessionId by mutableLongStateOf(-1L)
        private set

    var historyRepDrafts by mutableStateOf<List<String>>(emptyList())
        private set

    var historyDurationDrafts by mutableStateOf<List<String>>(emptyList())
        private set

    var historyEditsDirty by mutableStateOf(false)
        private set

    var historyTransferStatus by mutableStateOf<String?>(null)
        private set

    var latestHistoryExportUri by mutableStateOf<String?>(null)
        private set

    var latestHistoryExportLabel by mutableStateOf<String?>(null)
        private set

    var customEccentricSeconds by mutableIntStateOf(
        selectionPreferences.getInt(KEY_CUSTOM_ECCENTRIC_SECONDS, 2).coerceIn(0, 5),
    )
        private set

    var customBottomPauseSeconds by mutableIntStateOf(
        selectionPreferences.getInt(KEY_CUSTOM_BOTTOM_PAUSE_SECONDS, 1).coerceIn(0, 5),
    )
        private set

    var customConcentricSeconds by mutableIntStateOf(
        selectionPreferences.getInt(KEY_CUSTOM_CONCENTRIC_SECONDS, 2).coerceIn(0, 5),
    )
        private set

    var customTrainingPlan by mutableStateOf(
        CustomTrainingPlanCodec.decode(
            selectionPreferences.getString(KEY_CUSTOM_TRAINING_PLAN, null),
        ),
    )
        private set

    var customPlanRunning by mutableStateOf(false)
        private set

    var customPlanSaveMessage by mutableStateOf<String?>(null)
        private set

    private var nextCustomSetId: Long =
        (customTrainingPlan.sets.maxOfOrNull { it.id } ?: 0L) + 1L

    val restPresetOptions: List<Int> = defaultRestPreset().presetOptionsSeconds
    val preparationOptions: List<Int> = listOf(3, 5, 8)
    val backgroundMusicOptions: List<TrainingBackgroundMusicOption> = trainingBackgroundMusicOptions

    init {
        loadAvailableVoices()
        viewModelScope.launch {
            trainingHistoryRepository.observeRecentSessions().collect { sessions ->
                recentSessions = sessions
                if (selectedHistorySessionId == -1L && sessions.isNotEmpty()) {
                    selectedHistorySessionId = sessions.first().session.sessionId
                } else if (
                    selectedHistorySessionId != -1L &&
                    sessions.none { it.session.sessionId == selectedHistorySessionId }
                ) {
                    selectedHistorySessionId = sessions.firstOrNull()?.session?.sessionId ?: -1L
                }
                syncHistoryDrafts()
            }
        }
    }

    val selectedContext: ExerciseContext
        get() = resolveExerciseContext(
            familyId = selectedFamilyId,
            stepLevel = selectedStepLevel,
            fallback = defaultContext,
        )

    val activeContext: ExerciseContext
        get() = resolveContextForSession(
            state = sessionState,
            fallback = selectedContext,
        )

    val selectedHistorySession: TrainingSessionWithSets?
        get() = recentSessions.firstOrNull { it.session.sessionId == selectedHistorySessionId }

    fun selectFamily(familyId: String) {
        selectedFamilyId = familyId
        selectedStepLevel = 1
        persistSelection()
    }

    fun selectStep(stepLevel: Int) {
        selectedStepLevel = stepLevel
        persistSelection()
    }

    fun selectRestPreset(seconds: Int) {
        restPresetSeconds = seconds
    }

    fun updateSpeechEnabled(enabled: Boolean) {
        speechEnabled = enabled
        selectionPreferences.edit()
            .putBoolean(KEY_SPEECH_ENABLED, enabled)
            .apply()
        if (!enabled) {
            clearSpeechCueTracking()
        }
    }

    fun updateVoiceGuideMode(mode: VoiceGuideMode) {
        voiceGuideMode = mode
        selectionPreferences.edit()
            .putString(KEY_VOICE_GUIDE_MODE, mode.name)
            .apply()
    }

    fun updateSelectedVoice(voiceId: String) {
        selectedVoiceId = voiceId
        val label = availableVoices.firstOrNull { it.id == voiceId }?.label
        val editor = selectionPreferences.edit()
        editor.putString(KEY_SELECTED_VOICE_ID, voiceId)
        if (voiceId.isBlank() || label.isNullOrBlank()) {
            editor.remove(KEY_SELECTED_VOICE_LABEL)
        } else {
            editor.putString(KEY_SELECTED_VOICE_LABEL, label)
        }
        editor.apply()
    }

    fun updatePreparationSeconds(seconds: Int) {
        preparationSeconds = seconds
    }

    fun updateRestCountdownVoiceEnabled(enabled: Boolean) {
        restCountdownVoiceEnabled = enabled
        selectionPreferences.edit()
            .putBoolean(KEY_REST_COUNTDOWN_VOICE_ENABLED, enabled)
            .apply()
    }

    fun updateBackgroundMusicEnabled(enabled: Boolean) {
        backgroundMusicEnabled = enabled
    }

    fun updateSelectedBackgroundMusic(trackId: String) {
        if (findTrainingBackgroundMusicOption(trackId) != null) {
            selectedBackgroundMusicId = trackId
        }
    }

    fun updateCustomEccentricSeconds(seconds: Int) {
        customEccentricSeconds = seconds.coerceIn(0, 5)
        persistCustomCadence()
    }

    fun updateCustomBottomPauseSeconds(seconds: Int) {
        customBottomPauseSeconds = seconds.coerceIn(0, 5)
        persistCustomCadence()
    }

    fun updateCustomConcentricSeconds(seconds: Int) {
        customConcentricSeconds = seconds.coerceIn(0, 5)
        persistCustomCadence()
    }

    fun addCustomPlanSet() {
        val currentSets = customTrainingPlan.sets
        if (currentSets.size >= CUSTOM_MAX_SETS) {
            return
        }
        val lastSet = currentSets.lastOrNull()
        val newSet = CustomTrainingSetConfig(
            id = nextCustomSetId++,
            targetReps = lastSet?.targetReps ?: 15,
            restAfterSeconds = lastSet?.restAfterSeconds ?: 30,
        )
        customTrainingPlan = CustomTrainingPlan(sets = currentSets + newSet).normalized()
        persistCustomTrainingPlan()
    }

    fun removeCustomPlanSet(index: Int) {
        val currentSets = customTrainingPlan.sets
        if (currentSets.size <= 1 || index !in currentSets.indices) {
            return
        }
        customTrainingPlan = CustomTrainingPlan(
            sets = currentSets.filterIndexed { i, _ -> i != index },
        ).normalized()
        persistCustomTrainingPlan()
    }

    fun updateCustomPlanSetReps(index: Int, reps: Int) {
        val currentSets = customTrainingPlan.sets
        if (index !in currentSets.indices) {
            return
        }
        val safeReps = reps.coerceIn(CUSTOM_MIN_REPS, CUSTOM_MAX_REPS)
        customTrainingPlan = CustomTrainingPlan(
            sets = currentSets.mapIndexed { i, set ->
                if (i == index) set.copy(targetReps = safeReps) else set
            },
        )
        persistCustomTrainingPlan()
    }

    fun updateCustomPlanSetRestSeconds(index: Int, seconds: Int) {
        val currentSets = customTrainingPlan.sets
        if (index !in currentSets.indices) {
            return
        }
        val safeSeconds = seconds.coerceIn(CUSTOM_MIN_REST_SECONDS, CUSTOM_MAX_REST_SECONDS)
        customTrainingPlan = CustomTrainingPlan(
            sets = currentSets.mapIndexed { i, set ->
                if (i == index) set.copy(restAfterSeconds = safeSeconds) else set
            },
        )
        persistCustomTrainingPlan()
    }

    fun updateCustomPlanRunning(running: Boolean) {
        customPlanRunning = running
    }

    fun clearCustomPlanSaveMessage() {
        customPlanSaveMessage = null
    }

    fun saveCustomCompletedTraining(
        familyId: String,
        stepLevel: Int,
        restPresetSecondsForRecord: Int,
        sessionStartedAtUtc: Instant,
        sessionEndedAtUtc: Instant,
        completedSets: List<WorkoutSetResult>,
    ) {
        if (completedSets.isEmpty()) {
            customPlanSaveMessage = "没有可保存的已完成组数"
            return
        }
        val completedState = TrainingSessionState.Completed(
            familyId = familyId,
            stepLevel = stepLevel,
            restPreset = RestPreset(defaultRestSeconds = restPresetSecondsForRecord.coerceAtLeast(0)),
            sessionStartedAtUtc = sessionStartedAtUtc,
            sessionEndedAtUtc = if (sessionEndedAtUtc.isBefore(sessionStartedAtUtc)) {
                sessionStartedAtUtc
            } else {
                sessionEndedAtUtc
            },
            completedSets = completedSets,
        )
        viewModelScope.launch {
            runCatching {
                trainingHistoryRepository.saveCompletedSession(completedState)
            }.onSuccess {
                customPlanSaveMessage = "已自动保存到训练历史"
            }.onFailure {
                customPlanSaveMessage = "训练已完成（历史保存暂未成功）"
            }
        }
    }

    private fun persistCustomTrainingPlan() {
        selectionPreferences.edit()
            .putString(KEY_CUSTOM_TRAINING_PLAN, CustomTrainingPlanCodec.encode(customTrainingPlan))
            .apply()
    }

    private fun persistCustomCadence() {
        selectionPreferences.edit()
            .putInt(KEY_CUSTOM_ECCENTRIC_SECONDS, customEccentricSeconds)
            .putInt(KEY_CUSTOM_BOTTOM_PAUSE_SECONDS, customBottomPauseSeconds)
            .putInt(KEY_CUSTOM_CONCENTRIC_SECONDS, customConcentricSeconds)
            .apply()
    }

    fun markSpeechCueSpoken(cueToken: String) {
        lastSpokenCueToken = cueToken
    }

    fun markWhistleCuePlayed(cueToken: String) {
        lastPlayedWhistleCueToken = cueToken
        lastPlayedWhistleCompletedAtMs = SystemClock.elapsedRealtime()
    }

    fun selectHistorySession(sessionId: Long) {
        selectedHistorySessionId = sessionId
        historyEditsDirty = false
        syncHistoryDrafts()
    }

    fun loadSelectedHistoryAsCurrent() {
        val session = selectedHistorySession ?: return
        selectedFamilyId = session.session.familyId
        selectedStepLevel = session.session.stepLevel
        persistSelection()
        restPresetSeconds = session.session.restPresetSeconds
        sessionState = TrainingSessionState.Idle
        summaryRepDrafts = emptyList()
        summarySaved = false
        tickerJob?.cancel()
        tickerJob = null
        nowUtc = Instant.now()
    }

    fun deleteSelectedHistorySession() {
        val sessionId = selectedHistorySessionId
        if (sessionId == -1L) {
            return
        }
        viewModelScope.launch {
            trainingHistoryRepository.deleteSession(sessionId)
        }
    }

    private fun persistSelection() {
        selectionPreferences.edit()
            .putString(KEY_SELECTED_FAMILY_ID, selectedFamilyId)
            .putInt(KEY_SELECTED_STEP_LEVEL, selectedStepLevel)
            .apply()
    }

    fun beginTraining() {
        val preparedAt = Instant.now()
        nowUtc = preparedAt
        summaryRepDrafts = emptyList()
        summarySaved = false
        val customCadence = com.liuyi.trainer.model.CadenceProfile(
            id = "custom",
            label = "${customEccentricSeconds}-${customBottomPauseSeconds}-${customConcentricSeconds} 自定义节奏",
            eccentricSeconds = customEccentricSeconds,
            bottomPauseSeconds = customBottomPauseSeconds,
            concentricSeconds = customConcentricSeconds,
            topPauseSeconds = 0,
            source = "用户自定义节奏"
        )
        sessionState = prepareTrainingSession(
            familyId = selectedContext.family.id,
            stepLevel = selectedContext.step.level,
            cadenceProfile = customCadence,
            restPreset = defaultRestPreset().copy(defaultRestSeconds = restPresetSeconds),
            prepareStartedAtUtc = preparedAt,
            preparationSeconds = preparationSeconds,
        )
        ensureTicker()
    }

    fun finishSet() {
        val currentState = sessionState
        if (currentState !is TrainingSessionState.SetRunning) {
            return
        }

        val endedAt = Instant.now()
        nowUtc = endedAt
        sessionState = finishCurrentSet(
            state = currentState,
            endedAtUtc = endedAt,
        )
        ensureTicker()
    }

    fun beginNextSet() {
        val currentState = sessionState
        if (currentState !is TrainingSessionState.RestRunning &&
            currentState !is TrainingSessionState.RestOvertime
        ) {
            return
        }

        val preparedAt = Instant.now()
        nowUtc = preparedAt
        sessionState = prepareNextSet(
            state = currentState,
            prepareStartedAtUtc = preparedAt,
            preparationSeconds = preparationSeconds,
        )
        ensureTicker()
    }

    fun completeTraining() {
        val currentState = sessionState
        if (currentState == TrainingSessionState.Idle ||
            currentState is TrainingSessionState.Completed
        ) {
            return
        }

        val endedAt = Instant.now()
        nowUtc = endedAt
        val completedState = completeTrainingSession(
            state = currentState,
            endedAtUtc = endedAt,
        )
        sessionState = completedState
        summaryRepDrafts = completedState.completedSets.map { it.completedRepCount.toString() }
        summarySaved = false
        ensureTicker()
    }

    fun updateSummaryRep(
        index: Int,
        value: String,
    ) {
        if (summarySaved) {
            return
        }
        if (index !in summaryRepDrafts.indices) {
            return
        }

        val sanitized = value.filter(Char::isDigit).take(4)
        summaryRepDrafts = summaryRepDrafts.mapIndexed { currentIndex, currentValue ->
            if (currentIndex == index) {
                sanitized
            } else {
                currentValue
            }
        }
    }

    fun saveCompletedTraining() {
        val currentState = sessionState
        if (currentState !is TrainingSessionState.Completed || summarySaved) {
            return
        }

        val adjustedSets = currentState.completedSets.mapIndexed { index, set ->
            set.copy(
                completedRepCount = summaryRepDrafts.getOrNull(index)?.toIntOrNull()
                    ?: set.completedRepCount,
            )
        }
        val adjustedState = currentState.copy(completedSets = adjustedSets)
        sessionState = adjustedState
        summarySaved = true
        viewModelScope.launch {
            trainingHistoryRepository.saveCompletedSession(adjustedState)
        }
    }

    fun updateHistoryRep(
        index: Int,
        value: String,
    ) {
        if (index !in historyRepDrafts.indices) {
            return
        }

        val sanitized = value.filter(Char::isDigit).take(4)
        historyRepDrafts = historyRepDrafts.mapIndexed { currentIndex, currentValue ->
            if (currentIndex == index) {
                sanitized
            } else {
                currentValue
            }
        }
        historyEditsDirty = true
    }

    fun updateHistoryDuration(
        index: Int,
        value: String,
    ) {
        if (index !in historyDurationDrafts.indices) {
            return
        }

        val sanitized = value.filter(Char::isDigit).take(5)
        historyDurationDrafts = historyDurationDrafts.mapIndexed { currentIndex, currentValue ->
            if (currentIndex == index) {
                sanitized
            } else {
                currentValue
            }
        }
        historyEditsDirty = true
    }

    fun saveSelectedHistoryEdits() {
        val session = selectedHistorySession ?: return
        val sortedSets = session.sets.sortedBy { it.setIndex }
        if (sortedSets.isEmpty()) {
            return
        }

        val setUpdates = sortedSets.mapIndexed { index, set ->
            Triple(
                set.setId,
                historyRepDrafts.getOrNull(index)?.toIntOrNull() ?: set.completedRepCount,
                (historyDurationDrafts.getOrNull(index)?.toLongOrNull() ?: (set.elapsedMs / 1000L)) * 1000L,
            )
        }

        viewModelScope.launch {
            trainingHistoryRepository.updateSessionSetDetails(
                sessionId = session.session.sessionId,
                setUpdates = setUpdates,
            )
            historyEditsDirty = false
        }
    }

    fun exportHistoryBackup(uri: Uri) {
        historyTransferStatus = "正在导出训练历史…"
        viewModelScope.launch {
            runCatching {
                val backupJson = trainingHistoryRepository.exportBackupJson()
                writeTextToUri(uri, backupJson)
                latestHistoryExportUri = uri.toString()
                latestHistoryExportLabel = queryDisplayName(uri) ?: "liuyi-history-backup.json"
                historyTransferStatus = "已导出 ${recentSessions.size} 条历史记录"
            }.onFailure { error ->
                historyTransferStatus = "导出失败：${error.toReadableBackupMessage()}"
            }
        }
    }

    fun importHistoryBackup(
        uri: Uri,
        mode: TrainingHistoryImportMode,
    ) {
        historyTransferStatus = "正在导入训练历史…"
        historyEditsDirty = false
        viewModelScope.launch {
            runCatching {
                val rawJson = readTextFromUri(uri)
                val result = trainingHistoryRepository.importBackupJson(
                    rawJson = rawJson,
                    mode = mode,
                )
                selectedHistorySessionId = -1L
                historyTransferStatus = when (mode) {
                    TrainingHistoryImportMode.Replace ->
                        "已替换导入 ${result.sessionCount} 条记录，共 ${result.setCount} 组"

                    TrainingHistoryImportMode.Merge ->
                        "已合并导入 ${result.sessionCount} 条记录，共 ${result.setCount} 组"
                }
            }.onFailure { error ->
                historyTransferStatus = "导入失败：${error.toReadableBackupMessage()}"
            }
        }
    }

    fun finishActiveTrainingFromAnywhere(): Boolean {
        return when (sessionState) {
            TrainingSessionState.Idle -> false
            is TrainingSessionState.Completed -> true
            is TrainingSessionState.PreparingSet -> {
                sessionState = TrainingSessionState.Idle
                tickerJob?.cancel()
                tickerJob = null
                nowUtc = Instant.now()
                false
            }

            else -> {
                completeTraining()
                true
            }
        }
    }

    private fun ensureTicker() {
        tickerJob?.cancel()
        tickerJob = when (sessionState) {
            is TrainingSessionState.PreparingSet,
            is TrainingSessionState.SetRunning,
            is TrainingSessionState.RestRunning,
            is TrainingSessionState.RestOvertime
            -> viewModelScope.launch {
                while (isActive) {
                    val currentState = sessionState
                    val now = Instant.now()
                    nowUtc = now

                    sessionState = when (currentState) {
                        is TrainingSessionState.PreparingSet -> updatePreparingState(
                            state = currentState,
                            nowUtc = now,
                        )

                        is TrainingSessionState.RestRunning -> updateRestState(
                            state = currentState,
                            nowUtc = now,
                        )

                        else -> currentState
                    }

                    delay(100)
                }
            }

            else -> null
        }
    }

    private fun syncHistoryDrafts() {
        if (historyEditsDirty) {
            return
        }

        val sortedSets = selectedHistorySession
            ?.sets
            ?.sortedBy { it.setIndex }

        historyRepDrafts = sortedSets
            ?.map { it.completedRepCount.toString() }
            ?: emptyList()

        historyDurationDrafts = sortedSets
            ?.map { (it.elapsedMs / 1000L).toString() }
            ?: emptyList()
    }

    private fun loadAvailableVoices() {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(getApplication()) { status ->
            val currentSavedId = selectedVoiceId
            val currentSavedLabel = selectionPreferences
                .getString(KEY_SELECTED_VOICE_LABEL, null)
                ?.takeIf(String::isNotBlank)

            if (status == TextToSpeech.SUCCESS) {
                val discoveredVoices = buildVoiceOptions(engine?.voices.orEmpty())
                val mergedVoices = buildList {
                    add(defaultVoiceOption())
                    addAll(discoveredVoices)
                    if (currentSavedId.isNotBlank() &&
                        discoveredVoices.none { it.id == currentSavedId }
                    ) {
                        add(
                            DeviceVoiceOption(
                                id = currentSavedId,
                                label = currentSavedLabel ?: currentSavedId,
                                isRecommended = true,
                            ),
                        )
                    }
                }
                availableVoices = mergedVoices
                // Never reset selectedVoiceId here: third-party TTS engines may report
                // voices asynchronously or briefly miss them during cold start.
            } else {
                availableVoices = buildInitialVoiceList(
                    savedVoiceId = currentSavedId,
                    savedVoiceLabel = currentSavedLabel,
                )
            }

            engine?.shutdown()
            if (voiceProbe === engine) {
                voiceProbe = null
            }
        }
        voiceProbe = engine
    }

    override fun onCleared() {
        voiceProbe?.shutdown()
        voiceProbe = null
        super.onCleared()
    }

    private fun clearSpeechCueTracking() {
        lastSpokenCueToken = null
        lastPlayedWhistleCueToken = null
        lastPlayedWhistleCompletedAtMs = 0L
    }

    private fun writeTextToUri(
        uri: Uri,
        text: String,
    ) {
        val outputStream = getApplication<Application>().contentResolver.openOutputStream(uri)
            ?: throw IOException("系统没有返回可写入的备份文件")
        outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write(text)
        }
    }

    private fun readTextFromUri(uri: Uri): String {
        val inputStream = getApplication<Application>().contentResolver.openInputStream(uri)
            ?: throw IOException("无法读取所选备份文件")
        return inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
            reader.readText()
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        val resolver = getApplication<Application>().contentResolver
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { currentCursor ->
            if (currentCursor.moveToFirst()) {
                return currentCursor.getString(0)?.takeIf(String::isNotBlank)
            }
        }
        return null
    }
}

private const val SELECTION_PREFS_NAME = "liuyi_trainer_selection"
private const val KEY_SELECTED_FAMILY_ID = "selected_family_id"
private const val KEY_SELECTED_STEP_LEVEL = "selected_step_level"
private const val KEY_CUSTOM_TRAINING_PLAN = "custom_training_plan_json"
private const val KEY_CUSTOM_ECCENTRIC_SECONDS = "custom_eccentric_seconds"
private const val KEY_CUSTOM_BOTTOM_PAUSE_SECONDS = "custom_bottom_pause_seconds"
private const val KEY_CUSTOM_CONCENTRIC_SECONDS = "custom_concentric_seconds"
private const val KEY_SPEECH_ENABLED = "speech_enabled"
private const val KEY_VOICE_GUIDE_MODE = "voice_guide_mode"
private const val KEY_SELECTED_VOICE_ID = "selected_voice_id"
private const val KEY_SELECTED_VOICE_LABEL = "selected_voice_label"
private const val KEY_REST_COUNTDOWN_VOICE_ENABLED = "rest_countdown_voice_enabled"

private fun buildInitialVoiceList(
    savedVoiceId: String,
    savedVoiceLabel: String?,
): List<DeviceVoiceOption> = buildList {
    add(defaultVoiceOption())
    if (savedVoiceId.isNotBlank()) {
        add(
            DeviceVoiceOption(
                id = savedVoiceId,
                label = savedVoiceLabel ?: savedVoiceId,
                isRecommended = true,
            ),
        )
    }
}

private fun defaultVoiceOption(): DeviceVoiceOption = DeviceVoiceOption(
    id = "",
    label = "系统默认",
)

private fun buildVoiceOptions(voices: Collection<Voice>): List<DeviceVoiceOption> {
    val usableVoices = voices.filter(::isUsableVoice)
    if (usableVoices.isEmpty()) {
        return emptyList()
    }

    val preferredLocale = Locale.getDefault()
    val localVoices = usableVoices
        .filter(::supportsEmbeddedSynthesis)
        .ifEmpty { usableVoices }
    val prioritizedVoices = localVoices
        .filter { voice -> isRelevantTrainingVoice(voice.locale, preferredLocale) }
        .ifEmpty { localVoices }

    return prioritizedVoices
        .groupBy { voice -> voice.locale.toLanguageTag() }
        .values
        .mapNotNull { sameLocaleVoices ->
            sameLocaleVoices
                .maxWithOrNull(
                    compareBy<Voice> { voice ->
                        voiceSelectionScore(
                            voice = voice,
                            preferredLocale = preferredLocale,
                        )
                    }.thenByDescending { it.quality }
                        .thenBy { -it.latency },
                )
                ?.toDeviceVoiceOptionForLocale(preferredLocale)
        }
        .distinctBy { option -> option.label }
        .sortedWith(
            compareByDescending<DeviceVoiceOption> { option ->
                option.isRecommended
            }.thenByDescending { option ->
                option.languageTag == preferredLocale.toLanguageTag()
            }.thenByDescending { option ->
                option.languageTag.substringBefore('-') == preferredLocale.language
            }.thenByDescending { option ->
                option.languageTag.substringBefore('-') == Locale.SIMPLIFIED_CHINESE.language
            }.thenBy { option ->
                option.label
            },
        )
}

private fun isUsableVoice(voice: Voice): Boolean {
    val features = voice.features.orEmpty()
    return !voice.isNetworkConnectionRequired &&
        !features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
}

private fun supportsEmbeddedSynthesis(voice: Voice): Boolean {
    val features = voice.features.orEmpty()
    return features.isEmpty() || features.contains(TextToSpeech.Engine.KEY_FEATURE_EMBEDDED_SYNTHESIS)
}

private fun isRelevantTrainingVoice(
    locale: Locale,
    preferredLocale: Locale,
): Boolean {
    val language = locale.language
    return locale.toLanguageTag() == preferredLocale.toLanguageTag() ||
        language == preferredLocale.language ||
        language == Locale.SIMPLIFIED_CHINESE.language
}

private fun voiceSelectionScore(
    voice: Voice,
    preferredLocale: Locale,
): Int {
    val tag = voice.locale.toLanguageTag()
    val language = tag.substringBefore('-')
    var score = 0

    if (tag == preferredLocale.toLanguageTag()) {
        score += 400
    }
    if (language == preferredLocale.language) {
        score += 200
    }
    if (language == Locale.SIMPLIFIED_CHINESE.language) {
        score += 100
    }
    if (language == Locale.ENGLISH.language) {
        score += 20
    }

    score += voice.quality
    score -= voice.latency
    return score
}

private fun Voice.toDeviceVoiceOptionForLocale(preferredLocale: Locale): DeviceVoiceOption {
    val localeTag = locale.toLanguageTag()
    val localeLabel = locale.toReadableVoiceLocaleLabel()
    val shortName = name
        .substringAfterLast('/')
        .substringAfterLast('#')
        .substringAfterLast('.')
        .ifBlank { name }
    val readableName = shortName.takeIf(::looksLikeHumanReadableVoiceName)
    val label = readableName?.let { "$localeLabel · $it" } ?: localeLabel

    return DeviceVoiceOption(
        id = name,
        label = label,
        languageTag = localeTag,
        isRecommended = isRelevantTrainingVoice(locale, preferredLocale),
    )
}

private fun Locale.toReadableVoiceLocaleLabel(): String {
    if (language == Locale.SIMPLIFIED_CHINESE.language) {
        val scriptLabel = when (script) {
            "Hans" -> "简体"
            "Hant" -> "繁体"
            else -> null
        }
        val regionLabel = when (country.uppercase(Locale.ROOT)) {
            "CN" -> "大陆"
            "SG" -> "新加坡"
            "TW" -> "台湾"
            "HK" -> "香港"
            "MO" -> "澳门"
            else -> country.takeIf { it.isNotBlank() }?.let { getDisplayCountry(Locale.SIMPLIFIED_CHINESE) }
        }
        return listOfNotNull("中文", scriptLabel, regionLabel)
            .distinct()
            .joinToString("·")
            .ifBlank { "中文" }
    }

    val languageLabel = getDisplayLanguage(Locale.SIMPLIFIED_CHINESE).ifBlank { getDisplayLanguage(this) }
    val regionLabel = getDisplayCountry(Locale.SIMPLIFIED_CHINESE).takeIf { it.isNotBlank() }
    return listOfNotNull(languageLabel, regionLabel).joinToString("·")
}

private fun looksLikeHumanReadableVoiceName(name: String): Boolean {
    if (name.length <= 1) {
        return false
    }
    if (name.equals("default", ignoreCase = true)) {
        return false
    }
    if (Regex("^[a-z]{2,3}([-_][A-Za-z0-9]{2,})+$").matches(name)) {
        return false
    }

    val stripped = name.replace(Regex("[_\\-]"), "")
    val hasLetters = stripped.any { it.isLetter() }
    val hasOnlyLettersAndDigits = stripped.all { it.isLetterOrDigit() }
    return hasLetters && !hasOnlyLettersAndDigits
}

private fun Throwable.toReadableBackupMessage(): String = when (this) {
    is IllegalArgumentException -> message ?: "备份文件内容不完整"
    is IOException -> message ?: "文件读写失败"
    else -> "请确认文件格式正确，且系统文件管理器允许当前读写操作"
}

private fun resolveExerciseContext(
    familyId: String,
    stepLevel: Int,
    fallback: ExerciseContext,
): ExerciseContext {
    val family = ExerciseCatalog.families.firstOrNull { it.id == familyId }
        ?: fallback.family
    val step = family.steps.firstOrNull { it.level == stepLevel }
        ?: family.steps.first()
    return ExerciseContext(
        family = family,
        step = step,
    )
}

private fun resolveContextForSession(
    state: TrainingSessionState,
    fallback: ExerciseContext,
): ExerciseContext = when (state) {
    is TrainingSessionState.PreparingSet -> resolveExerciseContext(
        familyId = state.familyId,
        stepLevel = state.stepLevel,
        fallback = fallback,
    )

    is TrainingSessionState.SetRunning -> resolveExerciseContext(
        familyId = state.familyId,
        stepLevel = state.stepLevel,
        fallback = fallback,
    )

    is TrainingSessionState.RestRunning -> resolveExerciseContext(
        familyId = state.familyId,
        stepLevel = state.stepLevel,
        fallback = fallback,
    )

    is TrainingSessionState.RestOvertime -> resolveExerciseContext(
        familyId = state.familyId,
        stepLevel = state.stepLevel,
        fallback = fallback,
    )

    is TrainingSessionState.Completed -> resolveExerciseContext(
        familyId = state.familyId,
        stepLevel = state.stepLevel,
        fallback = fallback,
    )

    TrainingSessionState.Idle -> fallback
}
