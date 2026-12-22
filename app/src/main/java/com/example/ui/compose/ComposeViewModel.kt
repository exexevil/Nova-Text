package com.example.ui.compose

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.sms.PhoneNumberHelper
import com.example.data.sms.SendResult
import com.example.data.sms.SmsRepository
import com.example.domain.model.ContactInfo
import com.example.domain.model.SimInfo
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
    initialMessage: String = ""
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ComposeUiState(
            messageBody = initialMessage,
            availableSims = repository.simManager.getActiveSims(),
            hasContactsPermission = repository.roleManager.hasContactsPermission()
        )
    )
    val uiState: StateFlow<ComposeUiState> = _uiState.asStateFlow()

    private val queryFlow = MutableStateFlow("")

    init {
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

    fun send(onOpenedThread: (threadId: Long, address: String, displayName: String) -> Unit) {
        val state = _uiState.value
        val finalRecipients = state.recipients.toMutableList()
        if (finalRecipients.isEmpty() && state.query.isNotBlank()) {
            if (!PhoneNumberHelper.isValidRecipient(state.query)) {
                _uiState.value = state.copy(error = "Enter a valid phone number")
                return
            }
            finalRecipients.add(SelectedRecipient(state.query.trim(), state.query.trim()))
        }
        if (finalRecipients.isEmpty()) {
            _uiState.value = state.copy(error = "Add at least one recipient")
            return
        }
        if (state.messageBody.isBlank()) {
            // Open thread directly without sending empty text
            val first = finalRecipients.first()
            viewModelScope.launch {
                val tid = repository.provider.getOrCreateThreadId(finalRecipients.map { it.address }.toSet())
                onOpenedThread(tid, first.address, first.displayName)
            }
            return
        }

        _uiState.value = state.copy(isSending = true, error = null)
        viewModelScope.launch {
            var lastThreadId = -1L
            var lastError: String? = null
            for (recipient in finalRecipients) {
                when (val result = repository.sendSms(
                    recipient = recipient.address,
                    body = state.messageBody,
                    preferredSimSubId = state.selectedSimSubId
                )) {
                    is SendResult.Sent -> lastThreadId = result.threadId
                    is SendResult.Error -> lastError = result.reason
                }
            }
            _uiState.value = _uiState.value.copy(isSending = false, error = lastError)
            if (lastError == null && lastThreadId >= 0L) {
                val first = finalRecipients.first()
                onOpenedThread(lastThreadId, first.address, first.displayName)
            }
        }
    }

    class Factory(
        private val repository: SmsRepository,
        private val initialMessage: String = ""
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            ComposeViewModel(repository, initialMessage) as T
    }
}
