package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.subscription.SubscriptionRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val AI_REPORT_REASONS = listOf(
    "inaccurate" to "Inaccurate",
    "harmful" to "Harmful / unsafe",
    "offensive" to "Offensive",
    "medical_claim" to "Medical claim",
    "other" to "Other"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiMessageCard(
    text: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 14.sp,
    showFollowUps: Boolean = false,
    onFollowUp: ((String) -> Unit)? = null,
    reportSource: String = "assistant"
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    var showReportDialog by remember { mutableStateOf(false) }
    var selectedReason by remember { mutableStateOf("inaccurate") }
    var reportNote by remember { mutableStateOf("") }
    var reported by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    if (showReportDialog) {
        AlertDialog(
            onDismissRequest = { showReportDialog = false },
            title = { Text("Report AI response") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Flag inaccurate, unsafe, or inappropriate AI output so our team can review it.",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AI_REPORT_REASONS.forEach { (id, label) ->
                            FilterChip(
                                selected = selectedReason == id,
                                onClick = { selectedReason = id },
                                label = { Text(label) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                    OutlinedTextField(
                        value = reportNote,
                        onValueChange = { reportNote = it.take(500) },
                        label = { Text("Optional note") },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 3
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showReportDialog = false
                        val snippet = cleanTextForCopy(text).take(600)
                        val note = reportNote
                        val reason = selectedReason
                        reportNote = ""
                        scope.launch {
                            SubscriptionRepository.submitAiReport(
                                reason = reason,
                                note = note,
                                snippet = snippet,
                                source = reportSource
                            ).onSuccess {
                                reported = true
                                Toast.makeText(context, "Thanks. Your report has been sent.", Toast.LENGTH_SHORT).show()
                            }.onFailure {
                                Toast.makeText(context, "Could not send report. Please sign in and try again.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                ) {
                    Text("Submit report")
                }
            },
            dismissButton = {
                TextButton(onClick = { showReportDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    val (bodyText, followUps) = remember(text) { splitFollowUps(text) }

    val shape = RoundedCornerShape(
        topStart = 16.dp,
        topEnd = 16.dp,
        bottomEnd = 16.dp,
        bottomStart = 4.dp
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f), shape)
            .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(13.dp)
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Text(
                text = "KardIQ AI",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.weight(1f))

            IconButton(
                onClick = { showReportDialog = true },
                modifier = Modifier.testTag("ai_report_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Flag,
                    contentDescription = "Report AI response",
                    tint = if (reported) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }

            IconButton(
                onClick = {
                    val cleaned = cleanTextForCopy(text)
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("KardIQ AI", cleaned))
                    copied = true
                },
                modifier = Modifier.testTag("ai_copy_button")
            ) {
                Icon(
                    imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                    contentDescription = "Copy answer",
                    tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        Box(modifier = Modifier.padding(end = 8.dp)) {
            MarkdownText(
                text = bodyText,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = fontSize
            )
        }

        if (showFollowUps && onFollowUp != null && followUps.isNotEmpty()) {
            Spacer(modifier = Modifier.height(12.dp))
            FlowRow(
                modifier = Modifier.padding(end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                followUps.forEach { question ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(16.dp))
                            .clickable(role = Role.Button) { onFollowUp(question) }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = question,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "General wellness info, not medical advice.",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
            modifier = Modifier.padding(end = 8.dp)
        )
    }
}

private fun splitFollowUps(text: String): Pair<String, List<String>> {
    val lines = text.lines()
    val followUpLine = lines.findLast { it.trimStart().startsWith("FOLLOWUPS:") }
        ?: return text to emptyList()

    val rawQuestions = followUpLine.trimStart().removePrefix("FOLLOWUPS:")
    val questions = rawQuestions.split("|")
        .map { it.trim().trim('"') }
        .filter { it.isNotBlank() && it.length <= 80 }
        .take(3)

    val body = lines
        .filterNot { it.trimStart().startsWith("FOLLOWUPS:") }
        .joinToString("\n")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()

    return body to questions
}

private fun cleanTextForCopy(text: String): String {
    val filtered = text.lines()
        .filterNot { line ->
            val trimmed = line.trimStart()
            trimmed.startsWith("YOUTUBE_SEARCH:") || trimmed.startsWith("FOLLOWUPS:")
        }
        .joinToString("\n")
    return filtered.replace(Regex("\n{3,}"), "\n\n").trim()
}
