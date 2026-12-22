package com.example.ui.inbox

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.MarkChatRead
import androidx.compose.material.icons.outlined.MarkChatUnread
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MarkChatRead
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.sms.ClipboardHelper
import com.example.domain.model.Conversation
import com.example.domain.model.SearchResult
import com.example.ui.components.DateFormatter
import com.example.ui.components.EmptyStateView
import com.example.ui.components.MotionTokens
import com.example.ui.components.NovaAvatar
import com.example.ui.components.OtpCopyChip
import com.example.ui.components.PendingDeletionUndoBar
import com.example.ui.components.SetupActionBanner
import com.example.ui.components.SheetActionRow
import com.example.ui.components.rememberReducedMotion
import com.example.ui.theme.NovaTheme
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun InboxScreen(
    viewModel: InboxViewModel,
    onOpenConversation: (threadId: Long, address: String, displayName: String) -> Unit,
    onNewMessage: () -> Unit,
    onOpenArchived: () -> Unit,
    onOpenSpamBlocked: () -> Unit,
    onOpenSettings: () -> Unit,
    onRequestDefaultSmsRole: () -> Unit,
    onRequestCorePermissions: () -> Unit,
    onRequestNotificationPermission: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
    val isSearchActive by viewModel.isSearchActive.collectAsStateWithLifecycle()
    val isSearching by viewModel.isSearching.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val reducedMotion = rememberReducedMotion()

    val listState = rememberLazyListState()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())

    // Smart scroll-direction tracking for fluid FAB reveal/hide
    var lastIndex by remember { mutableIntStateOf(0) }
    var lastOffset by remember { mutableIntStateOf(0) }
    val isFabExpanded by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset < 60
        }
    }
    var showFab by remember { mutableStateOf(true) }
    LaunchedEffect(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset) {
        val currentIdx = listState.firstVisibleItemIndex
        val currentOff = listState.firstVisibleItemScrollOffset
        val scrollingDown = currentIdx > lastIndex || (currentIdx == lastIndex && currentOff > lastOffset + 12)
        val scrollingUp = currentIdx < lastIndex || (currentIdx == lastIndex && currentOff < lastOffset - 12)
        if (currentIdx == 0 && currentOff < 32) {
            showFab = true
        } else if (scrollingDown) {
            showFab = false
        } else if (scrollingUp) {
            showFab = true
        }
        lastIndex = currentIdx
        lastOffset = currentOff
    }

    var overflowExpanded by remember { mutableStateOf(false) }
    var actionSheetTarget by remember { mutableStateOf<Conversation?>(null) }

    BackHandler(enabled = state.isSelectionMode || isSearchActive) {
        when {
            state.isSelectionMode -> viewModel.clearSelection()
            isSearchActive -> viewModel.setSearchActive(false)
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (state.isSelectionMode) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        actionIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        navigationIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    ),
                    navigationIcon = {
                        IconButton(onClick = { viewModel.clearSelection() }) {
                            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.action_clear_selection))
                        }
                    },
                    title = {
                        Text(
                            text = stringResource(R.string.selected_count, state.selectedThreadIds.size),
                            style = MaterialTheme.typography.titleLarge
                        )
                    },
                    actions = {
                        IconButton(onClick = { viewModel.pinSelected() }) {
                            Icon(Icons.Outlined.PushPin, contentDescription = stringResource(R.string.action_pin))
                        }
                        IconButton(onClick = { viewModel.markSelectedRead() }) {
                            Icon(Icons.Outlined.MarkChatRead, contentDescription = stringResource(R.string.action_mark_read))
                        }
                        IconButton(onClick = { viewModel.archiveSelected(true) }) {
                            Icon(Icons.Outlined.Archive, contentDescription = stringResource(R.string.action_archive))
                        }
                        IconButton(onClick = { viewModel.deleteSelectedConversations() }) {
                            Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.action_delete))
                        }
                    }
                )
            } else if (!isSearchActive) {
                LargeTopAppBar(
                    scrollBehavior = scrollBehavior,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.inbox_title),
                                style = MaterialTheme.typography.headlineLarge
                            )
                            if (state.totalUnread > 0) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary)
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = if (state.totalUnread > 99) "99+" else state.totalUnread.toString(),
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                }
                            }
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { viewModel.setSearchActive(true) },
                            modifier = Modifier.testTag("inbox_search_button")
                        ) {
                            Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.action_search))
                        }
                        Box {
                            IconButton(
                                onClick = { overflowExpanded = true },
                                modifier = Modifier.testTag("inbox_menu_button")
                            ) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.action_more_options))
                            }
                            DropdownMenu(
                                expanded = overflowExpanded,
                                onDismissRequest = { overflowExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.archived_title)) },
                                    leadingIcon = { Icon(Icons.Outlined.Archive, contentDescription = null) },
                                    onClick = {
                                        overflowExpanded = false
                                        onOpenArchived()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.spam_blocked_title)) },
                                    leadingIcon = { Icon(Icons.Outlined.Block, contentDescription = null) },
                                    onClick = {
                                        overflowExpanded = false
                                        onOpenSpamBlocked()
                                    }
                                )
                                if (state.totalUnread > 0) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.action_mark_all_read)) },
                                        leadingIcon = { Icon(Icons.Outlined.DoneAll, contentDescription = null) },
                                        onClick = {
                                            overflowExpanded = false
                                            viewModel.markAllRead()
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.settings_title)) },
                                    leadingIcon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                                    onClick = {
                                        overflowExpanded = false
                                        onOpenSettings()
                                    }
                                )
                            }
                        }
                    }
                )
            }
        },
        floatingActionButton = {
            AnimatedVisibility(
                visible = showFab && !state.isSelectionMode && !isSearchActive,
                enter = scaleIn(
                    animationSpec = MotionTokens.fabSpring(),
                    initialScale = 0.82f
                ) + fadeIn(tween(if (reducedMotion) 0 else 150)),
                exit = scaleOut(
                    animationSpec = MotionTokens.fabSpring(),
                    targetScale = 0.82f
                ) + fadeOut(tween(if (reducedMotion) 0 else 120))
            ) {
                ExtendedFloatingActionButton(
                    onClick = onNewMessage,
                    expanded = isFabExpanded,
                    icon = {
                        Icon(Icons.Rounded.Edit, contentDescription = stringResource(R.string.action_new_message))
                    },
                    text = {
                        Text(
                            text = stringResource(R.string.compose_title),
                            style = MaterialTheme.typography.labelLarge
                        )
                    },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.testTag("new_message_fab")
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 720.dp)
                    .align(Alignment.TopCenter)
                    .testTag("inbox_list"),
                contentPadding = PaddingValues(bottom = 96.dp, top = 4.dp)
            ) {
                // Contextual real-status setup banners (shown only when genuinely needed)
                if (!state.isDefaultSms) {
                    item(key = "banner_default_role", contentType = "banner") {
                        SetupActionBanner(
                            icon = Icons.Rounded.Sms,
                            title = stringResource(R.string.role_banner_title),
                            body = stringResource(R.string.role_banner_body),
                            actionLabel = stringResource(R.string.action_set_default),
                            onAction = onRequestDefaultSmsRole,
                            testTag = "default_sms_banner",
                            modifier = Modifier
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                                .animateItem(
                                    fadeInSpec = MotionTokens.quickFade(reducedMotion),
                                    placementSpec = MotionTokens.itemPlacementSpring(),
                                    fadeOutSpec = MotionTokens.quickFade(reducedMotion)
                                )
                        )
                    }
                } else if (!state.hasReadSmsPermission) {
                    item(key = "banner_sms_perm", contentType = "banner") {
                        SetupActionBanner(
                            icon = Icons.Rounded.Sms,
                            title = stringResource(R.string.permission_banner_title),
                            body = stringResource(R.string.permission_banner_body),
                            actionLabel = stringResource(R.string.action_grant_permission),
                            onAction = onRequestCorePermissions,
                            testTag = "sms_permission_banner",
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }
                }

                if (!state.hasNotificationPermission && state.isDefaultSms) {
                    item(key = "banner_notif_perm", contentType = "banner") {
                        SetupActionBanner(
                            icon = Icons.Rounded.NotificationsActive,
                            title = stringResource(R.string.notification_permission_title),
                            body = stringResource(R.string.notification_permission_body),
                            actionLabel = stringResource(R.string.action_grant_permission),
                            onAction = onRequestNotificationPermission,
                            testTag = "notif_permission_banner",
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }
                }

                if (!state.isLoading && state.conversations.isEmpty()) {
                    item(key = "empty_state", contentType = "empty") {
                        EmptyStateView(
                            icon = Icons.Outlined.Sms,
                            title = stringResource(R.string.inbox_empty_title),
                            body = stringResource(R.string.inbox_empty_body),
                            actionLabel = if (state.isDefaultSms) stringResource(R.string.action_new_message) else null,
                            onAction = if (state.isDefaultSms) onNewMessage else null
                        )
                    }
                } else {
                    items(
                        items = state.conversations,
                        key = { it.threadId },
                        contentType = { "conversation_row" }
                    ) { convo ->
                        ConversationRow(
                            conversation = convo,
                            isSelected = convo.threadId in state.selectedThreadIds,
                            onClick = {
                                if (state.isSelectionMode) {
                                    viewModel.toggleSelection(convo.threadId)
                                } else {
                                    onOpenConversation(convo.threadId, convo.address, convo.displayName)
                                }
                            },
                            onLongClick = {
                                if (state.isSelectionMode) {
                                    viewModel.toggleSelection(convo.threadId)
                                } else {
                                    actionSheetTarget = convo
                                }
                            },
                            onCopyOtp = { code ->
                                ClipboardHelper.copyText(
                                    context = context,
                                    label = context.getString(R.string.notif_otp_label),
                                    text = code,
                                    isSensitive = true
                                )
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        context.getString(R.string.code_copied_to_clipboard, code)
                                    )
                                }
                            },
                            modifier = Modifier.animateItem(
                                fadeInSpec = MotionTokens.quickFade(reducedMotion),
                                placementSpec = MotionTokens.itemPlacementSpring(),
                                fadeOutSpec = MotionTokens.quickFade(reducedMotion)
                            )
                        )
                    }
                }
            }

            // Smooth Search Overlay keeping the underlying LazyListState completely preserved
            AnimatedVisibility(
                visible = isSearchActive,
                enter = fadeIn(tween(if (reducedMotion) 0 else MotionTokens.SEARCH_MS)),
                exit = fadeOut(tween(if (reducedMotion) 0 else 160))
            ) {
                InboxSearchOverlay(
                    query = searchQuery,
                    results = searchResults,
                    isSearching = isSearching,
                    onQueryChange = viewModel::updateSearchQuery,
                    onClose = { viewModel.setSearchActive(false) },
                    onSelectResult = { result ->
                        viewModel.setSearchActive(false)
                        onOpenConversation(
                            result.conversation.threadId,
                            result.conversation.address,
                            result.conversation.displayName
                        )
                    }
                )
            }

            // Genuine 3-second floating Undo deletion bar
            PendingDeletionUndoBar(
                pendingItems = state.pendingDeletions,
                onUndo = viewModel::undoDeletion,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp)
            )
        }
    }

    // Modern bottom sheet for quick conversation management
    val target = actionSheetTarget
    if (target != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { actionSheetTarget = null },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 12.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    NovaAvatar(name = target.displayName, photoUri = target.photoUri, size = 44.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = target.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (target.displayName != target.address) {
                            Text(
                                text = target.address,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                SheetActionRow(
                    icon = if (target.isPinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin,
                    label = stringResource(if (target.isPinned) R.string.action_unpin else R.string.action_pin),
                    onClick = {
                        viewModel.togglePin(target.threadId)
                        actionSheetTarget = null
                    }
                )
                SheetActionRow(
                    icon = if (target.isUnread) Icons.Outlined.MarkChatRead else Icons.Outlined.MarkChatUnread,
                    label = stringResource(if (target.isUnread) R.string.action_mark_read else R.string.action_mark_unread),
                    onClick = {
                        if (target.isUnread) viewModel.markRead(target.threadId)
                        else viewModel.markUnread(target.threadId)
                        actionSheetTarget = null
                    }
                )
                SheetActionRow(
                    icon = Icons.Outlined.Archive,
                    label = stringResource(R.string.action_archive),
                    onClick = {
                        viewModel.archive(target.threadId, true)
                        actionSheetTarget = null
                    }
                )
                SheetActionRow(
                    icon = Icons.Rounded.MarkChatRead,
                    label = stringResource(R.string.selected_count, 1).replace("1", "Select"),
                    onClick = {
                        viewModel.toggleSelection(target.threadId)
                        actionSheetTarget = null
                    }
                )
                SheetActionRow(
                    icon = Icons.Outlined.Block,
                    label = stringResource(R.string.action_block),
                    onClick = {
                        viewModel.blockNumber(target.address)
                        actionSheetTarget = null
                    }
                )
                SheetActionRow(
                    icon = Icons.Outlined.Delete,
                    label = stringResource(R.string.action_delete),
                    tint = MaterialTheme.colorScheme.error,
                    onClick = {
                        viewModel.scheduleDeleteConversation(target)
                        actionSheetTarget = null
                    },
                    testTag = "sheet_delete_conversation"
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ConversationRow(
    conversation: Conversation,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onCopyOtp: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val bgColor = if (isSelected) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.background
    }

    val timeText = remember(conversation.timestamp) {
        DateFormatter.formatConversationTime(conversation.timestamp)
    }

    Surface(
        color = bgColor,
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .testTag("conversation_row_${conversation.threadId}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            NovaAvatar(
                name = conversation.displayName,
                photoUri = conversation.photoUri,
                size = 50.dp,
                isSelected = isSelected,
                isUnread = conversation.isUnread
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = conversation.displayName,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = if (conversation.isUnread) FontWeight.Bold else FontWeight.SemiBold
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    if (conversation.isPinned) {
                        Icon(
                            imageVector = Icons.Rounded.PushPin,
                            contentDescription = stringResource(R.string.pinned_label),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        text = timeText,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = if (conversation.isUnread) FontWeight.SemiBold else FontWeight.Medium
                        ),
                        color = if (conversation.isUnread) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(Modifier.height(3.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    when {
                        !conversation.draftText.isNullOrBlank() -> {
                            Row(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.draft_prefix),
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.error,
                                    maxLines = 1
                                )
                                Text(
                                    text = conversation.draftText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        else -> {
                            val prefix = if (conversation.lastMessageIsOutgoing) stringResource(R.string.you_prefix) else ""
                            Text(
                                text = "$prefix${conversation.snippet}",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = if (conversation.isUnread) FontWeight.Medium else FontWeight.Normal
                                ),
                                color = if (conversation.isUnread) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    if (conversation.isUnread) {
                        Spacer(Modifier.width(10.dp))
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(NovaTheme.colors.unreadDot)
                        )
                    }
                }

                val otpCode = conversation.detectedOtp?.code
                if (!otpCode.isNullOrBlank() && onCopyOtp != null && conversation.isUnread) {
                    Spacer(Modifier.height(6.dp))
                    OtpCopyChip(code = otpCode, onCopy = { onCopyOtp(otpCode) })
                }
            }
        }
    }
}

@Composable
private fun InboxSearchOverlay(
    query: String,
    results: List<SearchResult>,
    isSearching: Boolean,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    onSelectResult: (SearchResult) -> Unit
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClose, modifier = Modifier.testTag("search_back_button")) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
            }
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focusRequester)
                            .testTag("search_input"),
                        decorationBox = { inner ->
                            if (query.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.search_hint),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            inner()
                        }
                    )
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
        }

        if (isSearching) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            if (query.isNotBlank() && !isSearching && results.isEmpty()) {
                item(key = "no_results") {
                    EmptyStateView(
                        icon = Icons.Rounded.Search,
                        title = stringResource(R.string.inbox_no_results_title),
                        body = stringResource(R.string.inbox_no_results_body)
                    )
                }
            } else {
                items(
                    items = results,
                    key = { it.conversation.threadId }
                ) { result ->
                    val convo = result.conversation
                    val displayConvo = if (result.matchedMessageBody != null) {
                        convo.copy(snippet = result.matchedMessageBody, lastMessageIsOutgoing = false)
                    } else convo
                    ConversationRow(
                        conversation = displayConvo,
                        isSelected = false,
                        onClick = { onSelectResult(result) },
                        onLongClick = {}
                    )
                }
            }
        }
    }
}
