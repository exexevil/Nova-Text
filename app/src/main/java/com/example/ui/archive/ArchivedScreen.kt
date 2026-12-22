package com.example.ui.archive

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.domain.model.Conversation
import com.example.ui.components.EmptyStateView
import com.example.ui.components.MotionTokens
import com.example.ui.components.SheetActionRow
import com.example.ui.components.rememberReducedMotion
import com.example.ui.inbox.ConversationRow
import com.example.ui.inbox.InboxViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchivedScreen(
    viewModel: InboxViewModel,
    onBack: () -> Unit,
    onOpenConversation: (threadId: Long, address: String, displayName: String) -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val reducedMotion = rememberReducedMotion()
    var actionTarget by remember { mutableStateOf<Conversation?>(null) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                title = {
                    Text(
                        text = stringResource(R.string.archived_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            if (state.archivedConversations.isEmpty()) {
                item(key = "archived_empty") {
                    EmptyStateView(
                        icon = Icons.Outlined.Archive,
                        title = stringResource(R.string.archived_empty_title),
                        body = stringResource(R.string.archived_empty_body)
                    )
                }
            } else {
                items(
                    items = state.archivedConversations,
                    key = { it.threadId }
                ) { convo ->
                    ConversationRow(
                        conversation = convo,
                        isSelected = false,
                        onClick = { onOpenConversation(convo.threadId, convo.address, convo.displayName) },
                        onLongClick = { actionTarget = convo },
                        modifier = Modifier.animateItem(
                            fadeInSpec = MotionTokens.quickFade(reducedMotion),
                            placementSpec = MotionTokens.itemPlacementSpring(),
                            fadeOutSpec = MotionTokens.quickFade(reducedMotion)
                        )
                    )
                }
            }
        }
    }

    val target = actionTarget
    if (target != null) {
        ModalBottomSheet(onDismissRequest = { actionTarget = null }) {
            SheetActionRow(
                icon = Icons.Outlined.Unarchive,
                label = stringResource(R.string.action_unarchive),
                onClick = {
                    viewModel.archive(target.threadId, false)
                    actionTarget = null
                }
            )
            SheetActionRow(
                icon = Icons.Outlined.Delete,
                label = stringResource(R.string.action_delete),
                tint = MaterialTheme.colorScheme.error,
                onClick = {
                    viewModel.scheduleDeleteConversation(target)
                    actionTarget = null
                }
            )
        }
    }
}
