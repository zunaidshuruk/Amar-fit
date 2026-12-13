package com.example.presentation.social

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.repository.FirebaseManager
import com.example.data.social.BlockReport
import com.example.presentation.viewmodel.ShasthoViewModel

/** Who is being blocked or reported, and from which screen. [report] true opens the report dialog, false the block confirmation. */
data class SafetyTarget(val uid: String, val name: String, val source: BlockReport.Source, val report: Boolean)

/** The three dots with "Report" and "Block". */
@Composable
fun SafetyMenuButton(onReport: () -> Unit, onBlock: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Default.MoreVert, contentDescription = "Report or block")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("Report") },
                leadingIcon = { Icon(Icons.Default.Flag, contentDescription = null) },
                onClick = { open = false; onReport() }
            )
            DropdownMenuItem(
                text = { Text("Block") },
                leadingIcon = { Icon(Icons.Default.Block, contentDescription = null) },
                onClick = { open = false; onBlock() }
            )
        }
    }
}

/**
 * Shows the report dialog or the block confirmation for [target] (nothing when it is null).
 * [onFinished] runs after a block was saved (also when it came from "Also block" in a report), e.g. to leave a chat with that person.
 */
@Composable
fun SafetyDialogs(viewModel: ShasthoViewModel, target: SafetyTarget?, onClear: () -> Unit, onFinished: () -> Unit = {}) {
    if (target == null) return
    if (target.report) {
        ReportDialog(
            name = target.name,
            onSubmit = { reason, note, alsoBlock ->
                viewModel.reportUser(target.uid, target.name, reason, note, target.source, alsoBlock, onFinished)
                onClear()
            },
            onDismiss = onClear
        )
    } else {
        BlockConfirmDialog(
            name = target.name,
            onConfirm = {
                viewModel.blockUser(target.uid, target.name, onFinished)
                onClear()
            },
            onDismiss = onClear
        )
    }
}

@Composable
fun BlockConfirmDialog(name: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Block $name?") },
        text = {
            Text(
                "$name will not be able to send you friend requests, messages or kudos, or see your daily progress. " +
                    "If you are friends, the friendship ends. They are not told that you blocked them. You can unblock them later from the Requests tab."
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Block", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun ReportDialog(name: String, onSubmit: (BlockReport.Reason, String, Boolean) -> Unit, onDismiss: () -> Unit) {
    var reason by remember { mutableStateOf<BlockReport.Reason?>(null) }
    var note by remember { mutableStateOf("") }
    var alsoBlock by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Report $name") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Your report goes to the KardIQ team. $name is not told who reported them.",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                BlockReport.Reason.values().forEach { option ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { reason = option }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = reason == option, onClick = { reason = option })
                        Text(option.label, fontSize = 14.sp)
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(BlockReport.MAX_NOTE_LENGTH) },
                    label = { Text("Details (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 4
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { alsoBlock = !alsoBlock },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = alsoBlock, onCheckedChange = { alsoBlock = it })
                    Text("Also block $name", fontSize = 14.sp)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = reason != null, onClick = { reason?.let { onSubmit(it, note, alsoBlock) } }) { Text("Send report") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** The "Blocked" list with an Unblock button for each person. Adds nothing when nobody is blocked. */
fun LazyListScope.blockedPeopleItems(blocked: List<FirebaseManager.BlockedUser>, onUnblock: (FirebaseManager.BlockedUser) -> Unit) {
    if (blocked.isEmpty()) return
    item {
        Text(
            "Blocked",
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 16.dp)
        )
    }
    items(blocked) { person ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(person.name, fontWeight = FontWeight.Medium)
            TextButton(onClick = { onUnblock(person) }) { Text("Unblock") }
        }
    }
}
