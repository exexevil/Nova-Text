package com.example.ui.conversation

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ScheduleSend
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Forward
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SimCard
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.NovaApplication
import com.example.R
import com.example.data.sms.ClipboardHelper
import com.example.domain.model.Message
import com.example.domain.model.MessageDirection
import com.example.domain.model.MessageStatus
import com.example.domain.security.SuspiciousLinkDetector
import com.example.ui.components.DateFormatter
import com.example.ui.components.MotionTokens
import com.example.ui.components.NovaAvatar
import com.example.ui.components.OtpCopyChip
import com.example.ui.components.PendingDeletionUndoBar
import com.example.ui.components.SheetActionRow
import com.example.ui.components.rememberReducedMotion
import com.example.ui.theme.NovaTheme
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationScreen(
    viewModel: ConversationViewModel,
    onBack: () -> Unit,
    onForward: (String) -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val reducedMotion = rememberReducedMotion()
    val listState = rememberLazyListState()

    // Register active open thread so SmsDeliverReceiver skips redundant heads-up alerts
    DisposableEffect(state.threadId) {
        val app = context.applicationContext as? NovaApplication
        app?.container?.activeOpenThreadId = state.threadId
        app?.container?.notificationManager?.dismissForThread(state.threadId)
        onDispose {
            if (app?.container?.activeOpenThreadId == state.threadId) {
                app.container.activeOpenThreadId = -1L
            }
            viewModel.persistDraftNow()
        }
    }

    // Track compositeKey + count so initial cache render, prepended pages, and new arrivals behave smoothly
    var hasInitialScrolled by remember { mutableStateOf(false) }
    var previousFirstKey by remember { mutableStateOf<String?>(null) }
    var previousLastKey by remember { mutableStateOf<String?>(null) }
    var previousCount by remember { mutableIntStateOf(0) }
    val seenKeys = remember(state.threadId) { HashSet<String>() }

    val isNearBottom by remember {
        derivedStateOf {
            val total = listState.layoutInfo.totalItemsCount
            if (total == 0) true
            else {
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= total - 3
            }
        }
    }

    LaunchedEffect(state.messages) {
        val count = state.messages.size
        if (count == 0) return@LaunchedEffect
        val firstKey = state.messages.first().compositeKey
        val lastKey = state.messages.last().compositeKey

        if (!hasInitialScrolled) {
            listState.scrollToItem(count)
            state.messages.forEach { seenKeys.add(it.compositeKey) }
            hasInitialScrolled = true
        } else if (count > previousCount && previousFirstKey != null && firstKey != previousFirstKey && lastKey == previousLastKey) {
            // Older messages prepended at top — preserve reading anchor cleanly
            val added = count - previousCount
            val currentIdx = listState.firstVisibleItemIndex
            val currentOff = listState.firstVisibleItemScrollOffset
            listState.scrollToItem(currentIdx + added, currentOff)
            state.messages.forEach { seenKeys.add(it.compositeKey) }
        } else if (lastKey != previousLastKey && isNearBottom) {
            // Genuinely new message arrived while near bottom — follow smoothly
            listState.animateScrollToItem(count)
        }
        previousCount = count
        previousFirstKey = firstKey
        previousLastKey = lastKey
    }

    LaunchedEffect(state.statusNotice) {
        val notice = state.statusNotice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(notice)
        viewModel.clearStatusNotice()
    }

    // Zero-permission Android Photo Picker for MMS image attachments
    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) viewModel.setAttachment(uri)
    }

    var overflowExpanded by remember { mutableStateOf(false) }
    var scheduleMenuExpanded by remember { mutableStateOf(false) }
    var selectedMessageForSheet by remember { mutableStateOf<Message?>(null) }
    var reminderTargetMessage by remember { mutableStateOf<Message?>(null) }
    var detailsMessage by remember { mutableStateOf<Message?>(null) }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("conversation_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        NovaAvatar(name = state.displayName, photoUri = state.photoUri, size = 38.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = state.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (state.displayName != state.address && state.address.isNotBlank()) {
                                Text(
                                    text = state.address,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                },
                actions = {
                    if (state.address.any { it.isDigit() }) {
                        IconButton(onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_DIAL, "tel:${Uri.encode(state.address)}".toUri())
                                )
                            }
                        }) {
                            Icon(Icons.Rounded.Call, contentDescription = stringResource(R.string.action_call))
                        }
                    }
                    Box {
                        IconButton(onClick = { overflowExpanded = true }) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.action_more_options))
                        }
                        DropdownMenu(
                            expanded = overflowExpanded,
                            onDismissRequest = { overflowExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_archive)) },
                                leadingIcon = { Icon(Icons.Outlined.Archive, contentDescription = null) },
                                onClick = {
                                    overflowExpanded = false
                                    viewModel.archiveThread()
                                    onBack()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_block)) },
                                leadingIcon = { Icon(Icons.Outlined.Block, contentDescription = null) },
                                onClick = {
                                    overflowExpanded = false
                                    viewModel.blockSender()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_delete)) },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.Delete,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                },
                                onClick = {
                                    overflowExpanded = false
                                    viewModel.scheduleDeleteConversation(onScheduled = onBack)
                                }
                            )
                        }
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.navigationBarsPadding()) {
                    // Multi-SIM selector pills when dual SIM is active
                    if (state.availableSims.size > 1) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            state.availableSims.forEach { sim ->
                                val selected = state.selectedSimSubId == sim.subscriptionId
                                AssistChip(
                                    onClick = {
                                        viewModel.selectSim(if (selected) null else sim.subscriptionId)
                                    },
                                    label = { Text("SIM ${sim.slotIndex + 1} · ${sim.displayName}") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.SimCard,
                                            contentDescription = null,
                                            tint = if (selected) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                )
                            }
                        }
                    }

                    // Attached MMS image preview
                    AnimatedVisibility(visible = state.attachedImageUri != null) {
                        val uri = state.attachedImageUri
                        if (uri != null) {
                            Box(modifier = Modifier.padding(start = 16.dp, top = 8.dp)) {
                                AsyncImage(
                                    model = uri,
                                    contentDescription = stringResource(R.string.attachment_preview_desc),
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(88.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                )
                                Surface(
                                    onClick = { viewModel.setAttachment(null) },
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.inverseSurface,
                                    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .minimumInteractiveComponentSize()
                                        .padding(4.dp)
                                        .size(28.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.Rounded.Close,
                                            contentDescription = stringResource(R.string.remove_attachment),
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        IconButton(
                            onClick = {
                                photoPicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            modifier = Modifier.testTag("attach_image_button")
                        ) {
                            Icon(
                                Icons.Outlined.Image,
                                contentDescription = stringResource(R.string.action_attach),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (state.draftText.isNotBlank() && state.attachedImageUri == null) {
                            Box {
                                IconButton(
                                    onClick = { scheduleMenuExpanded = true },
                                    modifier = Modifier.testTag("schedule_send_button")
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Outlined.ScheduleSend,
                                        contentDescription = stringResource(R.string.scheduled_action),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                DropdownMenu(
                                    expanded = scheduleMenuExpanded,
                                    onDismissRequest = { scheduleMenuExpanded = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.reminder_1h)) },
                                        onClick = {
                                            scheduleMenuExpanded = false
                                            viewModel.scheduleSend(DateFormatter.inHours(1))
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.reminder_3h)) },
                                        onClick = {
                                            scheduleMenuExpanded = false
                                            viewModel.scheduleSend(DateFormatter.inHours(3))
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.reminder_tomorrow)) },
                                        onClick = {
                                            scheduleMenuExpanded = false
                                            viewModel.scheduleSend(DateFormatter.tomorrowAtHour(9))
                                        }
                                    )
                                }
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.weight(1f)
                        ) {
                            BasicTextField(
                                value = state.draftText,
                                onValueChange = viewModel::updateDraft,
                                maxLines = 5,
                                textStyle = MaterialTheme.typography.bodyLarge.copy(
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp)
                                    .testTag("composer_input"),
                                decorationBox = { inner ->
                                    if (state.draftText.isEmpty()) {
                                        Text(
                                            text = if (state.attachedImageUri != null) {
                                                stringResource(R.string.composer_mms_hint)
                                            } else {
                                                stringResource(R.string.composer_hint)
                                            },
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    inner()
                                }
                            )
                        }

                        Spacer(Modifier.width(6.dp))

                        val canSend = (state.draftText.isNotBlank() || state.attachedImageUri != null) && !state.isSending
                        Surface(
                            onClick = {
                                viewModel.send {
                                    scope.launch {
                                        if (state.messages.isNotEmpty()) {
                                            listState.animateScrollToItem(state.messages.size)
                                        }
                                    }
                                }
                            },
                            enabled = canSend,
                            shape = CircleShape,
                            color = if (canSend) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = if (canSend) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("send_message_button")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.AutoMirrored.Rounded.Send,
                                    contentDescription = stringResource(R.string.action_send),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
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
                    .testTag("message_list"),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                item(key = "load_older_header", contentType = "header") {
                    if (state.hasMoreMessages) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            TextButton(onClick = viewModel::loadOlderMessages) {
                                Text(stringResource(R.string.load_older_messages))
                            }
                        }
                    }
                }

                itemsIndexed(
                    items = state.messages,
                    key = { _, msg -> msg.compositeKey },
                    contentType = { _, msg -> if (msg.direction == MessageDirection.OUTGOING) "out" else "in" }
                ) { index, message ->
                    val prev = state.messages.getOrNull(index - 1)
                    val next = state.messages.getOrNull(index + 1)
                    val showDateHeader = prev == null || !DateFormatter.isSameDay(prev.timestamp, message.timestamp)
                    val isFirstInGroup = prev == null || showDateHeader || prev.direction != message.direction
                    val isLastInGroup = next == null ||
                        !DateFormatter.isSameDay(next.timestamp, message.timestamp) ||
                        next.direction != message.direction

                    val isNewItem = hasInitialScrolled && message.compositeKey !in seenKeys
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateItem(
                                fadeInSpec = if (isNewItem) MotionTokens.bubbleEntranceSpec(reducedMotion) else null,
                                placementSpec = if (reducedMotion) null else MotionTokens.itemPlacementSpring(),
                                fadeOutSpec = MotionTokens.smallTransitionSpec(reducedMotion)
                            )
                    ) {
                        if (showDateHeader) {
                            DateSeparatorPill(timestampMs = message.timestamp)
                        }

                        MessageBubbleRow(
                            message = message,
                            isFirstInGroup = isFirstInGroup,
                            isLastInGroup = isLastInGroup,
                            onLongClick = { selectedMessageForSheet = message },
                            onRetry = { viewModel.retryMessage(message) },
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
                            }
                        )
                    }
                }
            }

            // Floating "scroll to latest" chip when reading older messages
            AnimatedVisibility(
                visible = !isNearBottom && state.messages.isNotEmpty(),
                enter = scaleIn(MotionTokens.fabSpring()) + fadeIn(),
                exit = scaleOut(MotionTokens.fabSpring()) + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp)
            ) {
                SmallFloatingActionButton(
                    onClick = {
                        scope.launch {
                            listState.animateScrollToItem(state.messages.size)
                        }
                    },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    shape = CircleShape,
                    modifier = Modifier.testTag("scroll_to_bottom_fab")
                ) {
                    Icon(
                        Icons.Rounded.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.scroll_to_bottom)
                    )
                }
            }

            PendingDeletionUndoBar(
                pendingItems = state.pendingDeletions,
                onUndo = viewModel::undoDeletion,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp)
            )
        }
    }

    // Message action sheet
    val msg = selectedMessageForSheet
    if (msg != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { selectedMessageForSheet = null },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 12.dp)
            ) {
                val otpCode = msg.otpResult?.code
                if (!otpCode.isNullOrBlank()) {
                    SheetActionRow(
                        icon = Icons.Outlined.ContentCopy,
                        label = "${stringResource(R.string.action_copy_code)} ($otpCode)",
                        tint = NovaTheme.colors.otpAccent,
                        onClick = {
                            ClipboardHelper.copyText(context, "OTP", otpCode, isSensitive = true)
                            selectedMessageForSheet = null
                            scope.launch {
                                snackbarHostState.showSnackbar(
                                    resources.getString(R.string.code_copied_to_clipboard, otpCode)
                                )
                            }
                        }
                    )
                }
                SheetActionRow(
                    icon = Icons.Outlined.ContentCopy,
                    label = stringResource(R.string.action_copy),
                    onClick = {
                        ClipboardHelper.copyText(context, "Message", msg.body, isSensitive = msg.otpResult?.isOtp == true)
                        selectedMessageForSheet = null
                        scope.launch {
                            snackbarHostState.showSnackbar(resources.getString(R.string.copied_to_clipboard))
                        }
                    }
                )
                SheetActionRow(
                    icon = if (msg.isStarred) Icons.Rounded.Star else Icons.Outlined.StarBorder,
                    label = stringResource(if (msg.isStarred) R.string.action_unstar else R.string.action_star),
                    onClick = {
                        viewModel.toggleStar(msg)
                        selectedMessageForSheet = null
                    }
                )
                SheetActionRow(
                    icon = Icons.Outlined.Alarm,
                    label = stringResource(R.string.remind_me_action),
                    onClick = {
                        reminderTargetMessage = msg
                        selectedMessageForSheet = null
                    },
                    testTag = "sheet_remind_me"
                )
                SheetActionRow(
                    icon = Icons.AutoMirrored.Rounded.Forward,
                    label = stringResource(R.string.action_forward),
                    onClick = {
                        selectedMessageForSheet = null
                        onForward(msg.body)
                    }
                )
                SheetActionRow(
                    icon = Icons.Outlined.Share,
                    label = stringResource(R.string.action_share),
                    onClick = {
                        selectedMessageForSheet = null
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, msg.body)
                        }
                        context.startActivity(Intent.createChooser(shareIntent, null))
                    }
                )
                SheetActionRow(
                    icon = Icons.Outlined.Info,
                    label = stringResource(R.string.action_details),
                    onClick = {
                        detailsMessage = msg
                        selectedMessageForSheet = null
                    }
                )
                SheetActionRow(
                    icon = Icons.Outlined.Delete,
                    label = stringResource(R.string.action_delete),
                    tint = MaterialTheme.colorScheme.error,
                    onClick = {
                        viewModel.scheduleDeleteMessage(msg)
                        selectedMessageForSheet = null
                    },
                    testTag = "sheet_delete_message"
                )
            }
        }
    }

    // Message details dialog
    val infoMsg = detailsMessage
    if (infoMsg != null) {
        AlertDialog(
            onDismissRequest = { detailsMessage = null },
            title = { Text(stringResource(R.string.message_details_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DetailLine(stringResource(R.string.detail_type), if (infoMsg.isMms) "MMS" else "SMS")
                    DetailLine(stringResource(R.string.detail_sender), infoMsg.address.ifBlank { state.address })
                    DetailLine(stringResource(R.string.detail_time), DateFormatter.formatFullTimestamp(infoMsg.timestamp))
                    DetailLine(stringResource(R.string.detail_status), statusLabel(infoMsg.status))
                    viewModel.simLabelFor(infoMsg.subscriptionId)?.let { simLabel ->
                        DetailLine(stringResource(R.string.detail_sim), simLabel)
                    }
                    infoMsg.otpResult?.let { otp ->
                        if (otp.isOtp) {
                            DetailLine(
                                stringResource(R.string.detail_otp_confidence),
                                "${(otp.confidence * 100).toInt()}% (local)"
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { detailsMessage = null }) {
                    Text(stringResource(R.string.action_close))
                }
            }
        )
    }

    val remTarget = reminderTargetMessage
    if (remTarget != null) {
        AlertDialog(
            onDismissRequest = { reminderTargetMessage = null },
            title = { Text(stringResource(R.string.remind_me_action)) },
            text = {
                Column {
                    listOf(
                        stringResource(R.string.reminder_1h) to { DateFormatter.inHours(1) },
                        stringResource(R.string.reminder_3h) to { DateFormatter.inHours(3) },
                        stringResource(R.string.reminder_tomorrow) to { DateFormatter.tomorrowAtHour(9) }
                    ).forEach { (label, timeProvider) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.scheduleReminder(remTarget, timeProvider())
                                    reminderTargetMessage = null
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Alarm,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { reminderTargetMessage = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun DateSeparatorPill(timestampMs: Long) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Text(
                text = DateFormatter.formatDateSeparator(timestampMs),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubbleRow(
    message: Message,
    isFirstInGroup: Boolean,
    isLastInGroup: Boolean,
    onLongClick: () -> Unit,
    onRetry: () -> Unit,
    onCopyOtp: (String) -> Unit
) {
    val isOutgoing = message.direction == MessageDirection.OUTGOING
    val bubbleColor = when {
        isOutgoing && message.status == MessageStatus.FAILED -> MaterialTheme.colorScheme.errorContainer
        isOutgoing -> NovaTheme.colors.outgoingBubble
        else -> NovaTheme.colors.incomingBubble
    }
    val textColor = when {
        isOutgoing && message.status == MessageStatus.FAILED -> MaterialTheme.colorScheme.onErrorContainer
        isOutgoing -> NovaTheme.colors.onOutgoingBubble
        else -> NovaTheme.colors.onIncomingBubble
    }

    val bubbleShape = if (isOutgoing) {
        RoundedCornerShape(
            topStart = 20.dp,
            bottomStart = 20.dp,
            topEnd = if (isFirstInGroup) 20.dp else 6.dp,
            bottomEnd = if (isLastInGroup) 6.dp else 6.dp
        )
    } else {
        RoundedCornerShape(
            topStart = if (isFirstInGroup) 20.dp else 6.dp,
            bottomStart = if (isLastInGroup) 6.dp else 6.dp,
            topEnd = 20.dp,
            bottomEnd = 20.dp
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = if (isFirstInGroup) 6.dp else 1.dp),
        horizontalAlignment = if (isOutgoing) Alignment.End else Alignment.Start
    ) {
        Surface(
            shape = bubbleShape,
            color = bubbleColor,
            shadowElevation = if (!isOutgoing && !NovaTheme.colors.isDark) 0.5.dp else 0.dp,
            modifier = Modifier
                .widthIn(max = 300.dp)
                .combinedClickable(
                    onClick = { if (message.status == MessageStatus.FAILED) onRetry() },
                    onLongClick = onLongClick
                )
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)) {
                message.attachments.filter { it.isImage }.forEach { att ->
                    AsyncImage(
                        model = att.contentUri,
                        contentDescription = stringResource(R.string.attachment_preview_desc),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(190.dp)
                            .clip(RoundedCornerShape(14.dp))
                    )
                    if (message.body.isNotBlank()) Spacer(Modifier.height(6.dp))
                }
                if (message.body.isNotBlank()) {
                    Text(
                        text = message.body,
                        style = MaterialTheme.typography.bodyLarge,
                        color = textColor
                    )
                }
            }
        }

        val otpCode = message.otpResult?.code
        if (!isOutgoing && !otpCode.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            OtpCopyChip(code = otpCode, onCopy = { onCopyOtp(otpCode) })
        }

        val hasSuspiciousLink = remember(message.compositeKey, message.body, isOutgoing) {
            !isOutgoing && SuspiciousLinkDetector.hasSuspiciousLink(message.body)
        }
        if (hasSuspiciousLink) {
            Spacer(Modifier.height(4.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.testTag("suspicious_link_warning")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = stringResource(R.string.suspicious_link_warning),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 2
                    )
                }
            }
        }

        if (isLastInGroup || message.isStarred || message.status == MessageStatus.FAILED) {
            Spacer(Modifier.height(3.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .padding(horizontal = 6.dp)
                    .then(
                        if (message.status == MessageStatus.FAILED) {
                            Modifier.clickable(onClick = onRetry)
                        } else Modifier
                    )
            ) {
                if (message.isStarred) {
                    Icon(
                        imageVector = Icons.Rounded.Star,
                        contentDescription = "Starred",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(12.dp)
                    )
                }
                Text(
                    text = if (message.status == MessageStatus.FAILED) {
                        stringResource(R.string.status_failed)
                    } else {
                        DateFormatter.formatMessageTime(message.timestamp)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (message.status == MessageStatus.FAILED) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                if (isOutgoing) {
                    val reducedMotion = rememberReducedMotion()
                    AnimatedContent(
                        targetState = message.status,
                        transitionSpec = {
                            fadeIn(MotionTokens.smallTransitionSpec(reducedMotion)) togetherWith
                                fadeOut(MotionTokens.smallTransitionSpec(reducedMotion))
                        },
                        label = "message_status_transition"
                    ) { status ->
                        val (icon, tint, desc) = when (status) {
                            MessageStatus.SENDING -> Triple(
                                Icons.Rounded.Schedule,
                                MaterialTheme.colorScheme.onSurfaceVariant,
                                stringResource(R.string.status_sending)
                            )
                            MessageStatus.SENT -> Triple(
                                Icons.Rounded.Done,
                                MaterialTheme.colorScheme.onSurfaceVariant,
                                stringResource(R.string.status_sent)
                            )
                            MessageStatus.DELIVERED -> Triple(
                                Icons.Rounded.DoneAll,
                                MaterialTheme.colorScheme.primary,
                                stringResource(R.string.status_delivered)
                            )
                            MessageStatus.FAILED -> Triple(
                                Icons.Rounded.ErrorOutline,
                                MaterialTheme.colorScheme.error,
                                stringResource(R.string.status_failed)
                            )
                            MessageStatus.RECEIVED -> Triple(
                                Icons.Rounded.Done,
                                MaterialTheme.colorScheme.onSurfaceVariant,
                                ""
                            )
                        }
                        Icon(
                            imageVector = icon,
                            contentDescription = desc,
                            tint = tint,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun statusLabel(status: MessageStatus): String = when (status) {
    MessageStatus.SENDING -> stringResource(R.string.status_sending)
    MessageStatus.SENT -> stringResource(R.string.status_sent)
    MessageStatus.DELIVERED -> stringResource(R.string.status_delivered)
    MessageStatus.FAILED -> stringResource(R.string.status_failed)
    MessageStatus.RECEIVED -> "Received"
}
