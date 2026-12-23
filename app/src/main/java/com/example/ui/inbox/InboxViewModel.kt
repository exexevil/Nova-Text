package com.example.ui.inbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.sms.RoleOnboardingState
import com.example.data.sms.SmsRepository
import com.example.domain.model.BlockedEntry
import com.example.domain.model.Conversation
import com.example.domain.model.InboxCategory
import com.example.domain.model.InboxFilter
import com.example.domain.model.NovaSettings
import com.example.domain.model.PendingDeletion
import com.example.domain.model.SearchFilter
import com.example.domain.model.SearchResult
import com.example.domain.model.SyncState
import com.example.util.SafeLogger
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class RoleCapabilityState(
    val isResolved: Boolean = false,
    val isDefaultSms: Boolean = false,
    val isRoleAvailable: Boolean = true,
    val hasReadSmsPermission: Boolean = false,
    val hasContactsPermission: Boolean = false,
    val hasNotificationPermission: Boolean = true
)

data class InboxUiState(
    val conversations: List<Conversation> = emptyList(),
    val archivedConversations: List<Conversation> = emptyList(),
    val blockedConversations: List<Conversation> = emptyList(),
    val blockedEntries: List<BlockedEntry> = emptyList(),
    val selectedThreadIds: Set<Long> = emptySet(),
    val pendingDeletions: List<PendingDeletion> = emptyList(),
    val totalUnread: Int = 0,
    val unreadConversationCount: Int = 0,
    val otpConversationCount: Int = 0,
    val transactionConversationCount: Int = 0,
    val promotionConversationCount: Int = 0,
    val selectedFilter: InboxFilter = InboxFilter.ALL,
    val isRoleStatusResolved: Boolean = false,
    val isDefaultSms: Boolean = false,
    val hasReadSmsPermission: Boolean = false,
    val hasNotificationPermission: Boolean = true,
    val hasResolvedOnboardingState: Boolean = false,
    val settings: NovaSettings = NovaSettings(),
    val syncState: SyncState = SyncState(),
    val hasCacheLoaded: Boolean = false,
    val roleOnboardingState: RoleOnboardingState = RoleOnboardingState.UNKNOWN
) {
    val isSelectionMode: Boolean get() = selectedThreadIds.isNotEmpty()

    val isRoleRequestInProgress: Boolean
        get() = roleOnboardingState == RoleOnboardingState.REQUESTING_DEFAULT ||
            roleOnboardingState == RoleOnboardingState.REQUESTING_PERMISSIONS

    /**
     * Shown strictly on first-ever launch AFTER both role state and DataStore onboarding
     * state have resolved, preventing any false setup flicker for existing default-SMS users.
     */
    val showFirstLaunchOnboarding: Boolean
        get() = isRoleStatusResolved &&
            hasResolvedOnboardingState &&
            !isDefaultSms &&
            !settings.defaultSmsOnboardingPresented

    val effectiveFilter: InboxFilter
        get() = if (!settings.smartCategoriesEnabled &&
            (selectedFilter == InboxFilter.TRANSACTIONS || selectedFilter == InboxFilter.PROMOTIONS)
        ) {
            InboxFilter.ALL
        } else {
            selectedFilter
        }

    val filteredConversations: List<Conversation>
        get() = when (effectiveFilter) {
            InboxFilter.ALL -> conversations
            InboxFilter.UNREAD -> conversations.filter { it.isUnread }
            InboxFilter.CODES -> conversations.filter { it.detectedOtp?.isOtp == true }
            InboxFilter.TRANSACTIONS -> conversations.filter { it.category == InboxCategory.TRANSACTIONS }
            InboxFilter.PROMOTIONS -> conversations.filter { it.category == InboxCategory.PROMOTIONS }
        }
}

@OptIn(FlowPreview::class)
class InboxViewModel(
    private val repository: SmsRepository
) : ViewModel() {

    private val _selectedIds = MutableStateFlow<Set<Long>>(emptySet())
    private val _selectedFilter = MutableStateFlow(InboxFilter.ALL)
    private val _roleState = MutableStateFlow(RoleCapabilityState())
    private val _roleOnboardingState = MutableStateFlow(RoleOnboardingState.UNKNOWN)
    val roleOnboardingState: StateFlow<RoleOnboardingState> = _roleOnboardingState.asStateFlow()

    private val _hasResolvedSettings = MutableStateFlow(false)
    private val _hasCacheLoaded = MutableStateFlow(false)
    private var blockedNumbersRefreshedForDefault = false
    private var initialSyncRequestedForSession = false
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchFilter = MutableStateFlow(SearchFilter.ALL)
    val searchFilter: StateFlow<SearchFilter> = _searchFilter.asStateFlow()

    private val _searchResults = MutableStateFlow<List<SearchResult>>(emptyList())
    val searchResults: StateFlow<List<SearchResult>> = _searchResults.asStateFlow()

    private val _isSearchActive = MutableStateFlow(false)
    val isSearchActive: StateFlow<Boolean> = _isSearchActive.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private val conversationsTracked = repository.conversations.onEach {
        _hasCacheLoaded.value = true
    }

    private val settingsTracked = repository.settingsRepository.settings.onEach { settings ->
        _hasResolvedSettings.value = true
        if (!settings.smartCategoriesEnabled &&
            (_selectedFilter.value == InboxFilter.TRANSACTIONS || _selectedFilter.value == InboxFilter.PROMOTIONS)
        ) {
            _selectedFilter.value = InboxFilter.ALL
        }
        // If user already holds the default SMS role on first launch, persist onboarding presented
        // so it will never unexpectedly pop up later if they switch default apps.
        val role = _roleState.value
        if (role.isResolved && role.isDefaultSms && !settings.defaultSmsOnboardingPresented) {
            viewModelScope.launch {
                repository.settingsRepository.setDefaultSmsOnboardingPresented(true)
            }
        }
    }

    val uiState: StateFlow<InboxUiState> = combine(
        conversationsTracked,
        repository.observeBlockedEntries(),
        _selectedIds,
        repository.pendingDeletionManager.activePendingDeletions,
        settingsTracked,
        _roleState,
        _selectedFilter,
        repository.syncState,
        _hasResolvedSettings,
        _hasCacheLoaded,
        _roleOnboardingState
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val all = values[0] as List<Conversation>
        @Suppress("UNCHECKED_CAST")
        val blockedEntries = values[1] as List<BlockedEntry>
        @Suppress("UNCHECKED_CAST")
        val selected = values[2] as Set<Long>
        @Suppress("UNCHECKED_CAST")
        val pending = values[3] as List<PendingDeletion>
        val settings = values[4] as NovaSettings
        val role = values[5] as RoleCapabilityState
        val filter = values[6] as InboxFilter
        val syncState = values[7] as SyncState
        val settingsResolved = values[8] as Boolean
        val cacheLoaded = values[9] as Boolean
        val onboardingState = values[10] as RoleOnboardingState

        val inbox = all.filter { !it.isArchived && !it.isBlocked }
        val archived = all.filter { it.isArchived && !it.isBlocked }
        val blocked = all.filter { it.isBlocked }
        val unread = inbox.sumOf { it.unreadCount }
        val unreadConvoCount = inbox.count { it.isUnread }
        val otpConvoCount = inbox.count { it.detectedOtp?.isOtp == true }
        val transactionConvoCount = inbox.count { it.category == InboxCategory.TRANSACTIONS }
        val promotionConvoCount = inbox.count { it.category == InboxCategory.PROMOTIONS }

        InboxUiState(
            conversations = inbox,
            archivedConversations = archived,
            blockedConversations = blocked,
            blockedEntries = blockedEntries,
            selectedThreadIds = selected.filter { id -> all.any { it.threadId == id } }.toSet(),
            pendingDeletions = pending,
            totalUnread = unread,
            unreadConversationCount = unreadConvoCount,
            otpConversationCount = otpConvoCount,
            transactionConversationCount = transactionConvoCount,
            promotionConversationCount = promotionConvoCount,
            selectedFilter = filter,
            isRoleStatusResolved = role.isResolved,
            isDefaultSms = role.isDefaultSms,
            hasReadSmsPermission = role.hasReadSmsPermission,
            hasNotificationPermission = role.hasNotificationPermission,
            hasResolvedOnboardingState = settingsResolved,
            settings = settings,
            syncState = syncState,
            hasCacheLoaded = cacheLoaded,
            roleOnboardingState = onboardingState
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = InboxUiState()
    )

    init {
        refreshRoleAndPermissionState()
        viewModelScope.launch {
            combine(
                _searchQuery.debounce(180L).map { it.trim() },
                _searchFilter
            ) { query, filter -> query to filter }
                .collect { (query, filter) ->
                    if (query.isEmpty() && filter == SearchFilter.ALL) {
                        _searchResults.value = emptyList()
                        _isSearching.value = false
                    } else {
                        _isSearching.value = true
                        _searchResults.value = repository.search(query, filter)
                        _isSearching.value = false
                    }
                }
        }
    }

    /**
     * Cheap capability check run on activity resume.
     * Does NOT clear the contact cache or scan SMS history unless a relevant permission/role changed.
     * Deduplicates sync and blocked-number refreshes across ActivityResult + onResume bursts.
     */
    fun refreshRoleAndPermissionState(fromResume: Boolean = false) {
        val previous = _roleState.value
        val next = RoleCapabilityState(
            isResolved = true,
            isDefaultSms = repository.roleManager.isDefaultSmsApp(),
            isRoleAvailable = repository.roleManager.isRoleAvailable(),
            hasReadSmsPermission = repository.roleManager.hasReadSmsPermission(),
            hasContactsPermission = repository.roleManager.hasContactsPermission(),
            hasNotificationPermission = repository.roleManager.hasNotificationPermission()
        )
        _roleState.value = next

        val wasUnresolved = !previous.isResolved
        val smsChanged = previous.isResolved && previous.hasReadSmsPermission != next.hasReadSmsPermission
        val contactsChanged = previous.isResolved && previous.hasContactsPermission != next.hasContactsPermission
        val roleBecameDefault = previous.isResolved && !previous.isDefaultSms && next.isDefaultSms
        val roleLost = previous.isResolved && previous.isDefaultSms && !next.isDefaultSms

        if (roleLost) {
            blockedNumbersRefreshedForDefault = false
            initialSyncRequestedForSession = false
        }

        val currentOnboarding = _roleOnboardingState.value
        val waitingForSystemDialog = fromResume && (
            currentOnboarding == RoleOnboardingState.REQUESTING_DEFAULT ||
                currentOnboarding == RoleOnboardingState.REQUESTING_PERMISSIONS
            )

        if (!waitingForSystemDialog || next.isDefaultSms) {
            val nextOnboarding = computeOnboardingState(next)
            transitionOnboarding(nextOnboarding, if (fromResume) "resume_refresh" else "capability_refresh")
        }

        if (smsChanged || contactsChanged) {
            repository.syncCoordinator.onPermissionsChanged(
                smsPermissionNowGranted = next.hasReadSmsPermission,
                contactsPermissionNowGranted = next.hasContactsPermission
            )
        }

        if (contactsChanged && next.hasContactsPermission) {
            refreshContactStateIfNeeded(forceInvalidate = true)
        }

        // Single controlled sync handoff: NEVER forceFullReconcile on first-time default-role grant.
        val shouldStartSync = next.hasReadSmsPermission && (
            (wasUnresolved && !initialSyncRequestedForSession) ||
                (smsChanged && next.hasReadSmsPermission) ||
                (roleBecameDefault && !initialSyncRequestedForSession)
            )
        if (shouldStartSync) {
            triggerSyncHandoff(reason = if (roleBecameDefault) "role_became_default" else "read_sms_available")
        }

        if (next.isDefaultSms && !blockedNumbersRefreshedForDefault) {
            blockedNumbersRefreshedForDefault = true
            viewModelScope.launch { repository.refreshSystemBlockedNumbers() }
        }

        if (next.isDefaultSms && _hasResolvedSettings.value && !uiState.value.settings.defaultSmsOnboardingPresented) {
            markDefaultSmsOnboardingPresented()
        }
    }

    fun onRoleRequestLaunched() {
        transitionOnboarding(RoleOnboardingState.REQUESTING_DEFAULT, "role_request_launched")
    }

    fun onRoleRequestUnavailable() {
        transitionOnboarding(RoleOnboardingState.ROLE_UNAVAILABLE, "role_request_unavailable")
    }

    fun onPermissionRequestLaunched() {
        if (_roleState.value.isDefaultSms) {
            transitionOnboarding(RoleOnboardingState.REQUESTING_PERMISSIONS, "permission_request_launched")
        }
    }

    fun onPermissionsResult() {
        SafeLogger.d("Onboarding", "Permissions result received ${repository.roleManager.diagnosticSummary()} ${heapSummary()}")
        val next = RoleCapabilityState(
            isResolved = true,
            isDefaultSms = repository.roleManager.isDefaultSmsApp(),
            isRoleAvailable = repository.roleManager.isRoleAvailable(),
            hasReadSmsPermission = repository.roleManager.hasReadSmsPermission(),
            hasContactsPermission = repository.roleManager.hasContactsPermission(),
            hasNotificationPermission = repository.roleManager.hasNotificationPermission()
        )
        val previous = _roleState.value
        _roleState.value = next
        transitionOnboarding(computeOnboardingState(next), "permissions_result")

        val smsChanged = previous.hasReadSmsPermission != next.hasReadSmsPermission
        val contactsChanged = previous.hasContactsPermission != next.hasContactsPermission
        if (smsChanged || contactsChanged) {
            repository.syncCoordinator.onPermissionsChanged(
                smsPermissionNowGranted = next.hasReadSmsPermission,
                contactsPermissionNowGranted = next.hasContactsPermission
            )
        }
        if (contactsChanged && next.hasContactsPermission) {
            refreshContactStateIfNeeded(forceInvalidate = true)
        }
        if (next.hasReadSmsPermission && (!initialSyncRequestedForSession || smsChanged)) {
            triggerSyncHandoff(reason = "permissions_granted")
        }
    }

    fun refreshContactStateIfNeeded(forceInvalidate: Boolean = false) {
        if (!forceInvalidate) return
        repository.contactRepository.clearCache()
        viewModelScope.launch {
            repository.syncCoordinator.refreshCachedContactInfo()
        }
    }

    fun requestIncrementalMessageSync(forceFullReconcile: Boolean = false) {
        repository.requestIncrementalSync(forceFullReconcile = forceFullReconcile)
    }

    fun retryFailedSync() {
        repository.syncCoordinator.retryFailedSync()
    }

    fun markDefaultSmsOnboardingPresented() {
        viewModelScope.launch {
            repository.settingsRepository.setDefaultSmsOnboardingPresented(true)
        }
    }

    /**
     * Handles the ActivityResult from Android's default SMS role dialog.
     * Verifies actual role ownership (never trusts resultCode blindly), persists onboarding
     * completion ONLY on confirmed grant, and triggers at most one ordinary resumable sync.
     */
    fun onDefaultSmsRoleResult(resultOk: Boolean) {
        val held = repository.roleManager.isDefaultSmsApp()
        val available = repository.roleManager.isRoleAvailable()
        SafeLogger.d(
            "Onboarding",
            "Role result resultOk=$resultOk held=$held available=$available ${repository.roleManager.diagnosticSummary()} ${heapSummary()}"
        )

        val previous = _roleState.value
        val next = RoleCapabilityState(
            isResolved = true,
            isDefaultSms = held,
            isRoleAvailable = available,
            hasReadSmsPermission = repository.roleManager.hasReadSmsPermission(),
            hasContactsPermission = repository.roleManager.hasContactsPermission(),
            hasNotificationPermission = repository.roleManager.hasNotificationPermission()
        )
        _roleState.value = next

        if (held) {
            transitionOnboarding(
                if (next.hasReadSmsPermission) RoleOnboardingState.READY else RoleOnboardingState.DEFAULT_GRANTED,
                "role_granted"
            )
            // Persist completion ONLY after confirmed role grant
            markDefaultSmsOnboardingPresented()

            val smsChanged = previous.hasReadSmsPermission != next.hasReadSmsPermission
            val contactsChanged = previous.hasContactsPermission != next.hasContactsPermission
            if (smsChanged || contactsChanged) {
                repository.syncCoordinator.onPermissionsChanged(
                    smsPermissionNowGranted = next.hasReadSmsPermission,
                    contactsPermissionNowGranted = next.hasContactsPermission
                )
            }
            if (next.hasReadSmsPermission && !initialSyncRequestedForSession) {
                triggerSyncHandoff(reason = "role_result_granted")
            }
            if (!blockedNumbersRefreshedForDefault) {
                blockedNumbersRefreshedForDefault = true
                viewModelScope.launch { repository.refreshSystemBlockedNumbers() }
            }
        } else {
            // Cancelled or declined: keep onboarding recoverable instead of suppressing it permanently
            transitionOnboarding(
                if (available) RoleOnboardingState.NOT_DEFAULT else RoleOnboardingState.ROLE_UNAVAILABLE,
                "role_not_granted"
            )
        }
    }

    private fun triggerSyncHandoff(reason: String) {
        initialSyncRequestedForSession = true
        SafeLogger.d("Onboarding", "Triggering ordinary resumable sync reason=$reason ${heapSummary()}")
        requestIncrementalMessageSync(forceFullReconcile = false)
    }

    private fun computeOnboardingState(role: RoleCapabilityState): RoleOnboardingState = when {
        !role.isResolved -> RoleOnboardingState.UNKNOWN
        role.isDefaultSms && role.hasReadSmsPermission -> RoleOnboardingState.READY
        role.isDefaultSms && !role.hasReadSmsPermission -> RoleOnboardingState.PERMISSION_REQUIRED
        !role.isRoleAvailable -> RoleOnboardingState.ROLE_UNAVAILABLE
        else -> RoleOnboardingState.NOT_DEFAULT
    }

    private fun transitionOnboarding(next: RoleOnboardingState, trigger: String) {
        val prev = _roleOnboardingState.value
        if (prev != next) {
            _roleOnboardingState.value = next
            SafeLogger.d("Onboarding", "State $prev -> $next trigger=$trigger ${heapSummary()}")
        }
    }

    private fun heapSummary(): String {
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
        val maxMb = rt.maxMemory() / (1024L * 1024L)
        return "heap=${usedMb}/${maxMb}MB"
    }

    fun setFilter(filter: InboxFilter) {
        _selectedFilter.value = filter
    }

    fun setSearchFilter(filter: SearchFilter) {
        _searchFilter.value = filter
    }

    fun setSearchActive(active: Boolean) {
        _isSearchActive.value = active
        if (!active) {
            _searchQuery.value = ""
            _searchFilter.value = SearchFilter.ALL
            _searchResults.value = emptyList()
        }
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun toggleSelection(threadId: Long) {
        val current = _selectedIds.value
        _selectedIds.value = if (threadId in current) current - threadId else current + threadId
    }

    fun clearSelection() {
        _selectedIds.value = emptySet()
    }

    fun togglePin(threadId: Long) {
        viewModelScope.launch { repository.togglePin(threadId) }
    }

    fun archive(threadId: Long, archived: Boolean) {
        viewModelScope.launch { repository.setArchived(threadId, archived) }
    }

    fun markRead(threadId: Long) {
        viewModelScope.launch { repository.markThreadRead(threadId) }
    }

    fun markUnread(threadId: Long) {
        viewModelScope.launch { repository.markThreadUnread(threadId) }
    }

    fun markAllRead() {
        viewModelScope.launch { repository.markAllRead() }
    }

    fun blockNumber(number: String) {
        viewModelScope.launch { repository.blockNumber(number) }
    }

    fun unblockNumber(number: String) {
        viewModelScope.launch { repository.unblockNumber(number) }
    }

    fun scheduleDeleteConversation(conversation: Conversation) {
        viewModelScope.launch {
            repository.pendingDeletionManager.scheduleConversationDeletion(
                threadId = conversation.threadId,
                senderDisplay = conversation.displayName,
                previewSnippet = conversation.snippet.take(80)
            )
        }
    }

    fun deleteSelectedConversations() {
        val ids = _selectedIds.value
        val targets = uiState.value.conversations.filter { it.threadId in ids }
        clearSelection()
        viewModelScope.launch {
            targets.forEach { convo ->
                repository.pendingDeletionManager.scheduleConversationDeletion(
                    threadId = convo.threadId,
                    senderDisplay = convo.displayName,
                    previewSnippet = convo.snippet.take(80)
                )
            }
        }
    }

    fun archiveSelected(archived: Boolean) {
        val ids = _selectedIds.value.toList()
        clearSelection()
        viewModelScope.launch { ids.forEach { repository.setArchived(it, archived) } }
    }

    fun pinSelected() {
        val ids = _selectedIds.value.toList()
        clearSelection()
        viewModelScope.launch { ids.forEach { repository.togglePin(it) } }
    }

    fun markSelectedRead() {
        val ids = _selectedIds.value.toList()
        clearSelection()
        viewModelScope.launch { ids.forEach { repository.markThreadRead(it) } }
    }

    fun undoDeletion(pendingId: Long) {
        viewModelScope.launch { repository.pendingDeletionManager.undo(pendingId) }
    }

    class Factory(private val repository: SmsRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = InboxViewModel(repository) as T
    }
}
