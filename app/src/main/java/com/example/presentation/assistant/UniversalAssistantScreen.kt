package com.example.presentation.assistant

import android.app.Activity
import com.example.presentation.common.bottomSafePadding
import com.example.presentation.common.FullScreenDialog
import com.example.presentation.common.appSafeInsets
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material3.*
import com.example.util.ai.AssistantRouter
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.local.AssistantChatSession
import com.example.data.local.SavedChat
import com.example.presentation.viewmodel.ShasthoViewModel
import com.example.ui.components.AiMessageCard
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalPermissionsApi::class)
@Composable
fun UniversalAssistantScreen(
    viewModel: ShasthoViewModel,
    onNavigateBack: () -> Unit = {},
    starter: String? = null,
    fresh: Boolean = false,
    subscriptionViewModel: com.example.presentation.subscription.SubscriptionViewModel? = null,
    onNavigateToSubscription: () -> Unit = {}
) {
    val subState = subscriptionViewModel?.uiState?.collectAsState()?.value
    var upgradeDialogMessage by remember { mutableStateOf<String?>(null) }

    fun sendWithCreditCheck(prompt: String, requiresDeepReview: Boolean = false) {
        // a message about chest pain, breathing trouble or self-harm must always get through: no upgrade dialog, no credit used
        if (AssistantRouter.isEmergency(prompt)) {
            viewModel.sendUniversalAssistantMessage(prompt)
            return
        }
        val currentSub = subState
        if (currentSub != null) {
            if (requiresDeepReview && !com.example.data.subscription.SubscriptionRules.canUseDeepReview(currentSub.effectiveTier)) {
                upgradeDialogMessage = "Deep Health Review is available on Pro (BDT 150/month) and Max (BDT 250/month). Upgrade to unlock it and go ad-free."
                return
            }
            if (!com.example.data.subscription.SubscriptionRules.canSendAiMessage(currentSub.effectiveTier, currentSub.creditsUsed)) {
                upgradeDialogMessage = if (currentSub.effectiveTier == com.example.data.subscription.SubscriptionTier.BASIC) {
                    "You have used all 15 free AI credits for this month. Upgrade to Pro (150 credits, BDT 150/month) or Max (Unlimited, BDT 250/month) to keep chatting."
                } else {
                    "You have used all 150 Pro AI credits for this month. Upgrade to Max (BDT 250/month) for unlimited AI credits and Offline AI."
                }
                return
            }
            subscriptionViewModel?.consumeAiCreditIfLimited()
        }
        viewModel.sendUniversalAssistantMessage(prompt)
    }

    if (upgradeDialogMessage != null) {
        AlertDialog(
            onDismissRequest = { upgradeDialogMessage = null },
            title = { Text("Upgrade your plan") },
            text = { Text(upgradeDialogMessage.orEmpty()) },
            confirmButton = {
                TextButton(
                    onClick = {
                        upgradeDialogMessage = null
                        onNavigateToSubscription()
                    }
                ) {
                    Text("View plans")
                }
            },
            dismissButton = {
                TextButton(onClick = { upgradeDialogMessage = null }) {
                    Text("Later")
                }
            }
        )
    }

    var starterHandled by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(starter, fresh) {
        if (fresh && !starterHandled) {
            starterHandled = true
            viewModel.startNewAssistantChat()
        } else if (!starter.isNullOrBlank() && !starterHandled) {
            starterHandled = true
            viewModel.startNewAssistantChat()
            sendWithCreditCheck(starter)
        }
    }

    val messages by viewModel.activeAssistantMessages.collectAsState()
    val sessions by viewModel.assistantSessions.collectAsState()
    val legacyChats by viewModel.savedChats.collectAsState()
    val selectedTab by viewModel.universalAssistantTab.collectAsState()
    val isLoading by viewModel.isLoadingUniversalAssistant.collectAsState()
    val statusMessage by viewModel.universalAssistantStatus.collectAsState()
    val loggedConfirmation by viewModel.foodChatLoggedConfirmation.collectAsState()
    val pendingEntry by viewModel.pendingFoodLogEntry.collectAsState()
    val pendingEntries by viewModel.pendingFoodLogEntries.collectAsState()
    val reviewPending = pendingEntry != null || pendingEntries.isNotEmpty()

    var input by remember { mutableStateOf("") }
    var sessionToDelete by remember { mutableStateOf<AssistantChatSession?>(null) }
    var showClearAllDialog by remember { mutableStateOf(false) }
    var legacyChatToView by remember { mutableStateOf<SavedChat?>(null) }
    var legacyChatToDelete by remember { mutableStateOf<SavedChat?>(null) }

    val listState = rememberLazyListState()
    val context = LocalContext.current

    val micPermissionState = rememberPermissionState(android.Manifest.permission.RECORD_AUDIO)

    val speechRecognizerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spokenText = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
            if (!spokenText.isNullOrBlank()) {
                input = if (input.isBlank()) spokenText else "$input $spokenText"
            }
        }
    }

    fun launchVoiceInput() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Ask me anything about your health...")
        }
        try {
            speechRecognizerLauncher.launch(intent)
        } catch (e: Exception) {
            android.widget.Toast.makeText(context, "Voice input isn't available on this device.", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    BackHandler(enabled = reviewPending) {
        viewModel.discardPendingFoodLog()
    }

    LaunchedEffect(Unit) {
        viewModel.loadUniversalAssistantHistory()
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    LaunchedEffect(loggedConfirmation) {
        loggedConfirmation?.let {
            android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show()
            viewModel.clearFoodChatLoggedConfirmation()
        }
    }

    // Confirmation dialog for deleting an individual chat session
    sessionToDelete?.let { session ->
        AlertDialog(
            onDismissRequest = { sessionToDelete = null },
            title = { Text("Delete Conversation") },
            text = { Text("Are you sure you want to delete \"${session.title}\"? This action cannot be undone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteAssistantSession(session.id)
                        sessionToDelete = null
                    }
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { sessionToDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Confirmation dialog for clearing all history
    if (showClearAllDialog) {
        AlertDialog(
            onDismissRequest = { showClearAllDialog = false },
            title = { Text("Clear All History?") },
            text = { Text("This will permanently delete all saved AI conversation sessions.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearAllAssistantHistory()
                        showClearAllDialog = false
                    }
                ) {
                    Text("Clear All", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (legacyChatToView != null) {
        FullScreenDialog(
            onDismissRequest = { legacyChatToView = null }
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background
            ) {
                Box(modifier = Modifier.fillMaxSize().windowInsetsPadding(appSafeInsets())) {
                    LegacyChatViewer(chat = legacyChatToView!!, onBack = { legacyChatToView = null })
                }
            }
        }
    }

    legacyChatToDelete?.let { chat ->
        AlertDialog(
            onDismissRequest = { legacyChatToDelete = null },
            title = { Text("Delete Conversation") },
            text = { Text("Are you sure you want to delete this saved chat? This action cannot be undone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteChat(chat)
                        legacyChatToDelete = null
                    }
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { legacyChatToDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            "KardIQ AI Assistant",
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            buildString {
                                append(
                                    if (selectedTab == 0) {
                                        if (messages.isEmpty()) "Fresh chat window" else "${messages.size} messages"
                                    } else {
                                        "${sessions.size} saved conversations"
                                    }
                                )
                                subState?.let { s ->
                                    val rem = s.creditsRemaining
                                    if (rem != null) {
                                        append(String.format(Locale.US, " · %d credits left", rem))
                                    } else {
                                        append(" · Unlimited AI")
                                    }
                                }
                            },
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.clickable { onNavigateToSubscription() }
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    FilledTonalButton(
                        onClick = {
                            viewModel.startNewAssistantChat()
                            input = ""
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .testTag("new_chat_button")
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = "New Chat",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("New Chat", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            )
        },
        bottomBar = {
            // Only show input bar when in Chat tab
            if (selectedTab == 0) {
                Surface(
                    tonalElevation = 2.dp,
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .bottomSafePadding()
                            .imePadding()
                    ) {
                        if (!isLoading && !reviewPending) {
                            val activeMsgs by viewModel.activeAssistantMessages.collectAsState()
                            val hasAssistantMsg = activeMsgs.any { !it.isUser }
                            val lastUserMsg = activeMsgs.lastOrNull { it.isUser }?.text.orEmpty()

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                SuggestionChip(
                                    onClick = { sendWithCreditCheck(AssistantRouter.DEEP_REVIEW_PROMPT, requiresDeepReview = true) },
                                    label = { Text("Deep review", fontSize = 12.sp, fontWeight = FontWeight.Medium) },
                                    icon = { Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(14.dp)) },
                                    shape = RoundedCornerShape(16.dp)
                                )
                                if (hasAssistantMsg && lastUserMsg.isNotBlank()) {
                                    SuggestionChip(
                                        onClick = { sendWithCreditCheck(AssistantRouter.GO_DEEPER_PREFIX + lastUserMsg) },
                                        label = { Text("Go deeper", fontSize = 12.sp, fontWeight = FontWeight.Medium) },
                                        icon = { Icon(Icons.Default.TrendingUp, contentDescription = null, modifier = Modifier.size(14.dp)) },
                                        shape = RoundedCornerShape(16.dp)
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            IconButton(
                                onClick = {
                                    if (micPermissionState.status.isGranted) {
                                        launchVoiceInput()
                                    } else {
                                        micPermissionState.launchPermissionRequest()
                                    }
                                },
                                enabled = !isLoading && !reviewPending,
                                modifier = Modifier.testTag("assistant_mic_button")
                            ) {
                                Icon(
                                    Icons.Default.Mic,
                                    contentDescription = "Voice input",
                                    tint = if (!isLoading && !reviewPending) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                )
                            }
                            OutlinedTextField(
                                value = input,
                                onValueChange = { input = it },
                                placeholder = { Text("Ask about meals, workouts, trends...", fontSize = 14.sp) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("assistant_input"),
                                shape = RoundedCornerShape(24.dp),
                                enabled = !isLoading && !reviewPending,
                                maxLines = 4
                            )
                            IconButton(
                                onClick = {
                                    if (input.isNotBlank() && !isLoading && !reviewPending) {
                                        sendWithCreditCheck(input)
                                        input = ""
                                    }
                                },
                                enabled = input.isNotBlank() && !isLoading && !reviewPending,
                                modifier = Modifier.testTag("assistant_send_button")
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "Send",
                                    tint = if (input.isNotBlank() && !isLoading && !reviewPending) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Navigation Tabs between Chat Window and History Tab
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                ) {
                    Button(
                        onClick = { viewModel.setUniversalAssistantTab(0) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (selectedTab == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = if (selectedTab == 0) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 4.dp)
                            .testTag("tab_chat"),
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Chat,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            "Chat",
                            fontWeight = if (selectedTab == 0) FontWeight.Bold else FontWeight.Medium,
                            fontSize = 14.sp
                        )
                    }
                    Button(
                        onClick = { viewModel.setUniversalAssistantTab(1) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (selectedTab == 1) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = if (selectedTab == 1) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 4.dp)
                            .testTag("tab_history"),
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Icon(
                            Icons.Default.History,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            "History (${sessions.size})",
                            fontWeight = if (selectedTab == 1) FontWeight.Bold else FontWeight.Medium,
                            fontSize = 14.sp
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                // Content View according to active tab
                if (selectedTab == 0) {
                    // TAB 0: ACTIVE CHAT WINDOW
                    if (messages.isEmpty()) {
                        // Empty chat window
                        EmptyChatState(
                            onSelectSuggestion = { suggestion ->
                                input = suggestion
                            },
                            onSendSuggestion = { suggestion ->
                                sendWithCreditCheck(suggestion)
                            }
                        )
                    } else {
                        // Message list
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(vertical = 12.dp)
                        ) {
                            items(messages) { msg ->
                                if (msg.isUser) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .widthIn(max = 320.dp)
                                                .clip(
                                                    RoundedCornerShape(
                                                        topStart = 16.dp,
                                                        topEnd = 16.dp,
                                                        bottomStart = 16.dp,
                                                        bottomEnd = 4.dp
                                                    )
                                                )
                                                .background(MaterialTheme.colorScheme.primary)
                                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                        ) {
                                            Text(
                                                text = msg.text,
                                                color = MaterialTheme.colorScheme.onPrimary,
                                                fontSize = 14.sp,
                                                lineHeight = 20.sp
                                            )
                                        }
                                    }
                                } else {
                                    AiMessageCard(
                                        text = msg.text,
                                        modifier = Modifier.fillMaxWidth(),
                                        showFollowUps = !isLoading && msg === messages.last(),
                                        onFollowUp = { question -> sendWithCreditCheck(question) },
                                        reportSource = "assistant"
                                    )
                                }
                            }
                            if (isLoading) {
                                item {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.Start
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(16.dp))
                                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(14.dp),
                                                    strokeWidth = 2.dp
                                                )
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text(
                                                    statusMessage ?: "Thinking...",
                                                    fontSize = 13.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            item { Spacer(modifier = Modifier.height(8.dp)) }
                        }
                    }
                } else {
                    // TAB 1: SAVED CHAT HISTORY
                    ChatHistoryTab(
                        sessions = sessions,
                        onOpenSession = { session ->
                            viewModel.openAssistantSession(session)
                        },
                        onDeleteSession = { session ->
                            sessionToDelete = session
                        },
                        onClearAll = {
                            showClearAllDialog = true
                        },
                        onStartNewChat = {
                            viewModel.startNewAssistantChat()
                            input = ""
                        },
                        legacyChats = legacyChats,
                        onOpenLegacyChat = { legacyChatToView = it },
                        onDeleteLegacyChat = { legacyChatToDelete = it }
                    )
                }
            }

            // Overlay for pending food review (shared with food logging)
            pendingEntry?.let { entry ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.75f))
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(24.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(24.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Review Meal",
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            IconButton(onClick = { viewModel.discardPendingFoodLog() }) {
                                Icon(Icons.Default.Close, contentDescription = "Close")
                            }
                        }

                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 12.dp),
                            color = MaterialTheme.colorScheme.outlineVariant
                        )

                        Text(
                            text = "${entry.name} (${entry.calories} kcal)\n\nCategory: ${entry.category} • Meal: ${entry.mealType}${if (entry.description.isNotBlank()) "\n\n" + entry.description else ""}",
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 15.sp,
                            modifier = Modifier
                                .verticalScroll(rememberScrollState())
                                .weight(1f, fill = false)
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceAround
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("Carbs", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("${entry.carbsG.toInt()}g", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("Protein", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("${entry.proteinG.toInt()}g", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("Fat", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("${entry.fatG.toInt()}g", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        Button(
                            onClick = { viewModel.confirmPendingFoodLog() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("confirm_food_log_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary
                            )
                        ) {
                            Text("Awesome! Log this meal")
                        }
                    }
                }
            }

            if (pendingEntries.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.75f))
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(24.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(24.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Review ${pendingEntries.size} food items",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            IconButton(onClick = { viewModel.discardPendingFoodLog() }) {
                                Icon(Icons.Default.Close, contentDescription = "Close")
                            }
                        }

                        Text(
                            text = "Total: ${pendingEntries.sumOf { it.calories }} kcal",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp
                        )

                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 12.dp),
                            color = MaterialTheme.colorScheme.outlineVariant
                        )

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 280.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            pendingEntries.forEachIndexed { index, item ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                        .padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(
                                            text = item.name,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.sp,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${item.mealType} • ${item.calories} kcal • P ${item.proteinG.toInt()}g C ${item.carbsG.toInt()}g F ${item.fatG.toInt()}g",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(
                                        onClick = { viewModel.removePendingFoodLogEntry(index) }
                                    ) {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = "Remove item",
                                            modifier = Modifier.size(20.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        Button(
                            onClick = { viewModel.confirmPendingFoodLogs() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("confirm_food_logs_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary
                            )
                        ) {
                            Text("Log all (${pendingEntries.size})")
                        }

                        Spacer(modifier = Modifier.height(4.dp))

                        TextButton(
                            onClick = { viewModel.discardPendingFoodLog() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Cancel", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyChatState(
    onSelectSuggestion: (String) -> Unit,
    onSendSuggestion: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(68.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(34.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = "How can I help you today?",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "This is a clean, fresh chat window. Ask me to log your food, analyze health trends, generate workouts, or give advice with zero bias from older chats.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 16.dp),
            lineHeight = 20.sp
        )

        Spacer(modifier = Modifier.height(28.dp))

        Text(
            text = "Suggested Questions",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
        )

        Spacer(modifier = Modifier.height(8.dp))

        val starterPrompts = listOf(
            AssistantRouter.DEEP_REVIEW_PROMPT to "Full 30-day health review",
            "🥗 Log grilled chicken salad with avocado for lunch" to "Log meal",
            "📊 Analyze my heart rate and sleep trends this week" to "Health trends",
            "🏃 Suggest a 20-minute bodyweight cardio routine" to "Workout plan",
            "🩺 What foods help keep blood glucose steady after eating?" to "Glucose advice"
        )

        starterPrompts.forEach { (prompt, label) ->
            OutlinedCard(
                onClick = { onSendSuggestion(prompt) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.outlinedCardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = label,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = prompt,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Icon(
                        Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send",
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                        modifier = Modifier
                            .size(16.dp)
                            .padding(start = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatHistoryTab(
    sessions: List<AssistantChatSession>,
    onOpenSession: (AssistantChatSession) -> Unit,
    onDeleteSession: (AssistantChatSession) -> Unit,
    onClearAll: () -> Unit,
    onStartNewChat: () -> Unit,
    legacyChats: List<SavedChat> = emptyList(),
    onOpenLegacyChat: (SavedChat) -> Unit = {},
    onDeleteLegacyChat: (SavedChat) -> Unit = {}
) {
    if (sessions.isEmpty() && legacyChats.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.size(68.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Default.History,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(34.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                "No Chat History Yet",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                "Your previous AI conversations will appear here. Each new chat starts with a fresh memory so you get accurate answers.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(24.dp))

            Button(
                onClick = onStartNewChat,
                shape = RoundedCornerShape(16.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Start a New Chat")
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (sessions.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Past Conversations (${sessions.size})",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(onClick = onClearAll) {
                            Text(
                                "Clear All",
                                color = MaterialTheme.colorScheme.error,
                                fontSize = 13.sp
                            )
                        }
                    }
                }

                items(sessions, key = { it.id }) { session ->
                    ElevatedCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenSession(session) },
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = session.title.ifBlank { "Conversation" },
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = { onDeleteSession(session) }
                                ) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "Delete chat",
                                        tint = MaterialTheme.colorScheme.error.copy(alpha = 0.7f),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }

                            if (session.preview.isNotBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = session.preview,
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    lineHeight = 18.sp
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = formatSessionDate(session.updatedAt),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.outline
                                )
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer
                                ) {
                                    Text(
                                        text = "${session.messageCount} msg${if (session.messageCount == 1) "" else "s"}",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (legacyChats.isNotEmpty()) {
                item {
                    Text(
                        "Older saved chats (${legacyChats.size})",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                }

                items(legacyChats, key = { it.cloudId }) { chat ->
                    ElevatedCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenLegacyChat(chat) },
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = chat.title.ifBlank { "Saved chat" },
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = { onDeleteLegacyChat(chat) }
                                ) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "Delete chat",
                                        tint = MaterialTheme.colorScheme.error.copy(alpha = 0.7f),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = SimpleDateFormat("EEE, d MMM yyyy", Locale.getDefault()).format(Date(chat.createdAt)),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatSessionDate(timestamp: Long): String {
    val now = System.currentTimeMillis()
    val diff = now - timestamp
    val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
    val todayCal = Calendar.getInstance()

    return when {
        diff < 60_000 -> "Just now"
        diff < 3_600_000 -> "${diff / 60_000}m ago"
        cal.get(Calendar.YEAR) == todayCal.get(Calendar.YEAR) &&
        cal.get(Calendar.DAY_OF_YEAR) == todayCal.get(Calendar.DAY_OF_YEAR) -> {
            SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(timestamp))
        }
        else -> {
            SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(timestamp))
        }
    }
}
