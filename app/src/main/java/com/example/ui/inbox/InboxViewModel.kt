package com.example.ui.inbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.sms.SmsRepository
import com.example.domain.model.BlockedEntry
import com.example.domain.model.Conversation
import com.example.domain.model.NovaSettings
import com.example.domain.model.PendingDeletion
import com.example.domain.model.SearchResult
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class InboxUiState(
    val conversations: List<Conversation> = emptyList(),
    val archivedConversations: List<Conversation> = emptyList(),
    val blockedConversations: List<Conversation> = emptyList(),
    val blockedEntries: List<BlockedEntry> = emptyList(),
    val selectedThreadIds: Set<Long> = emptySet(),
    val pendingDeletions: List<PendingDeletion> = emptyList(),
    val totalUnread: Int = 0,
    val isDefaultSms: Boolean = false,
    val hasReadSmsPermission: Boolean = false,
    val hasNotificationPermission: Boolean = true,
    val settings: NovaSettings = NovaSettings(),
    val isLoading: Boolean = true
) {
    val isSelectionMode: Boolean get() = selectedThreadIds.isNotEmpty()
}

@OptIn(FlowPreview::class)
class InboxViewModel(
    private val repository: SmsRepository
) : ViewModel() {

    private val _selectedIds = MutableStateFlow<Set<Long>>(emptySet())
    private val _roleAndPermTick = MutableStateFlow(0)
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchResults = MutableStateFlow<List<SearchResult>>(emptyList())
    val searchResults: StateFlow<List<SearchResult>> = _searchResults.asStateFlow()

    private val _isSearchActive = MutableStateFlow(false)
    val isSearchActive: StateFlow<Boolean> = _isSearchActive.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    val uiState: StateFlow<InboxUiState> = combine(
        repository.conversations,
        repository.observeBlockedEntries(),
        _selectedIds,
        repository.pendingDeletionManager.activePendingDeletions,
        repository.settingsRepository.settings,
        _roleAndPermTick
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

        val inbox = all.filter { !it.isArchived && !it.isBlocked }
        val archived = all.filter { it.isArchived && !it.isBlocked }
        val blocked = all.filter { it.isBlocked }
        val unread = inbox.sumOf { it.unreadCount }

        InboxUiState(
            conversations = inbox,
            archivedConversations = archived,
            blockedConversations = blocked,
            blockedEntries = blockedEntries,
            selectedThreadIds = selected.filter { id -> all.any { it.threadId == id } }.toSet(),
            pendingDeletions = pending,
            totalUnread = unread,
            isDefaultSms = repository.roleManager.isDefaultSmsApp(),
            hasReadSmsPermission = repository.roleManager.hasReadSmsPermission(),
            hasNotificationPermission = repository.roleManager.hasNotificationPermission(),
            settings = settings,
            isLoading = false
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = InboxUiState()
    )

    init {
        viewModelScope.launch {
            _searchQuery
                .debounce(180L)
                .map { it.trim() }
                .collect { query ->
                    if (query.isEmpty()) {
                        _searchResults.value = emptyList()
                        _isSearching.value = false
                    } else {
                        _isSearching.value = true
                        _searchResults.value = repository.search(query)
                        _isSearching.value = false
                    }
                }
        }
    }

    fun refreshStatus() {
        repository.contactRepository.clearCache()
        _roleAndPermTick.value++
        repository.notifyDataChanged()
    }

    fun setSearchActive(active: Boolean) {
        _isSearchActive.value = active
        if (!active) {
            _searchQuery.value = ""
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
