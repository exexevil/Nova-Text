package com.example.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.sms.SmsRepository
import com.example.domain.model.NovaSettings
import com.example.domain.model.SimInfo
import com.example.domain.model.SyncState
import com.example.domain.model.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsUiState(
    val settings: NovaSettings = NovaSettings(),
    val isRoleStatusResolved: Boolean = false,
    val isDefaultSms: Boolean = false,
    val hasSmsPermission: Boolean = false,
    val hasNotificationPermission: Boolean = true,
    val hasContactsPermission: Boolean = false,
    val availableSims: List<SimInfo> = emptyList(),
    val syncState: SyncState = SyncState()
)

class SettingsViewModel(
    private val repository: SmsRepository
) : ViewModel() {

    private val refreshTick = MutableStateFlow(0)

    val uiState: StateFlow<SettingsUiState> = combine(
        repository.settingsRepository.settings,
        repository.syncState,
        refreshTick
    ) { settings, syncState, _ ->
        SettingsUiState(
            settings = settings,
            isRoleStatusResolved = true,
            isDefaultSms = repository.roleManager.isDefaultSmsApp(),
            hasSmsPermission = repository.roleManager.hasReadSmsPermission(),
            hasNotificationPermission = repository.roleManager.hasNotificationPermission(),
            hasContactsPermission = repository.roleManager.hasContactsPermission(),
            availableSims = repository.simManager.getActiveSims(),
            syncState = syncState
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsUiState()
    )

    fun refresh() {
        refreshTick.value++
    }

    fun requestCacheRepair() {
        repository.requestIncrementalSync(forceFullReconcile = true)
    }

    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch {
        repository.settingsRepository.setThemeMode(mode)
    }

    fun setOtpEnabled(enabled: Boolean) = viewModelScope.launch {
        repository.settingsRepository.setOtpDetectorEnabled(enabled)
    }

    fun setOtpActionsEnabled(enabled: Boolean) = viewModelScope.launch {
        repository.settingsRepository.setOtpNotificationActionsEnabled(enabled)
    }

    fun setHideOtpLockscreen(enabled: Boolean) = viewModelScope.launch {
        repository.settingsRepository.setHideOtpOnLockScreen(enabled)
    }

    fun setStrictOtpMode(enabled: Boolean) = viewModelScope.launch {
        repository.settingsRepository.setStrictOtpMode(enabled)
    }

    fun setNotificationsEnabled(enabled: Boolean) = viewModelScope.launch {
        repository.settingsRepository.setNotificationsEnabled(enabled)
    }

    fun setShowPreviews(enabled: Boolean) = viewModelScope.launch {
        repository.settingsRepository.setShowMessagePreviews(enabled)
    }

    fun setVibration(enabled: Boolean) = viewModelScope.launch {
        repository.settingsRepository.setVibrationEnabled(enabled)
    }

    fun setDeliveryReports(enabled: Boolean) = viewModelScope.launch {
        repository.settingsRepository.setDeliveryReportsEnabled(enabled)
    }

    fun setAutoDrafts(enabled: Boolean) = viewModelScope.launch {
        repository.settingsRepository.setAutoSaveDraftsEnabled(enabled)
    }

    fun setPreferredSim(subId: Int) = viewModelScope.launch {
        repository.settingsRepository.setPreferredSimSubId(subId)
    }

    class Factory(private val repository: SmsRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = SettingsViewModel(repository) as T
    }
}
