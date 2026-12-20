package com.example.data.repository

import com.example.BuildConfig
import com.example.data.local.DailyMetric
import com.example.data.local.MetricsDao
import com.example.data.local.UserDao
import com.example.data.local.UserProfile
import com.example.data.remote.*
import com.example.data.sync.CollectionReconciler
import com.example.data.sync.MetricMerger
import com.example.data.sync.MetricReconciler
import com.example.data.sync.ProfileMerger
import com.example.data.sync.SyncIds
import com.example.data.sync.UploadPolicy
import com.example.data.sync.ReconcileResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import retrofit2.HttpException
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

import com.example.presentation.viewmodel.ChatMessage
import com.example.util.ai.DeepAnalysisStyle
import com.example.util.ai.DeshiFoodRules
import com.example.util.ai.DossierInput
import com.example.util.ai.DossierMode
import com.example.util.ai.HealthDossierBuilder
import com.example.util.ai.MedicalNotes

private fun aiResponseStyle(maxWords: Int, followUps: Boolean = false): String {
    val base = """
        RESPONSE STYLE (this overrides any earlier formatting instructions):
        - Open with ONE short sentence that directly answers the question. No greeting, and do not restate the question.
        - If the answer needs more, add at most 3 sections. Start each with a markdown heading line like "## Short title" (2 to 4 words). Short answers need no headings.
        - Under a heading, use bullet lines that start with "- " (at most 4 per section). Each bullet is one short sentence and begins with the key term in **bold**. Use a numbered list ("1. ", "2. ") only for steps that must happen in order.
        - Use plain, simple language. If you use a medical term, explain it in a few words. Prefer Bangladeshi foods, local units and everyday examples where relevant.
        - When the user's own numbers or goals are known, use them directly instead of generic ranges.
        - If there is one clear next action, finish with exactly one line in this form: > **Next step:** one concrete action.
        - Do not use tables, emojis or horizontal rules in chat replies. Add a one-line safety caveat only when the topic involves a health risk or condition.
        - Keep the whole reply under about $maxWords words unless the user asks for a detailed plan, recipe or explanation.
    """.trimIndent()
    return if (followUps) base + "\n- After everything else, on the very last line, output exactly: FOLLOWUPS: <question 1> | <question 2>. These are two short follow-up questions the user is likely to ask next, each under 8 words, written the way the user would say them, with no numbering. Skip this line for simple confirmations and errors." else base
}

class AppRepository(
    private val userDao: UserDao,
    private val metricsDao: MetricsDao,
    private val savedDietChartDao: com.example.data.local.SavedDietChartDao,
    private val savedWorkoutDao: com.example.data.local.SavedWorkoutDao,
    private val savedChatDao: com.example.data.local.SavedChatDao,
    private val activityEventDao: com.example.data.local.ActivityEventDao? = null,
    private val youtubeVideoCacheDao: com.example.data.local.YoutubeVideoCacheDao? = null,
    private val medicalRecordDao: com.example.data.local.MedicalRecordDao? = null,
    private val foodChatMessageDao: com.example.data.local.FoodChatMessageDao? = null,
    private val assistantChatMessageDao: com.example.data.local.AssistantChatMessageDao? = null,
    private val assistantChatSessionDao: com.example.data.local.AssistantChatSessionDao? = null,
    private val healthExerciseSessionDao: com.example.data.local.HealthExerciseSessionDao? = null,
    private val workoutProgramDao: com.example.data.local.WorkoutProgramDao? = null,
    private val cycleDao: com.example.data.local.CycleDao? = null
) {

    suspend fun logActivityEvent(type: String, description: String, timestamp: Long = System.currentTimeMillis(), source: String = "app", externalId: String? = null) {
        val event = com.example.data.local.ActivityEvent(
            type = type,
            description = description,
            timestamp = timestamp,
            source = source,
            externalId = externalId
        )
        activityEventDao?.insert(event)
        // events created in the app follow the user to their other phones; Health Connect ones stay per phone
        if (source == "app") {
            syncScope.launch {
                try {
                    FirebaseManager.syncActivityEvent(event)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    suspend fun hasActivityEventWithExternalId(externalId: String): Boolean {
        return activityEventDao?.existsByExternalId(externalId) ?: false
    }

    suspend fun saveFoodChatMessage(text: String, isUser: Boolean) {
        foodChatMessageDao?.insert(
            com.example.data.local.FoodChatMessage(text = text, isUser = isUser)
        )
    }

    suspend fun saveAssistantChatMessage(text: String, isUser: Boolean) {
        assistantChatMessageDao?.insert(
            com.example.data.local.AssistantChatMessage(text = text, isUser = isUser)
        )
    }

    suspend fun saveAssistantChatMessage(sessionId: String, text: String, isUser: Boolean) {
        val message = com.example.data.local.AssistantChatMessage(sessionId = sessionId, text = text, isUser = isUser)
        assistantChatMessageDao?.insert(message)
        syncScope.launch {
            try {
                FirebaseManager.syncAssistantMessage(sessionId, message)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun getAssistantSessionsFlow(): kotlinx.coroutines.flow.Flow<List<com.example.data.local.AssistantChatSession>> {
        return assistantChatSessionDao?.getAllSessions() ?: kotlinx.coroutines.flow.flowOf(emptyList())
    }

    suspend fun getAssistantMessagesForSession(sessionId: String): List<com.example.presentation.viewmodel.ChatMessage> {
        return assistantChatMessageDao?.getMessagesBySession(sessionId)?.map {
            com.example.presentation.viewmodel.ChatMessage(it.text, it.isUser)
        } ?: emptyList()
    }

    suspend fun saveAssistantSession(session: com.example.data.local.AssistantChatSession) {
        assistantChatSessionDao?.insertOrUpdate(session)
        syncScope.launch {
            try {
                FirebaseManager.syncAssistantSession(session)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    suspend fun deleteAssistantSession(sessionId: String) {
        assistantChatSessionDao?.deleteSessionById(sessionId)
        assistantChatMessageDao?.deleteMessagesBySession(sessionId)
        syncScope.launch {
            try {
                FirebaseManager.softDeleteAssistantSession(sessionId)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    suspend fun clearAllAssistantHistory() {
        val ids = assistantChatSessionDao?.getAllSessions()?.firstOrNull()?.map { it.id } ?: emptyList()
        assistantChatSessionDao?.clearAll()
        assistantChatMessageDao?.clearAll()
        if (ids.isNotEmpty()) {
            syncScope.launch {
                try {
                    ids.forEach { FirebaseManager.softDeleteAssistantSession(it) }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    /**
     * Two-way sync of assistant chats changed after [sinceUpdatedAt] (0 = everything, used on a new phone).
     * Newer chats come in with their messages, deleted chats are removed here, chats this phone has ahead
     * are uploaded. Returns the number of local changes, or -1 when the cloud could not be read.
     */
    suspend fun reconcileAssistantChats(sinceUpdatedAt: Long): Int {
        val sessionDao = assistantChatSessionDao ?: return 0
        val messageDao = assistantChatMessageDao ?: return 0
        val pull = FirebaseManager.fetchAssistantSessions(sinceUpdatedAt) ?: return -1
        val localSessions = (sessionDao.getAllSessions().firstOrNull() ?: emptyList()).associateBy { it.id }
        var changes = 0

        for (doc in pull.live) {
            val remote = doc.item.copy(id = doc.id)
            val local = localSessions[doc.id]
            if (local == null || remote.updatedAt > local.updatedAt) {
                sessionDao.insertOrUpdate(remote)
                changes++
                val remoteMessages = FirebaseManager.fetchAssistantMessages(doc.id)
                if (remoteMessages != null) {
                    val have = messageDao.getMessagesBySession(doc.id)
                        .map { SyncIds.messageId(it.timestamp, it.isUser, it.text) }.toHashSet()
                    for (rm in remoteMessages) {
                        if (rm.id !in have) messageDao.insert(rm.item.copy(id = 0, sessionId = doc.id))
                    }
                }
            } else if (local.updatedAt > remote.updatedAt) {
                // this phone is ahead: upload the chat and the messages the cloud lacks
                FirebaseManager.syncAssistantSession(local)
                val remoteIds = FirebaseManager.fetchAssistantMessages(doc.id)?.map { it.id }?.toHashSet()
                if (remoteIds != null) {
                    for (m in messageDao.getMessagesBySession(doc.id)) {
                        if (SyncIds.messageId(m.timestamp, m.isUser, m.text) !in remoteIds) {
                            FirebaseManager.syncAssistantMessage(doc.id, m)
                        }
                    }
                }
            }
        }

        for (id in pull.deletedIds) {
            if (localSessions.containsKey(id)) {
                sessionDao.deleteSessionById(id)
                messageDao.deleteMessagesBySession(id)
                changes++
            }
        }

        if (sinceUpdatedAt == 0L) {
            // first full pass on this phone: upload chats the cloud has never seen
            val known = pull.live.map { it.id }.toSet() + pull.deletedIds
            for (local in localSessions.values) {
                if (local.id !in known) {
                    FirebaseManager.syncAssistantSession(local)
                    messageDao.getMessagesBySession(local.id).forEach { FirebaseManager.syncAssistantMessage(local.id, it) }
                }
            }
        }
        return changes
    }

    /**
     * Two-way sync of workout / activity history events created in the app (events imported from Health Connect
     * stay on their own phone), for events since [sinceTimestamp]. Returns the number of local changes or -1.
     */
    suspend fun reconcileActivityEvents(sinceTimestamp: Long): Int {
        val dao = activityEventDao ?: return 0
        val remote = FirebaseManager.fetchActivityEvents(sinceTimestamp) ?: return -1
        val local = (dao.getEventsSince(sinceTimestamp).firstOrNull() ?: emptyList()).filter { it.source == "app" }
        val localIds = local.map { SyncIds.activityEventId(it.timestamp, it.type, it.description) }.toHashSet()
        val remoteIds = HashSet<String>()
        var changes = 0
        for (doc in remote) {
            remoteIds.add(doc.id)
            if (doc.id !in localIds) {
                dao.insert(doc.item.copy(id = 0, source = "app"))
                changes++
            }
        }
        for (event in local) {
            if (SyncIds.activityEventId(event.timestamp, event.type, event.description) !in remoteIds) {
                FirebaseManager.syncActivityEvent(event)
            }
        }
        return changes
    }

    fun getTodayActivityEvents(startOfDay: Long, endOfDay: Long): kotlinx.coroutines.flow.Flow<List<com.example.data.local.ActivityEvent>> {
        return activityEventDao?.getTodayEvents(startOfDay, endOfDay) ?: kotlinx.coroutines.flow.flowOf(emptyList())
    }

    fun getAllActivityEvents(): kotlinx.coroutines.flow.Flow<List<com.example.data.local.ActivityEvent>> {
        return activityEventDao?.getAllEvents() ?: kotlinx.coroutines.flow.flowOf(emptyList())
    }

    fun observeHealthExerciseSessions(fromMillis: Long, toMillis: Long): kotlinx.coroutines.flow.Flow<List<com.example.data.local.HealthExerciseSession>> = healthExerciseSessionDao?.observeBetween(fromMillis, toMillis) ?: kotlinx.coroutines.flow.flowOf(emptyList())
    suspend fun upsertHealthExerciseSessions(sessions: List<com.example.data.local.HealthExerciseSession>) { healthExerciseSessionDao?.upsertAll(sessions) }
    suspend fun deleteHealthExerciseSessionsBetween(fromMillis: Long, toMillis: Long) { healthExerciseSessionDao?.deleteBetween(fromMillis, toMillis) }

    suspend fun deleteAccount(): DeleteAccountResult {
        return FirebaseManager.deleteAccount()
    }

    /** Cloud writes run here so saving a metric never waits for (or fails because of) the network. */
    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun syncDataOnLogin() {
        FirebaseManager.pullDataOnLogin(userDao, metricsDao, savedDietChartDao, savedWorkoutDao, savedChatDao, medicalRecordDao, workoutProgramDao)
    }

    private fun resolveApiKeys(): List<String> {
        val youtubeKey = try { BuildConfig.YOUTUBE_API_KEY } catch (e: Throwable) { null }
        fun isValidKey(key: String?): Boolean {
            if (key.isNullOrBlank()) return false
            val trimmed = key.trim()
            if (trimmed.startsWith("MY_GEMINI_API_KEY") || trimmed == "default" || trimmed.length < 10) return false
            if (!youtubeKey.isNullOrBlank() && trimmed == youtubeKey.trim()) return false
            return true
        }

        val apiKeys = mutableListOf<String>()

        // 1. Key 3 first (user priority)
        try {
            val key3 = BuildConfig.GEMINI_API_KEY_3
            if (isValidKey(key3) && !apiKeys.contains(key3)) apiKeys.add(key3)
        } catch (e: Throwable) { /* Ignored */ }

        // 2. Key 2 second
        try {
            val key2 = BuildConfig.GEMINI_API_KEY_2
            if (isValidKey(key2) && !apiKeys.contains(key2)) apiKeys.add(key2)
        } catch (e: Throwable) { /* Ignored */ }

        // 3. Key 1 third
        try {
            val key1 = BuildConfig.GEMINI_API_KEY
            if (isValidKey(key1) && !apiKeys.contains(key1)) apiKeys.add(key1)
        } catch (e: Throwable) { /* Ignored */ }

        // 4. Any other fields dynamically in BuildConfig that look like Gemini API keys
        try {
            for (field in BuildConfig::class.java.fields) {
                if (field.type == String::class.java && field.name.contains("GEMINI") && !field.name.contains("YOUTUBE")) {
                    val value = field.get(null) as? String
                    if (isValidKey(value) && value != null && !apiKeys.contains(value)) {
                        apiKeys.add(value)
                    }
                }
            }
        } catch (e: Throwable) { /* Ignored */ }

        // 5. Check environment variables as a direct fallback
        try {
            val env3 = System.getenv("GEMINI_API_KEY_3")
            if (isValidKey(env3) && !apiKeys.contains(env3)) apiKeys.add(env3)
            val env2 = System.getenv("GEMINI_API_KEY_2")
            if (isValidKey(env2) && !apiKeys.contains(env2)) apiKeys.add(env2)
            val env1 = System.getenv("GEMINI_API_KEY")
            if (isValidKey(env1) && !apiKeys.contains(env1)) apiKeys.add(env1)
        } catch (e: Throwable) { /* Ignored */ }

        return apiKeys
    }

    private val candidateModels = listOf(
        "gemini-3.1-flash-lite-preview",
        "gemini-flash-lite-latest",
        "gemini-3.5-flash-lite",
        "gemini-flash-latest",
        "gemini-3.5-flash",
        "gemini-3.1-pro-preview"
    )

    private suspend fun executeGeminiCallWithBackoff(
        request: GenerateContentRequest,
        maxRetries: Int = 2,
        model: String? = null
    ): GenerateContentResponse {
        val apiKeys = resolveApiKeys()

        if (apiKeys.isEmpty()) {
            throw Exception("API Key is missing or invalid. Please configure GEMINI_API_KEY in the Secrets panel.")
        }

        val modelsToTry = if (!model.isNullOrBlank()) {
            listOf(model) + candidateModels.filter { it != model }
        } else {
            candidateModels
        }

        var currentDelay = 1000L
        var lastException: Exception? = null

        for (attempt in 0..maxRetries) {
            for (currModel in modelsToTry) {
                for (apiKey in apiKeys) {
                    try {
                        return RetrofitClient.service.generateContent(currModel, apiKey, request)
                    } catch (e: HttpException) {
                        val code = e.code()
                        if (code == 429 || code == 403 || code == 404 || code == 503 || code == 400) {
                            lastException = e
                            continue // try next key or model
                        }
                        throw e
                    } catch (e: Exception) {
                        lastException = e
                        continue
                    }
                }
            }
            if (attempt < maxRetries) {
                kotlinx.coroutines.delay(currentDelay)
                currentDelay *= 2
            }
        }
        throw lastException ?: Exception("AI service temporarily unavailable. Please try again.")
    }

    private fun streamGeminiCall(request: GenerateContentRequest): kotlinx.coroutines.flow.Flow<String> = kotlinx.coroutines.flow.flow {
        val apiKeys = resolveApiKeys()
        if (apiKeys.isEmpty()) throw Exception("API Key is missing or invalid.")
        var lastError: Exception? = null
        for (currModel in candidateModels) {
            for (apiKey in apiKeys) {
                try {
                    val responseBody = RetrofitClient.service.streamGenerateContent(model = currModel, apiKey = apiKey, request = request)
                    responseBody.source().use { source ->
                        while (true) {
                            val line = source.readUtf8Line() ?: break
                            if (line.startsWith("data: ")) {
                                val jsonPart = line.removePrefix("data: ").trim()
                                if (jsonPart.isEmpty()) continue
                                try {
                                    val adapter = RetrofitClient.moshi.adapter(GenerateContentResponse::class.java)
                                    val parsed = adapter.fromJson(jsonPart)
                                    val textChunk = parsed?.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text
                                    if (!textChunk.isNullOrEmpty()) {
                                        emit(textChunk)
                                    }
                                } catch (e: Exception) {
                                    // skip a malformed/partial chunk, keep reading
                                }
                            }
                        }
                    }
                    return@flow
                } catch (e: Exception) {
                    lastError = e
                    continue
                }
            }
        }
        if (lastError != null) throw lastError
    }.flowOn(Dispatchers.IO)

    fun getFoodChatResponseStream(chatHistory: List<ChatMessage>): kotlinx.coroutines.flow.Flow<String> {
        val systemInstruction = """
            You are KardIQ's food-logging assistant for users in Bangladesh. Your job is to have a short, natural conversation to figure out exactly what the user ate, then log it.

            Language handling:
            - The user may write in English, in Bangla script, or in phonetic Bangla typed with English letters (e.g. "ami duita ruti r ek bati dal khaisi"). Understand all three naturally, the way a Bangladeshi person reading a text message would. Never ask the user to "please use English" or explain that you detected Banglish -- just understand it and respond warmly in the same style/language they used.
            - Respond primarily in English unless the user writes in Bangla or Banglish, in which case you may reply in Bangla script.

            Conversation flow:
            - If the user's description is missing an important detail you need for a reasonable calorie/macro estimate (roughly how much, e.g. "a plate of rice" with no sense of portion, or an ambiguous dish name), ask ONE short, natural clarifying question at a time. Do not interrogate -- one question, then log using reasonable defaults if they don't give a precise answer.
            - Once you have enough information (this usually only takes 1-2 exchanges), respond with a brief, friendly confirmation sentence, then on a new line write exactly:
            READY_TO_LOG
            followed immediately by a single raw JSON object (no markdown, no code fences) with these exact keys:
            "name" (string), "category" (string), "calories" (integer), "carbs" (number, grams), "protein" (number, grams), "fat" (number, grams), "sodium" (number, milligrams), "sugar" (number, grams), "fiber" (number, grams), "description" (string), "mealType" (string, one of "Breakfast", "Lunch", "Dinner", "Snack" -- infer from context or time of day if not stated).
            - Only emit READY_TO_LOG once, when you are done -- not while still asking clarifying questions.
        """.trimIndent()

        val foodNonBlank = chatHistory.filter { it.text.isNotBlank() }
        val foodSanitized = if (foodNonBlank.isNotEmpty() && !foodNonBlank.first().isUser) foodNonBlank.drop(1) else foodNonBlank
        val foodFinalHistory = foodSanitized.ifEmpty { foodNonBlank }.ifEmpty { listOf(ChatMessage("Hello", true)) }

        val apiContents = foodFinalHistory.map { msg ->
            Content(
                role = if (msg.isUser) "user" else "model",
                parts = listOf(Part(text = msg.text))
            )
        }

        val request = GenerateContentRequest(
            contents = apiContents,
            systemInstruction = Content(parts = listOf(Part(text = systemInstruction)))
        )

        return streamGeminiCall(request)
    }

    val userProfile = userDao.getUserProfile()
    
    fun getMetricsForDate(date: String) = metricsDao.getMetricsForDate(date)

    fun getMetricsHistory(startDate: String) = metricsDao.getMetricsHistory(startDate)

    fun getMetricsHistoryRange(startDate: String, endDate: String) = metricsDao.getMetricsHistoryRange(startDate, endDate)

    suspend fun saveUserProfile(profile: UserProfile, stampTime: Boolean = true) {
        val existing = userDao.getUserProfile().firstOrNull()
        val changed = existing == null || existing.copy(updatedAt = 0L) != profile.copy(updatedAt = 0L)
        val stamped = if (stampTime && changed) {
            profile.copy(updatedAt = System.currentTimeMillis())
        } else if (stampTime) {
            profile.copy(updatedAt = existing?.updatedAt ?: profile.updatedAt)
        } else {
            profile
        }
        val profileToSave = if (stamped.friendCode.isBlank()) {
            val user = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
            val claimedCode = if (user != null) FirebaseManager.claimFriendCode(user.uid) else null
            if (claimedCode != null) stamped.copy(friendCode = claimedCode) else stamped
        } else {
            stamped
        }
        userDao.insertProfile(profileToSave)
        if (changed || existing == null) {
            try {
                val mergedProfile = FirebaseManager.syncProfileMerged(profileToSave)
                if (mergedProfile != null && mergedProfile != profileToSave) userDao.insertProfile(mergedProfile)
                FirebaseManager.syncPublicProfile(
                    name = profileToSave.name,
                    currentStreak = profileToSave.currentStreak,
                    points = profileToSave.points,
                    badges = profileToSave.badges,
                    friendCode = profileToSave.friendCode,
                    leaderboardVisible = profileToSave.showOnLeaderboard
                )
                // Share my daily progress: off removes the shared copy at once, on publishes today's progress again
                when (com.example.data.social.SocialPrivacy.progressChange(existing?.shareProgressWithFriends, profileToSave.shareProgressWithFriends)) {
                    com.example.data.social.SocialPrivacy.ProgressChange.REMOVE -> FirebaseManager.deleteFriendStats()
                    com.example.data.social.SocialPrivacy.ProgressChange.PUBLISH ->
                        metricsDao.getMetricsForDate(java.time.LocalDate.now().toString()).firstOrNull()?.let { FirebaseManager.syncFriendStats(it, profileToSave) }
                    com.example.data.social.SocialPrivacy.ProgressChange.NONE -> Unit
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
    
    suspend fun saveMetrics(metric: DailyMetric, stampTime: Boolean = true) {
        val existing = metricsDao.getMetricsForDate(metric.date).firstOrNull()
        val changed = existing == null || existing.copy(updatedAt = 0L) != metric.copy(updatedAt = 0L)
        val toSave = if (stampTime && changed) {
            metric.copy(updatedAt = System.currentTimeMillis())
        } else {
            metric.copy(updatedAt = if (stampTime) (existing?.updatedAt ?: metric.updatedAt) else metric.updatedAt)
        }
        metricsDao.insertMetrics(toSave)
        if (changed || existing == null) {
            val passiveOnly = existing != null && UploadPolicy.isPassiveOnlyChange(existing, toSave)
            scheduleMetricUpload(toSave.date, passiveOnly)
        }
    }

    private val lastCloudWriteAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val pendingUploads = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Job>()

    /**
     * Walking updates (steps, distance, active calories, heart rate) are uploaded at most every 30 minutes;
     * the newest values go out when the wait is over. Anything the user enters is uploaded straight away.
     * If the app is closed while an upload is waiting, the next app open (or "Sync now") sends it.
     */
    private fun scheduleMetricUpload(date: String, passiveOnly: Boolean) {
        if (!passiveOnly) {
            pendingUploads.remove(date)?.cancel()
            syncScope.launch { uploadMetricNow(date) }
            return
        }
        val wait = UploadPolicy.delayUntilNextWrite(System.currentTimeMillis(), lastCloudWriteAt[date] ?: 0L)
        if (wait == 0L) {
            pendingUploads.remove(date)?.cancel()
            syncScope.launch { uploadMetricNow(date) }
        } else if (pendingUploads[date]?.isActive != true) {
            pendingUploads[date] = syncScope.launch {
                kotlinx.coroutines.delay(wait)
                pendingUploads.remove(date)
                uploadMetricNow(date)
            }
        }
    }

    /** Uploads the CURRENT local row of [date] (read-merge-write) and takes back what the cloud added. */
    private suspend fun uploadMetricNow(date: String) {
        try {
            val row = metricsDao.getMetricsForDate(date).firstOrNull() ?: return
            lastCloudWriteAt[date] = System.currentTimeMillis()
            // Read-merge-write in the cloud: another phone's higher counters / newer readings are kept,
            // and whatever it holds that this phone lacks comes straight back into the local row.
            val merged = FirebaseManager.syncMetricMerged(row)
            if (merged != null) applyRemoteMetric(merged)
            val currentProfile = userDao.getUserProfile().firstOrNull()
            if (currentProfile != null && currentProfile.shareProgressWithFriends && date == java.time.LocalDate.now().toString()) {
                FirebaseManager.syncFriendStats(row, currentProfile)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /**
     * Two-way catch-up of the profile: the most recently saved profile wins (points and badges only grow).
     * Returns true when the cloud was reachable.
     */
    suspend fun reconcileProfile(): Boolean {
        if (com.google.firebase.auth.FirebaseAuth.getInstance().currentUser == null) return false
        val remote = FirebaseManager.fetchProfile()
        val local = userDao.getUserProfile().firstOrNull()
        if (remote == null) {
            // nothing in the cloud yet (or offline): push ours if we have one
            if (local != null) return FirebaseManager.syncProfileMerged(local) != null
            return false
        }
        val merged = if (local == null) remote else ProfileMerger.merge(local, remote)
        if (local == null || merged != local) userDao.insertProfile(merged)
        if (local != null && merged != remote) FirebaseManager.syncProfileMerged(merged)
        return true
    }

    /** Merges a profile from a Drive backup into the current one instead of overwriting it. */
    suspend fun mergeBackupProfile(backup: UserProfile) {
        val local = userDao.getUserProfile().firstOrNull()
        if (local == null) {
            saveUserProfile(backup, stampTime = false)
            return
        }
        val merged = ProfileMerger.merge(local, backup)
        if (merged != local) saveUserProfile(merged, stampTime = false)
    }

    /**
     * Applies one synced collection both ways: items another phone added or changed come in, items another
     * phone deleted (tombstones) are removed here, items only this phone has are uploaded. Returns the number of
     * local changes, or -1 when the cloud could not be read.
     */
    private suspend fun <T : Any> reconcileOne(
        collection: String,
        clazz: Class<T>,
        windowField: String?,
        windowStart: String?,
        locals: List<T>,
        cloudIdOf: (T) -> String,
        sameContent: (T, T) -> Boolean,
        upsertLocal: suspend (String, T) -> Unit,
        deleteLocal: suspend (T) -> Unit,
        pushRemote: suspend (T) -> Unit
    ): Int {
        val pull = FirebaseManager.fetchCollection(collection, clazz, windowField, windowStart) ?: return -1
        val localById = locals.filter { cloudIdOf(it).isNotBlank() }.associateBy(cloudIdOf)
        val plan = CollectionReconciler.plan(localById.keys, pull.live.map { it.id }.toSet(), pull.deletedIds)
        var changes = 0
        for (doc in pull.live) {
            val local = localById[doc.id]
            if (local == null || !sameContent(local, doc.item)) {
                upsertLocal(doc.id, doc.item)
                changes++
            }
        }
        for (id in plan.deleteLocalIds) {
            localById[id]?.let {
                deleteLocal(it)
                changes++
            }
        }
        for (id in plan.pushIds) {
            localById[id]?.let { pushRemote(it) }
        }
        return changes
    }

    /**
     * Two-way sync of food logs, saved diet charts, saved workouts, workout programs, saved chats and medical
     * records. [foodLogDays] limits the food log window unless [fullHistory] is true (new phone).
     * Returns the number of local changes, or -1 when nothing could be read.
     */
    suspend fun reconcileCollections(fullHistory: Boolean, foodLogDays: Int): Int {
        if (com.google.firebase.auth.FirebaseAuth.getInstance().currentUser == null) return -1
        val start = if (fullHistory) null else java.time.LocalDate.now().minusDays((foodLogDays - 1).toLong()).toString()
        var total = 0
        var anyOk = false
        fun count(n: Int) {
            if (n >= 0) {
                anyOk = true
                total += n
            }
        }

        val foodAll = metricsDao.getAllFoodLogsUnbounded().firstOrNull() ?: emptyList()
        val foodLocals = if (start == null) foodAll else foodAll.filter { it.date >= start }
        count(reconcileOne(
            "diet_logs", com.example.data.local.FoodLog::class.java, if (start == null) null else "date", start,
            foodLocals, { it.cloudId }, { a, b -> a.copy(id = 0) == b.copy(id = 0) },
            { id, item -> metricsDao.insertFoodLog(item.copy(id = 0, cloudId = id)) },
            { metricsDao.deleteFoodLog(it) },
            { FirebaseManager.syncFoodLog(it) }
        ))

        count(reconcileOne(
            "saved_diet_charts", com.example.data.local.SavedDietChart::class.java, null, null,
            savedDietChartDao.getAllSavedCharts().firstOrNull() ?: emptyList(), { it.cloudId },
            { a, b -> a.copy(id = 0) == b.copy(id = 0) },
            { id, item -> savedDietChartDao.insertChart(item.copy(id = 0, cloudId = id)) },
            { savedDietChartDao.deleteChart(it) },
            { FirebaseManager.syncSavedDietChart(it) }
        ))

        count(reconcileOne(
            "saved_workouts", com.example.data.local.SavedWorkout::class.java, null, null,
            savedWorkoutDao.getAllSavedWorkouts().firstOrNull() ?: emptyList(), { it.cloudId }, { a, b -> a == b },
            { id, item -> savedWorkoutDao.insertWorkout(item.copy(cloudId = id)) },
            { savedWorkoutDao.deleteWorkout(it) },
            { FirebaseManager.syncSavedWorkout(it) }
        ))

        count(reconcileOne(
            "saved_chats", com.example.data.local.SavedChat::class.java, null, null,
            savedChatDao.getAllSavedChats().firstOrNull() ?: emptyList(), { it.cloudId }, { a, b -> a == b },
            { id, item -> savedChatDao.insertChat(item.copy(cloudId = id)) },
            { savedChatDao.deleteChat(it) },
            { FirebaseManager.syncSavedChat(it) }
        ))

        medicalRecordDao?.let { dao ->
            count(reconcileOne(
                "medical_records", com.example.data.local.MedicalRecord::class.java, null, null,
                dao.getAllMedicalRecords().firstOrNull() ?: emptyList(), { it.cloudId }, { a, b -> a == b },
                { id, item -> dao.insertMedicalRecord(item.copy(cloudId = id)) },
                { dao.deleteMedicalRecord(it) },
                { FirebaseManager.syncMedicalRecord(it) }
            ))
        }

        workoutProgramDao?.let { dao ->
            count(reconcileOne(
                "workout_programs", com.example.data.local.WorkoutProgram::class.java, null, null,
                dao.getAllOnce(), { it.cloudId }, { a, b -> a == b },
                { id, item -> dao.upsert(item.copy(cloudId = id)) },
                { dao.delete(it.cloudId) },
                { FirebaseManager.syncWorkoutProgram(it) }
            ))
        }
        return if (anyOk) total else -1
    }

    /**
     * Merges one cloud row into the phone's row (counters keep the higher value, readings the newest
     * non-empty one). Never writes back to the cloud, so it cannot start a ping-pong. Returns true when
     * the local row changed.
     */
    suspend fun applyRemoteMetric(remote: DailyMetric): Boolean {
        if (remote.date.isBlank()) return false
        val local = metricsDao.getMetricsForDate(remote.date).firstOrNull()
        val merged = if (local == null) remote else MetricMerger.merge(local, remote)
        if (local != null && merged == local) return false
        if (local == null && MetricReconciler.isEmpty(remote)) return false
        metricsDao.insertMetrics(merged)
        return true
    }

    /**
     * Two-way catch-up with the cloud for the last [daysBack] days (all history when null):
     * pulls rows that are newer or higher in the cloud and pushes what the cloud lacks.
     */
    suspend fun reconcileMetrics(daysBack: Int?): ReconcileResult {
        val start = daysBack?.let { java.time.LocalDate.now().minusDays((it - 1).toLong()).toString() }
        val remotes = FirebaseManager.fetchMetrics(start) ?: return ReconcileResult(0, 0, false)
        val locals = (if (start == null) metricsDao.getAllMetrics() else metricsDao.getMetricsHistory(start)).firstOrNull()
            ?: emptyList()
        val plan = MetricReconciler.plan(locals, remotes)
        var pulled = 0
        for (remote in plan.applyFromRemote) {
            if (applyRemoteMetric(remote)) pulled++
        }
        var pushed = 0
        for (date in plan.pushDates) {
            val local = metricsDao.getMetricsForDate(date).firstOrNull() ?: continue
            val merged = FirebaseManager.syncMetricMerged(local)
            if (merged != null) {
                pushed++
                applyRemoteMetric(merged)
            }
        }
        return ReconcileResult(pulled, pushed, true)
    }

    /** Live feed of the cloud's rows from the last [daysBack] days (a second phone's changes). */
    fun observeRemoteMetrics(daysBack: Int): kotlinx.coroutines.flow.Flow<List<DailyMetric>> {
        val start = java.time.LocalDate.now().minusDays((daysBack - 1).toLong()).toString()
        return FirebaseManager.observeMetrics(start)
    }

    suspend fun awardChallengeBonus(points: Int, badgeId: String) {
        val profile = userDao.getUserProfile().firstOrNull() ?: return
        val badges = profile.badges.split(",").filter { it.isNotBlank() }.toMutableList()
        if (!badges.contains(badgeId)) badges.add(badgeId)
        val updated = profile.copy(points = profile.points + points, badges = badges.joinToString(","))
        saveUserProfile(updated)
    }
    
    suspend fun checkAndAwardBadges(metric: DailyMetric) {
        val profile = userDao.getUserProfile().firstOrNull() ?: return
        
        var pointsToAdd = 0
        var newStreak = profile.currentStreak
        val currentBadges = profile.badges.split(",").filter { it.isNotBlank() }.toMutableSet()
        
        // Streak logic
        val isNewDay = profile.lastActiveDate != metric.date
        if (isNewDay) {
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            try {
                val lastDate = sdf.parse(profile.lastActiveDate)
                val currentDate = sdf.parse(metric.date)
                if (lastDate != null && currentDate != null) {
                    val diff = (currentDate.time - lastDate.time) / (1000 * 60 * 60 * 24)
                    if (diff == 1L) {
                        newStreak += 1
                    } else if (diff > 1L) {
                        newStreak = 1
                    }
                } else {
                    newStreak = 1
                }
            } catch (e: Exception) {
                newStreak = 1
            }
        }
        
        // award(): grants a badge exactly once and adds its points, keyed off com.example.data.model.ALL_BADGES.
        fun award(id: String, points: Int) {
            if (!currentBadges.contains(id)) {
                currentBadges.add(id)
                pointsToAdd += points
                com.example.data.repository.FirebaseManager.postActivityEvent("badge_earned", "Earned a new badge!")
            }
        }

        if (metric.waterLiters >= profile.dailyWaterLimitLiters) award("Hydration Hero", 50)
        if (metric.steps >= 10000) award("10k Steps Master", 100)
        if (newStreak >= 3) award("Consistency Starter", 20)

        // --- Steps & distance ---
        if (metric.steps > 0) award("First Steps", 10)
        if (metric.steps >= 5000) award("5K Strider", 30)
        if (metric.steps >= 15000) award("15K Steps Champion", 150)
        if (metric.steps >= 20000) award("20K Steps Legend", 250)
        if (metric.distanceMeters >= 5000f) award("Distance Walker", 60)
        if (metric.distanceMeters >= 10000f) award("Marathon Mover", 150)
        if (metric.distanceMeters >= 21000f) award("Half Marathon Hero", 300)

        // --- Hydration ---
        if (metric.waterLiters >= 1.0f) award("Water Sipper", 15)
        if (profile.dailyWaterLimitLiters > 0f && metric.waterLiters >= profile.dailyWaterLimitLiters / 2f) award("Halfway Hydrated", 25)
        if (profile.dailyWaterLimitLiters > 0f && metric.waterLiters >= profile.dailyWaterLimitLiters * 2f) award("Double Hydration", 70)

        // --- Sleep ---
        if (metric.sleepHours >= 7f) award("Power Rest", 40)
        if (metric.sleepHours >= 8f) award("Well Rested", 60)
        if (metric.sleepHours >= 9f) award("Deep Sleeper", 90)

        // --- Heart & vitals ---
        if (metric.restingHeartRate > 0) award("Heart Check-In", 15)
        if (metric.restingHeartRate in 40..70) award("Steady Heart", 80)
        if (metric.heartRate >= 140 || metric.heartRateMax >= 140) award("Cardio Zone", 70)
        if (metric.heartRateVariability > 0f) award("HRV Tracker", 20)
        if (metric.oxygenSaturation >= 95f) award("Oxygen Ace", 50)
        if (metric.respiratoryRate > 0f) award("Breath Aware", 15)
        if (metric.skinTemperatureCelsius > 0f) award("Temperature Check", 10)

        // --- Workouts ---
        if (metric.exerciseMinutes >= 30) award("Workout Warrior", 60)
        if (metric.exerciseMinutes >= 60) award("Iron Will", 100)
        if (metric.exerciseMinutes >= 90) award("Endurance Elite", 180)
        if (metric.activeCaloriesBurned >= 500) award("Calorie Crusher", 100)
        if (metric.activeCaloriesBurned >= 300) award("Fat Burner", 60)

        // --- Mindfulness ---
        if (metric.mindfulnessMinutes >= 1) award("Mindful Minute", 10)
        if (metric.mindfulnessMinutes >= 10) award("Calm Mind", 50)
        if (metric.mindfulnessMinutes >= 20) award("Zen Master", 90)

        // --- Nutrition ---
        if (metric.proteinG >= 100f) award("Protein Powerhouse", 60)
        if (metric.carbsG > 0f && metric.proteinG > 0f && metric.fatG > 0f) award("Balanced Plate", 50)
        if (metric.proteinG >= 120f && metric.carbsG >= 150f && metric.fatG >= 50f) award("Macro Master", 150)
        if (metric.caloriesConsumed > 0 && profile.dailyCalorieLimit > 0 && metric.caloriesConsumed <= profile.dailyCalorieLimit) award("Calorie Conscious", 80)
        if (metric.externalNutritionCalories > 0) award("Mindful Eater", 20)

        // --- Body & metrics logging ---
        if (metric.weightKg > 0f) award("Weigh-In Warrior", 15)
        val glucoseReadings = listOf(
            metric.bloodGlucoseMorning, metric.bloodGlucoseNight,
            metric.bloodGlucoseBeforeBreakfast, metric.bloodGlucoseAfterBreakfast,
            metric.bloodGlucoseBeforeLunch, metric.bloodGlucoseAfterLunch,
            metric.bloodGlucoseBeforeDinner, metric.bloodGlucoseAfterDinner
        )
        if (glucoseReadings.any { it > 0f }) award("Glucose Guardian", 20)
        if (profile.bloodGlucoseTargetMax > 0f) {
            val inRange = glucoseReadings.any { it > 0f && it in profile.bloodGlucoseTargetMin..profile.bloodGlucoseTargetMax }
            if (inRange) award("In-Range Champion", 90)
        }
        if (metric.bloodPressure.isNotBlank()) {
            award("BP Tracker", 20)
            try {
                val parts = metric.bloodPressure.split("/")
                val systolic = parts.getOrNull(0)?.trim()?.toIntOrNull()
                val diastolic = parts.getOrNull(1)?.trim()?.toIntOrNull()
                if (systolic != null && diastolic != null && systolic <= 120 && diastolic <= 80) {
                    award("Healthy Pressure", 90)
                }
            } catch (e: Exception) {
                // Unparsable blood pressure format; skip the "Healthy Pressure" check for this entry.
            }
        }

        // --- Streaks ---
        if (newStreak >= 7) award("Week Warrior", 100)
        if (newStreak >= 14) award("Fortnight Fighter", 150)
        if (newStreak >= 30) award("Monthly Master", 300)
        if (newStreak >= 90) award("Quarter Champion", 500)
        if (newStreak >= 100) award("Century Streak", 600)
        if (newStreak >= 180) award("Half-Year Hero", 800)
        if (newStreak >= 365) award("Year-Long Legend", 1000)

        // --- Combo / all-rounder ---
        if (profile.stepGoal > 0 && metric.steps >= profile.stepGoal &&
            profile.dailyWaterLimitLiters > 0f && metric.waterLiters >= profile.dailyWaterLimitLiters &&
            profile.sleepGoalHours > 0f && metric.sleepHours >= profile.sleepGoalHours
        ) {
            award("Triple Threat", 200)
        }
        if (metric.steps > 0 && metric.waterLiters > 0f && metric.sleepHours > 0f &&
            metric.weightKg > 0f && metric.exerciseMinutes > 0
        ) {
            award("Full Log Day", 120)
        }
        val loggedMetricCount = listOf(
            metric.steps > 0, metric.waterLiters > 0f, metric.sleepHours > 0f,
            metric.weightKg > 0f, metric.exerciseMinutes > 0, metric.mindfulnessMinutes > 0,
            metric.heartRate > 0, metric.bloodPressure.isNotBlank()
        ).count { it }
        if (loggedMetricCount >= 5) award("Data Devotee", 100)
        if (metric.exerciseMinutes >= 30 && metric.mindfulnessMinutes >= 10) award("Two Birds", 100)
        if (metric.bloodPressure.isNotBlank() && metric.respiratoryRate > 0f && metric.oxygenSaturation > 0f) {
            award("Vitals Check", 90)
        }

        // --- Points milestones (checked against the running total including everything awarded above) ---
        val runningPoints = profile.points + pointsToAdd
        if (runningPoints >= 500) award("Point Collector", 0)
        if (runningPoints >= 1000) award("Point Master", 0)
        if (runningPoints >= 2500) award("Point Legend", 0)

        if (pointsToAdd > 0 || isNewDay) {
            val updatedProfile = profile.copy(
                points = profile.points + pointsToAdd,
                badges = currentBadges.joinToString(","),
                currentStreak = newStreak,
                lastActiveDate = metric.date
            )
            userDao.updateProfile(updatedProfile)
        }
    }

    fun getFoodLogsForDate(date: String) = metricsDao.getFoodLogsForDate(date)

    fun getRecentFoodLogs() = metricsDao.getRecentFoodLogs()

    suspend fun checkChronicDeficiency(logs: List<com.example.data.local.FoodLog>, profile: com.example.data.local.UserProfile): String? = withContext(Dispatchers.IO) {
        if (logs.size < 5) return@withContext null // Need some data
        
        val logsText = logs.take(21).joinToString("\n") { "${it.date}: ${it.name} - ${it.calories} kcal (${it.description})" }
        val systemInstruction = """
            You are an AI nutritionist evaluating a user for chronic macro-nutrient deficiencies based on their 7-day food log and profile.
            Profile: ${profile.age} years old, ${profile.weightKg}kg, ${profile.heightCm}cm, Gender: ${profile.gender}, Goals: ${profile.healthGoals}.
            Evaluate if there is a SEVERE, CHRONIC deficiency in Protein, Carbs, or Fats.
            If there is a severe deficiency, reply with ONLY a short 1-sentence alert message (e.g., "You have a chronic protein deficiency, consider adding eggs or lentils."). 
            If there is NO severe deficiency, reply exactly with "NONE".
        """.trimIndent() + "\n\n" + DeshiFoodRules.SHORT
        
        val request = GenerateContentRequest(
            contents = listOf(Content(parts = listOf(Part(text = "Food Logs:\n$logsText")))),
            systemInstruction = Content(parts = listOf(Part(text = systemInstruction)))
        )
        try {
            val response = executeGeminiCallWithBackoff(request)
            val text = response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text?.trim() ?: "NONE"
            val resultText = if (text.uppercase() == "NONE" || text.isEmpty()) null else text
            resultText?.let { MedicalNotes.appendDoctorNote(it) }
        } catch (e: Exception) {
            null
        }
    }

    suspend fun generateGlucoseGuidance(
        profile: com.example.data.local.UserProfile,
        metrics: List<com.example.data.local.DailyMetric>
    ): String = withContext(Dispatchers.IO) {
        val glucoseReadings = metrics.flatMap { m ->
            listOfNotNull(
                m.bloodGlucoseMorning.takeIf { it > 0 },
                m.bloodGlucoseNight.takeIf { it > 0 },
                m.bloodGlucoseBeforeBreakfast.takeIf { it > 0 },
                m.bloodGlucoseAfterBreakfast.takeIf { it > 0 },
                m.bloodGlucoseBeforeLunch.takeIf { it > 0 },
                m.bloodGlucoseAfterLunch.takeIf { it > 0 },
                m.bloodGlucoseBeforeDinner.takeIf { it > 0 },
                m.bloodGlucoseAfterDinner.takeIf { it > 0 }
            )
        }
        if (glucoseReadings.isEmpty()) return@withContext "Log a few blood glucose readings first so suggestions can be based on your actual data."

        val metricsText = metrics.take(7).joinToString("\n") { m ->
            "${m.date}: bgBeforeBreakfast=${m.bloodGlucoseBeforeBreakfast}, bgAfterBreakfast=${m.bloodGlucoseAfterBreakfast}, bgBeforeLunch=${m.bloodGlucoseBeforeLunch}, bgAfterLunch=${m.bloodGlucoseAfterLunch}, bgBeforeDinner=${m.bloodGlucoseBeforeDinner}, bgAfterDinner=${m.bloodGlucoseAfterDinner}, steps=${m.steps}, sleepHours=${m.sleepHours}, weightKg=${m.weightKg}, bloodPressure=${m.bloodPressure}, waterLiters=${m.waterLiters}, caloriesConsumed=${m.caloriesConsumed}, carbsG=${m.carbsG}, proteinG=${m.proteinG}, fatG=${m.fatG}, exerciseMinutes=${m.exerciseMinutes}"
        }
        val targetRangeText = if (profile.bloodGlucoseTargetMin > 0f && profile.bloodGlucoseTargetMax > 0f) {
            "User's target range: ${profile.bloodGlucoseTargetMin}-${profile.bloodGlucoseTargetMax} mmol/L (${Math.round(profile.bloodGlucoseTargetMin * 18.0182f)}-${Math.round(profile.bloodGlucoseTargetMax * 18.0182f)} mg/dL)."
        } else {
            "User has not set a target range."
        }

        val systemInstruction = """
            You are a wellness assistant. Based on the user's last 7 days of health metrics below (blood glucose readings, steps, sleep, weight, blood pressure, water, calories, macros, exercise minutes), suggest 3-5 SHORT, actionable, general lifestyle changes that could help lower or better manage blood glucose.
            Profile: ${profile.age} years old, ${profile.gender}, activity level: ${profile.activityLevel}. $targetRangeText
            All blood glucose values in the data (bg...) are in mmol/L. The user's preferred unit is ${if (profile.glucoseUnitMgdl) "mg/dL" else "mmol/L"}; whenever you mention a glucose number, write it in that unit (mg/dL = mmol/L x 18.0182).
            STRICT RULES — non-negotiable:
            - NEVER name a specific disease, diagnosis, or medical condition (e.g. do not say "diabetes").
            - NEVER claim certainty about the user's health status or guarantee a result.
            - Frame every suggestion as general wellness/lifestyle awareness only, never medical advice or a treatment plan.
            - Base suggestions only on patterns actually visible in the data provided (e.g. low exercise minutes, high evening readings, low water intake) — do not invent patterns that aren't there.
            - Format as a short markdown bullet list, one suggestion per bullet, each 1 sentence.
        """.trimIndent() + "\n\n" + DeshiFoodRules.SHORT

        val request = GenerateContentRequest(
            contents = listOf(Content(parts = listOf(Part(text = "7-Day Metrics (blood glucose values are in mmol/L):\n$metricsText")))),
            systemInstruction = Content(parts = listOf(Part(text = systemInstruction)))
        )
        try {
            val response = executeGeminiCallWithBackoff(request)
            val text = response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text?.trim()
                ?: "Could not generate suggestions right now. Please try again later."
            MedicalNotes.appendDoctorNote(text, force = true)
        } catch (e: Exception) {
            "Could not generate suggestions right now. Please try again later."
        }
    }

    suspend fun generateHealthInsight(
        profile: com.example.data.local.UserProfile,
        metrics: List<com.example.data.local.DailyMetric>,
        foodLogs: List<com.example.data.local.FoodLog>
    ): String = withContext(Dispatchers.IO) {
        if (metrics.isEmpty()) return@withContext "Keep logging your health data daily to unlock personalized wellness insights."

        val metricsText = metrics.take(7).joinToString("\n") { m ->
            "${m.date}: steps=${m.steps}, sleepHours=${m.sleepHours}, restingHR=${m.restingHeartRate}, weightKg=${m.weightKg}, waterLiters=${m.waterLiters}/${profile.dailyWaterLimitLiters}, caloriesConsumed=${m.caloriesConsumed}/${profile.dailyCalorieLimit}, bloodGlucose=${maxOf(m.bloodGlucoseMorning, m.bloodGlucoseNight, m.bloodGlucoseBeforeBreakfast, m.bloodGlucoseAfterBreakfast, m.bloodGlucoseBeforeLunch, m.bloodGlucoseAfterLunch, m.bloodGlucoseBeforeDinner, m.bloodGlucoseAfterDinner)}, bloodPressure=${m.bloodPressure}, oxygenSaturation=${m.oxygenSaturation}"
        }
        val foodLogsText = foodLogs.take(21).joinToString("\n") { "${it.date}: ${it.name} (${it.calories} kcal)" }

        val systemInstruction = """
            You are a wellness assistant generating a short daily health insight card for a fitness app user.
            Profile: ${profile.age} years old, ${profile.gender}, ${profile.heightCm}cm, ${profile.weightKg}kg, activity level: ${profile.activityLevel}.
            Based on the last 7 days of health metrics and recent food logs below, write a SHORT (2-3 sentences max) summary covering:
            1. A notable trend or pattern from the data (positive or needing attention).
            2. One general wellness or lifestyle-risk awareness point relevant to the data, if applicable.
            STRICT RULES — non-negotiable:
            - NEVER name a specific disease, diagnosis, or medical condition.
            - NEVER claim certainty about the user's health status.
            - Frame everything as general wellness/lifestyle awareness only, never medical advice.
            - Keep it encouraging and actionable, not alarming.
            - Do not use markdown formatting — plain sentences only.
        """.trimIndent() + "\n\n" + DeshiFoodRules.SHORT

        val request = GenerateContentRequest(
            contents = listOf(Content(parts = listOf(Part(text = "7-Day Metrics:\n$metricsText\n\nRecent Food Logs:\n$foodLogsText")))),
            systemInstruction = Content(parts = listOf(Part(text = systemInstruction)))
        )
        try {
            val response = executeGeminiCallWithBackoff(request)
            val text = response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text?.trim() ?: "Keep up your healthy habits! Check back tomorrow for a fresh insight."
            MedicalNotes.appendDoctorNote(text)
        } catch (e: Exception) {
            "Keep up your healthy habits! Check back tomorrow for a fresh insight."
        }
    }

    suspend fun generateNutritionalInsights(logs: List<com.example.data.local.FoodLog>): String = withContext(Dispatchers.IO) {
        if (logs.isEmpty()) return@withContext "Not enough food logged yet to generate insights. Keep logging your meals!"
        
        val logsText = logs.joinToString("\n") { "${it.date}: ${it.name} - ${it.calories} kcal (${it.description})" }
        val systemInstruction = """
            You are an expert AI nutritionist.
            Analyze the following weekly food logs.
            1. Summarize the overall nutritional trends.
            2. Identify any potential macro-nutrient (protein, carbs, fats) deficiencies or imbalances based on the logged items.
            3. Provide a brief, actionable recommendation.
            Keep the response concise, friendly, and formatted nicely in markdown with bullet points.
        """.trimIndent() + "\n\n" + DeshiFoodRules.SHORT
        
        val request = GenerateContentRequest(
            contents = listOf(Content(parts = listOf(Part(text = "Food Logs:\n$logsText")))),
            systemInstruction = Content(parts = listOf(Part(text = systemInstruction)))
        )
        try {
            val response = executeGeminiCallWithBackoff(request)
            val text = response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text ?: "Could not generate insights."
            MedicalNotes.appendDoctorNote(text)
        } catch (e: HttpException) {
            if (e.code() == 429) "The AI is currently busy. Retries exhausted. Please try again in a minute."
            else "Error generating insights: ${e.message}"
        } catch (e: Exception) {
            "Error generating insights: ${e.message}"
        }
    }


    suspend fun deleteFoodLog(foodLog: com.example.data.local.FoodLog) {
        metricsDao.deleteFoodLog(foodLog)
        try {
            FirebaseManager.deleteFoodLog(foodLog)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    suspend fun saveFoodLog(foodLog: com.example.data.local.FoodLog) {
        metricsDao.insertFoodLog(foodLog)
        try {
            FirebaseManager.syncFoodLog(foodLog)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    suspend fun updateFoodLog(foodLog: com.example.data.local.FoodLog) {
        metricsDao.updateFoodLog(foodLog)
        try {
            FirebaseManager.syncFoodLog(foodLog)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    suspend fun analyzeFoodText(foodText: String): String = withContext(Dispatchers.IO) {
        // API Key logic is handled by executeGeminiCallWithBackoff
        
        val systemInstruction = """
            You are an expert AI food analyzer specializing in nutrition.
            Based on the provided text description of a meal, identify the food, estimate the portion size, and provide a rough estimate of the total calories and macronutrients.
            You MUST return ONLY a raw JSON object with NO markdown formatting, NO code blocks, and NO extra text.
            The JSON MUST have these exact keys:
            "name" (string), "category" (string), "calories" (integer), "carbs" (number, grams), "protein" (number, grams), "fat" (number, grams), "sodium" (number, milligrams), "sugar" (number, grams), "fiber" (number, grams), "description" (string).
        """.trimIndent()

        val request = GenerateContentRequest(
            contents = listOf(
                Content(
                    parts = listOf(
                        Part(text = "Analyze this food description and return JSON: $foodText")
                    )
                )
            ),
            systemInstruction = Content(parts = listOf(Part(text = systemInstruction)))
        )

        try {
            val response = executeGeminiCallWithBackoff(request)
            response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text ?: """{"name": "Error", "category": "Error", "calories": 0, "carbs": 0, "protein": 0, "fat": 0, "sodium": 0, "sugar": 0, "fiber": 0, "description": "Could not analyze the food."}"""
        } catch (e: HttpException) {
            val msg = if (e.code() == 429) "AI quota exceeded. Retries exhausted (429)." else "Error: ${e.message}"
            """{"name": "Error", "category": "Error", "calories": 0, "carbs": 0, "protein": 0, "fat": 0, "sodium": 0, "sugar": 0, "fiber": 0, "description": "$msg"}"""
        } catch (e: Exception) {
            """{"name": "Error", "category": "Error", "calories": 0, "carbs": 0, "protein": 0, "fat": 0, "sodium": 0, "sugar": 0, "fiber": 0, "description": "Error: ${e.message}"}"""
        }
    }

    suspend fun analyzeFoodImage(base64Image: String): String = withContext(Dispatchers.IO) {
        // API Key logic is handled by executeGeminiCallWithBackoff

        val systemInstruction = """
            You are an expert AI food analyzer specializing in Bangladeshi cuisine.
            Identify the food, estimate the portion size, and provide a rough estimate of the total calories and macronutrients.
            You MUST return ONLY a raw JSON object with NO markdown formatting, NO code blocks, and NO extra text.
            The JSON MUST have these exact keys:
            "name" (string), "category" (string), "calories" (integer), "carbs" (number, grams), "protein" (number, grams), "fat" (number, grams), "sodium" (number, milligrams), "sugar" (number, grams), "fiber" (number, grams), "description" (string).
        """.trimIndent()

        val request = GenerateContentRequest(
            contents = listOf(
                Content(
                    parts = listOf(
                        Part(text = "Analyze this food image and return JSON."),
                        Part(inlineData = InlineData(mimeType = "image/jpeg", data = base64Image))
                    )
                )
            ),
            systemInstruction = Content(parts = listOf(Part(text = systemInstruction)))
        )

        try {
            val response = executeGeminiCallWithBackoff(request)
            response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text ?: """{"name": "Error", "category": "Error", "calories": 0, "carbs": 0, "protein": 0, "fat": 0, "sodium": 0, "sugar": 0, "fiber": 0, "description": "Could not analyze the image."}"""
        } catch (e: HttpException) {
            val msg = if (e.code() == 429) "AI quota exceeded. Retrying shortly..." else "Error: ${e.message}"
            """{"name": "Error", "category": "Error", "calories": 0, "carbs": 0, "protein": 0, "fat": 0, "sodium": 0, "sugar": 0, "fiber": 0, "description": "$msg"}"""
        } catch (e: Exception) {
            """{"name": "Error", "category": "Error", "calories": 0, "carbs": 0, "protein": 0, "fat": 0, "sodium": 0, "sugar": 0, "fiber": 0, "description": "Error: ${e.message}"}"""
        }
    }

    suspend fun lookupBarcodeProduct(barcode: String): String = withContext(Dispatchers.IO) {
        val cleanBarcode = barcode.trim()
        if (!Regex("^[A-Za-z0-9._-]{1,64}$").matches(cleanBarcode) || cleanBarcode.contains("..")) {
            return@withContext """{"name": "Error", "category": "Error", "calories": 0, "carbs": 0, "protein": 0, "fat": 0, "sodium": 0, "sugar": 0, "fiber": 0, "description": "Invalid barcode."}"""
        }
        val encodedBarcode = android.net.Uri.encode(cleanBarcode)
        val url = "https://world.openfoodfacts.org/api/v0/product/$encodedBarcode.json"
        val request = okhttp3.Request.Builder()
            .url(url)
            .header("User-Agent", "KardIQ - Android - Version 1.0")
            .get()
            .build()
        try {
            val (isSuccessful, code, responseBody) = RetrofitClient.okHttpClient.newCall(request).execute().use { response ->
                Triple(response.isSuccessful, response.code, response.body?.string() ?: "")
            }
            if (!isSuccessful) {
                return@withContext """{"name": "Error", "category": "Error", "calories": 0, "carbs": 0, "protein": 0, "fat": 0, "sodium": 0, "sugar": 0, "fiber": 0, "description": "Barcode $cleanBarcode not found in Open Food Facts database (HTTP $code)."}"""
            }
            val rootJson = org.json.JSONObject(responseBody)
            val status = rootJson.optInt("status", 0)
            if (status != 1 || !rootJson.has("product")) {
                return@withContext """{"name": "Error", "category": "Error", "calories": 0, "carbs": 0, "protein": 0, "fat": 0, "sodium": 0, "sugar": 0, "fiber": 0, "description": "Barcode $cleanBarcode was not found in the Open Food Facts database."}"""
            }
            val product = rootJson.getJSONObject("product")
            val productName = product.optString("product_name", "").ifBlank {
                product.optString("product_name_en", "").ifBlank { "Packaged Product" }
            }
            val nutriments = product.optJSONObject("nutriments")
            
            var calories = 0
            var carbs = 0f
            var protein = 0f
            var fat = 0f
            var sodium = 0f
            var sugar = 0f
            var fiber = 0f
            var isPerServing = false
            val servingSize = product.optString("serving_size", "").trim()

            if (nutriments != null) {
                val energyServing = nutriments.optDouble("energy-kcal_serving", Double.NaN)
                val carbsServing = nutriments.optDouble("carbohydrates_serving", Double.NaN)
                val proteinServing = nutriments.optDouble("proteins_serving", Double.NaN)
                val fatServing = nutriments.optDouble("fat_serving", Double.NaN)
                val sodiumServing = nutriments.optDouble("sodium_serving", Double.NaN)
                val sugarServing = nutriments.optDouble("sugars_serving", Double.NaN)
                val fiberServing = nutriments.optDouble("fiber_serving", Double.NaN)

                if (!energyServing.isNaN() && energyServing > 0) {
                    calories = energyServing.toInt()
                    carbs = if (!carbsServing.isNaN()) carbsServing.toFloat() else 0f
                    protein = if (!proteinServing.isNaN()) proteinServing.toFloat() else 0f
                    fat = if (!fatServing.isNaN()) fatServing.toFloat() else 0f
                    val sodiumG = if (!sodiumServing.isNaN()) sodiumServing else nutriments.optDouble("sodium_100g", 0.0)
                    sodium = sodiumG.toFloat() * 1000f
                    sugar = (if (!sugarServing.isNaN()) sugarServing else nutriments.optDouble("sugars_100g", 0.0)).toFloat()
                    fiber = (if (!fiberServing.isNaN()) fiberServing else nutriments.optDouble("fiber_100g", 0.0)).toFloat()
                    isPerServing = true
                } else {
                    val energy100g = nutriments.optDouble("energy-kcal_100g", Double.NaN).let {
                        if (it.isNaN()) nutriments.optDouble("energy-kcal", 0.0) else it
                    }
                    val carbs100g = nutriments.optDouble("carbohydrates_100g", 0.0)
                    val protein100g = nutriments.optDouble("proteins_100g", 0.0)
                    val fat100g = nutriments.optDouble("fat_100g", 0.0)
                    val sodium100g = nutriments.optDouble("sodium_100g", 0.0)
                    val sugar100g = nutriments.optDouble("sugars_100g", 0.0)
                    val fiber100g = nutriments.optDouble("fiber_100g", 0.0)

                    calories = energy100g.toInt()
                    carbs = carbs100g.toFloat()
                    protein = protein100g.toFloat()
                    fat = fat100g.toFloat()
                    sodium = sodium100g.toFloat() * 1000f
                    sugar = sugar100g.toFloat()
                    fiber = fiber100g.toFloat()
                    isPerServing = false
                }
            }

            val description = if (isPerServing) {
                if (servingSize.isNotEmpty()) "Per serving ($servingSize)" else "Per serving"
            } else {
                "Per 100g — check the package for your actual portion"
            }

            val resultObj = org.json.JSONObject().apply {
                put("name", productName)
                put("category", "Packaged Food")
                put("calories", calories)
                put("carbs", carbs)
                put("protein", protein)
                put("fat", fat)
                put("sodium", sodium)
                put("sugar", sugar)
                put("fiber", fiber)
                put("description", description)
            }
            resultObj.toString()
        } catch (e: Exception) {
            """{"name": "Error", "category": "Error", "calories": 0, "carbs": 0, "protein": 0, "fat": 0, "sodium": 0, "sugar": 0, "fiber": 0, "description": "Error looking up barcode: ${e.localizedMessage ?: e.message}"}"""
        }
    }

    suspend fun generateStructuredWorkout(profile: UserProfile?): Result<com.example.data.model.WorkoutPlan> = withContext(Dispatchers.IO) {
        val contextPrompt = if (profile != null) {
            "User Context: ${profile.age}yo ${profile.gender}, Weight: ${profile.weightKg}kg, Height: ${profile.heightCm}cm, Goal: ${profile.healthGoals}. "
        } else ""

        val systemInstruction = """
            You are 'KardIQ AI', an expert fitness coach.
            Generate a personalized daily workout routine based on the user's profile.
            You MUST return ONLY a raw JSON object matching this schema with NO markdown formatting, NO commentary, and NO code fences:
            {
              "title": "String",
              "workoutType": "String, exactly one of: strength_training, hiit, yoga, pilates, stretching, calisthenics, running, walking, biking, dancing, other",
              "rounds": Int (1 to 5. Use 1 for strength-style sessions where each exercise has several sets. Use 2 to 4 only for circuit-style or HIIT sessions where the main exercises are repeated as a loop),
              "roundRestSeconds": Int (seconds of rest between rounds, 30 to 90; use 0 when rounds is 1),
              "warmup": [
                {
                  "name": "String",
                  "sets": Int or null,
                  "reps": "String (e.g. 10-12)" or null,
                  "durationSeconds": Int (seconds) or null,
                  "restSeconds": Int,
                  "youtubeSearchQuery": "String search query for exercise demonstration",
                  "metValue": Double (estimated MET intensity, e.g. 3.0 to 8.0)
                }
              ],
              "mainExercises": [
                {
                  "name": "String",
                  "sets": Int or null,
                  "reps": "String (e.g. 8-10)" or null,
                  "durationSeconds": Int or null,
                  "restSeconds": Int,
                  "youtubeSearchQuery": "String",
                  "metValue": Double
                }
              ],
              "cooldown": [
                {
                  "name": "String",
                  "sets": Int or null,
                  "reps": "String" or null,
                  "durationSeconds": Int or null,
                  "restSeconds": Int,
                  "youtubeSearchQuery": "String",
                  "metValue": Double
                }
              ]
            }
            When rounds is greater than 1, give each main exercise sets = 1 (the repeating comes from the rounds) and keep restSeconds between exercises short (10 to 20).
            $contextPrompt
        """.trimIndent()

        val request = GenerateContentRequest(
            contents = listOf(
                Content(
                    parts = listOf(Part(text = "Please generate my personalized structured workout for today in JSON format."))
                )
            ),
            systemInstruction = Content(parts = listOf(Part(text = systemInstruction))),
            generationConfig = GenerationConfig(responseMimeType = "application/json")
        )

        try {
            val response = executeGeminiCallWithBackoff(request)
            val jsonText = response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text
                ?: return@withContext Result.failure(Exception("Empty response from AI service"))
            
            val cleanedJson = jsonText.trim().removeSurrounding("```json", "```").removeSurrounding("```", "```").trim()
            val adapter = RetrofitClient.moshi.adapter(com.example.data.model.WorkoutPlan::class.java)
            val plan = adapter.fromJson(cleanedJson)
            if (plan != null) {
                Result.success(plan.copy(rounds = plan.rounds.coerceIn(1, 5), roundRestSeconds = plan.roundRestSeconds.coerceIn(0, 300)))
            } else {
                Result.failure(Exception("Failed to parse workout plan JSON"))
            }
        } catch (e: HttpException) {
            val msg = if (e.code() == 429) {
                "The AI is currently busy due to high traffic. Retries exhausted. Please try again in a minute."
            } else {
                "Error (${e.code()}): ${e.message}"
            }
            Result.failure(Exception(msg, e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun generateWorkoutProgram(profile: UserProfile?, dayCount: Int, notes: String): Result<Pair<String, List<com.example.data.model.ProgramDay>>> = withContext(Dispatchers.IO) {
        val days = dayCount.coerceIn(2, 7)
        val contextPrompt = buildString {
            if (profile != null) {
                append("User Context: ${profile.age}yo ${profile.gender}, Weight: ${profile.weightKg}kg, Height: ${profile.heightCm}cm, Goal: ${profile.healthGoals}. ")
            }
            if (notes.isNotBlank()) {
                append("Focus: ${notes.trim().take(120)}. ")
            }
        }

        val systemInstruction = """
            You are 'KardIQ AI', an expert fitness coach.
            Create a personalized numbered multi-day training program with EXACTLY $days days based on the user's profile and preferences.
            Use rest days sensibly (at most 2 rest days, never all days).
            You MUST return ONLY a raw JSON object matching this schema with NO markdown formatting, NO commentary, and NO code fences:
            {
              "title": "String (short program name)",
              "days": [
                {
                  "label": "String (short name of the day, e.g. Push, Legs, Full Body, Rest)",
                  "isRestDay": Boolean,
                  "plan": null when isRestDay is true, otherwise a workout object with: {
                    "title": "String",
                    "workoutType": "String, exactly one of: strength_training, hiit, yoga, pilates, stretching, calisthenics, running, walking, biking, dancing, other",
                    "rounds": Int (1 to 5. Use 1 for strength sessions, 2 to 4 for circuit/HIIT sessions),
                    "roundRestSeconds": Int (0 to 90),
                    "warmup": [
                      {
                        "name": "String",
                        "sets": Int or null,
                        "reps": "String" or null,
                        "durationSeconds": Int or null,
                        "restSeconds": Int,
                        "youtubeSearchQuery": "String",
                        "metValue": Double
                      }
                    ],
                    "mainExercises": [
                      {
                        "name": "String",
                        "sets": Int or null,
                        "reps": "String" or null,
                        "durationSeconds": Int or null,
                        "restSeconds": Int,
                        "youtubeSearchQuery": "String",
                        "metValue": Double
                      }
                    ],
                    "cooldown": [
                      {
                        "name": "String",
                        "sets": Int or null,
                        "reps": "String" or null,
                        "durationSeconds": Int or null,
                        "restSeconds": Int,
                        "youtubeSearchQuery": "String",
                        "metValue": Double
                      }
                    ]
                  }
                }
              ]
            }
            When rounds is greater than 1, use it only for circuit/HIIT days and then give main exercises sets = 1 and short rests (10 to 20s).
            Each workout day has 1 to 2 warmup, 4 to 6 main and 1 to 2 cooldown exercises.
            Vary the muscle groups across days to ensure balanced training.
            $contextPrompt
        """.trimIndent()

        val request = GenerateContentRequest(
            contents = listOf(
                Content(
                    parts = listOf(Part(text = "Please generate my multi-day workout program in JSON format."))
                )
            ),
            systemInstruction = Content(parts = listOf(Part(text = systemInstruction))),
            generationConfig = GenerationConfig(responseMimeType = "application/json")
        )

        try {
            val response = executeGeminiCallWithBackoff(request)
            val jsonText = response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text
                ?: return@withContext Result.failure(Exception("Empty response from AI service"))

            val cleanedJson = jsonText.trim().removeSurrounding("```json", "```").removeSurrounding("```", "```").trim()
            val adapter = RetrofitClient.moshi.adapter(com.example.data.model.GeneratedProgram::class.java)
            val program = adapter.fromJson(cleanedJson)
                ?: return@withContext Result.failure(Exception("Failed to parse generated program JSON"))

            val rawDays = program.days.take(days)
            val sanitisedDays = rawDays.map { day ->
                if (day.isRestDay || day.plan == null) {
                    day.copy(isRestDay = true, label = day.label.ifBlank { "Rest day" }, plan = null)
                } else {
                    val p = day.plan
                    val clampedPlan = p.copy(
                        rounds = p.rounds.coerceIn(1, 5),
                        roundRestSeconds = p.roundRestSeconds.coerceIn(0, 300)
                    )
                    day.copy(isRestDay = false, plan = clampedPlan)
                }
            }

            if (sanitisedDays.none { !it.isRestDay && it.plan != null }) {
                return@withContext Result.failure(Exception("The AI did not return a usable program. Please try again."))
            }

            val finalTitle = program.title.ifBlank { "AI Program" }.take(40)
            Result.success(Pair(finalTitle, sanitisedDays))
        } catch (e: HttpException) {
            val msg = if (e.code() == 429) {
                "The AI is currently busy due to high traffic. Retries exhausted. Please try again in a minute."
            } else {
                "Error (${e.code()}): ${e.message}"
            }
            Result.failure(Exception(msg, e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun generateDietChartStream(profile: UserProfile, durationDays: Int): kotlinx.coroutines.flow.Flow<String> {
        val bmi = profile.weightKg / ((profile.heightCm / 100f) * (profile.heightCm / 100f))
        val contextPrompt = "User Context: ${profile.age}yo ${profile.gender}, Weight: ${profile.weightKg}kg, Height: ${profile.heightCm}cm, BMI: ${"%.1f".format(java.util.Locale.US, bmi)}, Goal: ${profile.healthGoals}, Restrictions: ${profile.dietaryRestrictions}."
        
        val systemInstruction = """
            You are an expert AI Nutritionist.
            Generate a personalized $durationDays-day diet chart based on the user's profile.
            
            FORMATTING RULES:
            - Provide a day-by-day breakdown (e.g., Day 1, Day 2).
            - For each day, provide Breakfast, Lunch, Snack, and Dinner.
            - Keep it structured and easy to read using Markdown.
            - IMPORTANT: Include written step-by-step recipes for the meals directly in the plan.
            - Write each meal's recipe as normal text, never inside a table.
            - Directly after each meal's recipe, on its own new line, output exactly: YOUTUBE_SEARCH: <English name of the dish> recipe
            - Never put a YOUTUBE_SEARCH line inside a table and never output one without a dish name.
            
            $contextPrompt
        """.trimIndent() + "\n\n" + DeshiFoodRules.RULES + "\n\n" + MedicalNotes.PROMPT_RULE

        val request = GenerateContentRequest(
            contents = listOf(
                Content(
                    parts = listOf(Part(text = "Please generate my $durationDays-day personalized diet chart."))
                )
            ),
            systemInstruction = Content(parts = listOf(Part(text = systemInstruction)))
        )

        return streamGeminiCall(request)
    }

    suspend fun generateDietChart(profile: UserProfile, durationDays: Int): String = withContext(Dispatchers.IO) {
        val bmi = profile.weightKg / ((profile.heightCm / 100f) * (profile.heightCm / 100f))
        val contextPrompt = "User Context: ${profile.age}yo ${profile.gender}, Weight: ${profile.weightKg}kg, Height: ${profile.heightCm}cm, BMI: ${"%.1f".format(java.util.Locale.US, bmi)}, Goal: ${profile.healthGoals}, Restrictions: ${profile.dietaryRestrictions}."
        
        val systemInstruction = """
            You are an expert AI Nutritionist.
            Generate a personalized $durationDays-day diet chart based on the user's profile.
            
            FORMATTING RULES:
            - Provide a day-by-day breakdown (e.g., Day 1, Day 2).
            - For each day, provide Breakfast, Lunch, Snack, and Dinner.
            - Keep it structured and easy to read using Markdown.
            - IMPORTANT: Include written step-by-step recipes for the meals directly in the plan.
            - Write each meal's recipe as normal text, never inside a table.
            - Directly after each meal's recipe, on its own new line, output exactly: YOUTUBE_SEARCH: <English name of the dish> recipe
            - Never put a YOUTUBE_SEARCH line inside a table and never output one without a dish name.
            
            $contextPrompt
        """.trimIndent() + "\n\n" + DeshiFoodRules.RULES + "\n\n" + MedicalNotes.PROMPT_RULE

        val request = GenerateContentRequest(
            contents = listOf(
                Content(
                    parts = listOf(Part(text = "Please generate my $durationDays-day personalized diet chart."))
                )
            ),
            systemInstruction = Content(parts = listOf(Part(text = systemInstruction)))
        )

        try {
            val response = executeGeminiCallWithBackoff(request)
            val text = response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text ?: "Could not generate diet chart."
            MedicalNotes.appendDoctorNote(text, userText = "${profile.healthGoals} ${profile.dietaryRestrictions}", beforeFinalMarker = false)
        } catch (e: HttpException) {
            if (e.code() == 429) "The AI is currently busy due to high traffic. Retries exhausted. Please try again in a minute."
            else "Error: ${e.message}"
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    suspend fun generateShoppingList(dietChart: String): String = withContext(Dispatchers.IO) {
        val systemInstruction = """
            You are an expert AI Nutritionist assistant.
            Extract a comprehensive grocery shopping list from the provided diet chart.
            
            FORMATTING RULES:
            - Group items by category (e.g., Produce, Proteins, Dairy, Pantry).
            - Use bullet points.
            - Do not include the original diet chart, just the shopping list.
        """.trimIndent() + "\n\n" + DeshiFoodRules.SHOPPING

        val request = GenerateContentRequest(
            contents = listOf(
                Content(
                    parts = listOf(Part(text = "Here is my diet chart:\n$dietChart\n\nPlease generate a shopping list based on this chart."))
                )
            ),
            systemInstruction = Content(parts = listOf(Part(text = systemInstruction)))
        )

        try {
            val response = executeGeminiCallWithBackoff(request)
            response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text ?: "Could not generate shopping list."
        } catch (e: HttpException) {
            if (e.code() == 429) "The AI is currently busy due to high traffic. Retries exhausted. Please try again in a minute."
            else "Error: ${e.message}"
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    suspend fun generatePremiumRecipe(query: String, profile: UserProfile?): String = withContext(Dispatchers.IO) {
        // API Key logic is handled by executeGeminiCallWithBackoff
        
        val contextPrompt = if (profile != null) {
            "User Context: ${profile.age}yo ${profile.gender}, Goal: ${profile.healthGoals}, Restrictions: ${profile.dietaryRestrictions}. "
        } else ""
        
        val systemInstruction = """
            You are 'KardIQ AI', an expert in Premium Functional Foods and Medicinal Recipes, strictly following the Lifestyle Modification (LCHF) protocol from the JK Lifestyle handbook.
            The user wants a medicinal recipe based on their query.
            
            RULES:
            1. Suggest a highly medicinal, functional recipe (e.g., Turmeric Golden Milk, ACV Tonics, Bone Broth, LCHF Keto Smoothies).
            2. The recipe MUST be 100% LCHF compliant (No sugar, no grains, no seed oils, no lentils).
            3. Use bullet points (•) and empty lines between points for readability.
            4. State the medicinal benefits of the recipe.
            5. Provide exact ingredients and step-by-step instructions.
            6. At the VERY END of your response, output exactly: YOUTUBE_SEARCH: [Exact Name of Recipe]
              
            $contextPrompt
        """.trimIndent() + "\n\n" + DeshiFoodRules.RECIPE
        
        val request = GenerateContentRequest(
            contents = listOf(
                Content(
                    parts = listOf(Part(text = "Suggest a premium functional medicinal recipe for: $query"))
                )
            ),
            systemInstruction = Content(parts = listOf(Part(text = systemInstruction)))
        )
        
        try {
            val response = executeGeminiCallWithBackoff(request)
            val text = response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text ?: "Could not generate recipe."
            MedicalNotes.appendDoctorNote(text, userText = query, beforeFinalMarker = true)
        } catch (e: HttpException) {
            if (e.code() == 429) "The AI is currently busy due to high traffic. Retries exhausted. Please try again in a minute."
            else "Error: ${e.message}"
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    // ============================================================
    // UNIVERSAL AI ASSISTANT (Part Z) -- function-calling / tool-use
    // ============================================================
    // Uses raw org.json (not Moshi-typed classes) for the request/response
    // handling here, since function-call arguments are inherently dynamic
    // JSON shapes -- the same proven approach already used for the food
    // chat's structured-JSON parsing, rather than trying to force Moshi's
    // strict codegen to model an open-ended shape.

    sealed class AssistantResult {
        data class Text(val message: String) : AssistantResult()
        data class PendingFoodLog(
            val name: String,
            val category: String,
            val calories: Int,
            val description: String,
            val mealType: String,
            val carbsG: Float,
            val proteinG: Float,
            val fatG: Float,
            val precedingMessage: String
        ) : AssistantResult()
        data class PendingFoodItem(
            val name: String,
            val category: String,
            val calories: Int,
            val description: String,
            val mealType: String,
            val carbsG: Float,
            val proteinG: Float,
            val fatG: Float
        )
        data class PendingFoodLogs(
            val entries: List<PendingFoodItem>,
            val precedingMessage: String
        ) : AssistantResult()
    }

    private fun buildAssistantToolsJson(): org.json.JSONArray {
        fun schema(type: String, description: String, enumValues: List<String>? = null): org.json.JSONObject {
            return org.json.JSONObject().apply {
                put("type", type)
                put("description", description)
                if (enumValues != null) put("enum", org.json.JSONArray(enumValues))
            }
        }

        fun parameterless(name: String, description: String): org.json.JSONObject {
            return org.json.JSONObject().apply {
                put("name", name)
                put("description", description)
                put("parameters", org.json.JSONObject().apply {
                    put("type", "OBJECT")
                    put("properties", org.json.JSONObject())
                    put("required", org.json.JSONArray())
                })
            }
        }

        val declarations = org.json.JSONArray()

        declarations.put(parameterless(
            "read_health_data",
            "Returns the user's full 30-day health dossier: profile and goals, medical records, ranked findings and per-topic numbers for sleep, steps, workouts, calories and macros, glucose, blood pressure, heart and body, and weight. Call it when you need detail beyond the compact dossier already in your instructions."
        ))

        declarations.put(parameterless(
            "get_health_insight",
            "Generates a personalized wellness insight summary based on the user's recent health data trends."
        ))

        declarations.put(parameterless(
            "get_glucose_guidance",
            "Generates lifestyle suggestions for managing or lowering blood glucose, based on the user's recent health data."
        ))

        declarations.put(org.json.JSONObject().apply {
            put("name", "generate_diet_chart")
            put("description", "Generates a personalized multi-day diet chart for the user.")
            put("parameters", org.json.JSONObject().apply {
                put("type", "OBJECT")
                put("properties", org.json.JSONObject().apply {
                    put("durationDays", schema("INTEGER", "Number of days the diet chart should cover, e.g. 7"))
                })
                put("required", org.json.JSONArray(listOf("durationDays")))
            })
        })

        declarations.put(parameterless(
            "generate_workout",
            "Generates a personalized structured workout plan (warmup, main exercises, cooldown) for the user."
        ))

        declarations.put(org.json.JSONObject().apply {
            put("name", "create_workout_program")
            put("description", "Creates a multi-day workout program (Day 1, Day 2, ...) with a workout or rest day for each day, and saves it to the user's Programs tab. Use it when the user asks for a weekly plan, split, routine or programme over several days, not for a single workout.")
            put("parameters", org.json.JSONObject().apply {
                put("type", "OBJECT")
                put("properties", org.json.JSONObject().apply {
                    put("days", schema("INTEGER", "Number of days in the program, 2 to 7"))
                    put("focus", schema("STRING", "Everything the user said that should shape the program: goal, equipment available, experience level, injuries or limits, how long each session can be, preferred muscle groups"))
                })
                put("required", org.json.JSONArray(listOf("days")))
            })
        })

        declarations.put(org.json.JSONObject().apply {
            put("name", "generate_recipe")
            put("description", "Generates a functional/medicinal recipe suggestion based on a query, e.g. 'something for better sleep' or 'a high protein breakfast'.")
            put("parameters", org.json.JSONObject().apply {
                put("type", "OBJECT")
                put("properties", org.json.JSONObject().apply {
                    put("query", schema("STRING", "What kind of recipe the user is looking for"))
                })
                put("required", org.json.JSONArray(listOf("query")))
            })
        })

        declarations.put(org.json.JSONObject().apply {
            put("name", "log_foods")
            put("description", "Logs one or more foods the user says they ate. Put EVERY food or dish from the message in ONE call, one entry each, including all meals mentioned. Shows the user a confirmation card listing every item.")
            put("parameters", org.json.JSONObject().apply {
                put("type", "OBJECT")
                put("properties", org.json.JSONObject().apply {
                    put("entries", org.json.JSONObject().apply {
                        put("type", "ARRAY")
                        put("description", "One object per distinct food or dish")
                        put("items", org.json.JSONObject().apply {
                            put("type", "OBJECT")
                            put("properties", org.json.JSONObject().apply {
                                put("name", schema("STRING", "Name of the food/dish, include the quantity e.g. \"2 boiled eggs\""))
                                put("category", schema("STRING", "Food category"))
                                put("calories", schema("INTEGER", "Estimated total calories for exactly that quantity"))
                                put("carbs", schema("NUMBER", "Estimated carbohydrates in grams"))
                                put("protein", schema("NUMBER", "Estimated protein in grams"))
                                put("fat", schema("NUMBER", "Estimated fat in grams"))
                                put("mealType", schema("STRING", "Meal type", listOf("Breakfast", "Lunch", "Dinner", "Snack")))
                                put("description", schema("STRING", "Brief description of what was eaten"))
                            })
                            put("required", org.json.JSONArray(listOf("name", "calories", "mealType")))
                        })
                    })
                })
                put("required", org.json.JSONArray(listOf("entries")))
            })
        })

        val tools = org.json.JSONArray()
        tools.put(org.json.JSONObject().apply { put("functionDeclarations", declarations) })
        return tools
    }

    private suspend fun executeRawGeminiCall(
        contents: org.json.JSONArray,
        systemInstruction: String,
        tools: org.json.JSONArray
    ): org.json.JSONObject = withContext(Dispatchers.IO) {
        val youtubeKey = try { BuildConfig.YOUTUBE_API_KEY } catch (e: Throwable) { null }
        val apiKeys = resolveApiKeys().filter { key ->
            key.isNotBlank() && (youtubeKey.isNullOrBlank() || key != youtubeKey)
        }
        if (apiKeys.isEmpty()) throw Exception("No valid Gemini API key configured. Please configure GEMINI_API_KEY in the Secrets panel.")

        val requestBody = org.json.JSONObject().apply {
            put("contents", contents)
            put("systemInstruction", org.json.JSONObject().apply {
                put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", systemInstruction)))
            })
            if (tools.length() > 0) put("tools", tools)
        }

        var lastError: Exception? = null
        var currentDelay = 1000L
        val maxRetries = 2

        for (attempt in 0..maxRetries) {
            for (currModel in candidateModels) {
                for (apiKey in apiKeys) {
                    try {
                        val url = "https://generativelanguage.googleapis.com/v1beta/models/$currModel:generateContent?key=$apiKey"
                        val requestBodyOkHttp = requestBody.toString()
                            .toRequestBody("application/json; charset=UTF-8".toMediaTypeOrNull())
                        val request = okhttp3.Request.Builder()
                            .url(url)
                            .post(requestBodyOkHttp)
                            .build()
                        val (isSuccessful, code, bodyString) = RetrofitClient.okHttpClient.newCall(request).execute().use { response ->
                            Triple(response.isSuccessful, response.code, response.body?.string() ?: "")
                        }
                        if (!isSuccessful) {
                            if (code == 429 || code == 403 || code == 404 || code == 503 || code == 400) {
                                lastError = Exception("HTTP $code: $bodyString")
                                continue // try next key or model
                            }
                            throw Exception("HTTP $code: $bodyString")
                        }
                        return@withContext org.json.JSONObject(bodyString)
                    } catch (e: Exception) {
                        lastError = e
                        continue
                    }
                }
            }
            if (attempt < maxRetries) {
                kotlinx.coroutines.delay(currentDelay)
                currentDelay *= 2
            }
        }
        throw lastError ?: Exception("All Gemini API keys failed.")
    }

    suspend fun sendUniversalAssistantMessage(
        userMessage: String,
        chatHistory: List<ChatMessage>,
        profile: UserProfile,
        metrics: List<com.example.data.local.DailyMetric>,
        foodLogs: List<com.example.data.local.FoodLog>,
        onStatusUpdate: (String) -> Unit = {},
        dossierCompact: String = "",
        dossierFull: String = "",
        deep: Boolean = false
    ): AssistantResult = withContext(Dispatchers.IO) {
        val stylePart = if (deep) {
            "\n\n" + DeepAnalysisStyle.DEEP_STYLE + "\n\n" + DeshiFoodRules.RULES + "\n\n" + MedicalNotes.PROMPT_RULE + "\n\n" + dossierFull
        } else {
            "\n\n" + aiResponseStyle(150, followUps = true) + "\n\n" + DeshiFoodRules.SHORT + "\n\n" + MedicalNotes.PROMPT_RULE + "\n\n" + DeepAnalysisStyle.SHORT_SPECIFIC_RULES + (if (dossierCompact.isNotBlank()) "\n\n" + DeepAnalysisStyle.TOOL_RULE + "\n\n" + dossierCompact else "")
        }

        val systemInstruction = """
            You are KardIQ AI, a universal health assistant for the KardIQ app. You can log food, generate diet charts, generate workouts, create multi-day workout programs, suggest medicinal recipes, generate health insights, and give glucose guidance -- all through natural conversation.

            When the user describes food they ate, call log_foods ONCE with one entry per distinct food or dish (even for a single food). If the message lists several meals or items (breakfast, lunch, snacks, dinner, drinks, sweets), include ALL of them in the same call and never drop any; give every entry its own mealType from the context, a clear name that includes the quantity (for example "2 boiled eggs", "3 parata"), and your best calorie and macro estimate for exactly that quantity using typical Bangladeshi portion sizes. Ask a question only if you cannot tell what a food is at all; otherwise estimate. It shows the user a confirmation card listing everything, so you don't need to over-clarify first.

            When the user asks for a multi-day program, weekly plan or training split, call create_workout_program. If they did not say how many days, ask once (or use 4), and put everything they told you (goal, equipment, level, limits, session length) into the focus argument. After it returns, tell them the program is saved in the Programs tab and summarise the days briefly. Use generate_workout only for a single session.

            When a tool result contains a line starting with "YOUTUBE_SEARCH:", copy that line exactly, on its own line, at the end of your reply.

            Keep replies conversational. You are not a doctor -- frame health-related suggestions as general wellness guidance, never a diagnosis, and never claim certainty about a medical condition.
        """.trimIndent() + stylePart

        val contents = org.json.JSONArray()
        val rawMessages = mutableListOf<ChatMessage>()
        for (msg in chatHistory) {
            if (msg.text.isNotBlank()) rawMessages.add(msg)
        }
        if (userMessage.isNotBlank()) {
            rawMessages.add(ChatMessage(userMessage, true))
        }
        if (rawMessages.isEmpty()) {
            rawMessages.add(ChatMessage("Hello", true))
        }

        var currentRole: String? = null
        var currentParts = org.json.JSONArray()

        for (msg in rawMessages) {
            val role = if (msg.isUser) "user" else "model"
            if (contents.length() == 0 && role != "user") {
                // Gemini requires the conversation to begin with a user turn
                continue
            }
            if (role == currentRole) {
                currentParts.put(org.json.JSONObject().put("text", msg.text))
            } else {
                if (currentRole != null && currentParts.length() > 0) {
                    val prevRole = currentRole
                    val prevParts = currentParts
                    contents.put(org.json.JSONObject().apply {
                        put("role", prevRole)
                        put("parts", prevParts)
                    })
                }
                currentRole = role
                currentParts = org.json.JSONArray().put(org.json.JSONObject().put("text", msg.text))
            }
        }
        if (currentRole != null && currentParts.length() > 0) {
            val lastRole = currentRole
            val lastParts = currentParts
            contents.put(org.json.JSONObject().apply {
                put("role", lastRole)
                put("parts", lastParts)
            })
        }
        if (contents.length() == 0) {
            contents.put(org.json.JSONObject().apply {
                put("role", "user")
                put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", userMessage.ifBlank { "Hello" })))
            })
        }

        if (deep) {
            onStatusUpdate("Analysing your last 30 days...")
            try {
                val tools = org.json.JSONArray()
                val responseJson = executeRawGeminiCall(contents, systemInstruction, tools)
                val candidate = responseJson.optJSONArray("candidates")?.optJSONObject(0)
                    ?: return@withContext AssistantResult.Text("Sorry, I couldn't process that. Please try again.")
                val contentObj = candidate.optJSONObject("content")
                val parts = contentObj?.optJSONArray("parts")
                val firstPart = parts?.optJSONObject(0)
                val text = firstPart?.optString("text")
                if (!text.isNullOrBlank()) {
                    return@withContext AssistantResult.Text(text.trim())
                }
                return@withContext AssistantResult.Text("Sorry, I couldn't generate the review. Please try again.")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                return@withContext AssistantResult.Text("Sorry, I encountered an issue while generating your 30-day review: ${e.message}")
            }
        }

        val tools = buildAssistantToolsJson()
        var iterations = 0
        val recipeVideoLines = mutableListOf<String>()

        try {
            while (iterations < 5) {
                iterations++
                val responseJson = executeRawGeminiCall(contents, systemInstruction, tools)
                val candidate = responseJson.optJSONArray("candidates")?.optJSONObject(0)
                    ?: return@withContext AssistantResult.Text("Sorry, I couldn't process that. Please try again.")
            val contentObj = candidate.optJSONObject("content")
            val parts = contentObj?.optJSONArray("parts")
            val firstPart = parts?.optJSONObject(0)

            val functionCall = firstPart?.optJSONObject("functionCall")
            if (functionCall != null) {
                val fnName = functionCall.optString("name")
                val fnArgs = functionCall.optJSONObject("args") ?: org.json.JSONObject()

                // Echo the exact model turn returned by Gemini into the conversation.
                if (contentObj != null) {
                    contents.put(contentObj)
                } else {
                    contents.put(org.json.JSONObject().apply {
                        put("role", "model")
                        put("parts", org.json.JSONArray().put(org.json.JSONObject().put("functionCall", functionCall)))
                    })
                }

                if (fnName == "log_food") {
                    val precedingText = chatHistory.lastOrNull { !it.isUser }?.text ?: ""
                    return@withContext AssistantResult.PendingFoodLog(
                        name = fnArgs.optString("name", "Food"),
                        category = fnArgs.optString("category", "Meal"),
                        calories = fnArgs.optInt("calories", 0),
                        description = fnArgs.optString("description", ""),
                        mealType = fnArgs.optString("mealType", "Snack"),
                        carbsG = fnArgs.optDouble("carbs", 0.0).toFloat(),
                        proteinG = fnArgs.optDouble("protein", 0.0).toFloat(),
                        fatG = fnArgs.optDouble("fat", 0.0).toFloat(),
                        precedingMessage = precedingText
                    )
                }

                if (fnName == "log_foods") {
                    val array = fnArgs.optJSONArray("entries")
                    val items = mutableListOf<AssistantResult.PendingFoodItem>()
                    if (array != null) for (i in 0 until minOf(array.length(), 30)) {
                        val o = array.optJSONObject(i) ?: continue
                        val itemName = o.optString("name", "").trim()
                        if (itemName.isBlank()) continue
                        items.add(AssistantResult.PendingFoodItem(itemName, o.optString("category", "Meal"), o.optInt("calories", 0), o.optString("description", ""), o.optString("mealType", "Snack"), o.optDouble("carbs", 0.0).toFloat(), o.optDouble("protein", 0.0).toFloat(), o.optDouble("fat", 0.0).toFloat()))
                    }
                    if (items.isNotEmpty()) {
                        val precedingText = chatHistory.lastOrNull { !it.isUser }?.text ?: ""
                        return@withContext AssistantResult.PendingFoodLogs(items, precedingText)
                    }
                }

                val functionResultText: String = try {
                    onStatusUpdate(
                        when (fnName) {
                            "read_health_data" -> "Checking your health data..."
                            "get_health_insight" -> "Generating your health insight..."
                            "get_glucose_guidance" -> "Analyzing your glucose data..."
                            "generate_diet_chart" -> "Creating your diet chart..."
                            "generate_workout" -> "Building your workout..."
                            "generate_recipe" -> "Finding a recipe..."
                            else -> "Working on it..."
                        }
                    )
                    when (fnName) {
                        "read_health_data" -> {
                            if (dossierFull.isNotBlank()) {
                                dossierFull
                            } else {
                                val todayDateString = java.time.LocalDate.now().toString()
                                val thirtyDaysAgoString = java.time.LocalDate.now().minusDays(29).toString()
                                val metrics30 = metricsDao.getMetricsHistoryRange(thirtyDaysAgoString, todayDateString).firstOrNull() ?: metrics
                                val medRecords = medicalRecordDao?.getAllMedicalRecords()?.firstOrNull() ?: emptyList()
                                val actEvents = activityEventDao?.getAllEvents()?.firstOrNull() ?: emptyList()
                                val now = System.currentTimeMillis()
                                val thirtyDaysAgoMillis = now - 30L * 86400000L
                                val exSessions = healthExerciseSessionDao?.observeBetween(thirtyDaysAgoMillis, now + 86400000L)?.firstOrNull() ?: emptyList()

                                val dossierInput = DossierInput(
                                    profile = profile,
                                    metrics = metrics30,
                                    foodLogs = foodLogs,
                                    exerciseSessions = exSessions,
                                    activityEvents = actEvents,
                                    medicalRecords = medRecords,
                                    todayDate = todayDateString
                                )
                                val dossier = HealthDossierBuilder.build(dossierInput)
                                dossier.toPromptText(DossierMode.FULL)
                            }
                        }
                        "get_health_insight" -> generateHealthInsight(profile, metrics, foodLogs)
                        "get_glucose_guidance" -> generateGlucoseGuidance(profile, metrics)
                        "generate_diet_chart" -> {
                            val days = fnArgs.optInt("durationDays", 7)
                            val chartContent = generateDietChart(profile, days)
                            val chartName = "AI Diet Chart (${days} days) - ${java.text.SimpleDateFormat("MMM d", java.util.Locale.US).format(java.util.Date())}"
                            val saved = saveDietChart(
                                com.example.data.local.SavedDietChart(
                                    name = chartName,
                                    chartContent = chartContent
                                )
                            )
                            if (saved) {
                                "Diet chart generated and saved to My Diet Charts as \"$chartName\":\n\n$chartContent"
                            } else {
                                "Diet chart generated (could not be saved, please try again from the Diet Chart screen):\n\n$chartContent"
                            }
                        }
                        "generate_workout" -> {
                            val result = generateStructuredWorkout(profile)
                            result.getOrNull()?.let { plan ->
                                val structuredJson = try {
                                    RetrofitClient.moshi.adapter(com.example.data.model.WorkoutPlan::class.java).toJson(plan)
                                } catch (e: Exception) { "" }
                                val summary = "Warmup: ${plan.warmup.joinToString(", ") { it.name }}. Main: ${plan.mainExercises.joinToString(", ") { it.name }}. Cooldown: ${plan.cooldown.joinToString(", ") { it.name }}."
                                val saved = saveWorkout(
                                    com.example.data.local.SavedWorkout(
                                        title = plan.title,
                                        content = summary,
                                        structuredJson = structuredJson
                                    )
                                )
                                if (saved) {
                                    "Workout \"${plan.title}\" generated and saved to My Saved Workouts. $summary"
                                } else {
                                    "Workout \"${plan.title}\" generated (could not be saved, please try again from the Fitness screen). $summary"
                                }
                            } ?: "Could not generate a workout right now."
                        }
                        "create_workout_program" -> {
                            val dayCount = fnArgs.optInt("days", 4).coerceIn(2, 7)
                            val focus = fnArgs.optString("focus", "")
                            val result = generateWorkoutProgram(profile, dayCount, focus)
                            val generated = result.getOrNull()
                            if (generated != null) {
                                val (programTitle, programDays) = generated
                                val program = com.example.data.local.WorkoutProgram(
                                    title = programTitle,
                                    daysJson = com.example.data.model.ProgramDaysJson.toJson(programDays),
                                    source = "ai"
                                )
                                val synced = saveWorkoutProgram(program)
                                val outline = programDays.mapIndexed { index, day ->
                                    "Day ${index + 1}: " + (if (day.isRestDay || day.plan == null) "Rest" else day.label.ifBlank { day.plan.title })
                                }.joinToString("; ")
                                val syncNote = if (synced) "" else " (saved on this phone; cloud sync failed)"
                                "Program \"$programTitle\" with ${programDays.size} days was created and saved to the Programs tab (Exercise > Programs)$syncNote. $outline"
                            } else {
                                "Could not create the program: " + (result.exceptionOrNull()?.message ?: "please try again.")
                            }
                        }
                        "generate_recipe" -> {
                            val query = fnArgs.optString("query", "a healthy recipe")
                            generatePremiumRecipe(query, profile)
                        }
                        else -> "Unknown function: $fnName"
                    }
                } catch (e: Exception) {
                    "Error executing $fnName: ${e.message}"
                }

                if (fnName == "generate_recipe") {
                    functionResultText.lines()
                        .map { it.trim() }
                        .filter { it.startsWith("YOUTUBE_SEARCH:") && it.substringAfter("YOUTUBE_SEARCH:").isNotBlank() }
                        .forEach { if (it !in recipeVideoLines) recipeVideoLines.add(it) }
                }

                val callId = functionCall.optString("id", "")
                contents.put(org.json.JSONObject().apply {
                    put("role", "function")
                    put("parts", org.json.JSONArray().put(org.json.JSONObject().apply {
                        put("functionResponse", org.json.JSONObject().apply {
                            if (callId.isNotBlank()) put("id", callId)
                            put("name", fnName)
                            put("response", org.json.JSONObject().apply {
                                put("name", fnName)
                                put("content", functionResultText)
                            })
                        })
                    }))
                })
                continue
            }

            val text = firstPart?.optString("text")
            if (!text.isNullOrBlank()) {
                val finalText = text.trim()
                val missingVideoLines = recipeVideoLines.filter { it !in finalText }
                val replyText = if (missingVideoLines.isEmpty()) finalText
                    else finalText + "\n\n" + missingVideoLines.joinToString("\n")
                return@withContext AssistantResult.Text(replyText)
            }
            return@withContext AssistantResult.Text("Sorry, I couldn't process that. Please try again.")
        }
        AssistantResult.Text("Sorry, that took too many steps to process. Please try rephrasing.")
        } catch (e: Exception) {
            // Tool-calling failed outright (e.g. this API key/project doesn't have
            // function-calling access, separate from ordinary quota limits) --
            // fall back to a plain conversational reply using the same
            // already-proven request path every other AI feature in this app
            // uses, so the assistant still responds instead of showing a raw error.
            android.util.Log.e("UniversalAssistant", "Tool-calling request failed, falling back to plain chat", e)
            try {
                val fallbackSystemInstruction = """
                    You are KardIQ AI, a friendly health assistant. You can't currently take actions
                    like logging food or generating a diet chart/workout in this conversation --
                    just have a normal, helpful conversation and give general guidance based on
                    what the user tells you. You are not a doctor -- frame suggestions as general
                    wellness guidance, never a diagnosis, and never claim certainty about a medical condition.
                """.trimIndent() + "\n\n" + aiResponseStyle(150, followUps = true)
                val fallbackRequest = GenerateContentRequest(
                    contents = (chatHistory + ChatMessage(userMessage, true)).map { msg ->
                        Content(role = if (msg.isUser) "user" else "model", parts = listOf(Part(text = msg.text)))
                    },
                    systemInstruction = Content(parts = listOf(Part(text = fallbackSystemInstruction)))
                )
                val fallbackResponse = executeGeminiCallWithBackoff(fallbackRequest)
                val fallbackText = fallbackResponse.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text?.trim()
                AssistantResult.Text(
                    (fallbackText ?: "Sorry, I couldn't process that. Please try again.") +
                        "\n\n(Note: I can't take actions like logging food or generating plans right now -- just chatting for the moment.)"
                )
            } catch (fallbackError: Exception) {
                AssistantResult.Text("Sorry, something went wrong: ${fallbackError.message ?: fallbackError.toString()}")
            }
        }
    }




    fun getAllSavedCharts() = savedDietChartDao.getAllSavedCharts()
    suspend fun saveDietChart(chart: com.example.data.local.SavedDietChart): Boolean {
        savedDietChartDao.insertChart(chart)
        return FirebaseManager.syncSavedDietChart(chart)
    }

    suspend fun deleteDietChart(chart: com.example.data.local.SavedDietChart): Boolean {
        savedDietChartDao.deleteChart(chart)
        return FirebaseManager.deleteSavedDietChart(chart)
    }
    
    fun getAllSavedWorkouts() = savedWorkoutDao.getAllSavedWorkouts()
    
    suspend fun saveWorkout(workout: com.example.data.local.SavedWorkout): Boolean {
        savedWorkoutDao.insertWorkout(workout)
        return FirebaseManager.syncSavedWorkout(workout)
    }
    
    suspend fun deleteWorkout(workout: com.example.data.local.SavedWorkout): Boolean {
        savedWorkoutDao.deleteWorkout(workout)
        return FirebaseManager.deleteSavedWorkout(workout)
    }

    fun getAllWorkoutPrograms(): kotlinx.coroutines.flow.Flow<List<com.example.data.local.WorkoutProgram>> = workoutProgramDao?.getAll() ?: kotlinx.coroutines.flow.flowOf(emptyList())
    suspend fun getWorkoutProgramsOnce(): List<com.example.data.local.WorkoutProgram> = workoutProgramDao?.getAllOnce() ?: emptyList()
    suspend fun saveWorkoutProgram(program: com.example.data.local.WorkoutProgram): Boolean { workoutProgramDao?.upsert(program); return FirebaseManager.syncWorkoutProgram(program) }
    suspend fun deleteWorkoutProgram(cloudId: String): Boolean { workoutProgramDao?.delete(cloudId); return FirebaseManager.deleteWorkoutProgram(cloudId) }

    fun getAllSavedChats() = savedChatDao.getAllSavedChats()

    suspend fun saveChat(chat: com.example.data.local.SavedChat): Boolean {
        savedChatDao.insertChat(chat)
        return FirebaseManager.syncSavedChat(chat)
    }

    suspend fun deleteChat(chat: com.example.data.local.SavedChat): Boolean {
        savedChatDao.deleteChat(chat)
        return FirebaseManager.deleteSavedChat(chat)
    }

    // ------------------------------------------------------------------ cycle tracker

    fun observePeriods(): kotlinx.coroutines.flow.Flow<List<com.example.data.local.PeriodLog>> =
        cycleDao?.observePeriods() ?: kotlinx.coroutines.flow.flowOf(emptyList())

    fun observeCycleDays(): kotlinx.coroutines.flow.Flow<List<com.example.data.local.CycleDayLog>> =
        cycleDao?.observeDays() ?: kotlinx.coroutines.flow.flowOf(emptyList())

    suspend fun getCycleDay(date: String): com.example.data.local.CycleDayLog? = cycleDao?.getDay(date)

    fun observeFasting(): kotlinx.coroutines.flow.Flow<List<com.example.data.local.FastingLog>> =
        cycleDao?.observeFasting() ?: kotlinx.coroutines.flow.flowOf(emptyList())

    suspend fun getFasting(date: String): com.example.data.local.FastingLog? = cycleDao?.getFasting(date)

    /** Sets what happened on a fasting day (a FastingType code; 0 clears it). */
    suspend fun setFasting(date: String, typeCode: Int) {
        val dao = cycleDao ?: return
        val entry = com.example.data.local.FastingLog(date = date, type = typeCode, updatedAt = System.currentTimeMillis())
        dao.upsertFasting(entry)
        syncScope.launch { FirebaseManager.syncFasting(entry) }
    }

    suspend fun getLivePeriods(): List<com.example.data.local.PeriodLog> =
        cycleDao?.getAllPeriodsIncludingRemoved()?.filter { !it.removed } ?: emptyList()

    /** Starts a period on [date] unless a logged period already covers that day. Returns the period that covers it. */
    suspend fun startPeriod(date: String): com.example.data.local.PeriodLog? {
        val dao = cycleDao ?: return null
        val live = dao.getAllPeriodsIncludingRemoved().filter { !it.removed }
        live.firstOrNull { it.startDate <= date && (if (it.endDate.isBlank()) date == it.startDate else date <= it.endDate) }?.let { return it }
        val period = com.example.data.local.PeriodLog(startDate = date)
        dao.upsertPeriod(period)
        syncScope.launch { FirebaseManager.syncPeriod(period) }
        return period
    }

    /**
     * Stores a period that Health Connect already has, unless a logged period starts within 3 days of it
     * (the same period recorded by another app). Returns the new period, or null when nothing was added.
     */
    suspend fun importPeriod(start: java.time.LocalDate, end: java.time.LocalDate?): com.example.data.local.PeriodLog? {
        val dao = cycleDao ?: return null
        val live = dao.getAllPeriodsIncludingRemoved().filter { !it.removed }
        val nearExisting = live.any {
            try { Math.abs(java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.parse(it.startDate), start)) <= 3 } catch (e: Exception) { false }
        }
        if (nearExisting) return null
        val period = com.example.data.local.PeriodLog(startDate = start.toString(), endDate = end?.toString() ?: "")
        dao.upsertPeriod(period)
        syncScope.launch { FirebaseManager.syncPeriod(period) }
        return period
    }

    /** Ends the most recent period that started on or before [date] and has no end yet. */
    suspend fun endPeriod(date: String): com.example.data.local.PeriodLog? {
        val dao = cycleDao ?: return null
        val open = dao.getAllPeriodsIncludingRemoved()
            .filter { !it.removed && it.startDate <= date && it.endDate.isBlank() }
            .maxByOrNull { it.startDate } ?: return null
        val updated = open.copy(endDate = date, updatedAt = System.currentTimeMillis())
        dao.upsertPeriod(updated)
        syncScope.launch { FirebaseManager.syncPeriod(updated) }
        return updated
    }

    suspend fun removePeriod(cloudId: String) {
        val dao = cycleDao ?: return
        val period = dao.getPeriod(cloudId) ?: return
        dao.upsertPeriod(period.copy(removed = true, updatedAt = System.currentTimeMillis()))
        syncScope.launch { FirebaseManager.deletePeriodRemote(cloudId) }
    }

    suspend fun saveCycleDay(day: com.example.data.local.CycleDayLog) {
        val dao = cycleDao ?: return
        val stamped = day.copy(updatedAt = System.currentTimeMillis())
        dao.upsertDay(stamped)
        syncScope.launch { FirebaseManager.syncCycleDay(stamped) }
    }

    /** Deletes all cycle data in the cloud first; only when that worked is the phone's copy cleared too (otherwise it would come back). */
    suspend fun deleteAllCycleData(): Boolean {
        val dao = cycleDao ?: return true
        if (!FirebaseManager.deleteAllCycleDataRemote()) return false
        dao.clearPeriods()
        dao.clearDays()
        dao.clearFasting()
        return true
    }

    /** Backup restore: a backed-up item is stored only when it is missing here or newer than the copy here. */
    suspend fun mergeCycleBackup(
        periods: List<com.example.data.local.PeriodLog>,
        days: List<com.example.data.local.CycleDayLog>,
        fasting: List<com.example.data.local.FastingLog> = emptyList()
    ) {
        val dao = cycleDao ?: return
        for (p in periods) {
            val local = dao.getPeriod(p.cloudId)
            if (local == null || p.updatedAt > local.updatedAt) dao.upsertPeriod(p)
        }
        for (d in days) {
            val local = dao.getDay(d.date)
            if (local == null || d.updatedAt > local.updatedAt) dao.upsertDay(d)
        }
        for (f in fasting) {
            val local = dao.getFasting(f.date)
            if (local == null || f.updatedAt > local.updatedAt) dao.upsertFasting(f)
        }
        reconcileCycleData()
    }

    /** Two-way catch-up with the cloud (newest wins; a deletion marker beats a live copy). Returns the number of local changes, or -1. */
    suspend fun reconcileCycleData(): Int {
        val dao = cycleDao ?: return -1
        if (com.google.firebase.auth.FirebaseAuth.getInstance().currentUser == null) return -1
        var changes = 0
        var anyOk = false

        val periodPull = FirebaseManager.fetchCollection("period_logs", com.example.data.local.PeriodLog::class.java)
        if (periodPull != null) {
            anyOk = true
            val remoteLive = periodPull.live.map { it.item.copy(cloudId = it.id) }
            val plan = com.example.data.cycle.LwwSyncPlanner.plan(
                dao.getAllPeriodsIncludingRemoved(), remoteLive, periodPull.deletedIds,
                { it.cloudId }, { it.updatedAt }, { it.removed }
            )
            plan.pull.forEach { dao.upsertPeriod(it); changes++ }
            plan.push.forEach { if (it.removed) FirebaseManager.deletePeriodRemote(it.cloudId) else FirebaseManager.syncPeriod(it) }
            plan.removeLocal.forEach { id ->
                dao.getPeriod(id)?.let { dao.upsertPeriod(it.copy(removed = true, updatedAt = System.currentTimeMillis())); changes++ }
            }
            dao.purgeRemovedBefore(System.currentTimeMillis() - 30L * 24L * 60L * 60L * 1000L)
        }

        val dayPull = FirebaseManager.fetchCollection("cycle_days", com.example.data.local.CycleDayLog::class.java)
        if (dayPull != null) {
            anyOk = true
            val remoteLive = dayPull.live.map { it.item.copy(date = it.id) }
            val plan = com.example.data.cycle.LwwSyncPlanner.plan(
                dao.getAllDays(), remoteLive, emptySet(), { it.date }, { it.updatedAt }
            )
            plan.pull.forEach { dao.upsertDay(it); changes++ }
            plan.push.forEach { FirebaseManager.syncCycleDay(it) }
        }

        val fastPull = FirebaseManager.fetchCollection("fasting_days", com.example.data.local.FastingLog::class.java)
        if (fastPull != null) {
            anyOk = true
            val remoteLive = fastPull.live.map { it.item.copy(date = it.id) }
            val plan = com.example.data.cycle.LwwSyncPlanner.plan(
                dao.getAllFasting(), remoteLive, emptySet(), { it.date }, { it.updatedAt }
            )
            plan.pull.forEach { dao.upsertFasting(it); changes++ }
            plan.push.forEach { FirebaseManager.syncFasting(it) }
        }
        return if (anyOk) changes else -1
    }

    fun getMedicalRecords(): kotlinx.coroutines.flow.Flow<List<com.example.data.local.MedicalRecord>> =
        medicalRecordDao?.getAllMedicalRecords() ?: kotlinx.coroutines.flow.flowOf(emptyList())

    suspend fun addMedicalRecord(record: com.example.data.local.MedicalRecord): Boolean {
        medicalRecordDao?.insertMedicalRecord(record)
        return FirebaseManager.syncMedicalRecord(record)
    }

    suspend fun deleteMedicalRecord(record: com.example.data.local.MedicalRecord): Boolean {
        medicalRecordDao?.deleteMedicalRecord(record)
        return FirebaseManager.deleteMedicalRecordRemote(record.cloudId)
    }

    suspend fun resolveYoutubeVideoId(searchQuery: String): String? = withContext(Dispatchers.IO) {
        val trimmedQuery = searchQuery.trim()
        val normalizedQuery = trimmedQuery.lowercase()
        if (normalizedQuery.isBlank()) return@withContext null

        try {
            val cached = youtubeVideoCacheDao?.getByQuery(normalizedQuery)
            if (cached != null && cached.videoId.isNotBlank()) {
                return@withContext cached.videoId
            }
        } catch (e: Exception) {
            // Proceed to network on cache failure
        }

        val apiKey = try {
            val key = com.example.BuildConfig.YOUTUBE_API_KEY
            if (key.isBlank() || key.startsWith("MY_YOUTUBE_API_KEY") || key == "default") null else key
        } catch (e: Throwable) {
            null
        }

        if (apiKey == null) {
            return@withContext null
        }

        try {
            val response = com.example.data.remote.YouTubeClient.service.searchVideo(
                query = trimmedQuery,
                apiKey = apiKey
            )
            val videoId = response.items?.firstOrNull()?.id?.videoId
            if (!videoId.isNullOrBlank()) {
                try {
                    youtubeVideoCacheDao?.insert(
                        com.example.data.local.YoutubeVideoCache(
                            query = normalizedQuery,
                            videoId = videoId
                        )
                    )
                } catch (e: Exception) {
                    // Ignore cache insert error
                }
                videoId
            } else {
                null
            }
        } catch (e: Exception) {
            // 403 quota exceeded, bad key, or network failure - return null without crashing
            null
        }
    }

    private var cachedExerciseLibrary: List<com.example.data.local.LibraryExercise>? = null

    suspend fun getExerciseLibrary(context: android.content.Context): List<com.example.data.local.LibraryExercise> = withContext(Dispatchers.IO) {
        cachedExerciseLibrary?.let { return@withContext it }
        try {
            val json = context.assets.open("exercises.json").bufferedReader().use { it.readText() }
            val listType = com.squareup.moshi.Types.newParameterizedType(
                List::class.java,
                com.example.data.local.LibraryExercise::class.java
            )
            val adapter = com.example.data.remote.RetrofitClient.moshi.adapter<List<com.example.data.local.LibraryExercise>>(listType)
            val parsed = adapter.fromJson(json) ?: emptyList()
            cachedExerciseLibrary = parsed
            parsed
        } catch (e: Exception) {
            android.util.Log.e("AppRepository", "Error loading exercise library", e)
            emptyList()
        }
    }
}