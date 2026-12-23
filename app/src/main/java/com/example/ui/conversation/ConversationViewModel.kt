package com.example.ui.conversation

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.sms.MessageReminderManager
import com.example.data.sms.ScheduledMessageManager
import com.example.data.sms.SendResult
import com.example.data.sms.SmsRepository
import com.example.domain.model.Message
import com.example.domain.model.PendingDeletion
import com.example.domain.model.SimInfo
import com.example.ui.components.DateFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ConversationUiState(
    val threadId: Long = -1L,
    val address: String = "",
    val displayName: String = "",
    val photoUri: String? = null,
    val messages: List<Message> = emptyList(),
    val draftText: String = "",
    val availableSims: List<SimInfo> = emptyList(),
    val selectedSimSubId: Int? = null,
    val pendingDeletions: List<PendingDeletion> = emptyList(),
    val attachedImageUri: Uri? = null,
    val hasMoreMessages: Boolean = false,
    val isSending: Boolean = false,
    val statusNotice: String? = null,
    val isLoading: Boolean = true
)

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationViewModel(
    private val repository: SmsRepository,
    val threadId: Long,
    val address: String,
    initialDisplayName: String,
    private val scheduledMessageManager: ScheduledMessageManager? = null,
    private val reminderManager: MessageReminderManager? = null,
    private val appScope: CoroutineScope? = null
) : ViewModel() {

    private val _pageLimit = MutableStateFlow(50)
    private val _draftText = MutableStateFlow("")
    private val _selectedSimSubId = MutableStateFlow<Int?>(null)
    private val _attachedImageUri = MutableStateFlow<Uri?>(null)
    private val _isSending = MutableStateFlow(false)
    private val _statusNotice = MutableStateFlow<String?>(null)
    private val _contactInfo = MutableStateFlow(initialDisplayName to (null as String?))
    private val _availableSims = MutableStateFlow<List<SimInfo>>(emptyList())

    val draftText: StateFlow<String> = _draftText.asStateFlow()

    val uiState: StateFlow<ConversationUiState> = combine(
        _pageLimit.flatMapLatest { limit -> repository.observeMessages(threadId, limit) },
        repository.observeMessageCount(threadId),
        _draftText,
        _selectedSimSubId,
        repository.pendingDeletionManager.activePendingDeletions,
        _attachedImageUri,
        _isSending,
        _statusNotice,
        _contactInfo,
        _availableSims
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val messages = values[0] as List<Message>
        val totalCachedCount = values[1] as Int
        val draft = values[2] as String
        val simSubId = values[3] as Int?
        @Suppress("UNCHECKED_CAST")
        val pending = values[4] as List<PendingDeletion>
        val attached = values[5] as Uri?
        val sending = values[6] as Boolean
        val notice = values[7] as String?
        @Suppress("UNCHECKED_CAST")
        val contact = values[8] as Pair<String, String?>
        @Suppress("UNCHECKED_CAST")
        val sims = values[9] as List<SimInfo>

        ConversationUiState(
            threadId = threadId,
            address = address,
            displayName = contact.first,
            photoUri = contact.second,
            messages = messages,
            draftText = draft,
            availableSims = sims,
            selectedSimSubId = simSubId,
            pendingDeletions = pending.filter { it.threadId == threadId },
            attachedImageUri = attached,
            hasMoreMessages = totalCachedCount > messages.size,
            isSending = sending,
            statusNotice = notice,
            isLoading = false
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ConversationUiState(
            threadId = threadId,
            address = address,
            displayName = initialDisplayName,
            availableSims = _availableSims.value
        )
    )

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _availableSims.value = runCatching { repository.simManager.getActiveSims() }.getOrDefault(emptyList())
        }
        viewModelScope.launch {
            val resolved = repository.contactRepository.resolveSync(address)
            if (resolved != null) {
                _contactInfo.value = resolved.displayName to resolved.photoUri
            }
            val savedDraft = repository.getDraft(threadId)
            if (savedDraft.isNotBlank()) {
                _draftText.value = savedDraft
            }
            repository.markThreadRead(threadId)
        }
    }

    fun updateDraft(text: String) {
        _draftText.value = text
    }

    fun persistDraftNow() {
        val current = _draftText.value
        viewModelScope.launch {
            repository.saveDraft(threadId, address, current)
        }
    }

    fun loadOlderMessages() {
        _pageLimit.value += 50
    }

    fun selectSim(subId: Int?) {
        _selectedSimSubId.value = subId
        viewModelScope.launch {
            repository.setThreadPreferredSim(threadId, subId)
        }
    }

    fun setAttachment(uri: Uri?) {
        _attachedImageUri.value = uri
    }

    fun clearStatusNotice() {
        _statusNotice.value = null
    }

    fun send(onSent: () -> Unit = {}) {
        val text = _draftText.value.trim()
        val image = _attachedImageUri.value
        if (text.isEmpty() && image == null) return

        _isSending.value = true
        _draftText.value = ""
        _attachedImageUri.value = null

        viewModelScope.launch {
            val result = if (image != null) {
                repository.sendMmsImage(
                    recipient = address,
                    imageUri = image,
                    caption = text,
                    threadId = threadId,
                    preferredSimSubId = _selectedSimSubId.value
                )
            } else {
                repository.sendSms(
                    recipient = address,
                    body = text,
                    threadId = threadId,
                    preferredSimSubId = _selectedSimSubId.value
                )
            }
            _isSending.value = false
            when (result) {
                is SendResult.Sent -> {
                    repository.saveDraft(threadId, address, "")
                    onSent()
                }
                is SendResult.Error -> {
                    _draftText.value = text
                    _attachedImageUri.value = image
                    _statusNotice.value = result.reason
                }
            }
        }
    }

    fun scheduleSend(scheduledAtMs: Long) {
        val manager = scheduledMessageManager ?: return
        val text = _draftText.value.trim()
        if (text.isEmpty()) {
            _statusNotice.value = "Enter a text message to schedule"
            return
        }
        if (_attachedImageUri.value != null) {
            _statusNotice.value = "Scheduled send supports text SMS only"
            return
        }
        _draftText.value = ""
        viewModelScope.launch {
            manager.schedule(
                threadId = threadId,
                recipientAddress = address,
                displayName = uiState.value.displayName,
                body = text,
                scheduledAtMs = scheduledAtMs,
                subscriptionId = _selectedSimSubId.value ?: -1
            )
            repository.saveDraft(threadId, address, "")
            _statusNotice.value = "Scheduled for ${DateFormatter.formatFullTimestamp(scheduledAtMs)}"
        }
    }

    fun scheduleReminder(message: Message, remindAtMs: Long) {
        val manager = reminderManager ?: return
        viewModelScope.launch {
            manager.scheduleReminder(
                messageKey = message.compositeKey,
                threadId = threadId,
                senderDisplay = uiState.value.displayName,
                snippet = message.body.ifBlank { if (message.isMms) "Picture message" else "" },
                remindAtMs = remindAtMs
            )
            _statusNotice.value = "Reminder set for ${DateFormatter.formatFullTimestamp(remindAtMs)}"
        }
    }

    fun retryMessage(message: Message) {
        viewModelScope.launch {
            val result = repository.retryFailedMessage(message)
            if (result is SendResult.Error) {
                _statusNotice.value = result.reason
            }
        }
    }

    fun toggleStar(message: Message) {
        viewModelScope.launch { repository.toggleStar(message) }
    }

    fun scheduleDeleteMessage(message: Message) {
        viewModelScope.launch {
            repository.pendingDeletionManager.scheduleMessageDeletion(
                threadId = threadId,
                messageId = message.id,
                isMms = message.isMms,
                senderDisplay = uiState.value.displayName,
                previewSnippet = message.body.take(80)
            )
        }
    }

    fun scheduleDeleteConversation(onScheduled: () -> Unit) {
        viewModelScope.launch {
            repository.pendingDeletionManager.scheduleConversationDeletion(
                threadId = threadId,
                senderDisplay = uiState.value.displayName,
                previewSnippet = uiState.value.messages.lastOrNull()?.body?.take(80).orEmpty()
            )
            onScheduled()
        }
    }

    fun blockSender() {
        viewModelScope.launch {
            repository.blockNumber(address)
            _statusNotice.value = "Sender blocked"
        }
    }

    fun archiveThread() {
        viewModelScope.launch {
            repository.setArchived(threadId, true)
        }
    }

    fun undoDeletion(pendingId: Long) {
        viewModelScope.launch { repository.pendingDeletionManager.undo(pendingId) }
    }

    fun simLabelFor(subId: Int): String? = repository.simManager.labelFor(subId)

    override fun onCleared() {
        super.onCleared()
        val current = _draftText.value
        (appScope ?: CoroutineScope(Dispatchers.IO)).launch {
            repository.saveDraft(threadId, address, current)
        }
    }

    class Factory(
        private val repository: SmsRepository,
        private val threadId: Long,
        private val address: String,
        private val displayName: String,
        private val scheduledMessageManager: ScheduledMessageManager? = null,
        private val reminderManager: MessageReminderManager? = null,
        private val appScope: CoroutineScope? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            ConversationViewModel(
                repository = repository,
                threadId = threadId,
                address = address,
                initialDisplayName = displayName,
                scheduledMessageManager = scheduledMessageManager,
                reminderManager = reminderManager,
                appScope = appScope
            ) as T
    }
}
