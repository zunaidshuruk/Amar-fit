package com.example.presentation.subscription

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.subscription.AdminSubscriptionRow
import com.example.data.subscription.AiContentReport
import com.example.data.subscription.SubscriptionRules
import com.example.data.subscription.SubscriptionTier
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val DAY_MS = 86_400_000L

@Composable
fun AdminSubscriptionsScreen(
    subscriptionViewModel: SubscriptionViewModel,
    onNavigateBack: () -> Unit
) {
    val state by subscriptionViewModel.uiState.collectAsState()
    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf("all") }
    var selectedTab by remember { mutableStateOf("subscriptions") }
    var editingRow by remember { mutableStateOf<AdminSubscriptionRow?>(null) }

    LaunchedEffect(state.isAdmin) {
        if (state.isAdmin) {
            subscriptionViewModel.loadAdminData()
        }
    }

    if (state.adminActionMessage != null) {
        AlertDialog(
            onDismissRequest = { subscriptionViewModel.clearAdminMessage() },
            title = { Text("Admin Panel") },
            text = { Text(state.adminActionMessage.orEmpty()) },
            confirmButton = {
                TextButton(onClick = { subscriptionViewModel.clearAdminMessage() }) {
                    Text("OK")
                }
            }
        )
    }

    editingRow?.let { row ->
        EditSubscriptionDialog(
            row = row,
            onDismiss = { editingRow = null },
            onSave = { tier, status, expiresAt, note ->
                subscriptionViewModel.adminUpdateSubscription(row, tier, status, expiresAt, note)
                editingRow = null
            },
            onResetCredits = {
                subscriptionViewModel.adminResetCredits(row)
                editingRow = null
            }
        )
    }

    val filteredRows = remember(state.adminRows, searchQuery, selectedFilter) {
        val q = searchQuery.trim().lowercase(Locale.US)
        state.adminRows.filter { row ->
            val matchesFilter = when (selectedFilter) {
                "basic" -> row.effectiveTier == SubscriptionTier.BASIC
                "pro" -> row.effectiveTier == SubscriptionTier.PRO
                "max" -> row.effectiveTier == SubscriptionTier.MAX
                "pending" -> row.hasPendingVerification
                else -> true
            }
            val matchesQuery = q.isEmpty() ||
                row.displayName.lowercase(Locale.US).contains(q) ||
                row.email.lowercase(Locale.US).contains(q) ||
                row.friendCode.lowercase(Locale.US).contains(q) ||
                row.uid.lowercase(Locale.US).contains(q)
            matchesFilter && matchesQuery
        }
    }

    val basicCount = remember(state.adminRows) { state.adminRows.count { it.effectiveTier == SubscriptionTier.BASIC } }
    val proCount = remember(state.adminRows) { state.adminRows.count { it.effectiveTier == SubscriptionTier.PRO } }
    val maxCount = remember(state.adminRows) { state.adminRows.count { it.effectiveTier == SubscriptionTier.MAX } }
    val estMrrBdt = remember(state.adminRows) { SubscriptionRules.estimateMrrBdt(state.adminRows) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onNavigateBack,
                    modifier = Modifier.testTag("admin_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }
                Text(
                    text = "Admin: Subscriptions",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f)
                )
                if (state.isAdmin) {
                    IconButton(
                        onClick = { subscriptionViewModel.loadAdminData() },
                        modifier = Modifier.testTag("admin_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        if (!state.isAdmin) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(20.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Admin access required",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "Only verified project administrators can view or modify user subscriptions.",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            return@LazyColumn
        }

        // KPI Summary Card
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(MaterialTheme.colorScheme.primary)
                    .padding(16.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Est. Monthly Revenue",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f)
                    )
                    Text(
                        text = String.format(Locale.US, "BDT %,d / mo", estMrrBdt),
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        KpiPill("Total", state.adminRows.size.toString())
                        KpiPill("Basic", basicCount.toString())
                        KpiPill("Pro", proCount.toString())
                        KpiPill("Max", maxCount.toString())
                    }
                }
            }
        }

        // Section tabs
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = selectedTab == "subscriptions",
                    onClick = { selectedTab = "subscriptions" },
                    label = { Text(String.format(Locale.US, "Users (%d)", state.adminRows.size)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                FilterChip(
                    selected = selectedTab == "reports",
                    onClick = { selectedTab = "reports" },
                    label = {
                        val openCount = state.aiReports.count { it.status == "open" }
                        Text(String.format(Locale.US, "AI Reports (%d)", openCount))
                    },
                    leadingIcon = {
                        Icon(Icons.Default.Flag, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        if (state.isLoadingAdmin) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(10.dp))
                    Text("Loading from Firestore...", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        state.adminError?.let { err ->
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(14.dp)
                ) {
                    Text(
                        text = err,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        if (selectedTab == "subscriptions") {
            item {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search name, email, code, or UID") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("admin_search_input"),
                    shape = RoundedCornerShape(14.dp)
                )
            }
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("all" to "All", "basic" to "Basic", "pro" to "Pro", "max" to "Max", "pending" to "Pending").forEach { (id, label) ->
                        FilterChip(
                            selected = selectedFilter == id,
                            onClick = { selectedFilter = id },
                            label = { Text(label) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            if (!state.isLoadingAdmin && filteredRows.isEmpty()) {
                item {
                    Text(
                        text = "No matching users found.",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }
            }

            items(filteredRows, key = { it.uid }) { row ->
                AdminUserRowCard(row = row, onEdit = { editingRow = row })
            }
        } else {
            if (!state.isLoadingAdmin && state.aiReports.isEmpty()) {
                item {
                    Text(
                        text = "No AI reports yet.",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }
            }
            items(state.aiReports, key = { it.id }) { report ->
                AiReportCard(
                    report = report,
                    onMarkReviewed = { subscriptionViewModel.adminMarkReportReviewed(report.id) }
                )
            }
        }
    }
}

@Composable
private fun KpiPill(label: String, value: String) {
    Column(horizontalAlignment = Alignment.Start) {
        Text(
            text = label,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.78f)
        )
        Text(
            text = value,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onPrimary
        )
    }
}

@Composable
private fun AdminUserRowCard(row: AdminSubscriptionRow, onEdit: () -> Unit) {
    val tier = row.effectiveTier
    val sub = row.subscription
    val expiryText = if (sub != null && sub.expiresAt > 0L) {
        "Expires ${SimpleDateFormat("dd MMM yyyy", Locale.US).format(Date(sub.expiresAt))}"
    } else {
        if (tier == SubscriptionTier.BASIC) "Free plan" else "No expiry"
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable { onEdit() }
            .padding(14.dp)
            .testTag("admin_user_row_${row.uid}")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = row.displayName,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = tier.displayName,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (tier == SubscriptionTier.BASIC) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (tier == SubscriptionTier.BASIC) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.primary)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                    if (row.hasPendingVerification) {
                        Text(
                            text = "Pending",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                }
                if (row.email.isNotBlank()) {
                    Text(
                        text = row.email,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val creditText = tier.monthlyAiCredits?.let {
                    String.format(Locale.US, "AI: %d/%d", row.creditsUsedThisMonth, it)
                } ?: String.format(Locale.US, "AI: %d (Unlimited)", row.creditsUsedThisMonth)
                Text(
                    text = "$expiryText · $creditText · ${row.uid.take(8)}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onEdit) {
                Icon(
                    imageVector = Icons.Default.Edit,
                    contentDescription = "Edit subscription",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun AiReportCard(report: AiContentReport, onMarkReviewed: () -> Unit) {
    val dateStr = if (report.createdAt > 0L) {
        SimpleDateFormat("dd MMM yyyy HH:mm", Locale.US).format(Date(report.createdAt))
    } else {
        "Unknown time"
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = report.reason.replace('_', ' ').replaceFirstChar { it.uppercase() },
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = report.status.uppercase(Locale.US),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (report.status == "open") MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
                )
            }
            Text(
                text = "$dateStr · ${report.source}",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (report.note.isNotBlank()) {
                Text(
                    text = "User note: ${report.note}",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
            if (report.snippet.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.background)
                        .padding(10.dp)
                ) {
                    Text(
                        text = report.snippet,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (report.status == "open") {
                OutlinedButton(
                    onClick = onMarkReviewed,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Mark Reviewed")
                }
            }
        }
    }
}

@Composable
private fun EditSubscriptionDialog(
    row: AdminSubscriptionRow,
    onDismiss: () -> Unit,
    onSave: (SubscriptionTier, String, Long, String) -> Unit,
    onResetCredits: () -> Unit
) {
    var selectedTier by remember(row) { mutableStateOf(row.effectiveTier) }
    var selectedStatus by remember(row) { mutableStateOf(row.subscription?.status ?: "active") }
    var expiresAt by remember(row) { mutableLongStateOf(row.subscription?.expiresAt ?: 0L) }
    var note by remember(row) { mutableStateOf(row.subscription?.adminNote.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit: ${row.displayName}") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "UID: ${row.uid}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text("Plan Tier", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SubscriptionTier.entries.forEach { tier ->
                        FilterChip(
                            selected = selectedTier == tier,
                            onClick = { selectedTier = tier },
                            label = { Text(tier.displayName) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }

                Text("Status", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SubscriptionRules.VALID_STATUSES.forEach { st ->
                        FilterChip(
                            selected = selectedStatus == st,
                            onClick = { selectedStatus = st },
                            label = { Text(st.replaceFirstChar { it.uppercase() }) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }

                Text(
                    text = if (expiresAt > 0L) {
                        "Expires: ${SimpleDateFormat("dd MMM yyyy", Locale.US).format(Date(expiresAt))}"
                    } else {
                        "Expires: No expiry"
                    },
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(onClick = { expiresAt = System.currentTimeMillis() + 30L * DAY_MS }) {
                        Text("+1m")
                    }
                    OutlinedButton(onClick = { expiresAt = System.currentTimeMillis() + 90L * DAY_MS }) {
                        Text("+3m")
                    }
                    OutlinedButton(onClick = { expiresAt = System.currentTimeMillis() + 365L * DAY_MS }) {
                        Text("+1y")
                    }
                    OutlinedButton(onClick = { expiresAt = 0L }) {
                        Text("None")
                    }
                }

                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(500) },
                    label = { Text("Admin note") },
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedButton(
                    onClick = onResetCredits,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(String.format(Locale.US, "Reset AI credits (%d used)", row.creditsUsedThisMonth))
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(selectedTier, selectedStatus, expiresAt, note) }) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
