package com.example.ui.scheduled

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ScheduleSend
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.sms.MessageReminderManager
import com.example.data.sms.ScheduledMessageManager
import com.example.data.sms.SmsRepository
import com.example.domain.model.MessageReminder
import com.example.domain.model.ScheduledMessage
import com.example.domain.model.ScheduledMessageStatus
import com.example.ui.components.DateFormatter
import com.example.ui.components.EmptyStateView
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduledMessagesScreen(
    repository: SmsRepository,
    scheduledManager: ScheduledMessageManager,
    reminderManager: MessageReminderManager,
    onBack: () -> Unit,
    onOpenConversation: (threadId: Long, address: String, displayName: String) -> Unit
) {
    val scheduledList by scheduledManager.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val reminders by reminderManager.observeActive().collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("scheduled_back_button")) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                },
                title = {
                    Text(
                        text = stringResource(R.string.scheduled_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .testTag("scheduled_list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            item(key = "scheduled_disclaimer") {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .widthIn(max = 680.dp)
                        .fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.scheduled_disclaimer),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            if (scheduledList.isEmpty() && reminders.isEmpty()) {
                item(key = "scheduled_empty") {
                    EmptyStateView(
                        icon = Icons.AutoMirrored.Outlined.ScheduleSend,
                        title = stringResource(R.string.scheduled_empty_title),
                        body = stringResource(R.string.scheduled_empty_body)
                    )
                }
            } else {
                if (scheduledList.isNotEmpty()) {
                    item(key = "header_scheduled") {
                        SectionTitle(
                            text = stringResource(R.string.scheduled_section_messages),
                            modifier = Modifier
                                .widthIn(max = 680.dp)
                                .fillMaxWidth()
                        )
                    }
                    items(
                        items = scheduledList,
                        key = { "sched_${it.id}" }
                    ) { item ->
                        ScheduledSmsCard(
                            item = item,
                            onSendNow = {
                                scope.launch {
                                    scheduledManager.cancel(item.id)
                                    repository.sendSms(
                                        recipient = item.recipientAddress,
                                        body = item.body,
                                        threadId = item.threadId,
                                        preferredSimSubId = item.subscriptionId.takeIf { it != -1 }
                                    )
                                    scheduledManager.deleteEntry(item.id)
                                }
                            },
                            onCancelOrRemove = {
                                scope.launch {
                                    if (item.status == ScheduledMessageStatus.PENDING) {
                                        scheduledManager.cancel(item.id)
                                    } else {
                                        scheduledManager.deleteEntry(item.id)
                                    }
                                }
                            }
                        )
                    }
                }

                if (reminders.isNotEmpty()) {
                    item(key = "header_reminders") {
                        SectionTitle(
                            text = stringResource(R.string.scheduled_section_reminders),
                            modifier = Modifier
                                .widthIn(max = 680.dp)
                                .fillMaxWidth()
                        )
                    }
                    items(
                        items = reminders,
                        key = { "rem_${it.id}" }
                    ) { rem ->
                        ReminderCard(
                            reminder = rem,
                            onOpen = { onOpenConversation(rem.threadId, rem.senderDisplay, rem.senderDisplay) },
                            onDismiss = { scope.launch { reminderManager.dismiss(rem.id) } }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(top = 6.dp, bottom = 2.dp, start = 4.dp)
    )
}

@Composable
private fun ScheduledSmsCard(
    item: ScheduledMessage,
    onSendNow: () -> Unit,
    onCancelOrRemove: () -> Unit
) {
    val statusText = when (item.status) {
        ScheduledMessageStatus.PENDING -> stringResource(R.string.scheduled_status_pending)
        ScheduledMessageStatus.SENDING -> stringResource(R.string.scheduled_status_sending)
        ScheduledMessageStatus.SENT -> stringResource(R.string.scheduled_status_sent)
        ScheduledMessageStatus.FAILED -> stringResource(R.string.scheduled_status_failed)
        ScheduledMessageStatus.CANCELLED -> stringResource(R.string.scheduled_status_cancelled)
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .widthIn(max = 680.dp)
            .fillMaxWidth()
            .testTag("scheduled_card_${item.id}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ScheduleSend,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.displayName,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${DateFormatter.formatFullTimestamp(item.scheduledAtMs)} · $statusText",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (item.status == ScheduledMessageStatus.FAILED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = item.body,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis
            )
            if (!item.errorReason.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = item.errorReason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                if (item.status == ScheduledMessageStatus.PENDING || item.status == ScheduledMessageStatus.FAILED) {
                    TextButton(onClick = onSendNow) {
                        Text(stringResource(R.string.scheduled_send_now))
                    }
                }
                TextButton(onClick = onCancelOrRemove) {
                    Text(
                        if (item.status == ScheduledMessageStatus.PENDING) {
                            stringResource(R.string.scheduled_cancel)
                        } else {
                            stringResource(R.string.reminder_dismiss)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ReminderCard(
    reminder: MessageReminder,
    onOpen: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .widthIn(max = 680.dp)
            .fillMaxWidth()
            .testTag("reminder_card_${reminder.id}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.Alarm,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = reminder.senderDisplay,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = DateFormatter.formatFullTimestamp(reminder.remindAtMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.reminder_dismiss))
                }
            }
            if (reminder.snippet.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = reminder.snippet,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
