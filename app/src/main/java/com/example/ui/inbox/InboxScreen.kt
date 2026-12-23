package com.example.ui.inbox

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ScheduleSend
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
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MarkChatRead
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material.icons.rounded.SyncProblem
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.material3.TextButton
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.sms.ClipboardHelper
import com.example.domain.model.Conversation
import com.example.domain.model.InboxFilter
import com.example.domain.model.SearchFilter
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
    onOpenStarred: () -> Unit,
    onOpenScheduled: () -> Unit,
    onOpenArchived: () -> Unit,
    onOpenSpamBlocked: () -> Unit,
    onOpenSettings: () -> Unit,
    onRequestDefaultSmsRole: () -> Unit,
    onRequestCorePermissions: () -> Unit,
    onRequestNotificationPermission: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val reducedMotion = rememberReducedMotion()

    // Smooth, flicker-free handoff: wait for role + onboarding state before deciding on one-time setup
    AnimatedContent(
        targetState = state.showFirstLaunchOnboarding,
        transitionSpec = {
            fadeIn(MotionTokens.largeTransitionSpec(reducedMotion)) togetherWith
                fadeOut(MotionTokens.navExitSpec(reducedMotion))
        },
        label = "onboarding_inbox_transition"
    ) { showOnboarding ->
        if (showOnboarding) {
            DefaultSmsOnboardingScreen(
                onSetAsDefault = onRequestDefaultSmsRole,
                onNotNow = {
                    viewModel.markDefaultSmsOnboardingPresented()
                },
                isRoleRequestInProgress = state.isRoleRequestInProgress,
                isRoleUnavailable = state.roleOnboardingState == com.example.data.sms.RoleOnboardingState.ROLE_UNAVAILABLE
            )
        } else {
            InboxMainContent(
                state = state,
                viewModel = viewModel,
                onOpenConversation = onOpenConversation,
                onNewMessage = onNewMessage,
                onOpenStarred = onOpenStarred,
                onOpenScheduled = onOpenScheduled,
                onOpenArchived = onOpenArchived,
                onOpenSpamBlocked = onOpenSpamBlocked,
                onOpenSettings = onOpenSettings,
                onRequestCorePermissions = onRequestCorePermissions,
                onRequestNotificationPermission = onRequestNotificationPermission
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun InboxMainContent(
    state: InboxUiState,
    viewModel: InboxViewModel,
    onOpenConversation: (threadId: Long, address: String, displayName: String) -> Unit,
    onNewMessage: () -> Unit,
    onOpenStarred: () -> Unit,
    onOpenScheduled: () -> Unit,
    onOpenArchived: () -> Unit,
    onOpenSpamBlocked: () -> Unit,
    onOpenSettings: () -> Unit,
    onRequestCorePermissions: () -> Unit,
    onRequestNotificationPermission: () -> Unit
) {
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val searchFilter by viewModel.searchFilter.collectAsStateWithLifecycle()
    val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
    val isSearchActive by viewModel.isSearchActive.collectAsStateWithLifecycle()
    val isSearching by viewModel.isSearching.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val reducedMotion = rememberReducedMotion()

    val listState = rememberLazyListState()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())

    var lastIndex by remember { mutableIntStateOf(0) }
    var lastOffset by remember { mutableIntStateOf(0) }
    val isFabExpanded by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset < 60
        }
    }
    var showFab by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (currentIdx, currentOff) ->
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
    }

    var overflowExpanded by remember { mutableStateOf(false) }
    var actionSheetTarget by remember { mutableStateOf<Conversation?>(null) }

    val visibleConversations = remember(state.conversations, state.effectiveFilter) {
        state.filteredConversations
    }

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
                                    text = { Text(stringResource(R.string.starred_title)) },
                                    leadingIcon = { Icon(Icons.Outlined.StarOutline, contentDescription = null) },
                                    onClick = {
                                        overflowExpanded = false
                                        onOpenStarred()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.scheduled_title)) },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Outlined.ScheduleSend, contentDescription = null) },
                                    onClick = {
                                        overflowExpanded = false
                                        onOpenScheduled()
                                    }
                                )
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
                    initialScale = 0.85f
                ) + fadeIn(MotionTokens.smallTransitionSpec(reducedMotion)),
                exit = scaleOut(
                    animationSpec = MotionTokens.fabSpring(),
                    targetScale = 0.85f
                ) + fadeOut(MotionTokens.searchExitSpec(reducedMotion))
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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 720.dp)
                    .align(Alignment.TopCenter)
            ) {
                // Subtle top progress bar ONLY during the one-time initial historical import
                AnimatedVisibility(
                    visible = state.syncState.isInitialImportRunning && state.conversations.isNotEmpty(),
                    enter = fadeIn(MotionTokens.smallTransitionSpec(reducedMotion)),
                    exit = fadeOut(MotionTokens.smallTransitionSpec(reducedMotion))
                ) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .testTag("initial_import_progress_bar")
                    )
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("inbox_list"),
                    contentPadding = PaddingValues(bottom = 96.dp, top = 2.dp)
                ) {
                    // Only show missing runtime permission banners when role is resolved and already default
                    // (Never re-show the repeated default-SMS setup banner after onboarding!)
                    if (state.isRoleStatusResolved && state.isDefaultSms && !state.hasReadSmsPermission) {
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

                    if (state.isRoleStatusResolved && state.isDefaultSms && !state.hasNotificationPermission) {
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

                    if (state.syncState.error != null) {
                        item(key = "banner_sync_error", contentType = "banner") {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp)
                                    .testTag("sync_error_banner")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.SyncProblem,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = stringResource(R.string.sync_error_banner),
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(
                                        onClick = viewModel::retryFailedSync,
                                        colors = ButtonDefaults.textButtonColors(
                                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    ) {
                                        Text(stringResource(R.string.sync_retry_action))
                                    }
                                }
                            }
                        }
                    }

                    // Lightweight in-memory filter pills (All · Unread · Codes · Finance · Promos) — zero provider queries
                    if (state.conversations.isNotEmpty()) {
                        item(key = "filter_chips", contentType = "filters") {
                            InboxFilterChipRow(
                                selected = state.effectiveFilter,
                                unreadCount = state.unreadConversationCount,
                                otpCount = state.otpConversationCount,
                                smartCategoriesEnabled = state.settings.smartCategoriesEnabled,
                                transactionCount = state.transactionConversationCount,
                                promotionCount = state.promotionConversationCount,
                                onSelect = viewModel::setFilter
                            )
                        }
                    }

                    when {
                        // First-ever import in progress with empty cache yet
                        state.syncState.isInitialImportRunning && state.conversations.isEmpty() -> {
                            item(key = "initial_import_state", contentType = "sync_state") {
                                Surface(
                                    shape = RoundedCornerShape(20.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 24.dp, vertical = 48.dp)
                                        .testTag("initial_import_card")
                                ) {
                                    Column(
                                        modifier = Modifier.padding(24.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Text(
                                            text = stringResource(R.string.sync_importing_title),
                                            style = MaterialTheme.typography.titleMedium,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Spacer(Modifier.height(8.dp))
                                        Text(
                                            text = stringResource(
                                                R.string.sync_importing_count,
                                                state.syncState.importedMessageCount
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(Modifier.height(16.dp))
                                        LinearProgressIndicator(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(4.dp)
                                                .clip(RoundedCornerShape(4.dp))
                                        )
                                    }
                                }
                            }
                        }

                        // Cache has finished loading and there are genuinely no conversations
                        state.hasCacheLoaded && state.conversations.isEmpty() && !state.syncState.isInitialImportRunning -> {
                            item(key = "empty_state", contentType = "empty") {
                                EmptyStateView(
                                    icon = Icons.Outlined.Sms,
                                    title = stringResource(R.string.inbox_empty_title),
                                    body = stringResource(R.string.inbox_empty_body),
                                    actionLabel = if (state.isDefaultSms) stringResource(R.string.action_new_message) else null,
                                    onAction = if (state.isDefaultSms) onNewMessage else null
                                )
                            }
                        }

                        // Filter returned zero matches
                        state.hasCacheLoaded && visibleConversations.isEmpty() -> {
                            item(key = "filter_empty_state", contentType = "empty") {
                                EmptyStateView(
                                    icon = Icons.Outlined.Sms,
                                    title = stringResource(R.string.filter_empty_title),
                                    body = stringResource(R.string.filter_empty_body)
                                )
                            }
                        }

                        else -> {
                            items(
                                items = visibleConversations,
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
                                            label = resources.getString(R.string.notif_otp_label),
                                            text = code,
                                            isSensitive = true
                                        )
                                        scope.launch {
                                            snackbarHostState.showSnackbar(
                                                resources.getString(R.string.code_copied_to_clipboard, code)
                                            )
                                        }
                                    },
                                    // Smooth placement spring only on genuine reorder/removal;
                                    // avoid re-fading the entire cached list on background syncs!
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = null,
                                        placementSpec = if (reducedMotion) null else MotionTokens.itemPlacementSpring(),
                                        fadeOutSpec = MotionTokens.smallTransitionSpec(reducedMotion)
                                    )
                                )
                            }
                        }
                    }
                }
            }

            // Smooth M3 Search Overlay preserving underlying LazyListState scroll position
            AnimatedVisibility(
                visible = isSearchActive,
                enter = slideInVertically(
                    animationSpec = MotionTokens.searchEnterSpec(reducedMotion),
                    initialOffsetY = { -it / 16 }
                ) + fadeIn(MotionTokens.searchEnterSpec(reducedMotion)),
                exit = slideOutVertically(
                    animationSpec = MotionTokens.searchExitSpec(reducedMotion),
                    targetOffsetY = { -it / 16 }
                ) + fadeOut(MotionTokens.searchExitSpec(reducedMotion))
            ) {
                InboxSearchOverlay(
                    query = searchQuery,
                    selectedFilter = searchFilter,
                    results = searchResults,
                    isSearching = isSearching,
                    onQueryChange = viewModel::updateSearchQuery,
                    onFilterChange = viewModel::setSearchFilter,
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

@Composable
private fun InboxFilterChipRow(
    selected: InboxFilter,
    unreadCount: Int,
    otpCount: Int,
    smartCategoriesEnabled: Boolean,
    transactionCount: Int,
    promotionCount: Int,
    onSelect: (InboxFilter) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilterChip(
            selected = selected == InboxFilter.ALL,
            onClick = { onSelect(InboxFilter.ALL) },
            label = { Text(stringResource(R.string.filter_all)) },
            shape = RoundedCornerShape(50),
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
            ),
            modifier = Modifier.testTag("filter_chip_all")
        )
        FilterChip(
            selected = selected == InboxFilter.UNREAD,
            onClick = { onSelect(InboxFilter.UNREAD) },
            label = {
                Text(
                    if (unreadCount > 0) "${stringResource(R.string.filter_unread)} ($unreadCount)"
                    else stringResource(R.string.filter_unread)
                )
            },
            shape = RoundedCornerShape(50),
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
            ),
            modifier = Modifier.testTag("filter_chip_unread")
        )
        FilterChip(
            selected = selected == InboxFilter.CODES,
            onClick = { onSelect(InboxFilter.CODES) },
            label = {
                Text(
                    if (otpCount > 0) "${stringResource(R.string.filter_codes)} ($otpCount)"
                    else stringResource(R.string.filter_codes)
                )
            },
            shape = RoundedCornerShape(50),
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = NovaTheme.colors.otpContainer,
                selectedLabelColor = NovaTheme.colors.onOtpContainer
            ),
            modifier = Modifier.testTag("filter_chip_codes")
        )
        if (smartCategoriesEnabled) {
            FilterChip(
                selected = selected == InboxFilter.TRANSACTIONS,
                onClick = { onSelect(InboxFilter.TRANSACTIONS) },
                label = {
                    Text(
                        if (transactionCount > 0) "${stringResource(R.string.filter_transactions)} ($transactionCount)"
                        else stringResource(R.string.filter_transactions)
                    )
                },
                shape = RoundedCornerShape(50),
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                ),
                modifier = Modifier.testTag("filter_chip_transactions")
            )
            FilterChip(
                selected = selected == InboxFilter.PROMOTIONS,
                onClick = { onSelect(InboxFilter.PROMOTIONS) },
                label = {
                    Text(
                        if (promotionCount > 0) "${stringResource(R.string.filter_promotions)} ($promotionCount)"
                        else stringResource(R.string.filter_promotions)
                    )
                },
                shape = RoundedCornerShape(50),
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                ),
                modifier = Modifier.testTag("filter_chip_promotions")
            )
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
    modifier: Modifier = Modifier,
    onCopyOtp: ((String) -> Unit)? = null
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
    selectedFilter: SearchFilter,
    results: List<SearchResult>,
    isSearching: Boolean,
    onQueryChange: (String) -> Unit,
    onFilterChange: (SearchFilter) -> Unit,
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

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                SearchFilter.ALL to R.string.filter_all,
                SearchFilter.UNREAD to R.string.filter_unread,
                SearchFilter.STARRED to R.string.filter_starred,
                SearchFilter.CODES to R.string.filter_codes,
                SearchFilter.ATTACHMENTS to R.string.filter_attachments
            ).forEach { (filter, labelRes) ->
                FilterChip(
                    selected = selectedFilter == filter,
                    onClick = { onFilterChange(filter) },
                    label = { Text(stringResource(labelRes)) },
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.testTag("search_filter_${filter.name.lowercase()}")
                )
            }
        }

        if (isSearching) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            if ((query.isNotBlank() || selectedFilter != SearchFilter.ALL) && !isSearching && results.isEmpty()) {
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
