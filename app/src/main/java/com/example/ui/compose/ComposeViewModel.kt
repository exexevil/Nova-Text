package com.example.ui.compose

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.sms.PhoneNumberHelper
import com.example.data.sms.ScheduledMessageManager
import com.example.data.sms.SendResult
import com.example.data.sms.SmsRepository
import com.example.domain.model.ContactInfo
import com.example.domain.model.SimInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch

data class SelectedRecipient(
    val displayName: String,
    val address: String
)

data class ComposeUiState(
    val query: String = "",
    val recipients: List<SelectedRecipient> = emptyList(),
    val contacts: List<ContactInfo> = emptyList(),
    val messageBody: String = "",
    val availableSims: List<SimInfo> = emptyList(),
    val selectedSimSubId: Int? = null,
    val hasContactsPermission: Boolean = false,
    val isSending: Boolean = false,
    val error: String? = null
)

@OptIn(FlowPreview::class)
class ComposeViewModel(
    private val repository: SmsRepository,
    initialMessage: String = "",
    private val scheduledMessageManager: ScheduledMessageManager? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ComposeUiState(
            messageBody = initialMessage,
            hasContactsPermission = repository.roleManager.hasContactsPermission()
        )
    )
    val uiState: StateFlow<ComposeUiState> = _uiState.asStateFlow()

    private val queryFlow = MutableStateFlow("")

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val sims = runCatching { repository.simManager.getActiveSims() }.getOrDefault(emptyList())
            _uiState.value = _uiState.value.copy(availableSims = sims)
        }
        viewModelScope.launch {
            queryFlow.debounce(150L).collect { q ->
                val list = repository.contactRepository.searchContacts(q)
                _uiState.value = _uiState.value.copy(
                    contacts = list,
                    hasContactsPermission = repository.roleManager.hasContactsPermission()
                )
            }
        }
    }

    fun updateQuery(text: String) {
        _uiState.value = _uiState.value.copy(query = text, error = null)
        queryFlow.value = text
    }

    fun updateMessageBody(text: String) {
        _uiState.value = _uiState.value.copy(messageBody = text, error = null)
    }

    fun selectSim(subId: Int?) {
        _uiState.value = _uiState.value.copy(selectedSimSubId = subId)
    }

    fun addRecipient(displayName: String, address: String) {
        val norm = PhoneNumberHelper.normalize(address)
        val current = _uiState.value.recipients
        if (current.any { PhoneNumberHelper.normalize(it.address) == norm }) {
            _uiState.value = _uiState.value.copy(query = "", error = null)
            return
        }
        _uiState.value = _uiState.value.copy(
            recipients = current + SelectedRecipient(displayName, address),
            query = "",
            error = null
        )
        queryFlow.value = ""
    }

    fun addManualRecipientIfValid(): Boolean {
        val raw = _uiState.value.query.trim()
        if (!PhoneNumberHelper.isValidRecipient(raw)) {
            _uiState.value = _uiState.value.copy(error = "Enter a valid phone number")
            return false
        }
        addRecipient(raw, raw)
        return true
    }

    fun removeRecipient(recipient: SelectedRecipient) {
        _uiState.value = _uiState.value.copy(
            recipients = _uiState.value.recipients.filterNot { it.address == recipient.address }
        )
    }

    private fun resolveRecipients(): List<SelectedRecipient>? {
        val state = _uiState.value
        val finalRecipients = state.recipients.toMutableList()
        if (finalRecipients.isEmpty() && state.query.isNotBlank()) {
            if (!PhoneNumberHelper.isValidRecipient(state.query)) {
                _uiState.value = state.copy(error = "Enter a valid phone number")
                return null
            }
            finalRecipients.add(SelectedRecipient(state.query.trim(), state.query.trim()))
        }
        if (finalRecipients.isEmpty()) {
            _uiState.value = state.copy(error = "Add at least one recipient")
            return null
        }
        return finalRecipients
    }

    fun send(
        onOpenedThread: (threadId: Long, address: String, displayName: String) -> Unit,
        onMultiRecipientSent: (recipientCount: Int) -> Unit = { _ -> }
    ) {
        val state = _uiState.value
        val finalRecipients = resolveRecipients() ?: return

        if (state.messageBody.isBlank()) {
            if (finalRecipients.size > 1) {
                _uiState.value = state.copy(error = "Enter a message to send individually to multiple recipients")
                return
            }
            val first = finalRecipients.first()
            viewModelScope.launch {
                val tid = repository.provider.getOrCreateThreadId(setOf(first.address))
                onOpenedThread(tid, first.address, first.displayName)
            }
            return
        }

        _uiState.value = state.copy(isSending = true, error = null)
        viewModelScope.launch {
            var lastThreadId = -1L
            var lastError: String? = null
            var sentCount = 0
            for (recipient in finalRecipients) {
                when (val result = repository.sendSms(
                    recipient = recipient.address,
                    body = state.messageBody,
                    preferredSimSubId = state.selectedSimSubId
                )) {
                    is SendResult.Sent -> {
                        lastThreadId = result.threadId
                        sentCount++
                    }
                    is SendResult.Error -> lastError = result.reason
                }
            }
            _uiState.value = _uiState.value.copy(isSending = false, error = lastError)
            if (lastError == null && sentCount > 0) {
                if (finalRecipients.size > 1) {
                    onMultiRecipientSent(sentCount)
                } else if (lastThreadId >= 0L) {
                    val first = finalRecipients.first()
                    onOpenedThread(lastThreadId, first.address, first.displayName)
                }
            }
        }
    }

    fun scheduleSend(
        scheduledAtMs: Long,
        onScheduled: (count: Int) -> Unit
    ) {
        val manager = scheduledMessageManager ?: return
        val state = _uiState.value
        val finalRecipients = resolveRecipients() ?: return
        val body = state.messageBody.trim()
        if (body.isEmpty()) {
            _uiState.value = state.copy(error = "Enter a message to schedule")
            return
        }

        _uiState.value = state.copy(isSending = true, error = null)
        viewModelScope.launch {
            for (recipient in finalRecipients) {
                val tid = repository.provider.getOrCreateThreadId(setOf(recipient.address))
                manager.schedule(
                    threadId = tid,
                    recipientAddress = recipient.address,
                    displayName = recipient.displayName,
                    body = body,
                    scheduledAtMs = scheduledAtMs,
                    subscriptionId = state.selectedSimSubId ?: -1
                )
            }
            _uiState.value = _uiState.value.copy(isSending = false)
            onScheduled(finalRecipients.size)
        }
    }

    class Factory(
        private val repository: SmsRepository,
        private val initialMessage: String = "",
        private val scheduledMessageManager: ScheduledMessageManager? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            ComposeViewModel(repository, initialMessage, scheduledMessageManager) as T
    }
}
