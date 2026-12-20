package com.example.presentation.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AppDatabase
import com.example.data.local.DailyMetric
import com.example.data.local.UserProfile
import com.example.data.repository.AppRepository
import com.example.data.repository.FirebaseManager
import com.example.util.ai.AiEngineSetting
import com.example.util.ai.AssistantRouter
import com.example.util.ai.AssistantRoute
import com.example.util.ai.HealthFactsBuilder
import com.example.util.ai.KnowledgeRetriever
import com.example.util.ai.MedicalNotes
import com.example.util.ai.OnDeviceModelStore
import com.example.util.ai.OnDeviceLlm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import com.example.data.cycle.toSpan
import com.example.data.cycle.toEntry
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.feature.ExperimentalFeatureAvailabilityApi
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.BloodGlucoseRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import com.example.data.health.HealthConnectManager
import com.example.data.local.HealthExerciseSession

import androidx.health.connect.client.request.AggregateGroupByDurationRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.MindfulnessSessionRecord
import androidx.health.connect.client.records.MealType
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.SkinTemperatureRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.units.BloodGlucose
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Mass
import androidx.health.connect.client.units.Pressure
import androidx.health.connect.client.units.Volume

import androidx.health.connect.client.time.TimeRangeFilter
import com.example.ui.components.glucoseLooksWrongUnit
import com.example.util.ExerciseCalorieEstimator
import com.example.util.formatGlucose
import com.example.util.glucoseFromInput
import com.example.util.glucoseUnitLabel
import com.example.util.mmolToMgdl
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

data class HealthHistoryImportResult(val daysRead: Int, val daysUpdated: Int)

class ShasthoViewModel(application: Application) : AndroidViewModel(application) {
    private val database = AppDatabase.getDatabase(application)
    private val savedWorkoutSessionKeys = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val savedMindfulnessSessionKeys = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    fun syncDataOnLogin(onComplete: (Boolean) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                withTimeoutOrNull(4000L) {
                    repository.syncDataOnLogin()
                }
            } catch (e: Exception) {
                // Ignore sync timeout or network errors during startup
            }
            syncFromCloud(force = true)
            val profile = try {
                withTimeoutOrNull(1000L) {
                    repository.userProfile.firstOrNull()
                }
            } catch (e: Exception) {
                null
            }
            val hasValidProfile = profile != null && profile.onboardingCompleted
            if (profile != null && hasValidProfile && profile.friendCode.isBlank()) {
                try {
                    val user = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
                    if (user != null) {
                        val claimedCode = FirebaseManager.claimFriendCode(user.uid)
                        if (claimedCode != null) {
                            val updated = profile.copy(friendCode = claimedCode)
                            repository.saveUserProfile(updated)
                        }
                    }
                } catch (e: Exception) {
                    // Non-fatal -- the Friends screen will simply keep showing
                    // "Your code is being generated" and can be retried next launch.
                }
            }
            withContext(Dispatchers.Main) {
                onComplete(hasValidProfile)
            }
        }
    }

    fun deleteAccount(onComplete: (com.example.data.repository.DeleteAccountResult) -> Unit) {
        stopCloudListeners()
        viewModelScope.launch(Dispatchers.IO) {
            val result = repository.deleteAccount()
            if (result is com.example.data.repository.DeleteAccountResult.Success) {
                database.clearAllTables()
                _weeklyInsights.value = null
                _chatHistory.value = listOf(
                    ChatMessage("Hi! I'm KardIQ AI. How can I help you?", false)
                )
                _scanResult.value = null
                _dietChart.value = null
                _shoppingList.value = null
                _premiumRecipe.value = null
                withContext(Dispatchers.Main) {
                    onComplete(com.example.data.repository.DeleteAccountResult.Success)
                }
            } else {
                withContext(Dispatchers.Main) {
                    onComplete(result)
                }
            }
        }
    }

    private val _openLogSheetRequest = MutableStateFlow(false)
    /** Set by the More sheet's "Quick log"; the Today screen shows its log sheet and clears it. */
    val openLogSheetRequest: StateFlow<Boolean> = _openLogSheetRequest.asStateFlow()
    fun requestOpenLogSheet() { _openLogSheetRequest.value = true }
    fun consumeOpenLogSheetRequest() { _openLogSheetRequest.value = false }

    private var lastQuickSyncAt = 0L
    private var metricsListenerJob: kotlinx.coroutines.Job? = null

    /** What the Settings "Cloud sync" row shows. */
    data class CloudSyncStatus(val lastSyncAt: Long = 0L, val inProgress: Boolean = false, val message: String = "")

    private val _cloudSyncStatus = MutableStateFlow(
        CloudSyncStatus(
            lastSyncAt = getApplication<Application>().getSharedPreferences("ShasthoPrefs", android.content.Context.MODE_PRIVATE)
                .getLong("last_cloud_sync_at", 0L)
        )
    )
    val cloudSyncStatus: StateFlow<CloudSyncStatus> = _cloudSyncStatus.asStateFlow()

    /** "Sync now" button: runs a catch-up immediately (7 days, or the whole history on a new phone). */
    fun syncNow() = syncFromCloud(force = true)

    /**
     * Catches this phone up with the cloud: the last 7 days on every app resume (at most every 30 seconds),
     * the last 60 days once a day, and a live listener on the last 3 days so a second phone's changes show
     * up within seconds. Safe to call often; does nothing when signed out.
     */
    fun syncFromCloud(force: Boolean = false) {
        if (com.google.firebase.auth.FirebaseAuth.getInstance().currentUser == null) return
        val now = System.currentTimeMillis()
        if (!force && now - lastQuickSyncAt < 30_000L) {
            ensureMetricsListener()
            return
        }
        lastQuickSyncAt = now
        viewModelScope.launch {
            _cloudSyncStatus.value = _cloudSyncStatus.value.copy(inProgress = true)
            var message = "Couldn't reach the cloud. It will retry when you open the app."
            var succeeded = false
            try {
                val prefs = getApplication<Application>().getSharedPreferences("ShasthoPrefs", android.content.Context.MODE_PRIVATE)
                val lastFull = prefs.getLong("last_full_metrics_sync", 0L)
                val daily = now - lastFull > 24L * 60L * 60L * 1000L
                // First run on this phone (new sign-in or app update): pull the WHOLE history once, so a new
                // phone gets everything back. Afterwards: 60 days once a day, 7 days otherwise.
                val needFull = !prefs.getBoolean("metrics_full_restore_done", false)
                val result = repository.reconcileMetrics(daysBack = if (needFull) null else if (daily) 60 else 7)
                val profileOk = repository.reconcileProfile()
                val itemChanges = repository.reconcileCollections(fullHistory = needFull, foodLogDays = if (daily) 60 else 14)
                val itemsOk = itemChanges >= 0
                val dayMs = 24L * 60L * 60L * 1000L
                val chatSince = if (needFull) 0L else (prefs.getLong("last_chats_sync", 0L) - 10L * 60L * 1000L).coerceAtLeast(0L)
                val chatChanges = repository.reconcileAssistantChats(chatSince)
                if (chatChanges >= 0) prefs.edit().putLong("last_chats_sync", now).apply()
                val eventSince = if (needFull) now - 90L * dayMs else (prefs.getLong("last_events_sync", now - 90L * dayMs) - dayMs)
                val eventChanges = repository.reconcileActivityEvents(eventSince)
                if (eventChanges >= 0) prefs.edit().putLong("last_events_sync", now).apply()
                if (cycleActive.value) repository.reconcileCycleData()
                if (result.ok && (itemsOk || !needFull)) {
                    val edit = prefs.edit()
                    if (needFull) edit.putBoolean("metrics_full_restore_done", true)
                    if (needFull || daily) edit.putLong("last_full_metrics_sync", now)
                    edit.putLong("last_cloud_sync_at", System.currentTimeMillis())
                    edit.apply()
                    succeeded = true
                    message = if (result.pulled == 0 && result.pushed == 0 && itemChanges <= 0 && chatChanges <= 0 && eventChanges <= 0) "Up to date on this phone and in the cloud."
                    else "Synced: ${result.pulled} day(s) received, ${result.pushed} uploaded, ${maxOf(itemChanges, 0) + maxOf(chatChanges, 0) + maxOf(eventChanges, 0)} item(s) updated."
                    if (!profileOk) message += " Profile will sync later."
                    if (itemChanges < 0 || chatChanges < 0 || eventChanges < 0) message += " Some data could not be checked and will retry."
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
            _cloudSyncStatus.value = CloudSyncStatus(
                lastSyncAt = if (succeeded) System.currentTimeMillis() else _cloudSyncStatus.value.lastSyncAt,
                inProgress = false,
                message = message
            )
            ensureMetricsListener()
        }
    }

    private fun ensureMetricsListener() {
        if (com.google.firebase.auth.FirebaseAuth.getInstance().currentUser == null) return
        if (metricsListenerJob?.isActive == true) return
        metricsListenerJob = viewModelScope.launch {
            try {
                repository.observeRemoteMetrics(daysBack = 3).collect { rows ->
                    rows.forEach { repository.applyRemoteMetric(it) }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun stopCloudListeners() {
        metricsListenerJob?.cancel()
        metricsListenerJob = null
    }

    fun logout(onComplete: () -> Unit) {
        stopCloudListeners()
        getApplication<Application>().getSharedPreferences("ShasthoPrefs", android.content.Context.MODE_PRIVATE)
            .edit().remove("metrics_full_restore_done").remove("last_full_metrics_sync").remove("last_cloud_sync_at").remove("last_chats_sync").remove("last_events_sync").apply()
        _cloudSyncStatus.value = CloudSyncStatus()
        viewModelScope.launch(Dispatchers.IO) {
            com.google.firebase.auth.FirebaseAuth.getInstance().signOut()
            database.clearAllTables()
            _weeklyInsights.value = null
            _chatHistory.value = listOf(
                ChatMessage("Hi! I'm KardIQ AI. How can I help you?", false)
            )
            _foodChatHistory.value = emptyList()
            foodChatHistoryLoaded = false
            _scanResult.value = null
            _dietChart.value = null
            _shoppingList.value = null
            _premiumRecipe.value = null
            withContext(Dispatchers.Main) {
                onComplete()
            }
        }
    }

    private val repository = AppRepository(
        database.userDao(),
        database.metricsDao(),
        database.savedDietChartDao(),
        database.savedWorkoutDao(),
        database.savedChatDao(),
        database.activityEventDao(),
        database.youtubeVideoCacheDao(),
        database.medicalRecordDao(),
        database.foodChatMessageDao(),
        database.assistantChatMessageDao(),
        database.assistantChatSessionDao(),
        database.healthExerciseSessionDao(),
        database.workoutProgramDao(),
        database.cycleDao()
    )

    private val startOfDayMillis: Long
        get() = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis

    private val endOfDayMillis: Long
        get() = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 23)
            set(java.util.Calendar.MINUTE, 59)
            set(java.util.Calendar.SECOND, 59)
            set(java.util.Calendar.MILLISECOND, 999)
        }.timeInMillis

    private val _todayDate = MutableStateFlow(java.time.LocalDate.now().toString())
    val todayDate: StateFlow<String> = _todayDate.asStateFlow()
    val todayDateString: String get() = java.time.LocalDate.now().toString()

    fun refreshToday() {
        _todayDate.value = java.time.LocalDate.now().toString()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val todayActivityEvents: StateFlow<List<com.example.data.local.ActivityEvent>> = _todayDate
        .flatMapLatest { repository.getTodayActivityEvents(startOfDayMillis, endOfDayMillis) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val workoutHistory: StateFlow<List<com.example.data.local.ActivityEvent>> = repository
        .getAllActivityEvents()
        .map { events -> events.filter { it.type == "workout" && it.description.startsWith("Completed workout") } }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    fun logActivityEvent(
        type: String,
        description: String,
        timestamp: Long = System.currentTimeMillis(),
        source: String = "app",
        externalId: String? = null
    ) {
        viewModelScope.launch {
            repository.logActivityEvent(type, description, timestamp, source, externalId)
        }
    }

    fun logActivity(type: String, description: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.logActivityEvent(type, description)
        }
    }

    val userProfile = repository.userProfile.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = null
    )
    
    // todayDate definitions moved up

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val todayMetrics = _todayDate.flatMapLatest { dateStr ->
        repository.getMetricsForDate(dateStr)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )
    private val metricsWriteLock = kotlinx.coroutines.sync.Mutex()
    
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val metricsHistory = _todayDate.flatMapLatest { _ ->
        repository.getMetricsHistory(startDateForRange(90))
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    // ------------------------------------------------------------------ cycle tracker

    /** The Cycle entries (Settings, shortcuts, cards) are offered only to profiles set to Female. */
    val cycleAvailable: StateFlow<Boolean> = userProfile
        .map { com.example.data.cycle.CycleAccess.isAvailable(it?.gender) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Tracking is switched on, the person agreed on the consent screen, and the profile is Female. */
    val cycleActive: StateFlow<Boolean> = userProfile
        .map { it != null && com.example.data.cycle.CycleAccess.isActive(it.gender, it.cycleTrackingEnabled, it.cycleConsentAt) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val periodLogs: StateFlow<List<com.example.data.local.PeriodLog>> = repository.observePeriods()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val cycleDays: StateFlow<List<com.example.data.local.CycleDayLog>> = repository.observeCycleDays()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val cyclePrediction: StateFlow<com.example.data.cycle.CyclePrediction?> =
        combine(periodLogs, userProfile, _todayDate) { periods, profile, todayStr ->
            if (profile == null) {
                null
            } else {
                val today = try { java.time.LocalDate.parse(todayStr) } catch (e: Exception) { java.time.LocalDate.now() }
                com.example.data.cycle.CyclePredictor.predict(
                    periods.mapNotNull { it.toSpan() }, today, profile.cycleDefaultLength, profile.cyclePeriodDefaultLength
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // ---- Ramadan fasting make-up (optional, off by default)
    val fastingLogs: StateFlow<List<com.example.data.local.FastingLog>> = repository.observeFasting()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** The make-up ledger, or null unless Ramadan tracking is switched on. */
    val fastingLedger: StateFlow<com.example.data.cycle.FastingLedger?> =
        combine(fastingLogs, periodLogs, userProfile, _todayDate) { fasting, periods, profile, todayStr ->
            if (profile == null || !profile.ramadanTrackingEnabled) {
                null
            } else {
                val today = try { java.time.LocalDate.parse(todayStr) } catch (e: Exception) { java.time.LocalDate.now() }
                com.example.data.cycle.FastingLedgerBuilder.build(
                    fasting.mapNotNull { it.toEntry() }, periods.mapNotNull { it.toSpan() }, today, profile.ramadanOffsetDays
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun setFasting(date: java.time.LocalDate, type: com.example.data.cycle.FastingType) {
        viewModelScope.launch(Dispatchers.IO) { repository.setFasting(date.toString(), type.code) }
    }

    /** Counts the given period days inside Ramadan as missed fasts (the person confirmed them). */
    fun countAsMissedFasts(dates: List<java.time.LocalDate>) {
        viewModelScope.launch(Dispatchers.IO) {
            dates.forEach { repository.setFasting(it.toString(), com.example.data.cycle.FastingType.MISSED_PERIOD.code) }
        }
    }

    suspend fun getFastingType(date: java.time.LocalDate): com.example.data.cycle.FastingType =
        withContext(Dispatchers.IO) { com.example.data.cycle.FastingType.fromCode(repository.getFasting(date.toString())?.type ?: 0) }

    fun setRamadanTracking(enabled: Boolean, offsetDays: Int) {
        viewModelScope.launch {
            val profile = userProfile.value ?: return@launch
            saveProfile(profile.copy(ramadanTrackingEnabled = enabled, ramadanOffsetDays = offsetDays.coerceIn(-2, 2)))
        }
    }

    /**
     * Switches tracking on after the consent screen. The profile and the notification settings are saved in ONE write
     * (saving them one after the other could overwrite the first change with an older copy of the profile).
     */
    fun enableCycleTracking(aiEnabled: Boolean, discreet: Boolean, defaultCycle: Int, defaultPeriod: Int) {
        viewModelScope.launch {
            val profile = userProfile.value ?: return@launch
            if (!com.example.data.cycle.CycleAccess.isAvailable(profile.gender)) return@launch
            // the tracker's useful reminders start on; they can be switched off in Settings > Notifications
            val prefs = notificationPrefs.value.copy(cyclePeriodSoon = true, cyclePeriodLate = true)
            saveProfile(
                profile.copy(
                    cycleTrackingEnabled = true,
                    cycleConsentAt = System.currentTimeMillis(),
                    cycleAiEnabled = aiEnabled,
                    cycleDiscreetNotifications = discreet,
                    cycleDefaultLength = defaultCycle.coerceIn(21, 45),
                    cyclePeriodDefaultLength = defaultPeriod.coerceIn(2, 10),
                    notificationPrefsJson = com.example.data.notifications.NotificationPrefsCodec.encode(prefs)
                )
            )
            withContext(Dispatchers.Default) {
                com.example.presentation.notifications.ReminderScheduler.rescheduleAll(getApplication<Application>(), prefs)
            }
            repository.reconcileCycleData()
        }
    }

    /** Hides the tracker and stops its reminders; the logged data is kept (use deleteAllCycleData to remove it). */
    fun disableCycleTracking() {
        viewModelScope.launch {
            val profile = userProfile.value ?: return@launch
            saveProfile(profile.copy(cycleTrackingEnabled = false))
        }
    }

    fun updateCycleSettings(aiEnabled: Boolean, discreet: Boolean, defaultCycle: Int, defaultPeriod: Int) {
        viewModelScope.launch {
            val profile = userProfile.value ?: return@launch
            saveProfile(
                profile.copy(
                    cycleAiEnabled = aiEnabled,
                    cycleDiscreetNotifications = discreet,
                    cycleDefaultLength = defaultCycle.coerceIn(21, 45),
                    cyclePeriodDefaultLength = defaultPeriod.coerceIn(2, 10)
                )
            )
        }
    }

    fun startPeriodOn(date: java.time.LocalDate) {
        viewModelScope.launch(Dispatchers.IO) { repository.startPeriod(date.toString()) }
    }

    fun endPeriodOn(date: java.time.LocalDate) {
        viewModelScope.launch(Dispatchers.IO) {
            val ended = repository.endPeriod(date.toString()) ?: return@launch
            shareFinishedPeriodWithHealthConnect(ended)
        }
    }

    // ---- Health Connect for the cycle tracker (only when "Share with Health Connect" is on and the permissions are granted)
    private val cycleHcPrefs
        get() = getApplication<Application>().getSharedPreferences("CycleHealthConnect", android.content.Context.MODE_PRIVATE)

    /** Each finished period is written once (remembered by id), so nothing is duplicated in Health Connect. */
    private suspend fun shareFinishedPeriodWithHealthConnect(period: com.example.data.local.PeriodLog) {
        val profile = userProfile.value ?: return
        if (!profile.cycleHealthConnectSync || period.endDate.isBlank()) return
        val ctx = getApplication<Application>()
        if (!com.example.data.health.CycleHealthConnect.hasPermissions(ctx)) return
        val written = cycleHcPrefs.getStringSet("periods", emptySet())?.toMutableSet() ?: mutableSetOf()
        if (period.cloudId in written) return
        val span = period.toSpan() ?: return
        val end = span.end ?: return
        if (com.example.data.health.CycleHealthConnect.writePeriod(ctx, span.start, end)) {
            written.add(period.cloudId)
            cycleHcPrefs.edit().putStringSet("periods", written).apply()
        }
    }

    private suspend fun shareFlowWithHealthConnect(date: java.time.LocalDate, flow: Int) {
        val profile = userProfile.value ?: return
        if (!profile.cycleHealthConnectSync) return
        val ctx = getApplication<Application>()
        if (!com.example.data.health.CycleHealthConnect.hasPermissions(ctx)) return
        val key = "$date:$flow"
        val written = cycleHcPrefs.getStringSet("flow", emptySet())?.toMutableSet() ?: mutableSetOf()
        if (key in written) return
        if (com.example.data.health.CycleHealthConnect.writeFlow(ctx, date, flow)) {
            written.add(key)
            cycleHcPrefs.edit().putStringSet("flow", written).apply()
        }
    }

    fun setCycleHealthConnectSync(on: Boolean) {
        viewModelScope.launch {
            val profile = userProfile.value ?: return@launch
            saveProfile(profile.copy(cycleHealthConnectSync = on))
        }
    }

    /** Adds periods that Health Connect has and this app does not. [onResult] gets how many were added (-1 = could not read). */
    fun importCycleFromHealthConnect(onResult: (Int) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            var added = -1
            if (com.example.data.health.CycleHealthConnect.hasPermissions(ctx)) {
                added = 0
                val written = cycleHcPrefs.getStringSet("periods", emptySet())?.toMutableSet() ?: mutableSetOf()
                for (span in com.example.data.health.CycleHealthConnect.readPeriods(ctx)) {
                    val period = repository.importPeriod(span.start, span.end)
                    if (period != null) {
                        written.add(period.cloudId) // came from Health Connect: never write it back
                        added++
                    }
                }
                cycleHcPrefs.edit().putStringSet("periods", written).apply()
            }
            withContext(Dispatchers.Main) { onResult(added) }
        }
    }

    fun removePeriod(cloudId: String) {
        viewModelScope.launch(Dispatchers.IO) { repository.removePeriod(cloudId) }
    }

    fun saveCycleDay(date: java.time.LocalDate, flow: Int, symptoms: Int, mood: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.saveCycleDay(com.example.data.local.CycleDayLog(date = date.toString(), flow = flow, symptoms = symptoms, mood = mood))
            if (flow > 0) shareFlowWithHealthConnect(date, flow)
        }
    }

    suspend fun getCycleDay(date: java.time.LocalDate): com.example.data.local.CycleDayLog? =
        withContext(Dispatchers.IO) { repository.getCycleDay(date.toString()) }

    /** Removes all period and day logs from the cloud and this phone. [onResult] gets false if the cloud could not be reached. */
    fun deleteAllCycleData(onResult: (Boolean) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = repository.deleteAllCycleData()
            withContext(Dispatchers.Main) { onResult(ok) }
        }
    }

    // ------------------------------------------------------------------ notifications

    /** Settings > Notifications, decoded from the profile. */
    val notificationPrefs: StateFlow<com.example.data.notifications.NotificationPrefs> = userProfile
        .map { com.example.data.notifications.NotificationPrefsCodec.decode(it?.notificationPrefsJson) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, com.example.data.notifications.NotificationPrefs())

    /** Saves the preferences with the profile (so they follow the user to other phones) and re-arms every reminder. */
    fun saveNotificationPrefs(prefs: com.example.data.notifications.NotificationPrefs) {
        viewModelScope.launch {
            val profile = userProfile.value ?: return@launch
            saveProfile(profile.copy(notificationPrefsJson = com.example.data.notifications.NotificationPrefsCodec.encode(prefs)))
            withContext(Dispatchers.Default) {
                com.example.presentation.notifications.ReminderScheduler.rescheduleAll(getApplication<Application>(), prefs)
            }
        }
    }

    /** First login: when the app opens and Health Connect is not connected, ask once (the daily check repeats it every 3 days). */
    fun maybeNudgeHealthConnect(context: android.content.Context) {
        if (userProfile.value == null) return // not logged in yet
        val prefs = notificationPrefs.value
        viewModelScope.launch(Dispatchers.IO) {
            val now = java.time.LocalDateTime.now()
            com.example.presentation.notifications.HealthConnectNudge.maybeShow(
                context.applicationContext, prefs, now.toLocalDate(), now.hour * 60 + now.minute, firstOnly = true
            )
        }
    }

    /** Saves the chosen color theme on the profile (it syncs to the other phones like the rest of the profile). */
    fun setTheme(themeId: String) {
        val profile = userProfile.value ?: return
        if (profile.themeId == themeId) return
        viewModelScope.launch { saveProfile(profile.copy(themeId = themeId)) }
    }

    fun sendTestNotification() {
        com.example.presentation.notifications.NotificationHelper.showNotification(
            context = getApplication<Application>(),
            title = "KardIQ test notification",
            message = "Notifications are working. Tap to open the app.",
            notificationId = 9001,
            targetRoute = "today",
            channelId = com.example.data.notifications.Channels.GOALS
        )
    }

    /** Daily nutrition gaps check, only when it is switched on in Settings > Notifications. */
    fun runDailyNutritionGapCheck(context: android.content.Context) {
        val prefs = notificationPrefs.value
        if (!prefs.masterEnabled || !prefs.nutritionGaps) return
        checkNutritionalDeficiencies(context)
    }

    /**
     * Goal notifications (steps, water, calories, sleep, weekly workouts) are event driven: they are checked every time
     * today's numbers or the profile change, and each one is shown once per day (once per week for workouts).
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun startGoalNotifications() {
        viewModelScope.launch {
            combine(
                todayMetrics,
                userProfile,
                _todayDate.flatMapLatest { repository.getMetricsHistory(startDateForRange(7)) }
            ) { today, profile, recent -> Triple(today, profile, recent) }
                .collect { (today, profile, recent) ->
                    try {
                        evaluateGoalNotifications(today, profile, recent)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
        }
    }

    private fun evaluateGoalNotifications(today: DailyMetric?, profile: UserProfile?, recent: List<DailyMetric>) {
        if (profile == null) return
        val prefs = com.example.data.notifications.NotificationPrefsCodec.decode(profile.notificationPrefsJson)
        if (!prefs.masterEnabled) return
        if (!(prefs.stepGoalReached || prefs.waterGoalReached || prefs.calorieLimitReached ||
                prefs.sleepGoalReached || prefs.weeklyWorkoutGoalMet)) return
        val app = getApplication<Application>()
        val date = java.time.LocalDate.now()
        val time = java.time.LocalTime.now()
        val sp = app.getSharedPreferences("ShasthoPrefs", android.content.Context.MODE_PRIVATE)
        val dayPrefix = date.toString()
        val weekPrefix = com.example.data.notifications.GoalNotifier.weekKey(date)
        val notified = (sp.getStringSet("goal_notified", emptySet()) ?: emptySet())
            .filter { it.startsWith(dayPrefix) || it.startsWith(weekPrefix) }.toMutableSet()
        val goals = com.example.data.notifications.GoalSettings(
            stepGoal = profile.stepGoal,
            waterGoalLiters = profile.dailyWaterLimitLiters,
            calorieLimit = profile.dailyCalorieLimit,
            sleepGoalHours = profile.sleepGoalHours,
            weeklyWorkoutGoal = profile.weeklyWorkoutGoal
        )
        val notices = com.example.data.notifications.GoalNotifier.evaluate(
            prefs = prefs,
            goals = goals,
            today = today?.takeIf { it.date == dayPrefix },
            workoutDaysThisWeek = com.example.data.notifications.GoalNotifier.workoutDaysInWeek(recent, date),
            date = date,
            alreadyNotified = notified,
            minuteNow = time.hour * 60 + time.minute
        )
        if (notices.isEmpty()) return
        notices.forEach { notice ->
            com.example.presentation.notifications.NotificationHelper.showNotification(
                context = app,
                title = notice.title,
                message = notice.message,
                notificationId = 5000 + notice.event.ordinal,
                targetRoute = "today",
                channelId = com.example.data.notifications.Channels.GOALS
            )
            notified.add(notice.guardKey)
        }
        sp.edit().putStringSet("goal_notified", notified).apply()
    }

    init {
        startGoalNotifications()
    }

    init {
        viewModelScope.launch {
            while (true) {
                val now = java.time.LocalDateTime.now()
                val nextMidnight = now.toLocalDate().plusDays(1).atStartOfDay()
                kotlinx.coroutines.delay(java.time.Duration.between(now, nextMidnight).toMillis() + 1_000L)
                refreshToday()
            }
        }
    }

    // Converts a "last N days" window into an actual calendar start date (yyyy-MM-dd).
    // getMetricsHistory used to take a row LIMIT instead of a date range, which meant every
    // range (D/W/M/3M/Y) returned identical results whenever fewer rows existed than the
    // selected range's day count -- the "History Trend" range selector looked broken across
    // every metric detail screen because they all share this one function.
    private fun startDateForRange(days: Int): String {
        return java.time.LocalDate.now().minusDays((days - 1).toLong()).toString()
    }

    fun getMetricsHistoryFlow(days: Int): kotlinx.coroutines.flow.Flow<List<com.example.data.local.DailyMetric>> {
        return repository.getMetricsHistory(startDateForRange(days))
    }

    fun getMetricsHistoryFlowForPeriod(rangeKey: String, periodOffset: Int): kotlinx.coroutines.flow.Flow<List<com.example.data.local.DailyMetric>> {
        val windowDays = when (rangeKey) { "D" -> 1; "W" -> 7; "M" -> 30; "3M" -> 90; "Y" -> 365; else -> 7 }
        val today = java.time.LocalDate.now()
        val endDate = today.minusDays((periodOffset.toLong()) * windowDays)
        val startDate = endDate.minusDays((windowDays - 1).toLong())
        return repository.getMetricsHistoryRange(startDate.toString(), endDate.toString())
    }

    fun getMetricsForDateFlow(date: String): kotlinx.coroutines.flow.Flow<com.example.data.local.DailyMetric?> {
        return repository.getMetricsForDate(date)
    }

    fun getFoodLogsForDateFlow(date: String): kotlinx.coroutines.flow.Flow<List<com.example.data.local.FoodLog>> {
        return repository.getFoodLogsForDate(date)
    }

    fun getActivityEventsForDateFlow(date: String): kotlinx.coroutines.flow.Flow<List<com.example.data.local.ActivityEvent>> {
        val cal = java.util.Calendar.getInstance()
        val parsed = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(date)
        if (parsed != null) cal.time = parsed
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        val startMillis = cal.timeInMillis
        cal.set(java.util.Calendar.HOUR_OF_DAY, 23)
        cal.set(java.util.Calendar.MINUTE, 59)
        cal.set(java.util.Calendar.SECOND, 59)
        cal.set(java.util.Calendar.MILLISECOND, 999)
        val endMillis = cal.timeInMillis
        return repository.getTodayActivityEvents(startMillis, endMillis)
    }
    
    val recentFoodLogs = repository.getRecentFoodLogs().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )
    
    private val _updateInfo = MutableStateFlow<com.example.data.repository.UpdateChecker.UpdateInfo?>(null)
    val updateInfo: StateFlow<com.example.data.repository.UpdateChecker.UpdateInfo?> = _updateInfo.asStateFlow()

    fun checkForAppUpdate() {
        if (!com.example.BuildConfig.ENABLE_SELF_UPDATE) return
        viewModelScope.launch {
            val info = com.example.data.repository.UpdateChecker.checkForUpdate(com.example.BuildConfig.VERSION_CODE)
            _updateInfo.value = info
        }
    }

    fun dismissUpdateBanner() {
        _updateInfo.value = null
    }

    init {
        checkForAppUpdate()
    }

    private val _weeklyInsights = MutableStateFlow<String?>(null)
    val weeklyInsights: StateFlow<String?> = _weeklyInsights.asStateFlow()
    
    private val _isLoadingInsights = MutableStateFlow(false)
    val isLoadingInsights: StateFlow<Boolean> = _isLoadingInsights.asStateFlow()
    
    fun fetchWeeklyInsights() {
        viewModelScope.launch {
            _isLoadingInsights.value = true
            val logs = recentFoodLogs.value
            val insights = repository.generateNutritionalInsights(logs)
            _weeklyInsights.value = insights
            _isLoadingInsights.value = false
        }
    }

    private val _glucoseGuidance = MutableStateFlow<String?>(null)
    val glucoseGuidance: StateFlow<String?> = _glucoseGuidance.asStateFlow()

    private val _isLoadingGlucoseGuidance = MutableStateFlow(false)
    val isLoadingGlucoseGuidance: StateFlow<Boolean> = _isLoadingGlucoseGuidance.asStateFlow()

    fun fetchGlucoseGuidance() {
        viewModelScope.launch {
            _isLoadingGlucoseGuidance.value = true
            val profile = userProfile.filterNotNull().first()
            val metrics = getMetricsHistoryFlow(7).first()
            val guidance = repository.generateGlucoseGuidance(profile, metrics)
            _glucoseGuidance.value = guidance
            _isLoadingGlucoseGuidance.value = false
        }
    }

    suspend fun generateGlucoseCsvUri(): android.net.Uri? = withContext(Dispatchers.IO) {
        try {
            val endDate = java.time.LocalDate.now()
            val startDate = endDate.minusDays(29)
            val metricsList = repository.getMetricsHistoryRange(startDate.toString(), endDate.toString()).firstOrNull() ?: emptyList()
            val metricsMap = metricsList.associateBy { it.date }

            val useMgdl = userProfile.value?.glucoseUnitMgdl ?: false
            val unit = glucoseUnitLabel(useMgdl)
            fun csv(v: Float) = if (v > 0f) (if (useMgdl) Math.round(mmolToMgdl(v)).toString() else v.toString()) else ""

            val rows = mutableListOf<String>()
            rows.add("Date,Before Breakfast ($unit),After Breakfast ($unit),Before Lunch ($unit),After Lunch ($unit),Before Dinner ($unit),After Dinner ($unit),Specimen Source")

            var curDate = startDate
            while (!curDate.isAfter(endDate)) {
                val dateStr = curDate.toString()
                val m = metricsMap[dateStr]
                val bb = csv(m?.bloodGlucoseBeforeBreakfast ?: 0f)
                val ab = csv(m?.bloodGlucoseAfterBreakfast ?: 0f)
                val bl = csv(m?.bloodGlucoseBeforeLunch ?: 0f)
                val al = csv(m?.bloodGlucoseAfterLunch ?: 0f)
                val bd = csv(m?.bloodGlucoseBeforeDinner ?: 0f)
                val ad = csv(m?.bloodGlucoseAfterDinner ?: 0f)
                val source = if (m != null && m.bloodGlucoseSpecimenSource.isNotBlank() && m.bloodGlucoseSpecimenSource != "Not set") {
                    m.bloodGlucoseSpecimenSource
                } else {
                    ""
                }
                rows.add("$dateStr,$bb,$ab,$bl,$al,$bd,$ad,$source")
                curDate = curDate.plusDays(1)
            }

            val csvContent = rows.joinToString("\n")
            val exportsDir = java.io.File(getApplication<Application>().cacheDir, "exports").apply { mkdirs() }
            val file = java.io.File(exportsDir, "glucose_template.csv")
            file.writeText(csvContent)

            androidx.core.content.FileProvider.getUriForFile(
                getApplication(),
                "${getApplication<Application>().packageName}.fileprovider",
                file
            )
        } catch (e: Exception) {
            null
        }
    }

    data class GlucoseCsvImportResult(val daysImported: Int, val daysSkippedAlreadyLogged: Int, val rowsSkippedInvalid: Int)

    suspend fun importGlucoseCsv(uri: android.net.Uri): GlucoseCsvImportResult = withContext(Dispatchers.IO) {
        var daysImported = 0
        var daysSkippedAlreadyLogged = 0
        var rowsSkippedInvalid = 0
        try {
            val inputStream = getApplication<Application>().contentResolver.openInputStream(uri)
            if (inputStream == null) {
                return@withContext GlucoseCsvImportResult(0, 0, 1)
            }
            val lines = inputStream.bufferedReader().use { it.readLines() }
            val header = lines.firstOrNull().orEmpty()
            val fileIsMgdl = header.contains("mg/dL", ignoreCase = true)
            val dataLines = lines.drop(1).filter { it.isNotBlank() }

            for (line in dataLines) {
                val parts = line.split(",")
                if (parts.size != 8) {
                    rowsSkippedInvalid++
                    continue
                }
                val dateStr = parts[0].trim()
                try {
                    java.time.LocalDate.parse(dateStr)
                } catch (e: Exception) {
                    rowsSkippedInvalid++
                    continue
                }

                val specimenSourceRaw = parts[7].trim()
                val specimenSource = if (specimenSourceRaw.isNotBlank() && specimenSourceRaw != "Not set") specimenSourceRaw else "Not set"

                val bbRaw = parts[1].trim().takeIf { it.isNotBlank() }?.toFloatOrNull()
                val abRaw = parts[2].trim().takeIf { it.isNotBlank() }?.toFloatOrNull()
                val blRaw = parts[3].trim().takeIf { it.isNotBlank() }?.toFloatOrNull()
                val alRaw = parts[4].trim().takeIf { it.isNotBlank() }?.toFloatOrNull()
                val bdRaw = parts[5].trim().takeIf { it.isNotBlank() }?.toFloatOrNull()
                val adRaw = parts[6].trim().takeIf { it.isNotBlank() }?.toFloatOrNull()

                val parsedValues = listOfNotNull(bbRaw, abRaw, blRaw, alRaw, bdRaw, adRaw)
                if (parsedValues.any { glucoseLooksWrongUnit(it, fileIsMgdl) }) {
                    rowsSkippedInvalid++
                    continue
                }

                val existing = repository.getMetricsForDate(dateStr).firstOrNull()
                val hasExistingGlucose = existing != null && listOf(
                    existing.bloodGlucoseMorning,
                    existing.bloodGlucoseNight,
                    existing.bloodGlucoseBeforeBreakfast,
                    existing.bloodGlucoseAfterBreakfast,
                    existing.bloodGlucoseBeforeLunch,
                    existing.bloodGlucoseAfterLunch,
                    existing.bloodGlucoseBeforeDinner,
                    existing.bloodGlucoseAfterDinner
                ).any { it > 0f }

                if (hasExistingGlucose) {
                    daysSkippedAlreadyLogged++
                    continue
                }

                val bb = bbRaw?.let { glucoseFromInput(it, fileIsMgdl) }
                val ab = abRaw?.let { glucoseFromInput(it, fileIsMgdl) }
                val bl = blRaw?.let { glucoseFromInput(it, fileIsMgdl) }
                val al = alRaw?.let { glucoseFromInput(it, fileIsMgdl) }
                val bd = bdRaw?.let { glucoseFromInput(it, fileIsMgdl) }
                val ad = adRaw?.let { glucoseFromInput(it, fileIsMgdl) }

                val anyValue = listOf(bb, ab, bl, al, bd, ad).any { it != null }
                if (anyValue) {
                    saveGlucoseReadingsForDate(dateStr, bb, ab, bl, al, bd, ad, specimenSource)
                    daysImported++
                }
            }
        } catch (e: Exception) {
            // Return accumulated counts on unexpected exception
        }
        GlucoseCsvImportResult(daysImported, daysSkippedAlreadyLogged, rowsSkippedInvalid)
    }

    suspend fun saveGlucoseReadingsForDate(
        date: String,
        beforeBreakfast: Float? = null,
        afterBreakfast: Float? = null,
        beforeLunch: Float? = null,
        afterLunch: Float? = null,
        beforeDinner: Float? = null,
        afterDinner: Float? = null,
        specimenSource: String = "Not set"
    ) {
        val updated = metricsWriteLock.withLock {
            val current = repository.getMetricsForDate(date).firstOrNull() ?: DailyMetric(date = date)
            val u = current.copy(
                bloodGlucoseBeforeBreakfast = beforeBreakfast ?: current.bloodGlucoseBeforeBreakfast,
                bloodGlucoseAfterBreakfast = afterBreakfast ?: current.bloodGlucoseAfterBreakfast,
                bloodGlucoseBeforeLunch = beforeLunch ?: current.bloodGlucoseBeforeLunch,
                bloodGlucoseAfterLunch = afterLunch ?: current.bloodGlucoseAfterLunch,
                bloodGlucoseBeforeDinner = beforeDinner ?: current.bloodGlucoseBeforeDinner,
                bloodGlucoseAfterDinner = afterDinner ?: current.bloodGlucoseAfterDinner,
                bloodGlucoseSpecimenSource = specimenSource
            )
            repository.saveMetrics(u)
            u
        }
        repository.checkAndAwardBadges(updated)
        repository.logActivityEvent("glucose", "Logged blood glucose reading(s) for $date")
        beforeBreakfast?.let { writeGlucoseToHealthConnect(it, MealType.MEAL_TYPE_BREAKFAST, BloodGlucoseRecord.RELATION_TO_MEAL_BEFORE_MEAL, specimenSource, date) }
        afterBreakfast?.let { writeGlucoseToHealthConnect(it, MealType.MEAL_TYPE_BREAKFAST, BloodGlucoseRecord.RELATION_TO_MEAL_AFTER_MEAL, specimenSource, date) }
        beforeLunch?.let { writeGlucoseToHealthConnect(it, MealType.MEAL_TYPE_LUNCH, BloodGlucoseRecord.RELATION_TO_MEAL_BEFORE_MEAL, specimenSource, date) }
        afterLunch?.let { writeGlucoseToHealthConnect(it, MealType.MEAL_TYPE_LUNCH, BloodGlucoseRecord.RELATION_TO_MEAL_AFTER_MEAL, specimenSource, date) }
        beforeDinner?.let { writeGlucoseToHealthConnect(it, MealType.MEAL_TYPE_DINNER, BloodGlucoseRecord.RELATION_TO_MEAL_BEFORE_MEAL, specimenSource, date) }
        afterDinner?.let { writeGlucoseToHealthConnect(it, MealType.MEAL_TYPE_DINNER, BloodGlucoseRecord.RELATION_TO_MEAL_AFTER_MEAL, specimenSource, date) }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val todayFoodLogs = _todayDate.flatMapLatest { dateStr ->
        repository.getFoodLogsForDate(dateStr)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val allFoodLogs = repository.getRecentFoodLogs().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val frequentFoods: StateFlow<List<com.example.data.local.FoodLog>> = allFoodLogs
        .map { logs ->
            logs.groupBy { it.name }
                .values
                .map { group -> group.maxByOrNull { it.id }!! to group.size }
                .sortedByDescending { it.second }
                .take(8)
                .map { it.first }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    
    private val _chatHistory = MutableStateFlow<List<ChatMessage>>(
        listOf(ChatMessage("Hello! I am KardIQ AI, your universal health bot. Ask me anything about fitness, wellness, nutrition, or lifestyle!", false))
    )
    val chatHistory: StateFlow<List<ChatMessage>> = _chatHistory.asStateFlow()
    
    private val _scanResult = MutableStateFlow<String?>(null)
    val scanResult: StateFlow<String?> = _scanResult.asStateFlow()
    
    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    fun analyzeFoodText(foodText: String, mealType: String = "Snack") {
        viewModelScope.launch {
            _isScanning.value = true
            val result = repository.analyzeFoodText(foodText)
            try {
                val jsonString = result.substringAfter("{").substringBeforeLast("}")
                val json = org.json.JSONObject("{$jsonString}")
                val parsedName = json.optString("name", foodText)
                val parsedCategory = json.optString("category", "Manual Entry")
                val parsedCalories = json.optInt("calories", 0)
                val parsedCarbs = json.optDouble("carbs", 0.0).toFloat()
                val parsedProtein = json.optDouble("protein", 0.0).toFloat()
                val parsedFat = json.optDouble("fat", 0.0).toFloat()
                val parsedSodium = json.optDouble("sodium", 0.0).toFloat()
                val parsedSugar = json.optDouble("sugar", 0.0).toFloat()
                val parsedFiber = json.optDouble("fiber", 0.0).toFloat()
                val parsedDescription = json.optString("description", "")
                if (parsedCalories > 0) {
                    logScannedFood(
                        parsedName, parsedCategory, parsedCalories, parsedDescription,
                        mealType = mealType,
                        carbsG = parsedCarbs, proteinG = parsedProtein, fatG = parsedFat,
                        sodiumMg = parsedSodium, sugarG = parsedSugar, fiberG = parsedFiber
                    )
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
            _isScanning.value = false
        }
    }

    fun analyzeImage(base64Image: String) {
        viewModelScope.launch {
            _isScanning.value = true
            _scanResult.value = null
            
            val result = repository.analyzeFoodImage(base64Image)
            
            _scanResult.value = result
            _isScanning.value = false
        }
    }

    fun lookupBarcode(barcode: String) {
        viewModelScope.launch {
            _isScanning.value = true
            _scanResult.value = null
            val result = repository.lookupBarcodeProduct(barcode)
            _scanResult.value = result
            _isScanning.value = false
        }
    }

    fun setScanResultDirect(json: String) {
        _scanResult.value = json
    }
    
    fun clearScanResult() {
        _scanResult.value = null
    }


    fun updateTodayTileSlots(slots: List<String>) {
        viewModelScope.launch {
            val current = userProfile.value ?: UserProfile()
            val joined = slots.joinToString(",")
            val updated = current.copy(todayTileSlots = joined)
            repository.saveUserProfile(updated)
        }
    }

    fun recalculateAutoGoals(profile: UserProfile): UserProfile {
        return profile.copy(
            stepGoal = if (profile.stepGoalIsAuto) com.example.data.health.HealthGoalCalculator.calculateStepGoal(profile) else profile.stepGoal,
            sleepGoalHours = if (profile.sleepGoalIsAuto) com.example.data.health.HealthGoalCalculator.calculateSleepGoalHours(profile) else profile.sleepGoalHours,
            dailyWaterLimitLiters = if (profile.waterGoalIsAuto) com.example.data.health.HealthGoalCalculator.calculateWaterGoalLiters(profile) else profile.dailyWaterLimitLiters,
            dailyCalorieLimit = if (profile.calorieGoalIsAuto) com.example.data.health.HealthGoalCalculator.calculateCalorieGoal(profile) else profile.dailyCalorieLimit
        )
    }

    fun acceptPrivacyPolicy() {
        viewModelScope.launch(Dispatchers.IO) {
            val current = userProfile.value ?: return@launch
            saveProfile(current.copy(hasAcceptedPrivacyPolicy = true, acceptedPolicyVersion = com.example.data.model.LegalContent.POLICY_VERSION))
        }
    }

    suspend fun saveProfile(profile: UserProfile): Boolean {
        return try {
            val updatedProfile = recalculateAutoGoals(profile)
            repository.saveUserProfile(updatedProfile)
            // Initialize today's metrics if not exist
            metricsWriteLock.withLock {
                if (repository.getMetricsForDate(todayDateString).firstOrNull() == null) {
                    repository.saveMetrics(DailyMetric(date = todayDateString))
                }
            }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }
    
    fun setSleep(hours: Float) {
        viewModelScope.launch {
            metricsWriteLock.withLock {
                val current = repository.getMetricsForDate(todayDateString).firstOrNull() ?: DailyMetric(date = todayDateString)
                val updated = current.copy(sleepHours = hours)
                repository.saveMetrics(updated)
            }
            repository.logActivityEvent("sleep", "Logged ${hours}h sleep")

            // Write to Health Connect
            try {
                if (hours > 0f) {
                    val healthConnectClient = HealthConnectClient.getOrCreate(getApplication())
                    val endInstant = Instant.now()
                    val startInstant = endInstant.minusSeconds((hours * 3600f).toLong().coerceAtLeast(1L))
                    val zoneOffset = ZoneId.systemDefault().rules.getOffset(endInstant)
                    val sleepSession = SleepSessionRecord(
                        startTime = startInstant,
                        startZoneOffset = zoneOffset,
                        endTime = endInstant,
                        endZoneOffset = zoneOffset,
                        title = "Sleep"
                    )
                    healthConnectClient.insertRecords(listOf(sleepSession))
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun addWater(amountLiters: Float, onHealthConnectSyncResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val updated = metricsWriteLock.withLock {
                val current = repository.getMetricsForDate(todayDateString).firstOrNull() ?: DailyMetric(date = todayDateString)
                val u = current.copy(waterLiters = current.waterLiters + amountLiters)
                repository.saveMetrics(u)
                u
            }
            repository.checkAndAwardBadges(updated)
            repository.logActivityEvent("water", "Logged ${amountLiters}L water")

            // Write to Health Connect
            try {
                if (amountLiters > 0f) {
                    val healthConnectClient = HealthConnectClient.getOrCreate(getApplication())
                    val now = Instant.now()
                    val zoneOffset = ZoneId.systemDefault().rules.getOffset(now)
                    val hydrationRecord = HydrationRecord(
                        startTime = now,
                        startZoneOffset = zoneOffset,
                        endTime = now,
                        endZoneOffset = zoneOffset,
                        volume = Volume.liters(amountLiters.toDouble())
                    )
                    healthConnectClient.insertRecords(listOf(hydrationRecord))
                    onHealthConnectSyncResult(true)
                } else {
                    onHealthConnectSyncResult(true)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                onHealthConnectSyncResult(false)
            }
        }
    }

    private fun resolveHealthConnectExerciseType(workoutType: String?, planTitle: String): Int {
        when (workoutType?.trim()?.lowercase()) {
            "strength_training" -> return ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING
            "hiit" -> return ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING
            "yoga" -> return ExerciseSessionRecord.EXERCISE_TYPE_YOGA
            "pilates" -> return ExerciseSessionRecord.EXERCISE_TYPE_PILATES
            "stretching" -> return ExerciseSessionRecord.EXERCISE_TYPE_STRETCHING
            "calisthenics" -> return ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS
            "running" -> return ExerciseSessionRecord.EXERCISE_TYPE_RUNNING
            "walking" -> return ExerciseSessionRecord.EXERCISE_TYPE_WALKING
            "biking" -> return ExerciseSessionRecord.EXERCISE_TYPE_BIKING
            "dancing" -> return ExerciseSessionRecord.EXERCISE_TYPE_DANCING
        }
        val t = planTitle.lowercase()
        return when {
            listOf("hiit", "interval", "tabata").any { it in t } -> ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING
            "yoga" in t -> ExerciseSessionRecord.EXERCISE_TYPE_YOGA
            "pilates" in t -> ExerciseSessionRecord.EXERCISE_TYPE_PILATES
            listOf("stretch", "mobility", "flexibility").any { it in t } -> ExerciseSessionRecord.EXERCISE_TYPE_STRETCHING
            listOf("running", "jog").any { it in t } -> ExerciseSessionRecord.EXERCISE_TYPE_RUNNING
            "walk" in t -> ExerciseSessionRecord.EXERCISE_TYPE_WALKING
            listOf("cycling", "bike", "biking").any { it in t } -> ExerciseSessionRecord.EXERCISE_TYPE_BIKING
            listOf("dance", "zumba").any { it in t } -> ExerciseSessionRecord.EXERCISE_TYPE_DANCING
            listOf("calisthenic", "bodyweight").any { it in t } -> ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS
            listOf("strength", "muscle", "resistance", "dumbbell", "lifting").any { it in t } -> ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING
            else -> ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT
        }
    }

    suspend fun saveCompletedWorkoutSession(
        planTitle: String,
        startTime: Instant,
        endTime: Instant,
        totalElapsedSeconds: Int,
        caloriesBurned: Double?,
        workoutType: String? = null
    ) = withContext(Dispatchers.IO) {
        val sessionKey = "${planTitle}_${startTime.toEpochMilli()}"
        if (savedWorkoutSessionKeys.contains(sessionKey)) {
            return@withContext
        }
        savedWorkoutSessionKeys.add(sessionKey)

        // 1. Save locally first:
        // Update today's DailyMetric locally: ADD (not overwrite) the session's total elapsed minutes
        // to exerciseMinutes and the session's computed MET-based calorie total to activeCaloriesBurned.
        // If calorie total is null, skip only the calorie increment, still record the duration.
        val durationSeconds = if (totalElapsedSeconds > 0) {
            totalElapsedSeconds
        } else {
            java.time.Duration.between(startTime, endTime).seconds.toInt().coerceAtLeast(0)
        }
        val elapsedMinutes = (durationSeconds / 60).coerceAtLeast(if (durationSeconds > 0) 1 else 0)
        val calIncrement = caloriesBurned?.let { kotlin.math.round(it).toInt().coerceAtLeast(0) }

        val updated = metricsWriteLock.withLock {
            val current = repository.getMetricsForDate(todayDateString).firstOrNull() ?: DailyMetric(date = todayDateString)
            val u = current.copy(
                exerciseMinutes = (current.exerciseMinutes + elapsedMinutes).coerceAtLeast(0),
                activeCaloriesBurned = if (calIncrement != null) (current.activeCaloriesBurned + calIncrement).coerceAtLeast(0) else current.activeCaloriesBurned
            )
            repository.saveMetrics(u)
            u
        }
        repository.checkAndAwardBadges(updated)
        val logMsg = if (calIncrement != null) {
            "Completed workout '$planTitle' (${elapsedMinutes}m, ~${calIncrement} kcal)"
        } else {
            "Completed workout '$planTitle' (${elapsedMinutes}m)"
        }
        repository.logActivityEvent("workout", logMsg)

        // 2. Health Connect write in its own try-catch (can never block or fail the local save)
        try {
            val healthConnectClient = HealthConnectClient.getOrCreate(getApplication())
            val effectiveEndTime = if (endTime.isAfter(startTime)) endTime else startTime.plusSeconds(durationSeconds.toLong().coerceAtLeast(1L))
            val startOffset = ZoneId.systemDefault().rules.getOffset(startTime)
            val endOffset = ZoneId.systemDefault().rules.getOffset(effectiveEndTime)
            val exerciseSession = ExerciseSessionRecord(
                startTime = startTime,
                startZoneOffset = startOffset,
                endTime = effectiveEndTime,
                endZoneOffset = endOffset,
                exerciseType = resolveHealthConnectExerciseType(workoutType, planTitle),
                title = planTitle
            )
            healthConnectClient.insertRecords(listOf(exerciseSession))
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // 3. Active calories for this session — separate try so a missing WRITE_ACTIVE_CALORIES_BURNED permission can never affect the session write above
        if (calIncrement != null && calIncrement > 0) {
            try {
                val client = HealthConnectClient.getOrCreate(getApplication())
                val endForCalories = if (endTime.isAfter(startTime)) endTime else startTime.plusSeconds(durationSeconds.toLong().coerceAtLeast(60L))
                val calStartOffset = ZoneId.systemDefault().rules.getOffset(startTime)
                val calEndOffset = ZoneId.systemDefault().rules.getOffset(endForCalories)
                client.insertRecords(listOf(
                    ActiveCaloriesBurnedRecord(
                        startTime = startTime,
                        startZoneOffset = calStartOffset,
                        endTime = endForCalories,
                        endZoneOffset = calEndOffset,
                        energy = Energy.kilocalories(calIncrement.toDouble())
                    )
                ))
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    suspend fun logManualExercise(
        name: String,
        category: String?,
        sets: Int?,
        reps: Int?,
        durationSeconds: Int,
        startTime: Instant,
        caloriesOverride: Int? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanName = name.trim().take(60)
        if (cleanName.isBlank()) return@withContext false
        val duration = durationSeconds.coerceIn(60, 6 * 3600)
        val end = minOf(startTime.plusSeconds(duration.toLong()), Instant.now())
        val start = end.minusSeconds(duration.toLong())

        val key = "manual_${cleanName}_${start.toEpochMilli()}"
        if (savedWorkoutSessionKeys.contains(key)) return@withContext false
        savedWorkoutSessionKeys.add(key)

        val title = if (sets != null && reps != null && sets > 0 && reps > 0) "$cleanName ($sets × $reps)" else cleanName
        val kcal = caloriesOverride?.coerceIn(0, 5000) ?: ExerciseCalorieEstimator.estimateKcal(category, userProfile.value?.weightKg ?: 0f, duration)
        val minutes = (duration / 60).coerceAtLeast(1)

        val dateString = start.atZone(ZoneId.systemDefault()).toLocalDate().toString()
        val updated = metricsWriteLock.withLock {
            val current = repository.getMetricsForDate(dateString).firstOrNull() ?: DailyMetric(date = dateString)
            val u = current.copy(
                exerciseMinutes = (current.exerciseMinutes + minutes).coerceAtLeast(0),
                activeCaloriesBurned = (current.activeCaloriesBurned + kcal).coerceAtLeast(0)
            )
            repository.saveMetrics(u)
            u
        }
        repository.checkAndAwardBadges(updated)
        repository.logActivityEvent("workout", "Logged exercise '$title' (${minutes}m, ~$kcal kcal)")

        val hcExerciseType = resolveHealthConnectExerciseType(ExerciseCalorieEstimator.workoutTypeKeyFor(category), cleanName)
        var hcRecordId: String? = null
        try {
            val healthConnectClient = HealthConnectClient.getOrCreate(getApplication())
            val startOffset = ZoneId.systemDefault().rules.getOffset(start)
            val endOffset = ZoneId.systemDefault().rules.getOffset(end)
            val exerciseSession = ExerciseSessionRecord(
                startTime = start,
                startZoneOffset = startOffset,
                endTime = end,
                endZoneOffset = endOffset,
                exerciseType = hcExerciseType,
                title = title
            )
            val response = healthConnectClient.insertRecords(listOf(exerciseSession))
            hcRecordId = response.recordIdsList.firstOrNull()
        } catch (e: Exception) {
            e.printStackTrace()
        }

        if (kcal > 0) {
            try {
                val client = HealthConnectClient.getOrCreate(getApplication())
                val calStartOffset = ZoneId.systemDefault().rules.getOffset(start)
                val calEndOffset = ZoneId.systemDefault().rules.getOffset(end)
                client.insertRecords(listOf(
                    ActiveCaloriesBurnedRecord(
                        startTime = start,
                        startZoneOffset = calStartOffset,
                        endTime = end,
                        endZoneOffset = calEndOffset,
                        energy = Energy.kilocalories(kcal.toDouble())
                    )
                ))
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        val row = HealthExerciseSession(
            recordId = hcRecordId ?: "manual-${java.util.UUID.randomUUID()}",
            exerciseType = hcExerciseType,
            typeLabel = HealthConnectManager.exerciseTypeLabel(hcExerciseType),
            title = title,
            startTime = start.toEpochMilli(),
            endTime = end.toEpochMilli(),
            durationMinutes = minutes,
            activeCalories = kcal,
            totalCalories = 0,
            distanceMeters = 0f,
            sourcePackage = getApplication<Application>().packageName,
            sourceLabel = "KardIQ",
            isOwnApp = true
        )
        repository.upsertHealthExerciseSessions(listOf(row))
        return@withContext true
    }

    suspend fun saveCompletedMindfulnessSession(
        sessionType: Int,
        startTime: Instant,
        endTime: Instant,
        steps: Int = 0
    ) = withContext(Dispatchers.IO) {
        val sessionKey = "${sessionType}_${startTime.toEpochMilli()}"
        if (savedMindfulnessSessionKeys.contains(sessionKey)) {
            return@withContext
        }
        savedMindfulnessSessionKeys.add(sessionKey)

        // 1. Save locally first:
        // Increment (never overwrite) today's DailyMetric.mindfulnessMinutes by the real elapsed minutes between startTime and endTime
        val durationSeconds = if (endTime.isAfter(startTime)) {
            java.time.Duration.between(startTime, endTime).seconds.toInt().coerceAtLeast(0)
        } else {
            0
        }
        val elapsedMinutes = (durationSeconds / 60).coerceAtLeast(if (durationSeconds > 0) 1 else 0)

        val updated = metricsWriteLock.withLock {
            val current = repository.getMetricsForDate(todayDateString).firstOrNull() ?: DailyMetric(date = todayDateString)
            val u = current.copy(
                mindfulnessMinutes = (current.mindfulnessMinutes + elapsedMinutes).coerceAtLeast(0)
            )
            repository.saveMetrics(u)
            u
        }
        repository.checkAndAwardBadges(updated)

        val sessionTitle = when (sessionType) {
            MindfulnessSessionRecord.MINDFULNESS_SESSION_TYPE_MEDITATION -> "Meditation"
            MindfulnessSessionRecord.MINDFULNESS_SESSION_TYPE_BREATHING -> "Breathing"
            MindfulnessSessionRecord.MINDFULNESS_SESSION_TYPE_MOVEMENT -> "Mindful Movement"
            else -> "Mindfulness"
        }

        if (steps == 0) {
            val logMsg = "Completed $sessionTitle session (${elapsedMinutes}m)"
            repository.logActivityEvent("mindfulness", logMsg)
        }

        // 2. Health Connect write in its own try-catch (can never block or fail the local save)
        try {
            val healthConnectClient = HealthConnectClient.getOrCreate(getApplication())
            val effectiveEndTime = if (endTime.isAfter(startTime)) endTime else startTime.plusSeconds(durationSeconds.toLong().coerceAtLeast(1L))
            val startOffset = ZoneId.systemDefault().rules.getOffset(startTime)
            val endOffset = ZoneId.systemDefault().rules.getOffset(effectiveEndTime)
            val mindfulnessRecord = MindfulnessSessionRecord(
                startTime = startTime,
                startZoneOffset = startOffset,
                endTime = effectiveEndTime,
                endZoneOffset = endOffset,
                mindfulnessSessionType = sessionType,
                title = sessionTitle
            )
            healthConnectClient.insertRecords(listOf(mindfulnessRecord))
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
    
    private suspend fun writeWeightToHealthConnect(weightKg: Float) {
        if (weightKg <= 0f) return
        try {
            val healthConnectClient = HealthConnectClient.getOrCreate(getApplication())
            val now = Instant.now()
            val zoneOffset = ZoneId.systemDefault().rules.getOffset(now)
            val record = WeightRecord(
                time = now,
                zoneOffset = zoneOffset,
                weight = Mass.kilograms(weightKg.toDouble())
            )
            healthConnectClient.insertRecords(listOf(record))
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun setWeightAndHeight(weight: Float, height: Float) {
        viewModelScope.launch {
            val currentProfile = userProfile.value ?: return@launch
            val updatedProfile = currentProfile.copy(weightKg = weight, heightCm = height)
            repository.saveUserProfile(updatedProfile)
            
            val updated = metricsWriteLock.withLock {
                val current = repository.getMetricsForDate(todayDateString).firstOrNull() ?: DailyMetric(date = todayDateString)
                val u = current.copy(weightKg = weight)
                repository.saveMetrics(u)
                u
            }
            repository.checkAndAwardBadges(updated)
            repository.logActivityEvent("weight", "Logged weight: ${weight}kg")
            writeWeightToHealthConnect(weight)
        }
    }
    
    fun setBloodPressure(
        systolic: Int,
        diastolic: Int,
        bodyPosition: String = "Not set",
        armLocation: String = "Not set",
        onHealthConnectSyncResult: (Boolean) -> Unit = {}
    ) {
        viewModelScope.launch {
            val value = "$systolic/$diastolic"
            val updated = metricsWriteLock.withLock {
                val current = repository.getMetricsForDate(todayDateString).firstOrNull() ?: DailyMetric(date = todayDateString)
                val u = current.copy(
                    bloodPressure = value,
                    bloodPressureBodyPosition = bodyPosition,
                    bloodPressureArmLocation = armLocation
                )
                repository.saveMetrics(u)
                u
            }
            repository.checkAndAwardBadges(updated)
            repository.logActivityEvent("blood_pressure", "Logged blood pressure: ${value}")

            // Write to Health Connect
            try {
                val healthConnectClient = HealthConnectClient.getOrCreate(getApplication())
                val now = Instant.now()
                val zoneOffset = ZoneId.systemDefault().rules.getOffset(now)
                val bpPosition = when (bodyPosition) {
                    "Standing" -> BloodPressureRecord.BODY_POSITION_STANDING_UP
                    "Sitting" -> BloodPressureRecord.BODY_POSITION_SITTING_DOWN
                    "Lying down" -> BloodPressureRecord.BODY_POSITION_LYING_DOWN
                    "Reclining" -> BloodPressureRecord.BODY_POSITION_RECLINING
                    else -> BloodPressureRecord.BODY_POSITION_UNKNOWN
                }
                val bpLocation = when (armLocation) {
                    "Left wrist" -> BloodPressureRecord.MEASUREMENT_LOCATION_LEFT_WRIST
                    "Right wrist" -> BloodPressureRecord.MEASUREMENT_LOCATION_RIGHT_WRIST
                    "Left upper arm" -> BloodPressureRecord.MEASUREMENT_LOCATION_LEFT_UPPER_ARM
                    "Right upper arm" -> BloodPressureRecord.MEASUREMENT_LOCATION_RIGHT_UPPER_ARM
                    else -> BloodPressureRecord.MEASUREMENT_LOCATION_UNKNOWN
                }
                val bpRecord = BloodPressureRecord(
                    time = now,
                    zoneOffset = zoneOffset,
                    systolic = Pressure.millimetersOfMercury(systolic.toDouble()),
                    diastolic = Pressure.millimetersOfMercury(diastolic.toDouble()),
                    bodyPosition = bpPosition,
                    measurementLocation = bpLocation
                )
                healthConnectClient.insertRecords(listOf(bpRecord))
                onHealthConnectSyncResult(true)
            } catch (e: Exception) {
                e.printStackTrace()
                onHealthConnectSyncResult(false)
            }
        }
    }

    private suspend fun writeGlucoseToHealthConnect(
        value: Float,
        mealType: Int,
        relationToMeal: Int,
        specimenSource: String,
        date: String
    ) {
        try {
            val healthConnectClient = HealthConnectClient.getOrCreate(getApplication())
            val recordInstant = if (date == todayDateString) {
                Instant.now()
            } else {
                java.time.LocalDate.parse(date).atTime(java.time.LocalTime.NOON).atZone(ZoneId.systemDefault()).toInstant()
            }
            val zoneOffset = ZoneId.systemDefault().rules.getOffset(recordInstant)
            val source = when (specimenSource) {
                "Interstitial fluid" -> BloodGlucoseRecord.SPECIMEN_SOURCE_INTERSTITIAL_FLUID
                "Capillary blood" -> BloodGlucoseRecord.SPECIMEN_SOURCE_CAPILLARY_BLOOD
                "Plasma" -> BloodGlucoseRecord.SPECIMEN_SOURCE_PLASMA
                "Serum" -> BloodGlucoseRecord.SPECIMEN_SOURCE_SERUM
                "Tears" -> BloodGlucoseRecord.SPECIMEN_SOURCE_TEARS
                "Whole blood" -> BloodGlucoseRecord.SPECIMEN_SOURCE_WHOLE_BLOOD
                else -> BloodGlucoseRecord.SPECIMEN_SOURCE_UNKNOWN
            }
            val record = BloodGlucoseRecord(
                time = recordInstant,
                zoneOffset = zoneOffset,
                level = BloodGlucose.millimolesPerLiter(value.toDouble()),
                specimenSource = source,
                mealType = mealType,
                relationToMeal = relationToMeal
            )
            healthConnectClient.insertRecords(listOf(record))
        } catch (e: Exception) {
            // Silently ignore — matches setBloodPressure's existing error-handling convention
        }
    }

    private val _isImportingHealthHistory = MutableStateFlow(false)
    val isImportingHealthHistory: StateFlow<Boolean> = _isImportingHealthHistory.asStateFlow()

    private val _healthImportReportDialog = MutableStateFlow<String?>(null)
    val healthImportReportDialog: StateFlow<String?> = _healthImportReportDialog.asStateFlow()

    fun clearHealthImportReportDialog() {
        _healthImportReportDialog.value = null
    }

    private suspend fun importHealthHistoryRange(context: Context, startDate: java.time.LocalDate, endDate: java.time.LocalDate): HealthHistoryImportResult {
        val daysMap = com.example.data.health.HealthHistoryImporter.readDays(context, startDate, endDate)
        val daysRead = daysMap.size
        var daysUpdated = 0

        var currentDate = startDate
        while (!currentDate.isAfter(endDate)) {
            val dateStr = currentDate.toString()
            val day = daysMap[dateStr]
            if (day != null) {
                val wasUpdated = metricsWriteLock.withLock {
                    val current = repository.getMetricsForDate(dateStr).firstOrNull() ?: DailyMetric(date = dateStr)
                    val updated = current.copy(
                        steps = maxOf(day.steps, current.steps),
                        distanceMeters = maxOf(day.distanceMeters, current.distanceMeters),
                        activeCaloriesBurned = maxOf(day.activeCalories, current.activeCaloriesBurned),
                        sleepHours = if (day.sleepHours > 0f) day.sleepHours else current.sleepHours,
                        exerciseMinutes = maxOf(day.exerciseMinutes, current.exerciseMinutes),
                        restingHeartRate = if (day.restingHeartRate > 0) day.restingHeartRate else current.restingHeartRate,
                        heartRateVariability = if (day.hrv > 0f) day.hrv else current.heartRateVariability,
                        oxygenSaturation = if (day.spo2 > 0f) day.spo2 else current.oxygenSaturation,
                        skinTemperatureCelsius = if (day.skinTemp != 0f) day.skinTemp else current.skinTemperatureCelsius,
                        respiratoryRate = if (day.respiratoryRate > 0f) day.respiratoryRate else current.respiratoryRate,
                        mindfulnessMinutes = maxOf(day.mindfulnessMinutes, current.mindfulnessMinutes),
                        heartRateMin = if (day.heartRateMin > 0) day.heartRateMin else current.heartRateMin,
                        heartRateMax = if (day.heartRateMax > 0) day.heartRateMax else current.heartRateMax,
                        heartRate = if (day.heartRateAvg > 0) day.heartRateAvg else current.heartRate,
                        bloodPressure = if (current.bloodPressure.isBlank() && day.bloodPressure.isNotBlank()) day.bloodPressure else current.bloodPressure,
                        bloodGlucoseMorning = if (current.bloodGlucoseMorning <= 0f && day.bloodGlucose > 0f) day.bloodGlucose else current.bloodGlucoseMorning
                    )
                    if (updated != current) {
                        repository.saveMetrics(updated)
                        true
                    } else {
                        false
                    }
                }
                if (wasUpdated) {
                    daysUpdated++
                }
            }
            currentDate = currentDate.plusDays(1)
        }

        return HealthHistoryImportResult(daysRead, daysUpdated)
    }

    suspend fun importHealthHistory(context: Context, daysBack: Int): HealthHistoryImportResult = withContext(Dispatchers.IO) {
        if (_isImportingHealthHistory.value) {
            return@withContext HealthHistoryImportResult(0, 0)
        }
        _isImportingHealthHistory.value = true
        try {
            val hasHistory = HealthConnectManager.hasHistoryPermission(context)
            val maxDays = if (hasHistory) 1825 else 30
            val effectiveDays = daysBack.coerceIn(1, maxDays)

            val endDate = java.time.LocalDate.now().minusDays(1)
            val startDate = endDate.minusDays((effectiveDays - 1).toLong().coerceAtLeast(0))

            val result = importHealthHistoryRange(context, startDate, endDate)
            val report = com.example.data.health.HealthHistoryImporter.lastReport
            _healthImportReportDialog.value = if (report.isNotBlank()) {
                "$report\n\nDatabase updated: ${result.daysUpdated} days."
            } else {
                "Import complete. Database updated: ${result.daysUpdated} days."
            }
            result
        } finally {
            _isImportingHealthHistory.value = false
        }
    }

    fun startHealthHistoryAutoImport(context: Context) {
        if (_isImportingHealthHistory.value) return
        val prefs = getApplication<Application>().getSharedPreferences("ShasthoPrefs", Context.MODE_PRIVATE)
        val recentDone = prefs.getBoolean("hh_recent_done", false)
        val fullDone = prefs.getBoolean("hh_full_done", false)
        if (recentDone && fullDone) return
        viewModelScope.launch(Dispatchers.IO) {
            if (_isImportingHealthHistory.value) return@launch
            _isImportingHealthHistory.value = true
            try {
                if (!HealthConnectManager.hasAnyPermissions(context)) return@launch
                val yesterday = java.time.LocalDate.now().minusDays(1)
                if (!recentDone) {
                    val lastTry = prefs.getLong("hh_recent_last_try", 0L)
                    if (System.currentTimeMillis() - lastTry > 24L * 60 * 60 * 1000) {
                        prefs.edit().putLong("hh_recent_last_try", System.currentTimeMillis()).apply()
                        val r = importHealthHistoryRange(context, yesterday.minusDays(29), yesterday)
                        if (r.daysRead > 0) prefs.edit().putBoolean("hh_recent_done", true).apply()
                    }
                }
                if (!fullDone && HealthConnectManager.hasHistoryPermission(context)) {
                    var windowEnd = yesterday.minusDays(30)
                    val oldest = yesterday.minusDays(1824)
                    var emptyInARow = 0
                    var completed = true
                    while (!windowEnd.isBefore(oldest) && emptyInARow < 4) {
                        val windowStart = if (windowEnd.minusDays(89).isBefore(oldest)) oldest else windowEnd.minusDays(89)
                        val r = try { importHealthHistoryRange(context, windowStart, windowEnd) } catch (e: Exception) { completed = false; break }
                        if (r.daysRead == 0) emptyInARow++ else emptyInARow = 0
                        windowEnd = windowStart.minusDays(1)
                    }
                    if (completed) prefs.edit().putBoolean("hh_full_done", true).apply()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                _isImportingHealthHistory.value = false
            }
        }
    }
    
    
    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    @OptIn(ExperimentalFeatureAvailabilityApi::class)
    fun syncWithHealthConnect(context: Context, showRefreshIndicator: Boolean = true) {
        viewModelScope.launch {
            if (showRefreshIndicator) _isSyncing.value = true
            try {
                if (HealthConnectClient.getSdkStatus(context) != HealthConnectClient.SDK_AVAILABLE) return@launch
                val healthConnectClient = HealthConnectClient.getOrCreate(context)
                
                // Set time range for today
                val zdt = ZonedDateTime.now(ZoneId.systemDefault())
                val startOfDay = zdt.toLocalDate().atStartOfDay(zdt.zone).toInstant()
                val endOfDay = zdt.toLocalDate().plusDays(1).atStartOfDay(zdt.zone).toInstant()
                val timeRangeFilter = TimeRangeFilter.between(startOfDay, endOfDay)
                
                // 1. Correct Total Steps using Aggregate (auto-deduplicates from multiple sources)
                val stepAggregate = healthConnectClient.aggregate(
                    AggregateRequest(
                        metrics = setOf(StepsRecord.COUNT_TOTAL),
                        timeRangeFilter = timeRangeFilter
                    )
                )
                val totalSteps = stepAggregate[StepsRecord.COUNT_TOTAL]?.toInt() ?: 0

                // 2. Sleep Tracking using Aggregate
                val sleepAggregate = healthConnectClient.aggregate(
                    AggregateRequest(
                        metrics = setOf(SleepSessionRecord.SLEEP_DURATION_TOTAL),
                        timeRangeFilter = timeRangeFilter
                    )
                )
                val totalSleepDuration = sleepAggregate[SleepSessionRecord.SLEEP_DURATION_TOTAL]
                var sleepHours = 0f
                if (totalSleepDuration != null) {
                    sleepHours = totalSleepDuration.toMinutes() / 60f
                } else {
                    // Fallback to readRecords if aggregate is empty
                    val sleepResponse = healthConnectClient.readRecords(
                        ReadRecordsRequest(SleepSessionRecord::class, timeRangeFilter)
                    )
                    var fallbackMinutes = 0L
                    for (record in sleepResponse.records) {
                        fallbackMinutes += java.time.Duration.between(record.startTime, record.endTime).toMinutes()
                    }
                    sleepHours = fallbackMinutes / 60f
                }

                // 3. Latest Blood Pressure
                var bloodPressure = ""
                val bpResponse = healthConnectClient.readRecords(
                    ReadRecordsRequest(BloodPressureRecord::class, timeRangeFilter)
                )
                if (bpResponse.records.isNotEmpty()) {
                    val latest = bpResponse.records.maxByOrNull { it.time }
                    if (latest != null) {
                        bloodPressure = "${latest.systolic.inMillimetersOfMercury.toInt()}/${latest.diastolic.inMillimetersOfMercury.toInt()}"
                    }
                }

                // 4. Latest Blood Glucose
                var bloodGlucose = 0f
                val bgResponse = healthConnectClient.readRecords(
                    ReadRecordsRequest(BloodGlucoseRecord::class, timeRangeFilter)
                )
                if (bgResponse.records.isNotEmpty()) {
                    val latest = bgResponse.records.maxByOrNull { it.time }
                    if (latest != null) {
                        bloodGlucose = latest.level.inMillimolesPerLiter.toFloat()
                    }
                }

                // 5. Latest Heart Rate + daily min/max
                var heartRate = 0
                var heartRateMin = 0
                var heartRateMax = 0
                val hrResponse = healthConnectClient.readRecords(
                    ReadRecordsRequest(HeartRateRecord::class, timeRangeFilter)
                )
                if (hrResponse.records.isNotEmpty()) {
                    val latestRecord = hrResponse.records.maxByOrNull { it.startTime }
                    if (latestRecord != null && latestRecord.samples.isNotEmpty()) {
                        heartRate = latestRecord.samples.last().beatsPerMinute.toInt()
                    }
                    val allBpm = hrResponse.records.flatMap { it.samples }.map { it.beatsPerMinute.toInt() }.filter { it > 0 }
                    if (allBpm.isNotEmpty()) {
                        heartRateMin = allBpm.min()
                        heartRateMax = allBpm.max()
                    }
                }

                // 5b. Latest Resting Heart Rate
                var restingHeartRateValue = 0
                try {
                    val restingHrResponse = healthConnectClient.readRecords(
                        ReadRecordsRequest(RestingHeartRateRecord::class, timeRangeFilter)
                    )
                    if (restingHrResponse.records.isNotEmpty()) {
                        val latestRestingRecord = restingHrResponse.records.maxByOrNull { it.time }
                        if (latestRestingRecord != null) {
                            restingHeartRateValue = latestRestingRecord.beatsPerMinute.toInt()
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }

                // 6. Distance using Aggregate
                val distanceAggregate = healthConnectClient.aggregate(
                    AggregateRequest(
                        metrics = setOf(DistanceRecord.DISTANCE_TOTAL),
                        timeRangeFilter = timeRangeFilter
                    )
                )
                val totalDistance = distanceAggregate[DistanceRecord.DISTANCE_TOTAL]?.inMeters?.toFloat() ?: 0f

                // 7. Exercise Session Duration
                val exerciseAggregate = healthConnectClient.aggregate(
                    AggregateRequest(
                        metrics = setOf(ExerciseSessionRecord.EXERCISE_DURATION_TOTAL),
                        timeRangeFilter = timeRangeFilter
                    )
                )
                val totalExerciseDuration = exerciseAggregate[ExerciseSessionRecord.EXERCISE_DURATION_TOTAL]
                var exerciseMinutes = 0
                if (totalExerciseDuration != null) {
                    exerciseMinutes = totalExerciseDuration.toMinutes().toInt()
                }

                val exerciseResponse = healthConnectClient.readRecords(
                    ReadRecordsRequest(ExerciseSessionRecord::class, timeRangeFilter)
                )
                if (totalExerciseDuration == null) {
                    var fallbackMinutes = 0L
                    for (record in exerciseResponse.records) {
                        fallbackMinutes += java.time.Duration.between(record.startTime, record.endTime).toMinutes()
                    }
                    exerciseMinutes = fallbackMinutes.toInt()
                }

                // Log externally-sourced exercise sessions (from other apps via Health Connect,
                // not this app's own writes) into Today's Activity, tagged accordingly.
                try {
                    val allSessionsToday = healthConnectClient.readRecords(
                        ReadRecordsRequest(ExerciseSessionRecord::class, timeRangeFilter)
                    ).records
                    for (session in allSessionsToday) {
                        val originPackage = session.metadata.dataOrigin.packageName
                        if (originPackage == context.packageName) continue
                        val sessionId = session.metadata.id
                        if (sessionId.isBlank()) continue
                        if (!repository.hasActivityEventWithExternalId(sessionId)) {
                            val durationMinutes = java.time.Duration.between(session.startTime, session.endTime).toMinutes()
                            val label = session.title?.takeIf { it.isNotBlank() } ?: when (session.exerciseType) {
                                ExerciseSessionRecord.EXERCISE_TYPE_RUNNING -> "Running"
                                ExerciseSessionRecord.EXERCISE_TYPE_WALKING -> "Walking"
                                ExerciseSessionRecord.EXERCISE_TYPE_BIKING -> "Cycling"
                                ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER,
                                ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL -> "Swimming"
                                ExerciseSessionRecord.EXERCISE_TYPE_YOGA -> "Yoga"
                                ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING -> "Strength Training"
                                ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING -> "HIIT"
                                ExerciseSessionRecord.EXERCISE_TYPE_PILATES -> "Pilates"
                                else -> "Workout"
                            }
                            repository.logActivityEvent(
                                type = "workout",
                                description = "$label (${durationMinutes} min)",
                                timestamp = session.startTime.toEpochMilli(),
                                source = "health_connect",
                                externalId = sessionId
                            )
                        }
                    }
                } catch (e: Exception) {
                    // Non-fatal -- external activity tagging is a nice-to-have, never blocks the rest of sync.
                }

                // 8. Nutrition Calories
                val nutritionAggregate = healthConnectClient.aggregate(
                    AggregateRequest(
                        metrics = setOf(NutritionRecord.ENERGY_TOTAL),
                        timeRangeFilter = timeRangeFilter
                    )
                )
                val totalEnergy = nutritionAggregate[NutritionRecord.ENERGY_TOTAL]
                var externalNutritionCalories = 0
                if (totalEnergy != null) {
                    externalNutritionCalories = totalEnergy.inKilocalories.toInt()
                }

                // 9. Active Calories Burned using Aggregate
                var activeCaloriesBurned = 0
                try {
                    val activeCaloriesAggregate = healthConnectClient.aggregate(
                        AggregateRequest(
                            metrics = setOf(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL),
                            timeRangeFilter = timeRangeFilter
                        )
                    )
                    val totalActiveCalories = activeCaloriesAggregate[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]
                    if (totalActiveCalories != null) {
                        activeCaloriesBurned = totalActiveCalories.inKilocalories.toInt()
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }

                // 10. Latest Heart Rate Variability (HRV Rmssd)
                var heartRateVariability = 0f
                try {
                    val hrvResponse = healthConnectClient.readRecords(
                        ReadRecordsRequest(HeartRateVariabilityRmssdRecord::class, timeRangeFilter)
                    )
                    if (hrvResponse.records.isNotEmpty()) {
                        val latestHrv = hrvResponse.records.maxByOrNull { it.time }
                        if (latestHrv != null) {
                            heartRateVariability = latestHrv.heartRateVariabilityMillis.toFloat()
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }

                // 11. Latest Oxygen Saturation (SpO2)
                var oxygenSaturation = 0f
                try {
                    val spo2Response = healthConnectClient.readRecords(
                        ReadRecordsRequest(OxygenSaturationRecord::class, timeRangeFilter)
                    )
                    if (spo2Response.records.isNotEmpty()) {
                        val latestSpo2 = spo2Response.records.maxByOrNull { it.time }
                        if (latestSpo2 != null) {
                            oxygenSaturation = latestSpo2.percentage.value.toFloat()
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }

                // 12. Latest Skin Temperature
                var skinTemperatureCelsius = 0f
                try {
                    val skinTempResponse = healthConnectClient.readRecords(
                        ReadRecordsRequest(SkinTemperatureRecord::class, timeRangeFilter)
                    )
                    if (skinTempResponse.records.isNotEmpty()) {
                        val latestSkinTemp = skinTempResponse.records.maxByOrNull { it.startTime }
                        val baseline = latestSkinTemp?.baseline
                        if (baseline != null) {
                            skinTemperatureCelsius = baseline.inCelsius.toFloat()
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }

                // 13. Latest Respiratory Rate (Breathing Rate)
                var respiratoryRate = 0f
                try {
                    val respResponse = healthConnectClient.readRecords(
                        ReadRecordsRequest(RespiratoryRateRecord::class, timeRangeFilter)
                    )
                    if (respResponse.records.isNotEmpty()) {
                        val latestResp = respResponse.records.maxByOrNull { it.time }
                        if (latestResp != null) {
                            respiratoryRate = latestResp.rate.toFloat()
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }

                // 14. Mindfulness Session Duration (Feature-Gated)
                var mindfulnessMinutes = 0
                try {
                    val isMindfulnessAvailable = healthConnectClient.features.getFeatureStatus(
                        HealthConnectFeatures.FEATURE_MINDFULNESS_SESSION
                    ) == HealthConnectFeatures.FEATURE_STATUS_AVAILABLE

                    if (isMindfulnessAvailable) {
                        val mindfulnessAggregate = healthConnectClient.aggregate(
                            AggregateRequest(
                                metrics = setOf(MindfulnessSessionRecord.MINDFULNESS_DURATION_TOTAL),
                                timeRangeFilter = timeRangeFilter
                            )
                        )
                        val totalMindfulnessDuration = mindfulnessAggregate[MindfulnessSessionRecord.MINDFULNESS_DURATION_TOTAL]
                        if (totalMindfulnessDuration != null) {
                            mindfulnessMinutes = totalMindfulnessDuration.toMinutes().toInt()
                        } else {
                            val mindfulnessResponse = healthConnectClient.readRecords(
                                ReadRecordsRequest(MindfulnessSessionRecord::class, timeRangeFilter)
                            )
                            var fallbackMinutes = 0L
                            for (record in mindfulnessResponse.records) {
                                fallbackMinutes += java.time.Duration.between(record.startTime, record.endTime).toMinutes()
                            }
                            mindfulnessMinutes = fallbackMinutes.toInt()
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }

                metricsWriteLock.withLock {
                    val current = repository.getMetricsForDate(todayDateString).firstOrNull() ?: DailyMetric(date = todayDateString)
                    val updated = current.copy(
                        steps = maxOf(totalSteps, current.steps),
                        sleepHours = if (sleepHours > 0f) sleepHours else current.sleepHours,
                        bloodPressure = if (bloodPressure.isNotEmpty()) bloodPressure else current.bloodPressure,
                        bloodGlucoseMorning = if (bloodGlucose > 0f) bloodGlucose else current.bloodGlucoseMorning,
                        heartRate = if (heartRate > 0) heartRate else current.heartRate,
                        heartRateMin = if (heartRateMin > 0) heartRateMin else current.heartRateMin,
                        heartRateMax = if (heartRateMax > 0) heartRateMax else current.heartRateMax,
                        restingHeartRate = if (restingHeartRateValue > 0) restingHeartRateValue else current.restingHeartRate,
                        distanceMeters = maxOf(totalDistance, current.distanceMeters),
                        exerciseMinutes = maxOf(exerciseMinutes, current.exerciseMinutes),
                        externalNutritionCalories = maxOf(externalNutritionCalories, current.externalNutritionCalories),
                        activeCaloriesBurned = maxOf(activeCaloriesBurned, current.activeCaloriesBurned),
                        heartRateVariability = if (heartRateVariability > 0f) heartRateVariability else current.heartRateVariability,
                        oxygenSaturation = if (oxygenSaturation > 0f) oxygenSaturation else current.oxygenSaturation,
                        skinTemperatureCelsius = if (skinTemperatureCelsius > 0f) skinTemperatureCelsius else current.skinTemperatureCelsius,
                        respiratoryRate = if (respiratoryRate > 0f) respiratoryRate else current.respiratoryRate,
                        mindfulnessMinutes = maxOf(mindfulnessMinutes, current.mindfulnessMinutes)
                    )
                    repository.saveMetrics(updated)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                if (showRefreshIndicator) _isSyncing.value = false
            }
        }
    }

    @OptIn(ExperimentalFeatureAvailabilityApi::class)
    suspend fun getHeartRateSamplesForDate(date: java.time.LocalDate): List<Pair<java.time.Instant, Int>> {
        return try {
            if (HealthConnectClient.getSdkStatus(getApplication()) != HealthConnectClient.SDK_AVAILABLE) {
                return emptyList()
            }
            val healthConnectClient = HealthConnectClient.getOrCreate(getApplication())
            val zoneId = ZoneId.systemDefault()
            val startOfDay = date.atStartOfDay(zoneId).toInstant()
            val endOfDay = date.plusDays(1).atStartOfDay(zoneId).toInstant()
            val timeRangeFilter = TimeRangeFilter.between(startOfDay, endOfDay)
            val hrResponse = healthConnectClient.readRecords(
                ReadRecordsRequest(HeartRateRecord::class, timeRangeFilter)
            )
            val samples = mutableListOf<Pair<java.time.Instant, Int>>()
            for (record in hrResponse.records) {
                for (sample in record.samples) {
                    samples.add(sample.time to sample.beatsPerMinute.toInt())
                }
            }
            samples.sortBy { it.first }
            samples
        } catch (e: Exception) {
            emptyList()
        }
    }

    suspend fun getHourlyStepsForDate(date: java.time.LocalDate): List<Pair<java.time.Instant, Int>> {
        return try {
            if (HealthConnectClient.getSdkStatus(getApplication()) != HealthConnectClient.SDK_AVAILABLE) {
                return emptyList()
            }
            val healthConnectClient = HealthConnectClient.getOrCreate(getApplication())
            val zoneId = ZoneId.systemDefault()
            val startOfDay = date.atStartOfDay(zoneId).toInstant()
            val endOfDay = date.plusDays(1).atStartOfDay(zoneId).toInstant()
            val response = healthConnectClient.aggregateGroupByDuration(
                AggregateGroupByDurationRequest(
                    metrics = setOf(StepsRecord.COUNT_TOTAL),
                    timeRangeFilter = TimeRangeFilter.between(startOfDay, endOfDay),
                    timeRangeSlicer = java.time.Duration.ofHours(1)
                )
            )
            response.map { bucket ->
                bucket.startTime to (bucket.result[StepsRecord.COUNT_TOTAL]?.toInt() ?: 0)
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private val _isRefreshingExerciseSessions = MutableStateFlow(false)
    val isRefreshingExerciseSessions: StateFlow<Boolean> = _isRefreshingExerciseSessions.asStateFlow()

    fun observeExerciseSessions(fromMillis: Long, toMillis: Long): kotlinx.coroutines.flow.Flow<List<com.example.data.local.HealthExerciseSession>> = repository.observeHealthExerciseSessions(fromMillis, toMillis)

    private suspend fun readExerciseSessionsWindow(
        client: HealthConnectClient,
        context: Context,
        granted: Set<String>,
        start: Instant,
        end: Instant
    ): List<HealthExerciseSession> {
        val metricsToQuery = mutableSetOf<androidx.health.connect.client.aggregate.AggregateMetric<*>>()
        if (HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class) in granted) {
            metricsToQuery.add(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL)
        }
        if (HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class) in granted) {
            metricsToQuery.add(TotalCaloriesBurnedRecord.ENERGY_TOTAL)
        }
        if (HealthPermission.getReadPermission(DistanceRecord::class) in granted) {
            metricsToQuery.add(DistanceRecord.DISTANCE_TOTAL)
        }

        val allRecords = mutableListOf<ExerciseSessionRecord>()
        var pageToken: String? = null
        do {
            val request = ReadRecordsRequest(
                recordType = ExerciseSessionRecord::class,
                timeRangeFilter = TimeRangeFilter.between(start, end),
                pageToken = pageToken,
                pageSize = 500
            )
            val response = client.readRecords(request)
            allRecords.addAll(response.records)
            pageToken = response.pageToken
        } while (pageToken != null)

        val sessions = mutableListOf<HealthExerciseSession>()
        val pm = context.packageManager
        for (record in allRecords) {
            val recordId = record.metadata.id
            if (recordId.isBlank()) continue

            val pkg = record.metadata.dataOrigin.packageName
            val sourceLabel = try {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            } catch (e: Exception) {
                pkg
            }
            val isOwnApp = (pkg == context.packageName)
            val typeLabel = HealthConnectManager.exerciseTypeLabel(record.exerciseType)
            val title = record.title.orEmpty()
            val startTime = record.startTime.toEpochMilli()
            val endTime = record.endTime.toEpochMilli()
            val durationMinutes = java.time.Duration.between(record.startTime, record.endTime).toMinutes().toInt()

            var activeCalories = 0
            var totalCalories = 0
            var distanceMeters = 0f

            if (metricsToQuery.isNotEmpty()) {
                try {
                    val agg = client.aggregate(
                        AggregateRequest(
                            metrics = metricsToQuery,
                            timeRangeFilter = TimeRangeFilter.between(record.startTime, record.endTime)
                        )
                    )
                    activeCalories = agg[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories?.toInt() ?: 0
                    totalCalories = agg[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.inKilocalories?.toInt() ?: 0
                    distanceMeters = agg[DistanceRecord.DISTANCE_TOTAL]?.inMeters?.toFloat() ?: 0f
                } catch (e: Exception) {
                    // ignore and leave at 0
                }
            }

            sessions.add(
                HealthExerciseSession(
                    recordId = recordId,
                    exerciseType = record.exerciseType,
                    typeLabel = typeLabel,
                    title = title,
                    startTime = startTime,
                    endTime = endTime,
                    durationMinutes = durationMinutes,
                    activeCalories = activeCalories,
                    totalCalories = totalCalories,
                    distanceMeters = distanceMeters,
                    sourcePackage = pkg,
                    sourceLabel = sourceLabel,
                    isOwnApp = isOwnApp
                )
            )
        }
        return sessions
    }

    suspend fun refreshExerciseSessions(context: Context, daysBack: Int): Boolean {
        if (HealthConnectClient.getSdkStatus(context) != HealthConnectClient.SDK_AVAILABLE) {
            return false
        }
        val healthConnectClient = HealthConnectClient.getOrCreate(context)
        val grantedPermissions = try {
            healthConnectClient.permissionController.getGrantedPermissions()
        } catch (e: Exception) {
            return false
        }
        val exerciseReadPermission = HealthPermission.getReadPermission(ExerciseSessionRecord::class)
        if (exerciseReadPermission !in grantedPermissions) {
            return false
        }

        _isRefreshingExerciseSessions.value = true
        return try {
            val maxAllowedDays = if (HealthConnectManager.hasHistoryPermission(context)) 3650 else 30
            val effectiveDaysBack = daysBack.coerceIn(1, maxAllowedDays)
            val zoneId = ZoneId.systemDefault()
            val startInstant = java.time.LocalDate.now().minusDays(effectiveDaysBack.toLong()).atStartOfDay(zoneId).toInstant()
            val endInstant = Instant.now()

            val sessions = readExerciseSessionsWindow(healthConnectClient, context, grantedPermissions, startInstant, endInstant)

            val startOfYesterdayMillis = java.time.LocalDate.now().minusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            val nowMillis = System.currentTimeMillis()
            repository.deleteHealthExerciseSessionsBetween(startOfYesterdayMillis, nowMillis + 60_000)
            repository.upsertHealthExerciseSessions(sessions)
            true
        } catch (e: Exception) {
            false
        } finally {
            _isRefreshingExerciseSessions.value = false
        }
    }

    private val _isBackfillingExerciseHistory = MutableStateFlow(false)
    val isBackfillingExerciseHistory: StateFlow<Boolean> = _isBackfillingExerciseHistory.asStateFlow()

    fun startExerciseHistoryBackfill(context: Context) {
        if (_isBackfillingExerciseHistory.value) return
        val prefs = getApplication<Application>().getSharedPreferences("ShasthoPrefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("exercise_history_backfilled", false)) return
        _isBackfillingExerciseHistory.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (HealthConnectClient.getSdkStatus(context) != HealthConnectClient.SDK_AVAILABLE) return@launch
                if (!HealthConnectManager.hasHistoryPermission(context)) return@launch
                val client = HealthConnectClient.getOrCreate(context)
                val granted = client.permissionController.getGrantedPermissions()
                if (HealthPermission.getReadPermission(ExerciseSessionRecord::class) !in granted) return@launch
                val zone = ZoneId.systemDefault()
                val today = java.time.LocalDate.now()
                val windowDays = 90L
                val maxDays = 1825L
                var offsetDays = 30L   // the last 30 days are covered by the normal refresh
                var emptyInARow = 0
                var completed = true
                while (offsetDays < maxDays && emptyInARow < 4) {
                    val start = today.minusDays(offsetDays + windowDays).atStartOfDay(zone).toInstant()
                    val end = today.minusDays(offsetDays).atStartOfDay(zone).toInstant()
                    val chunk = try {
                        readExerciseSessionsWindow(client, context, granted, start, end)
                    } catch (e: Exception) {
                        completed = false
                        break
                    }
                    if (chunk.isEmpty()) emptyInARow++ else { emptyInARow = 0; repository.upsertHealthExerciseSessions(chunk) }
                    offsetDays += windowDays
                }
                if (completed) prefs.edit().putBoolean("exercise_history_backfilled", true).apply()
            } catch (e: Exception) {
                // leave the flag unset so it retries next time
            } finally {
                _isBackfillingExerciseHistory.value = false
            }
        }
    }

    suspend fun getCaloriesBurnedForDate(date: java.time.LocalDate): Pair<Int, Int>? {
        return try {
            if (HealthConnectClient.getSdkStatus(getApplication()) != HealthConnectClient.SDK_AVAILABLE) return null
            val client = HealthConnectClient.getOrCreate(getApplication())
            val granted = client.permissionController.getGrantedPermissions()
            val metrics = mutableSetOf<androidx.health.connect.client.aggregate.AggregateMetric<*>>()
            if (HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class) in granted) metrics.add(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL)
            if (HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class) in granted) metrics.add(TotalCaloriesBurnedRecord.ENERGY_TOTAL)
            if (metrics.isEmpty()) return null
            val zoneId = ZoneId.systemDefault()
            val startOfDay = date.atStartOfDay(zoneId).toInstant()
            val nowInstant = Instant.now()
            val endOfDay = date.plusDays(1).atStartOfDay(zoneId).toInstant()
            val end = if (nowInstant.isBefore(endOfDay)) nowInstant else endOfDay
            if (!end.isAfter(startOfDay)) return null
            val agg = client.aggregate(AggregateRequest(metrics = metrics, timeRangeFilter = TimeRangeFilter.between(startOfDay, end)))
            val active = agg[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories?.toInt() ?: 0
            val total = agg[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.inKilocalories?.toInt() ?: 0
            Pair(active, total)
        } catch (e: Exception) {
            null
        }
    }

    suspend fun getHourlyActiveCaloriesForDate(date: java.time.LocalDate): List<Pair<java.time.Instant, Int>> {
        return try {
            if (HealthConnectClient.getSdkStatus(getApplication()) != HealthConnectClient.SDK_AVAILABLE) {
                return emptyList()
            }
            val healthConnectClient = HealthConnectClient.getOrCreate(getApplication())
            val zoneId = ZoneId.systemDefault()
            val startOfDay = date.atStartOfDay(zoneId).toInstant()
            val endOfDay = date.plusDays(1).atStartOfDay(zoneId).toInstant()
            val response = healthConnectClient.aggregateGroupByDuration(
                AggregateGroupByDurationRequest(
                    metrics = setOf(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL),
                    timeRangeFilter = TimeRangeFilter.between(startOfDay, endOfDay),
                    timeRangeSlicer = java.time.Duration.ofHours(1)
                )
            )
            response.map { bucket ->
                bucket.startTime to (bucket.result[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories?.toInt() ?: 0)
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    suspend fun getHourlyWaterForDate(date: java.time.LocalDate): List<Pair<java.time.Instant, Float>> {
        return try {
            if (HealthConnectClient.getSdkStatus(getApplication()) != HealthConnectClient.SDK_AVAILABLE) {
                return emptyList()
            }
            val healthConnectClient = HealthConnectClient.getOrCreate(getApplication())
            val zoneId = ZoneId.systemDefault()
            val startOfDay = date.atStartOfDay(zoneId).toInstant()
            val endOfDay = date.plusDays(1).atStartOfDay(zoneId).toInstant()
            val response = healthConnectClient.aggregateGroupByDuration(
                AggregateGroupByDurationRequest(
                    metrics = setOf(HydrationRecord.VOLUME_TOTAL),
                    timeRangeFilter = TimeRangeFilter.between(startOfDay, endOfDay),
                    timeRangeSlicer = java.time.Duration.ofHours(1)
                )
            )
            response.map { bucket ->
                bucket.startTime to (bucket.result[HydrationRecord.VOLUME_TOTAL]?.inLiters?.toFloat() ?: 0f)
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun checkNutritionalDeficiencies(context: android.content.Context) {
        viewModelScope.launch {
            val sharedPrefs = context.getSharedPreferences("ShasthoPrefs", android.content.Context.MODE_PRIVATE)
            val lastCheck = sharedPrefs.getLong("last_deficiency_check", 0L)
            val now = System.currentTimeMillis()
            if (now - lastCheck > 86400000L) {
                val profile = userProfile.filterNotNull().first()
                val logs = repository.getRecentFoodLogs().first()
                if (logs.size >= 5) {
                    val deficiencyAlert = repository.checkChronicDeficiency(logs, profile)
                    if (deficiencyAlert != null) {
                        com.example.presentation.notifications.NotificationHelper.showNotification(
                            context = context,
                            title = "Nutritional Alert",
                            message = deficiencyAlert,
                            notificationId = 400
                         )
                    }
                    sharedPrefs.edit().putLong("last_deficiency_check", now).apply()
                }
            }
        }
    }

    private val _healthInsight = MutableStateFlow<String?>(null)
    val healthInsight: StateFlow<String?> = _healthInsight.asStateFlow()

    private val _isLoadingHealthInsight = MutableStateFlow(false)
    val isLoadingHealthInsight: StateFlow<Boolean> = _isLoadingHealthInsight.asStateFlow()

    fun checkAndGenerateHealthInsight(context: android.content.Context) {
        viewModelScope.launch {
            val sharedPrefs = context.getSharedPreferences("ShasthoPrefs", android.content.Context.MODE_PRIVATE)
            val lastCheck = sharedPrefs.getLong("last_health_insight_check", 0L)
            val cachedText = sharedPrefs.getString("cached_health_insight_text", null)
            val now = System.currentTimeMillis()
            if (now - lastCheck <= 86400000L && cachedText != null) {
                _healthInsight.value = cachedText
                return@launch
            }
            _isLoadingHealthInsight.value = true
            try {
                val profile = userProfile.filterNotNull().first()
                val metrics = getMetricsHistoryFlow(7).first()
                val foodLogs = repository.getRecentFoodLogs().first()
                val insight = repository.generateHealthInsight(profile, metrics, foodLogs)
                _healthInsight.value = insight
                sharedPrefs.edit()
                    .putLong("last_health_insight_check", now)
                    .putString("cached_health_insight_text", insight)
                    .apply()
            } finally {
                _isLoadingHealthInsight.value = false
            }
        }
    }


    fun deleteFoodLog(foodLog: com.example.data.local.FoodLog) {
        viewModelScope.launch {
            repository.deleteFoodLog(foodLog)
        }
    }

    fun updateFoodLog(foodLog: com.example.data.local.FoodLog) {
        viewModelScope.launch {
            repository.updateFoodLog(foodLog)
        }
    }

    fun logScannedFood(
        name: String,
        category: String,
        calories: Int,
        description: String,
        time: String = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date()),
        mealType: String = "Snack",
        carbsG: Float = 0f,
        proteinG: Float = 0f,
        fatG: Float = 0f,
        sodiumMg: Float = 0f,
        sugarG: Float = 0f,
        fiberG: Float = 0f
    ) {
        viewModelScope.launch {
            val foodLog = com.example.data.local.FoodLog(
                date = todayDateString,
                name = name,
                category = category,
                calories = calories,
                description = description,
                time = time,
                mealType = mealType,
                carbsG = carbsG,
                proteinG = proteinG,
                fatG = fatG,
                sodiumMg = sodiumMg,
                sugarG = sugarG,
                fiberG = fiberG
            )
            repository.saveFoodLog(foodLog)

            // Also add calories to today's metrics
            val updated = metricsWriteLock.withLock {
                val current = repository.getMetricsForDate(todayDateString).firstOrNull() ?: DailyMetric(date = todayDateString)
                val u = current.copy(
                    caloriesConsumed = current.caloriesConsumed + calories,
                    carbsG = current.carbsG + carbsG,
                    proteinG = current.proteinG + proteinG,
                    fatG = current.fatG + fatG
                )
                repository.saveMetrics(u)
                u
            }
            repository.checkAndAwardBadges(updated)
            repository.logActivityEvent("food", "Logged $name")

            // Write to Health Connect
            try {
                if (calories > 0) {
                    val healthConnectClient = HealthConnectClient.getOrCreate(getApplication())
                    val now = Instant.now()
                    val zoneOffset = ZoneId.systemDefault().rules.getOffset(now)
                    val hcMealType = when (mealType.trim().lowercase()) {
                        "breakfast" -> MealType.MEAL_TYPE_BREAKFAST
                        "lunch" -> MealType.MEAL_TYPE_LUNCH
                        "dinner" -> MealType.MEAL_TYPE_DINNER
                        "snack" -> MealType.MEAL_TYPE_SNACK
                        else -> MealType.MEAL_TYPE_UNKNOWN
                    }
                    val nutritionRecord = NutritionRecord(
                        startTime = now,
                        startZoneOffset = zoneOffset,
                        endTime = now,
                        endZoneOffset = zoneOffset,
                        energy = Energy.kilocalories(calories.toDouble()),
                        name = name,
                        mealType = hcMealType,
                        totalCarbohydrate = if (carbsG > 0f) Mass.grams(carbsG.toDouble()) else null,
                        protein = if (proteinG > 0f) Mass.grams(proteinG.toDouble()) else null,
                        totalFat = if (fatG > 0f) Mass.grams(fatG.toDouble()) else null,
                        sodium = if (sodiumMg > 0f) Mass.milligrams(sodiumMg.toDouble()) else null,
                        sugar = if (sugarG > 0f) Mass.grams(sugarG.toDouble()) else null,
                        dietaryFiber = if (fiberG > 0f) Mass.grams(fiberG.toDouble()) else null
                    )
                    healthConnectClient.insertRecords(listOf(nutritionRecord))
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private suspend fun logFoodEntriesBatch(entries: List<PendingFoodLogEntry>) {
        if (entries.isEmpty()) return
        val timeNow = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
        for (entry in entries) {
            val foodLog = com.example.data.local.FoodLog(
                date = todayDateString,
                name = entry.name,
                category = entry.category,
                calories = entry.calories,
                description = entry.description,
                time = timeNow,
                mealType = entry.mealType,
                carbsG = entry.carbsG,
                proteinG = entry.proteinG,
                fatG = entry.fatG,
                sodiumMg = entry.sodiumMg,
                sugarG = entry.sugarG,
                fiberG = entry.fiberG
            )
            repository.saveFoodLog(foodLog)
        }

        val totalCals = entries.sumOf { it.calories }
        val totalCarbs = entries.sumOf { it.carbsG.toDouble() }.toFloat()
        val totalProtein = entries.sumOf { it.proteinG.toDouble() }.toFloat()
        val totalFat = entries.sumOf { it.fatG.toDouble() }.toFloat()
        val updated = metricsWriteLock.withLock {
            val current = repository.getMetricsForDate(todayDateString).firstOrNull() ?: DailyMetric(date = todayDateString)
            val u = current.copy(
                caloriesConsumed = current.caloriesConsumed + totalCals,
                carbsG = current.carbsG + totalCarbs,
                proteinG = current.proteinG + totalProtein,
                fatG = current.fatG + totalFat
            )
            repository.saveMetrics(u)
            u
        }
        repository.checkAndAwardBadges(updated)
        repository.logActivityEvent("food", "Logged ${entries.size} foods")

        try {
            val healthConnectClient = HealthConnectClient.getOrCreate(getApplication())
            val now = Instant.now()
            val zoneOffset = ZoneId.systemDefault().rules.getOffset(now)
            val records = mutableListOf<NutritionRecord>()
            for (entry in entries) {
                if (entry.calories > 0) {
                    val hcMealType = when (entry.mealType.trim().lowercase()) {
                        "breakfast" -> MealType.MEAL_TYPE_BREAKFAST
                        "lunch" -> MealType.MEAL_TYPE_LUNCH
                        "dinner" -> MealType.MEAL_TYPE_DINNER
                        "snack" -> MealType.MEAL_TYPE_SNACK
                        else -> MealType.MEAL_TYPE_UNKNOWN
                    }
                    records.add(
                        NutritionRecord(
                            startTime = now,
                            startZoneOffset = zoneOffset,
                            endTime = now,
                            endZoneOffset = zoneOffset,
                            energy = Energy.kilocalories(entry.calories.toDouble()),
                            name = entry.name,
                            mealType = hcMealType,
                            totalCarbohydrate = if (entry.carbsG > 0f) Mass.grams(entry.carbsG.toDouble()) else null,
                            protein = if (entry.proteinG > 0f) Mass.grams(entry.proteinG.toDouble()) else null,
                            totalFat = if (entry.fatG > 0f) Mass.grams(entry.fatG.toDouble()) else null,
                            sodium = if (entry.sodiumMg > 0f) Mass.milligrams(entry.sodiumMg.toDouble()) else null,
                            sugar = if (entry.sugarG > 0f) Mass.grams(entry.sugarG.toDouble()) else null,
                            dietaryFiber = if (entry.fiberG > 0f) Mass.grams(entry.fiberG.toDouble()) else null
                        )
                    )
                }
            }
            if (records.isNotEmpty()) {
                healthConnectClient.insertRecords(records)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun relogFood(log: com.example.data.local.FoodLog) {
        logScannedFood(
            name = log.name,
            category = log.category,
            calories = log.calories,
            description = log.description,
            mealType = log.mealType,
            carbsG = log.carbsG,
            proteinG = log.proteinG,
            fatG = log.fatG,
            sodiumMg = log.sodiumMg,
            sugarG = log.sugarG,
            fiberG = log.fiberG
        )
    }
    
    private val _foodChatHistory = MutableStateFlow<List<ChatMessage>>(emptyList())
    val foodChatHistory: StateFlow<List<ChatMessage>> = _foodChatHistory.asStateFlow()

    private val _isLoadingFoodChat = MutableStateFlow(false)
    val isLoadingFoodChat: StateFlow<Boolean> = _isLoadingFoodChat.asStateFlow()

    private val _foodChatLoggedConfirmation = MutableStateFlow<String?>(null)
    val foodChatLoggedConfirmation: StateFlow<String?> = _foodChatLoggedConfirmation.asStateFlow()

    private val _pendingFoodLogEntry = MutableStateFlow<PendingFoodLogEntry?>(null)
    val pendingFoodLogEntry: StateFlow<PendingFoodLogEntry?> = _pendingFoodLogEntry.asStateFlow()

    private val _pendingFoodLogEntries = MutableStateFlow<List<PendingFoodLogEntry>>(emptyList())
    val pendingFoodLogEntries: StateFlow<List<PendingFoodLogEntry>> = _pendingFoodLogEntries.asStateFlow()

    fun removePendingFoodLogEntry(index: Int) {
        val current = _pendingFoodLogEntries.value.toMutableList()
        if (index in current.indices) {
            current.removeAt(index)
            _pendingFoodLogEntries.value = current
        }
    }

    fun discardPendingFoodLogs() {
        _pendingFoodLogEntries.value = emptyList()
    }

    fun confirmPendingFoodLog() {
        val entry = _pendingFoodLogEntry.value ?: return
        logScannedFood(
            name = entry.name,
            category = entry.category,
            calories = entry.calories,
            description = entry.description,
            mealType = entry.mealType,
            carbsG = entry.carbsG,
            proteinG = entry.proteinG,
            fatG = entry.fatG,
            sodiumMg = entry.sodiumMg,
            sugarG = entry.sugarG,
            fiberG = entry.fiberG
        )
        _foodChatLoggedConfirmation.value = "${entry.name} logged -- ${entry.calories} kcal"
        _pendingFoodLogEntry.value = null
    }

    fun confirmPendingFoodLogs() {
        val entries = _pendingFoodLogEntries.value
        if (entries.isEmpty()) return
        _pendingFoodLogEntries.value = emptyList()
        viewModelScope.launch {
            logFoodEntriesBatch(entries)
        }
        _foodChatLoggedConfirmation.value = "${entries.size} items logged -- ${entries.sumOf { it.calories }} kcal"
    }

    fun discardPendingFoodLog() {
        _pendingFoodLogEntry.value = null
        discardPendingFoodLogs()
    }

    fun clearFoodChatLoggedConfirmation() {
        _foodChatLoggedConfirmation.value = null
    }

    private var foodChatHistoryLoaded = false

    data class PendingFoodLogEntry(
        val name: String,
        val category: String,
        val calories: Int,
        val description: String,
        val mealType: String,
        val carbsG: Float,
        val proteinG: Float,
        val fatG: Float,
        val sodiumMg: Float,
        val sugarG: Float,
        val fiberG: Float
    )

    fun sendFoodChatMessage(message: String) {
        viewModelScope.launch {
            val newUserMsg = ChatMessage(message, true)
            _foodChatHistory.value = _foodChatHistory.value + newUserMsg
            _isLoadingFoodChat.value = true
            repository.saveFoodChatMessage(message, true)

            val placeholderIndex = _foodChatHistory.value.size
            _foodChatHistory.value = _foodChatHistory.value + ChatMessage("", false)

            var accumulated = ""
            try {
                repository.getFoodChatResponseStream(_foodChatHistory.value.dropLast(1)).collect { chunk ->
                    accumulated += chunk
                    val displayText = accumulated.substringBefore("READY_TO_LOG").trim()
                    _foodChatHistory.value = _foodChatHistory.value.toMutableList().also {
                        it[placeholderIndex] = ChatMessage(displayText, false)
                    }
                }

                val finalDisplayText = accumulated.substringBefore("READY_TO_LOG").trim()
                if (finalDisplayText.isNotBlank()) {
                    repository.saveFoodChatMessage(finalDisplayText, false)
                }

                if (accumulated.contains("READY_TO_LOG")) {
                    val jsonPart = accumulated.substringAfter("READY_TO_LOG").trim()
                    try {
                        val json = org.json.JSONObject(jsonPart)
                        _pendingFoodLogEntry.value = PendingFoodLogEntry(
                            name = json.optString("name", "Food"),
                            category = json.optString("category", "Meal"),
                            calories = json.optInt("calories", 0),
                            description = json.optString("description", ""),
                            mealType = json.optString("mealType", "Snack"),
                            carbsG = json.optDouble("carbs", 0.0).toFloat(),
                            proteinG = json.optDouble("protein", 0.0).toFloat(),
                            fatG = json.optDouble("fat", 0.0).toFloat(),
                            sodiumMg = json.optDouble("sodium", 0.0).toFloat(),
                            sugarG = json.optDouble("sugar", 0.0).toFloat(),
                            fiberG = json.optDouble("fiber", 0.0).toFloat()
                        )
                    } catch (e: Exception) {
                        // Model didn't return valid JSON this turn -- leave the chat text as-is, no log happens.
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("FoodChat", "sendFoodChatMessage failed", e)
                val errText = "Error: ${e.message ?: e.toString()}"
                _foodChatHistory.value = _foodChatHistory.value.toMutableList().also {
                    it[placeholderIndex] = ChatMessage(errText, false)
                }
                repository.saveFoodChatMessage(errText, false)
            }
            _isLoadingFoodChat.value = false
        }
    }

    // ============================================================
    // ============================================================
    // UNIVERSAL AI ASSISTANT (Part Z)
    // ============================================================
    private val _activeAssistantSessionId = MutableStateFlow<String?>(null)
    val activeAssistantSessionId: StateFlow<String?> = _activeAssistantSessionId.asStateFlow()

    private val _activeAssistantMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val activeAssistantMessages: StateFlow<List<ChatMessage>> = _activeAssistantMessages.asStateFlow()

    // Backward-compatible alias
    val universalAssistantHistory: StateFlow<List<ChatMessage>> = _activeAssistantMessages.asStateFlow()

    val assistantSessions: StateFlow<List<com.example.data.local.AssistantChatSession>> = repository.getAssistantSessionsFlow()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    private val _universalAssistantTab = MutableStateFlow(0) // 0 = Chat, 1 = History
    val universalAssistantTab: StateFlow<Int> = _universalAssistantTab.asStateFlow()

    fun setUniversalAssistantTab(tab: Int) {
        _universalAssistantTab.value = tab
    }

    private val _isLoadingUniversalAssistant = MutableStateFlow(false)
    val isLoadingUniversalAssistant: StateFlow<Boolean> = _isLoadingUniversalAssistant.asStateFlow()

    private val _universalAssistantStatus = MutableStateFlow<String?>(null)
    val universalAssistantStatus: StateFlow<String?> = _universalAssistantStatus.asStateFlow()

    private var universalAssistantHistoryLoaded = false

    fun loadUniversalAssistantHistory() {
        if (universalAssistantHistoryLoaded) return
        universalAssistantHistoryLoaded = true
        if (_activeAssistantSessionId.value == null) {
            startNewAssistantChat()
        }
    }

    fun startNewAssistantChat() {
        _activeAssistantSessionId.value = java.util.UUID.randomUUID().toString()
        _activeAssistantMessages.value = emptyList()
        _universalAssistantTab.value = 0
        _universalAssistantStatus.value = null
        discardPendingFoodLog()
    }

    fun openAssistantSession(session: com.example.data.local.AssistantChatSession) {
        viewModelScope.launch {
            _activeAssistantSessionId.value = session.id
            val messages = repository.getAssistantMessagesForSession(session.id)
            _activeAssistantMessages.value = messages
            _universalAssistantTab.value = 0
            _universalAssistantStatus.value = null
            discardPendingFoodLog()
        }
    }

    fun deleteAssistantSession(sessionId: String) {
        viewModelScope.launch {
            repository.deleteAssistantSession(sessionId)
            if (_activeAssistantSessionId.value == sessionId) {
                startNewAssistantChat()
            }
        }
    }

    fun clearAllAssistantHistory() {
        viewModelScope.launch {
            repository.clearAllAssistantHistory()
            startNewAssistantChat()
        }
    }

    fun sendUniversalAssistantMessage(message: String) {
        if (message.isBlank()) return
        viewModelScope.launch {
            var currentSessionId = _activeAssistantSessionId.value
            val isNewSession = currentSessionId.isNullOrBlank() || _activeAssistantMessages.value.isEmpty()
            if (currentSessionId.isNullOrBlank()) {
                currentSessionId = java.util.UUID.randomUUID().toString()
                _activeAssistantSessionId.value = currentSessionId
            }

            val newUserMsg = ChatMessage(message, true)
            // CRITICAL FIX: Only messages from the current active chat session are kept in memory and passed to Gemini!
            // When a new chat is started, _activeAssistantMessages is empty, ensuring the AI never shows results
            // based on earlier conversations or past first entries.
            val historyBeforeThisMessage = _activeAssistantMessages.value
            _activeAssistantMessages.value = historyBeforeThisMessage + newUserMsg

            repository.saveAssistantChatMessage(currentSessionId, message, true)

            val sessionTitle = if (isNewSession) {
                message.trim().take(45).let { if (message.length > 45) "$it..." else it }
            } else {
                null
            }
            val existingSession = assistantSessions.value.find { it.id == currentSessionId }
            val sessionToSave = com.example.data.local.AssistantChatSession(
                id = currentSessionId,
                title = sessionTitle ?: existingSession?.title ?: message.take(45),
                preview = message.take(70),
                messageCount = (existingSession?.messageCount ?: 0) + 1,
                createdAt = existingSession?.createdAt ?: System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis()
            )
            repository.saveAssistantSession(sessionToSave)

            _isLoadingUniversalAssistant.value = true
            _universalAssistantStatus.value = "Thinking..."

            try {
                val profile = userProfile.filterNotNull().first()
                val metrics = getMetricsHistoryFlow(7).first()
                val foodLogs = repository.getRecentFoodLogs().first()

                val deep = AssistantRouter.isDeepRequest(message)
                if (deep) {
                    _universalAssistantStatus.value = "Analysing your last 30 days..."
                }
                val dossier = if (deep || AssistantRouter.isHealthQuestion(message)) buildDossier(profile) else null
                val dossierCompact = dossier?.toPromptText(com.example.util.ai.DossierMode.COMPACT).orEmpty()
                val dossierFull = dossier?.toPromptText(com.example.util.ai.DossierMode.FULL).orEmpty()

                val sessionHistoryForCall = historyBeforeThisMessage.takeLast(10).map { it.copy(text = AssistantRouter.stripFooter(it.text)) }

                val engineSetting = OnDeviceModelStore.getEngineSetting(getApplication())
                val modelReady = OnDeviceModelStore.findModelFile(getApplication()) != null
                val online = OnDeviceModelStore.isOnline(getApplication())
                val route = AssistantRouter.route(message, engineSetting, modelReady, online)

                if (deep && route != AssistantRoute.CLOUD) {
                    val reviewText = com.example.util.ai.OfflineReview.build(
                        dossier ?: buildDossier(profile),
                        com.example.data.local.coachTopics
                    )
                    val footer = AssistantRouter.buildFooter("your records (last 30 days)", emptyList(), false)
                    val finalText = reviewText + footer
                    _activeAssistantMessages.value = _activeAssistantMessages.value + ChatMessage(finalText, false)
                    repository.saveAssistantChatMessage(currentSessionId, finalText, false)
                    repository.saveAssistantSession(
                        sessionToSave.copy(
                            preview = finalText.take(70),
                            messageCount = sessionToSave.messageCount + 1,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    _isLoadingUniversalAssistant.value = false
                    _universalAssistantStatus.value = null
                    return@launch
                }

                when (route) {
                    AssistantRoute.NEEDS_SETUP, AssistantRoute.NEEDS_INTERNET, AssistantRoute.NEEDS_CLOUD_ENGINE -> {
                        val notice = AssistantRouter.notice(route)
                        _activeAssistantMessages.value = _activeAssistantMessages.value + ChatMessage(notice, false)
                        repository.saveAssistantChatMessage(currentSessionId, notice, false)
                        repository.saveAssistantSession(
                            sessionToSave.copy(
                                preview = notice.take(70),
                                messageCount = sessionToSave.messageCount + 1,
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                        _isLoadingUniversalAssistant.value = false
                        _universalAssistantStatus.value = null
                        return@launch
                    }
                    AssistantRoute.ON_DEVICE -> {
                        _universalAssistantStatus.value = "Running on device..."
                        val loadResult = OnDeviceLlm.shared(getApplication()).ensureLoaded()
                        if (!loadResult.ok) {
                            if (engineSetting == AiEngineSetting.ON_DEVICE) {
                                val errText = "Could not load the offline AI model (${loadResult.error ?: "error"}). Check Settings > Offline AI (beta), or switch the AI engine to Cloud."
                                _activeAssistantMessages.value = _activeAssistantMessages.value + ChatMessage(errText, false)
                                repository.saveAssistantChatMessage(currentSessionId, errText, false)
                                repository.saveAssistantSession(
                                    sessionToSave.copy(
                                        preview = errText.take(70),
                                        messageCount = sessionToSave.messageCount + 1,
                                        updatedAt = System.currentTimeMillis()
                                    )
                                )
                            } else {
                                val fallbackNotice = "Could not load on-device model (${loadResult.error ?: "error"}). Falling back to cloud AI..."
                                executeCloudAssistant(message, currentSessionId, sessionToSave, sessionHistoryForCall, profile, metrics, foodLogs, fallbackNotice, dossierCompact, dossierFull, deep)
                            }
                        } else {
                            val contextStr = AssistantRouter.buildContext(profile, metrics)
                            val todayDate = java.time.LocalDate.now().toString()
                            val topics = HealthFactsBuilder.detectTopics(message)
                            val metrics30 = if (topics.isNotEmpty()) getMetricsHistoryFlow(30).first() else emptyList()
                            val factsBlock = HealthFactsBuilder.build(topics, profile, metrics30, todayDate)
                            val hits = KnowledgeRetriever.search(message, com.example.data.local.coachTopics, 4)
                            val knowledgeBlock = KnowledgeRetriever.formatBlock(hits)

                            val sysInstruction = buildString {
                                append(AssistantRouter.ON_DEVICE_SYSTEM_PROMPT)
                                if (contextStr.isNotBlank()) {
                                    append("\n\nUser Context: $contextStr")
                                }
                                if (dossierCompact.isNotBlank()) {
                                    append("\n\nHealth Dossier:\n$dossierCompact")
                                }
                                if (factsBlock.isNotBlank()) {
                                    append("\n\n$factsBlock")
                                }
                                if (knowledgeBlock.isNotBlank()) {
                                    append("\n\n$knowledgeBlock")
                                }
                            }

                            val footer = AssistantRouter.buildFooter(
                                if (topics.isNotEmpty()) HealthFactsBuilder.sourceLabels(topics) else "",
                                KnowledgeRetriever.protocolNames(hits),
                                KnowledgeRetriever.needsDoctorNote(hits, message)
                            )

                            val history = sessionHistoryForCall.takeLast(6).map { it.isUser to it.text.take(600) }

                            var accumulated = ""
                            val assistantMsgIndex = _activeAssistantMessages.value.size
                            _activeAssistantMessages.value = _activeAssistantMessages.value + ChatMessage("", false)
                            var lastUiUpdate = 0L
                            var success = false

                            try {
                                OnDeviceLlm.shared(getApplication()).generate(
                                    prompt = message,
                                    systemInstruction = sysInstruction,
                                    history = history,
                                    maxOutputTokens = 400
                                ).collect { chunk ->
                                    accumulated += chunk
                                    val now = System.currentTimeMillis()
                                    if (now - lastUiUpdate >= 120) {
                                        lastUiUpdate = now
                                        val displayed = accumulated + footer
                                        val currentList = _activeAssistantMessages.value.toMutableList()
                                        if (currentList.size > assistantMsgIndex) {
                                            currentList[assistantMsgIndex] = ChatMessage(displayed, false)
                                            _activeAssistantMessages.value = currentList
                                        }
                                    }
                                }
                                if (accumulated.isNotBlank()) {
                                    success = true
                                }
                            } catch (e: Throwable) {
                                if (e is kotlinx.coroutines.CancellationException) throw e
                                android.util.Log.e("ShasthoViewModel", "OnDevice generation exception", e)
                            }

                            if (!success) {
                                val currentList = _activeAssistantMessages.value.toMutableList()
                                if (currentList.size > assistantMsgIndex) {
                                    currentList.removeAt(assistantMsgIndex)
                                    _activeAssistantMessages.value = currentList
                                }
                                if (engineSetting == AiEngineSetting.AUTO) {
                                    executeCloudAssistant(message, currentSessionId, sessionToSave, sessionHistoryForCall, profile, metrics, foodLogs, "The phone's AI had a problem, so the cloud AI answered.", dossierCompact, dossierFull, deep)
                                } else {
                                    val errText = "The offline AI could not answer right now. Please try again, or switch the AI engine to Cloud."
                                    _activeAssistantMessages.value = _activeAssistantMessages.value + ChatMessage(errText, false)
                                    repository.saveAssistantChatMessage(currentSessionId, errText, false)
                                    repository.saveAssistantSession(
                                        sessionToSave.copy(
                                            preview = errText.take(70),
                                            messageCount = sessionToSave.messageCount + 1,
                                            updatedAt = System.currentTimeMillis()
                                        )
                                    )
                                }
                            } else {
                                val finalMsg = accumulated + footer
                                val currentList = _activeAssistantMessages.value.toMutableList()
                                if (currentList.size > assistantMsgIndex) {
                                    currentList[assistantMsgIndex] = ChatMessage(finalMsg, false)
                                    _activeAssistantMessages.value = currentList
                                }

                                repository.saveAssistantChatMessage(currentSessionId, finalMsg, false)
                                repository.saveAssistantSession(
                                    sessionToSave.copy(
                                        preview = finalMsg.take(70),
                                        messageCount = sessionToSave.messageCount + 1,
                                        updatedAt = System.currentTimeMillis()
                                    )
                                )
                            }
                        }
                    }
                    AssistantRoute.ON_DEVICE_FOOD_LOG -> {
                        _universalAssistantStatus.value = "Reading your meal on this phone..."
                        handleOfflineFoodLog(message, currentSessionId, sessionToSave)
                    }
                    AssistantRoute.CLOUD -> {
                        executeCloudAssistant(message, currentSessionId, sessionToSave, sessionHistoryForCall, profile, metrics, foodLogs, null, dossierCompact, dossierFull, deep)
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.e("UniversalAssistant", "sendUniversalAssistantMessage failed", e)
                val rawMsg = e.message ?: ""
                val errorText = when {
                    isOfflineError(rawMsg, e) -> friendlyOfflineText
                    rawMsg.contains("429") || rawMsg.contains("quota", ignoreCase = true) ->
                        "The AI assistant is momentarily busy due to high traffic. Please try again in a moment."
                    rawMsg.contains("403") ->
                        "Access to the AI service was temporarily refused. Retrying automatically..."
                    else ->
                        "Sorry, I encountered an issue processing your request. Please try asking again."
                }
                _activeAssistantMessages.value = _activeAssistantMessages.value + ChatMessage(errorText, false)
                repository.saveAssistantChatMessage(currentSessionId, errorText, false)
            }
            _isLoadingUniversalAssistant.value = false
            _universalAssistantStatus.value = null
        }
    }

    /**
     * The one-line cycle summary for the AI, or null unless tracking is active AND "Use my cycle in AI answers" is on.
     * It is computed here from the logged periods; the daily logs, symptoms and mood are never part of it.
     */
    private suspend fun cycleSummaryForAi(profile: UserProfile): String? {
        if (!com.example.data.cycle.CycleAccess.isActive(profile.gender, profile.cycleTrackingEnabled, profile.cycleConsentAt)) return null
        if (!profile.cycleAiEnabled) return null
        return try {
            val today = java.time.LocalDate.parse(todayDateString)
            val prediction = com.example.data.cycle.CyclePredictor.predict(
                repository.getLivePeriods().mapNotNull { it.toSpan() }, today, profile.cycleDefaultLength, profile.cyclePeriodDefaultLength
            )
            com.example.data.cycle.CycleAiSummary.build(prediction, today)
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun buildDossier(profile: UserProfile): com.example.util.ai.Dossier = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        try {
            val now = System.currentTimeMillis()
            val startMillis = now - 29L * 86400000L
            val endMillis = now
            val metrics30 = getMetricsHistoryFlow(30).first()
            val recentFood = repository.getRecentFoodLogs().first()
            val exSessions = repository.observeHealthExerciseSessions(startMillis, endMillis).first()
            val actEvents = repository.getTodayActivityEvents(startMillis, endMillis).first()
            val medRecords = repository.getMedicalRecords().first()
            val input = com.example.util.ai.DossierInput(
                profile = profile,
                metrics = metrics30,
                foodLogs = recentFood,
                exerciseSessions = exSessions,
                activityEvents = actEvents,
                medicalRecords = medRecords,
                todayDate = todayDateString,
                cycleSummary = cycleSummaryForAi(profile)
            )
            com.example.util.ai.HealthDossierBuilder.build(input)
        } catch (e: Exception) {
            com.example.util.ai.HealthDossierBuilder.build(
                com.example.util.ai.DossierInput(
                    profile = profile,
                    metrics = emptyList(),
                    foodLogs = emptyList(),
                    exerciseSessions = emptyList(),
                    activityEvents = emptyList(),
                    medicalRecords = emptyList(),
                    todayDate = todayDateString
                )
            )
        }
    }

    private fun isOfflineError(msg: String?, throwable: Throwable? = null): Boolean {
        val raw = msg ?: throwable?.message ?: ""
        val lower = raw.lowercase()
        return lower.contains("unable to resolve host") ||
               lower.contains("no address associated with hostname") ||
               lower.contains("unknownhost") ||
               throwable is java.net.UnknownHostException
    }

    private val friendlyOfflineText = "I can't reach the cloud AI because you appear to be offline. Simple questions can be answered on this phone: choose Auto or On this phone only in Settings > Offline AI (beta)."

    /**
     * Food logging on the phone model (AP-7): the model writes a JSON list, OfflineFoodLog checks every number, and the items go
     * to the same review card the cloud assistant uses. Nothing is saved until the person confirms.
     */
    private suspend fun handleOfflineFoodLog(
        message: String,
        currentSessionId: String,
        sessionToSave: com.example.data.local.AssistantChatSession
    ) {
        val llm = OnDeviceLlm.shared(getApplication())
        val loadResult = llm.ensureLoaded()
        var items: List<com.example.util.ai.OfflineFoodLog.Item> = emptyList()
        var failure: String? = null
        if (!loadResult.ok) {
            failure = "Could not load the offline AI model (${loadResult.error ?: "error"}). Check Settings > Offline AI (beta)."
        } else {
            try {
                var text = ""
                llm.generate(
                    prompt = com.example.util.ai.OfflineFoodLog.prepare(message.take(com.example.util.ai.OfflineFoodLog.MAX_MESSAGE_LENGTH)),
                    systemInstruction = com.example.util.ai.OfflineFoodLog.SYSTEM_PROMPT,
                    maxOutputTokens = 700,
                    temperature = 0.2
                ).collect { chunk -> text += chunk }
                items = com.example.util.ai.OfflineFoodLog.parse(text, message, java.time.LocalTime.now().hour)
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.e("ShasthoViewModel", "Offline food log failed", e)
            }
        }
        if (items.isEmpty()) {
            val reply = failure ?: com.example.util.ai.OfflineFoodLog.COULD_NOT_READ
            _activeAssistantMessages.value = _activeAssistantMessages.value + ChatMessage(reply, false)
            repository.saveAssistantChatMessage(currentSessionId, reply, false)
            repository.saveAssistantSession(
                sessionToSave.copy(
                    preview = reply.take(70),
                    messageCount = sessionToSave.messageCount + 1,
                    updatedAt = System.currentTimeMillis()
                )
            )
            return
        }
        val summary = com.example.util.ai.OfflineFoodLog.summary(items)
        _activeAssistantMessages.value = _activeAssistantMessages.value + ChatMessage(summary, false)
        repository.saveAssistantChatMessage(currentSessionId, summary, false)
        val firstName = items.first().name
        repository.saveAssistantSession(
            sessionToSave.copy(
                preview = if (items.size > 1) "Logged: $firstName +${items.size - 1} more" else "Logged: $firstName",
                messageCount = sessionToSave.messageCount + 1,
                updatedAt = System.currentTimeMillis()
            )
        )
        _pendingFoodLogEntries.value = items.map {
            PendingFoodLogEntry(
                name = it.name,
                category = "Meal",
                calories = it.calories,
                description = "Estimated on this phone",
                mealType = it.mealType,
                carbsG = it.carbsG,
                proteinG = it.proteinG,
                fatG = it.fatG,
                sodiumMg = 0f,
                sugarG = 0f,
                fiberG = 0f
            )
        }
    }

    private suspend fun executeCloudAssistant(
        message: String,
        currentSessionId: String,
        sessionToSave: com.example.data.local.AssistantChatSession,
        sessionHistoryForCall: List<ChatMessage>,
        profile: UserProfile,
        metrics: List<DailyMetric>,
        foodLogs: List<com.example.data.local.FoodLog>,
        prefixNotice: String?,
        dossierCompact: String = "",
        dossierFull: String = "",
        deep: Boolean = false
    ) {
        if (prefixNotice != null) {
            _activeAssistantMessages.value = _activeAssistantMessages.value + ChatMessage(prefixNotice, false)
            repository.saveAssistantChatMessage(currentSessionId, prefixNotice, false)
        }
        when (val result = repository.sendUniversalAssistantMessage(
            userMessage = message,
            chatHistory = sessionHistoryForCall,
            profile = profile,
            metrics = metrics,
            foodLogs = foodLogs,
            onStatusUpdate = { status -> _universalAssistantStatus.value = status },
            dossierCompact = dossierCompact,
            dossierFull = dossierFull,
            deep = deep
        )) {
            is AppRepository.AssistantResult.Text -> {
                val rawMessage = if (isOfflineError(result.message)) friendlyOfflineText else result.message
                val messageText = MedicalNotes.appendDoctorNote(rawMessage, userText = message)
                _activeAssistantMessages.value = _activeAssistantMessages.value + ChatMessage(messageText, false)
                repository.saveAssistantChatMessage(currentSessionId, messageText, false)
                repository.saveAssistantSession(
                    sessionToSave.copy(
                        preview = messageText.take(70),
                        messageCount = sessionToSave.messageCount + 1,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            is AppRepository.AssistantResult.PendingFoodLog -> {
                val confirmationText = "I've prepared a food log entry for you to review below."
                _activeAssistantMessages.value = _activeAssistantMessages.value + ChatMessage(
                    confirmationText, false
                )
                repository.saveAssistantChatMessage(currentSessionId, confirmationText, false)
                repository.saveAssistantSession(
                    sessionToSave.copy(
                        preview = "Logged: ${result.name}",
                        messageCount = sessionToSave.messageCount + 1,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                _pendingFoodLogEntry.value = PendingFoodLogEntry(
                    name = result.name,
                    category = result.category,
                    calories = result.calories,
                    description = result.description,
                    mealType = result.mealType,
                    carbsG = result.carbsG,
                    proteinG = result.proteinG,
                    fatG = result.fatG,
                    sodiumMg = 0f,
                    sugarG = 0f,
                    fiberG = 0f
                )
            }
            is AppRepository.AssistantResult.PendingFoodLogs -> {
                val count = result.entries.size
                val confirmationText = if (count == 1) {
                    "I've prepared 1 food entry for you to review below."
                } else {
                    "I've prepared $count food entries for you to review below."
                }
                _activeAssistantMessages.value = _activeAssistantMessages.value + ChatMessage(
                    confirmationText, false
                )
                repository.saveAssistantChatMessage(currentSessionId, confirmationText, false)
                val firstName = result.entries.firstOrNull()?.name ?: "Food"
                val previewText = if (count > 1) "Logged: $firstName +${count - 1} more" else "Logged: $firstName"
                repository.saveAssistantSession(
                    sessionToSave.copy(
                        preview = previewText,
                        messageCount = sessionToSave.messageCount + 1,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                _pendingFoodLogEntries.value = result.entries.map {
                    PendingFoodLogEntry(
                        name = it.name,
                        category = it.category,
                        calories = it.calories,
                        description = it.description,
                        mealType = it.mealType,
                        carbsG = it.carbsG,
                        proteinG = it.proteinG,
                        fatG = it.fatG,
                        sodiumMg = 0f,
                        sugarG = 0f,
                        fiberG = 0f
                    )
                }
            }
        }
    }

    
    private val _structuredWorkoutPlan = MutableStateFlow<com.example.data.model.WorkoutPlan?>(null)
    val structuredWorkoutPlan: StateFlow<com.example.data.model.WorkoutPlan?> = _structuredWorkoutPlan.asStateFlow()

    private val _rawStructuredWorkoutJson = MutableStateFlow<String>("")
    val rawStructuredWorkoutJson: StateFlow<String> = _rawStructuredWorkoutJson.asStateFlow()

    private val _isLoadingStructuredWorkout = MutableStateFlow(false)
    val isLoadingStructuredWorkout: StateFlow<Boolean> = _isLoadingStructuredWorkout.asStateFlow()

    private val _structuredWorkoutError = MutableStateFlow<String?>(null)
    val structuredWorkoutError: StateFlow<String?> = _structuredWorkoutError.asStateFlow()
    
    fun updateStructuredWorkoutPlan(plan: com.example.data.model.WorkoutPlan) {
        _structuredWorkoutPlan.value = plan
        _rawStructuredWorkoutJson.value = com.example.data.remote.RetrofitClient.moshi
            .adapter(com.example.data.model.WorkoutPlan::class.java).toJson(plan)
    }

    suspend fun resolveYoutubeVideoId(searchQuery: String): String? {
        return repository.resolveYoutubeVideoId(searchQuery)
    }

    private val _isGeneratingProgram = MutableStateFlow(false)
    val isGeneratingProgram: StateFlow<Boolean> = _isGeneratingProgram.asStateFlow()
    private val _programGenerationError = MutableStateFlow<String?>(null)
    val programGenerationError: StateFlow<String?> = _programGenerationError.asStateFlow()
    fun clearProgramGenerationError() { _programGenerationError.value = null }
    fun generateWorkoutProgramWithAI(dayCount: Int, notes: String, onCreated: (String) -> Unit) {
        viewModelScope.launch {
            _isGeneratingProgram.value = true
            _programGenerationError.value = null
            val result = repository.generateWorkoutProgram(userProfile.value, dayCount, notes)
            result.onSuccess { (title, days) ->
                val program = com.example.data.local.WorkoutProgram(title = title, daysJson = com.example.data.model.ProgramDaysJson.toJson(days), source = "ai")
                val synced = repository.saveWorkoutProgram(program)
                if (!synced) _syncErrorEvent.emit("Saved locally, but couldn't sync to the cloud — check your connection")
                onCreated(program.cloudId)
            }.onFailure { error ->
                _programGenerationError.value = error.message ?: "Could not generate a program. Please try again."
            }
            _isGeneratingProgram.value = false
        }
    }

    private val _syncErrorEvent = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val syncErrorEvent: SharedFlow<String> = _syncErrorEvent.asSharedFlow()

    val savedDietCharts: StateFlow<List<com.example.data.local.SavedDietChart>> = repository.getAllSavedCharts()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
        
    val savedWorkouts: kotlinx.coroutines.flow.StateFlow<List<com.example.data.local.SavedWorkout>> = repository.getAllSavedWorkouts()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val workoutPrograms: StateFlow<List<com.example.data.local.WorkoutProgram>> = repository.getAllWorkoutPrograms().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun saveWorkoutProgram(program: com.example.data.local.WorkoutProgram) {
        viewModelScope.launch(Dispatchers.IO) {
            val success = repository.saveWorkoutProgram(program)
            if (!success) {
                _syncErrorEvent.emit("Saved locally, but couldn't sync to the cloud — check your connection")
            }
        }
    }
    fun deleteWorkoutProgram(cloudId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val success = repository.deleteWorkoutProgram(cloudId)
            if (!success) {
                _syncErrorEvent.emit("Saved locally, but couldn't sync to the cloud — check your connection")
            }
        }
    }
    fun completeProgramDay(cloudId: String, dayIndex: Int? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val program = repository.getWorkoutProgramsOnce().firstOrNull { it.cloudId == cloudId } ?: return@launch
            val days = com.example.data.model.ProgramDaysJson.parse(program.daysJson)
            if (days.isEmpty()) return@launch
            if (dayIndex != null && dayIndex != program.nextDayIndex) return@launch
            repository.saveWorkoutProgram(program.copy(nextDayIndex = (program.nextDayIndex + 1) % days.size, completedDays = program.completedDays + 1, lastCompletedAt = System.currentTimeMillis()))
        }
    }
    fun restartWorkoutProgram(cloudId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val program = repository.getWorkoutProgramsOnce().firstOrNull { it.cloudId == cloudId } ?: return@launch
            repository.saveWorkoutProgram(program.copy(nextDayIndex = 0, completedDays = 0, lastCompletedAt = 0L))
        }
    }

    private val _pendingProgramStart = MutableStateFlow<Pair<String, Int>?>(null)
    val pendingProgramStart: StateFlow<Pair<String, Int>?> = _pendingProgramStart.asStateFlow()
    fun requestProgramDayStart(programId: String, dayIndex: Int) { _pendingProgramStart.value = programId to dayIndex }
    fun clearPendingProgramStart() { _pendingProgramStart.value = null }

    fun saveDietChart(name: String, content: String, shoppingList: String) {
        viewModelScope.launch {
            val success = repository.saveDietChart(
                com.example.data.local.SavedDietChart(
                    name = name,
                    chartContent = content,
                    shoppingList = shoppingList
                )
            )
            if (!success) {
                _syncErrorEvent.emit("Saved locally, but couldn't sync to the cloud — check your connection")
            }
            repository.logActivityEvent("diet_chart", "Saved diet plan: $name")
        }
    }
    
    fun updateSavedDietChart(chart: com.example.data.local.SavedDietChart) {
        viewModelScope.launch {
            val success = repository.saveDietChart(chart)
            if (!success) {
                _syncErrorEvent.emit("Saved locally, but couldn't sync to the cloud — check your connection")
            }
        }
    }
    
    fun deleteSavedDietChart(chart: com.example.data.local.SavedDietChart) {
        viewModelScope.launch {
            val success = repository.deleteDietChart(chart)
            if (!success) {
                _syncErrorEvent.emit("Deleted locally, but couldn't sync to the cloud — check your connection")
            }
        }
    }

    private val _dietChart = MutableStateFlow<String?>(null)
    val dietChart: StateFlow<String?> = _dietChart

    private val _isGeneratingDiet = MutableStateFlow(false)
    val isGeneratingDiet: StateFlow<Boolean> = _isGeneratingDiet

    private val _shoppingList = MutableStateFlow<String?>(null)
    val shoppingList: StateFlow<String?> = _shoppingList

    private val _premiumRecipe = MutableStateFlow<String?>(null)
    val premiumRecipe: StateFlow<String?> = _premiumRecipe.asStateFlow()
    
    private val _isLoadingRecipe = MutableStateFlow(false)
    val isLoadingRecipe: StateFlow<Boolean> = _isLoadingRecipe.asStateFlow()
    

    fun generateDietChart(durationDays: Int) {
        viewModelScope.launch {
            _isGeneratingDiet.value = true
            val profile = userProfile.value
            if (profile != null) {
                _dietChart.value = ""
                var accumulated = ""
                try {
                    repository.generateDietChartStream(profile, durationDays).collect { chunk ->
                        accumulated += chunk
                        _dietChart.value = accumulated
                    }
                    _dietChart.value = MedicalNotes.appendDoctorNote(accumulated, userText = "${profile.healthGoals} ${profile.dietaryRestrictions}", beforeFinalMarker = false)
                } catch (e: Exception) {
                    _dietChart.value = "The AI is currently busy or unavailable. Please try again in a minute."
                }
            } else {
                _dietChart.value = "Please complete your profile first."
            }
            _isGeneratingDiet.value = false
        }
    }

    fun updateDietChart(newChart: String) {
        _dietChart.value = newChart
    }

    fun generateShoppingList(chart: String) {
        viewModelScope.launch {
            _isGeneratingDiet.value = true
            val list = repository.generateShoppingList(chart)
            _shoppingList.value = list
            _isGeneratingDiet.value = false
        }
    }

    fun generatePremiumRecipe(query: String) {
        viewModelScope.launch {
            _isLoadingRecipe.value = true
            _premiumRecipe.value = null
            val response = repository.generatePremiumRecipe(query, userProfile.value)
            _premiumRecipe.value = response
            _isLoadingRecipe.value = false
        }
    }
    fun saveWorkout(title: String, content: String, structuredJson: String = "") {
        viewModelScope.launch(Dispatchers.IO) {
            val workout = com.example.data.local.SavedWorkout(
                title = title,
                content = content,
                structuredJson = structuredJson
            )
            val success = repository.saveWorkout(workout)
            if (!success) {
                _syncErrorEvent.emit("Saved locally, but couldn't sync to the cloud — check your connection")
            }
            repository.logActivityEvent("workout", "Saved workout: $title")
        }
    }

    fun deleteWorkout(workout: com.example.data.local.SavedWorkout) {
        viewModelScope.launch(Dispatchers.IO) {
            val success = repository.deleteWorkout(workout)
            if (!success) {
                _syncErrorEvent.emit("Deleted locally, but couldn't sync to the cloud — check your connection")
            }
        }
    }

    fun updateSavedWorkoutPlan(workout: com.example.data.local.SavedWorkout, plan: com.example.data.model.WorkoutPlan): com.example.data.local.SavedWorkout {
        val json = com.example.data.remote.RetrofitClient.moshi.adapter(com.example.data.model.WorkoutPlan::class.java).toJson(plan)
        val updated = workout.copy(title = plan.title.ifBlank { workout.title }, structuredJson = json)
        viewModelScope.launch(Dispatchers.IO) {
            val success = repository.saveWorkout(updated)
            if (!success) {
                _syncErrorEvent.emit("Saved locally, but couldn't sync to the cloud — check your connection")
            }
        }
        return updated
    }

    val savedChats: StateFlow<List<com.example.data.local.SavedChat>> = repository.getAllSavedChats()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    fun saveChat(title: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val history = _chatHistory.value
            if (history.isNotEmpty()) {
                val listType = com.squareup.moshi.Types.newParameterizedType(List::class.java, ChatMessage::class.java)
                val adapter = com.example.data.remote.RetrofitClient.moshi.adapter<List<ChatMessage>>(listType)
                val jsonMessages = adapter.toJson(history)
                val chat = com.example.data.local.SavedChat(
                    title = title.ifBlank { "Chat Session" },
                    messages = jsonMessages
                )
                val success = repository.saveChat(chat)
                if (!success) {
                    _syncErrorEvent.emit("Saved locally, but couldn't sync to the cloud — check your connection")
                }
            }
        }
    }

    fun deleteChat(chat: com.example.data.local.SavedChat) {
        viewModelScope.launch(Dispatchers.IO) {
            val success = repository.deleteChat(chat)
            if (!success) {
                _syncErrorEvent.emit("Deleted locally, but couldn't sync to the cloud — check your connection")
            }
        }
    }

    val medicalRecords: StateFlow<List<com.example.data.local.MedicalRecord>> = repository.getMedicalRecords()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    fun addMedicalRecord(record: com.example.data.local.MedicalRecord) {
        viewModelScope.launch(Dispatchers.IO) {
            val success = repository.addMedicalRecord(record)
            if (!success) {
                _syncErrorEvent.emit("Saved locally, but couldn't sync to the cloud — check your connection")
            }
        }
    }

    fun deleteMedicalRecord(record: com.example.data.local.MedicalRecord) {
        viewModelScope.launch(Dispatchers.IO) {
            val success = repository.deleteMedicalRecord(record)
            if (!success) {
                _syncErrorEvent.emit("Deleted locally, but couldn't sync to the cloud — check your connection")
            }
        }
    }

    suspend fun getExerciseLibrary(context: android.content.Context): List<com.example.data.local.LibraryExercise> {
        return repository.getExerciseLibrary(context)
    }

    private val _incomingFriendRequests = MutableStateFlow<List<FirebaseManager.FriendRequestInfo>>(emptyList())
    val incomingFriendRequests: StateFlow<List<FirebaseManager.FriendRequestInfo>> = _incomingFriendRequests.asStateFlow()

    private val _outgoingFriendRequests = MutableStateFlow<List<FirebaseManager.FriendRequestInfo>>(emptyList())
    val outgoingFriendRequests: StateFlow<List<FirebaseManager.FriendRequestInfo>> = _outgoingFriendRequests.asStateFlow()

    private val _friendActionMessage = MutableStateFlow<String?>(null)
    val friendActionMessage: StateFlow<String?> = _friendActionMessage.asStateFlow()

    fun clearFriendActionMessage() {
        _friendActionMessage.value = null
    }

    fun refreshFriendRequests() {
        viewModelScope.launch(Dispatchers.IO) {
            val (incoming, outgoing) = FirebaseManager.getFriendRequests()
            _incomingFriendRequests.value = incoming
            _outgoingFriendRequests.value = outgoing
        }
    }

    fun sendFriendRequestByCode(code: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val trimmed = code.trim().uppercase()
            if (trimmed.isBlank()) {
                _friendActionMessage.value = "Enter a friend code."
                return@launch
            }
            val targetUid = FirebaseManager.resolveFriendCode(trimmed)
            if (targetUid == null) {
                _friendActionMessage.value = "No user found with that code."
                return@launch
            }
            val result = FirebaseManager.sendFriendRequest(targetUid)
            _friendActionMessage.value = result
            refreshFriendRequests()
        }
    }

    fun acceptFriendRequest(pairId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            FirebaseManager.acceptFriendRequest(pairId)
            refreshFriendRequests()
        }
    }

    fun declineOrCancelFriendRequest(pairId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            FirebaseManager.deleteFriendRequest(pairId)
            refreshFriendRequests()
        }
    }

    private val _kudosSentTo = MutableStateFlow<Set<String>>(emptySet())
    val kudosSentTo: StateFlow<Set<String>> = _kudosSentTo.asStateFlow()

    fun sendKudosToFriend(uid: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val sent = FirebaseManager.sendKudos(uid)
            if (sent) {
                _kudosSentTo.value = _kudosSentTo.value + uid
            }
        }
    }

    fun checkKudosSentToday(uid: String) {
        viewModelScope.launch(Dispatchers.IO) {
            if (FirebaseManager.hasSentKudosToday(uid)) {
                _kudosSentTo.value = _kudosSentTo.value + uid
            }
        }
    }

    fun removeFriend(pairId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            FirebaseManager.removeFriend(pairId)
            fetchFriendsList()
        }
    }

    // --- Block and report (sprint BM part 2) ---
    private val _blockedUsers = MutableStateFlow<List<FirebaseManager.BlockedUser>>(emptyList())
    val blockedUsers: StateFlow<List<FirebaseManager.BlockedUser>> = _blockedUsers.asStateFlow()

    fun refreshBlockedUsers() {
        viewModelScope.launch(Dispatchers.IO) {
            _blockedUsers.value = FirebaseManager.getBlockedUsers()
        }
    }

    /** Blocks a person, removes any friendship with them and hides them from the lists. [onDone] runs on the main thread, only when the block was saved. */
    fun blockUser(uid: String, name: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            val ok = kotlinx.coroutines.withContext(Dispatchers.IO) { FirebaseManager.blockUser(uid, name) }
            val shown = com.example.data.social.BlockReport.cleanName(name)
            _friendActionMessage.value = if (ok) "$shown is blocked." else "Couldn't block $shown. Try again."
            if (ok) {
                val blocked = kotlinx.coroutines.withContext(Dispatchers.IO) { FirebaseManager.getBlockedUsers() }
                _blockedUsers.value = blocked
                val hidden = blocked.map { it.uid }.toSet()
                _leaderboard.value = com.example.data.social.BlockReport.hideBlocked(_leaderboard.value, hidden) { it.uid }
                _friendsList.value = com.example.data.social.BlockReport.hideBlocked(_friendsList.value, hidden) { it.uid }
                _challenges.value = com.example.data.social.BlockReport.hideBlocked(_challenges.value, hidden) { it.otherUid }
                _incomingFriendRequests.value = com.example.data.social.BlockReport.hideBlocked(_incomingFriendRequests.value, hidden) { it.otherUid }
                _outgoingFriendRequests.value = com.example.data.social.BlockReport.hideBlocked(_outgoingFriendRequests.value, hidden) { it.otherUid }
                clearSelectedFriendStats()
                onDone()
            }
        }
    }

    fun unblockUser(uid: String, name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = FirebaseManager.unblockUser(uid)
            _friendActionMessage.value = if (ok) "${com.example.data.social.BlockReport.cleanName(name)} is unblocked. You are not friends any more; send a new request if you want to reconnect." else "Couldn't unblock. Try again."
            _blockedUsers.value = FirebaseManager.getBlockedUsers()
        }
    }

    fun reportUser(
        uid: String,
        name: String,
        reason: com.example.data.social.BlockReport.Reason,
        note: String,
        source: com.example.data.social.BlockReport.Source,
        alsoBlock: Boolean,
        onDone: () -> Unit = {}
    ) {
        viewModelScope.launch {
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) { FirebaseManager.reportUser(uid, reason, note, source) }
            _friendActionMessage.value = com.example.data.social.BlockReport.message(result)
            // [onDone] belongs to the block: reporting alone keeps you on the screen you were on
            if (alsoBlock && result != com.example.data.social.BlockReport.ReportResult.FAILED) {
                blockUser(uid, name, onDone)
            }
        }
    }

    private val _leaderboard = MutableStateFlow<List<FirebaseManager.LeaderboardEntry>>(emptyList())
    val leaderboard: StateFlow<List<FirebaseManager.LeaderboardEntry>> = _leaderboard.asStateFlow()

    private val _friendsList = MutableStateFlow<List<FirebaseManager.FriendInfo>>(emptyList())
    val friendsList: StateFlow<List<FirebaseManager.FriendInfo>> = _friendsList.asStateFlow()

    private val _selectedFriendStats = MutableStateFlow<FirebaseManager.FriendStatsInfo?>(null)
    val selectedFriendStats: StateFlow<FirebaseManager.FriendStatsInfo?> = _selectedFriendStats.asStateFlow()

    fun fetchLeaderboard() {
        viewModelScope.launch(Dispatchers.IO) {
            val blocked = FirebaseManager.getBlockedUsers()
            _blockedUsers.value = blocked
            // people you blocked never show up in your leaderboard
            _leaderboard.value = com.example.data.social.BlockReport.hideBlocked(
                FirebaseManager.getLeaderboard(), blocked.map { it.uid }.toSet()
            ) { it.uid }
        }
    }

    fun fetchFriendsList() {
        viewModelScope.launch(Dispatchers.IO) {
            _friendsList.value = FirebaseManager.getAcceptedFriends()
        }
    }

    /** True when a friend's progress was asked for and there is none (they switched sharing off, or it could not be read). */
    private val _friendStatsMissing = MutableStateFlow(false)
    val friendStatsMissing: StateFlow<Boolean> = _friendStatsMissing.asStateFlow()

    fun fetchFriendStats(uid: String) {
        _friendStatsMissing.value = false
        viewModelScope.launch(Dispatchers.IO) {
            val stats = FirebaseManager.getFriendStats(uid)
            _selectedFriendStats.value = stats
            _friendStatsMissing.value = stats == null
        }
    }

    fun clearSelectedFriendStats() {
        _selectedFriendStats.value = null
        _friendStatsMissing.value = false
    }

    /** Settings > Show me on the leaderboard. */
    fun setShowOnLeaderboard(visible: Boolean) {
        val profile = userProfile.value ?: return
        if (profile.showOnLeaderboard == visible) return
        viewModelScope.launch { saveProfile(profile.copy(showOnLeaderboard = visible)) }
    }

    /** Settings > Share my daily progress with friends. */
    fun setShareProgressWithFriends(share: Boolean) {
        val profile = userProfile.value ?: return
        if (profile.shareProgressWithFriends == share) return
        viewModelScope.launch { saveProfile(profile.copy(shareProgressWithFriends = share)) }
    }

    private val _challenges = MutableStateFlow<List<FirebaseManager.ChallengeInfo>>(emptyList())
    val challenges: StateFlow<List<FirebaseManager.ChallengeInfo>> = _challenges.asStateFlow()

    private val _challengeActionMessage = MutableStateFlow<String?>(null)
    val challengeActionMessage: StateFlow<String?> = _challengeActionMessage.asStateFlow()

    fun clearChallengeActionMessage() {
        _challengeActionMessage.value = null
    }

    fun createChallengeWithFriend(targetUid: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val challengeId = FirebaseManager.createChallenge(targetUid)
            _challengeActionMessage.value = if (challengeId != null) "Challenge sent!" else "Couldn't create challenge -- try again."
            fetchChallenges()
        }
    }

    fun fetchChallenges() {
        viewModelScope.launch(Dispatchers.IO) {
            val myUid = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid ?: return@launch
            val list = FirebaseManager.getMyChallenges()
            for (challenge in list) {
                if (challenge.status != "active") continue
                val mySteps = repository.getMetricsHistoryRange(challenge.startDate, challenge.endDate).firstOrNull()
                    ?.sumOf { it.steps } ?: 0
                FirebaseManager.updateMyChallengeProgress(challenge.challengeId, mySteps.toLong())
                val winnerUid = FirebaseManager.completeChallengeIfDue(
                    challenge.challengeId, challenge.endDate, mySteps.toLong(), challenge.otherProgress, myUid, challenge.otherUid
                )
                if (winnerUid == myUid) {
                    repository.awardChallengeBonus(150, "Challenge Champion")
                }
            }
            val blockedUids = FirebaseManager.getBlockedUsers().map { it.uid }.toSet()
            _challenges.value = com.example.data.social.BlockReport.hideBlocked(FirebaseManager.getMyChallenges(), blockedUids) { it.otherUid }
        }
    }

    private val _activityFeed = MutableStateFlow<List<FirebaseManager.ActivityFeedEntry>>(emptyList())
    val activityFeed: StateFlow<List<FirebaseManager.ActivityFeedEntry>> = _activityFeed.asStateFlow()

    fun fetchActivityFeed() {
        viewModelScope.launch(Dispatchers.IO) {
            _activityFeed.value = FirebaseManager.getActivityFeed()
        }
    }

    private var messagesJob: kotlinx.coroutines.Job? = null
    private val _messages = MutableStateFlow<List<FirebaseManager.DirectMessage>>(emptyList())
    val messages: StateFlow<List<FirebaseManager.DirectMessage>> = _messages.asStateFlow()

    fun startObservingMessages(pairId: String, friendName: String? = null) {
        messagesJob?.cancel()
        messagesJob = viewModelScope.launch {
            FirebaseManager.observeMessages(pairId).collect { list ->
                _messages.value = list
            }
        }
    }

    fun stopObservingMessages() {
        messagesJob?.cancel()
        _messages.value = emptyList()
    }

    private val _dmErrorMessage = MutableStateFlow<String?>(null)
    val dmErrorMessage: StateFlow<String?> = _dmErrorMessage.asStateFlow()

    fun clearDmErrorMessage() {
        _dmErrorMessage.value = null
    }

    fun sendMessage(pairId: String, text: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val error = FirebaseManager.sendDirectMessage(pairId, text)
            if (error != null) {
                _dmErrorMessage.value = error
            }
        }
    }

    companion object {
        fun calculateResilienceScore(metricsHistory: List<DailyMetric>): ResilienceResult {
            val recent7Days = metricsHistory.take(7)
            val recentSleepDay = recent7Days.firstOrNull { it.sleepHours > 0f }

            val sleepScore = recentSleepDay?.let {
                (100f - kotlin.math.abs(it.sleepHours - 8f) * 20f).coerceIn(0f, 100f)
            }

            val hrvScore = run {
                val mostRecentHrvDay = recent7Days.firstOrNull { it.heartRateVariability > 0f }
                if (mostRecentHrvDay != null) {
                    val todayHrv = mostRecentHrvDay.heartRateVariability
                    val priorHrvDays = metricsHistory.filter { it.date < mostRecentHrvDay.date && it.heartRateVariability > 0f }.take(7)
                    if (priorHrvDays.size >= 3) {
                        val avgHrv = priorHrvDays.map { it.heartRateVariability }.average().toFloat()
                        if (avgHrv > 0f) {
                            (50f + ((todayHrv - avgHrv) / avgHrv) * 200f).coerceIn(0f, 100f)
                        } else null
                    } else null
                } else null
            }

            val resilienceScore = when {
                sleepScore == null -> null
                hrvScore == null -> kotlin.math.round(sleepScore).toInt().coerceIn(0, 100)
                else -> kotlin.math.round(0.6f * sleepScore + 0.4f * hrvScore).toInt().coerceIn(0, 100)
            }

            val resilienceBucket = resilienceScore?.let { score ->
                when {
                    score >= 80 -> "Great"
                    score >= 60 -> "Good"
                    score >= 40 -> "Fair"
                    else -> "Low"
                }
            }

            return ResilienceResult(
                score = resilienceScore,
                bucket = resilienceBucket,
                sleepScore = sleepScore,
                hrvScore = hrvScore
            )
        }
    }

    private suspend fun gatherBackupPayload(): com.example.data.repository.DriveBackupPayload {
        val profile = repository.userProfile.firstOrNull()
        val dailyMetrics = database.metricsDao().getAllMetrics().firstOrNull() ?: emptyList()
        val foodLogs = database.metricsDao().getAllFoodLogsUnbounded().firstOrNull() ?: emptyList()
        val savedDietCharts = repository.getAllSavedCharts().firstOrNull() ?: emptyList()
        val savedWorkouts = repository.getAllSavedWorkouts().firstOrNull() ?: emptyList()
        val savedChats = repository.getAllSavedChats().firstOrNull() ?: emptyList()
        val medicalRecords = repository.getMedicalRecords().firstOrNull() ?: emptyList()
        val workoutPrograms = repository.getWorkoutProgramsOnce()
        // cycle data is part of the user's own backup only while tracking is on
        val cycleOn = cycleActive.value
        val periodLogs = if (cycleOn) repository.getLivePeriods() else emptyList()
        val cycleDayLogs = if (cycleOn) (database.cycleDao().getAllDays()) else emptyList()
        val fastingDayLogs = if (cycleOn) database.cycleDao().getAllFasting().filter { it.type > 0 } else emptyList()

        return com.example.data.repository.DriveBackupPayload(
            backupDate = java.time.Instant.now().toString(),
            profile = profile,
            dailyMetrics = dailyMetrics,
            foodLogs = foodLogs,
            savedDietCharts = savedDietCharts,
            savedWorkouts = savedWorkouts,
            savedChats = savedChats,
            medicalRecords = medicalRecords,
            workoutPrograms = workoutPrograms,
            periodLogs = periodLogs,
            cycleDays = cycleDayLogs,
            fastingDays = fastingDayLogs
        )
    }

    fun performDriveBackupWithToken(token: String, onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val payload = gatherBackupPayload()
                val success = com.example.data.repository.GoogleDriveManager.backupToDrive(token, payload)
                withContext(Dispatchers.Main) {
                    if (success) {
                        onResult(true, "Backup saved to Google Drive")
                    } else {
                        onResult(false, "Failed to upload backup to Google Drive")
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onResult(false, e.message ?: "Backup failed")
                }
            }
        }
    }

    fun backupToDrive(
        context: Context,
        onRequiresResolution: ((android.app.PendingIntent) -> Unit)? = null,
        onResult: (Boolean, String) -> Unit
    ) {
        com.example.data.repository.GoogleDriveManager.requestAuthorization(context)
            .addOnSuccessListener { authResult ->
                if (authResult.hasResolution()) {
                    val pendingIntent = authResult.pendingIntent
                    if (pendingIntent != null && onRequiresResolution != null) {
                        onRequiresResolution(pendingIntent)
                    } else {
                        onResult(false, "Authorization resolution required")
                    }
                } else {
                    val token = authResult.accessToken
                    if (!token.isNullOrBlank()) {
                        performDriveBackupWithToken(token, onResult)
                    } else {
                        onResult(false, "Failed to obtain Google Drive authorization token")
                    }
                }
            }
            .addOnFailureListener { e ->
                onResult(false, e.message ?: "Google Drive authorization failed")
            }
    }

    fun performFetchDriveBackupWithToken(
        token: String,
        onResult: (com.example.data.repository.DriveBackupPayload?, String) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val payload = com.example.data.repository.GoogleDriveManager.restoreFromDrive(token)
                withContext(Dispatchers.Main) {
                    if (payload != null) {
                        onResult(payload, "Backup fetched successfully")
                    } else {
                        onResult(null, "No backup found in Google Drive")
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onResult(null, e.message ?: "Failed to fetch backup")
                }
            }
        }
    }

    fun fetchDriveBackupForRestore(
        context: Context,
        onRequiresResolution: ((android.app.PendingIntent) -> Unit)? = null,
        onResult: (com.example.data.repository.DriveBackupPayload?, String) -> Unit
    ) {
        com.example.data.repository.GoogleDriveManager.requestAuthorization(context)
            .addOnSuccessListener { authResult ->
                if (authResult.hasResolution()) {
                    val pendingIntent = authResult.pendingIntent
                    if (pendingIntent != null && onRequiresResolution != null) {
                        onRequiresResolution(pendingIntent)
                    } else {
                        onResult(null, "Authorization resolution required")
                    }
                } else {
                    val token = authResult.accessToken
                    if (!token.isNullOrBlank()) {
                        performFetchDriveBackupWithToken(token, onResult)
                    } else {
                        onResult(null, "Failed to obtain Google Drive authorization token")
                    }
                }
            }
            .addOnFailureListener { e ->
                onResult(null, e.message ?: "Google Drive authorization failed")
            }
    }

    fun applyDriveBackup(
        payload: com.example.data.repository.DriveBackupPayload,
        onResult: (Boolean, String) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (payload.profile != null) {
                    // merge, don't overwrite: the newest saved profile wins, points and badges only grow
                    repository.mergeBackupProfile(payload.profile)
                }
                for (metric in payload.dailyMetrics) {
                    metricsWriteLock.withLock {
                        // merge: counters keep the higher value, readings the newest non-empty one
                        repository.applyRemoteMetric(metric)
                    }
                }
                // upload whatever the merge changed so the cloud and the other phones get it too
                repository.reconcileMetrics(daysBack = null)
                for (foodLog in payload.foodLogs) {
                    repository.saveFoodLog(foodLog.copy(id = 0))
                }
                for (chart in payload.savedDietCharts) {
                    repository.saveDietChart(chart.copy(id = 0))
                }
                for (workout in payload.savedWorkouts) {
                    repository.saveWorkout(workout)
                }
                for (program in payload.workoutPrograms) {
                    repository.saveWorkoutProgram(program)
                }
                for (chat in payload.savedChats) {
                    repository.saveChat(chat)
                }
                for (record in payload.medicalRecords) {
                    repository.addMedicalRecord(record)
                }
                if (payload.periodLogs.isNotEmpty() || payload.cycleDays.isNotEmpty() || payload.fastingDays.isNotEmpty()) {
                    repository.mergeCycleBackup(payload.periodLogs, payload.cycleDays, payload.fastingDays)
                }
                withContext(Dispatchers.Main) {
                    onResult(true, "Restore complete")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onResult(false, e.message ?: "Restore failed")
                }
            }
        }
    }
}

data class ResilienceResult(
    val score: Int?,
    val bucket: String?,
    val sleepScore: Float? = null,
    val hrvScore: Float? = null
)

@com.squareup.moshi.JsonClass(generateAdapter = true)
data class ChatMessage(
    val text: String,
    val isUser: Boolean
)
