package com.example.ui.inbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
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
    val hasCacheLoaded: Boolean = false
) {
    val isSelectionMode: Boolean get() = selectedThreadIds.isNotEmpty()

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
    private val _hasResolvedSettings = MutableStateFlow(false)
    private val _hasCacheLoaded = MutableStateFlow(false)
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
        _hasCacheLoaded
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
            hasCacheLoaded = cacheLoaded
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
     */
    fun refreshRoleAndPermissionState() {
        val previous = _roleState.value
        val next = RoleCapabilityState(
            isResolved = true,
            isDefaultSms = repository.roleManager.isDefaultSmsApp(),
            hasReadSmsPermission = repository.roleManager.hasReadSmsPermission(),
            hasContactsPermission = repository.roleManager.hasContactsPermission(),
            hasNotificationPermission = repository.roleManager.hasNotificationPermission()
        )
        if (previous == next) return
        _roleState.value = next

        val smsChanged = previous.isResolved && previous.hasReadSmsPermission != next.hasReadSmsPermission
        val contactsChanged = previous.isResolved && previous.hasContactsPermission != next.hasContactsPermission
        val roleBecameDefault = previous.isResolved && !previous.isDefaultSms && next.isDefaultSms

        if (!previous.isResolved) {
            if (next.hasReadSmsPermission || next.hasContactsPermission) {
                repository.syncCoordinator.onPermissionsChanged(
                    smsPermissionNowGranted = next.hasReadSmsPermission,
                    contactsPermissionNowGranted = next.hasContactsPermission
                )
            }
            if (next.hasReadSmsPermission && !repository.syncState.value.initialImportCompleted) {
                requestIncrementalMessageSync(forceFullReconcile = false)
            }
            if (next.isDefaultSms) {
                viewModelScope.launch { repository.refreshSystemBlockedNumbers() }
            }
            return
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

        if ((smsChanged && next.hasReadSmsPermission) || roleBecameDefault) {
            val shouldFullReconcile = roleBecameDefault && repository.syncState.value.initialImportCompleted
            requestIncrementalMessageSync(forceFullReconcile = shouldFullReconcile)
            if (next.isDefaultSms) {
                viewModelScope.launch { repository.refreshSystemBlockedNumbers() }
            }
        }

        if (next.isDefaultSms && _hasResolvedSettings.value && !uiState.value.settings.defaultSmsOnboardingPresented) {
            markDefaultSmsOnboardingPresented()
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

    fun onDefaultSmsRoleResult(granted: Boolean) {
        markDefaultSmsOnboardingPresented()
        val prevResolved = _roleState.value.isResolved
        val prevDefault = _roleState.value.isDefaultSms
        refreshRoleAndPermissionState()
        if (granted && (!prevResolved || prevDefault)) {
            // ViewModel may have been recreated while the RoleManager dialog was open, so ensure sync starts once.
            if (!repository.syncState.value.initialImportCompleted || !prevResolved) {
                requestIncrementalMessageSync(forceFullReconcile = false)
            }
            viewModelScope.launch { repository.refreshSystemBlockedNumbers() }
        }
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
