package com.example.ui.settings

import android.content.Context
import android.net.Uri
import androidx.biometric.BiometricManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.backup.BackupOperationResult
import com.example.data.backup.EncryptedBackupManager
import com.example.data.sms.SmsRepository
import com.example.domain.model.NovaSettings
import com.example.domain.model.SimInfo
import com.example.domain.model.SyncState
import com.example.domain.model.ThemeMode
import kotlinx.coroutines.Dispatchers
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
    val syncState: SyncState = SyncState(),
    val backupBusy: Boolean = false,
    val statusNotice: String? = null
)

class SettingsViewModel(
    private val repository: SmsRepository,
    private val encryptedBackupManager: EncryptedBackupManager? = null
) : ViewModel() {

    private val refreshTick = MutableStateFlow(0)
    private val availableSims = MutableStateFlow<List<SimInfo>>(emptyList())
    private val backupBusy = MutableStateFlow(false)
    private val statusNotice = MutableStateFlow<String?>(null)

    private data class SettingsCombinedInput(
        val settings: NovaSettings,
        val syncState: SyncState,
        val sims: List<SimInfo>,
        val isBusy: Boolean,
        val notice: String?
    )

    val uiState: StateFlow<SettingsUiState> = combine(
        repository.settingsRepository.settings,
        repository.syncState,
        availableSims,
        refreshTick,
        backupBusy,
        statusNotice
    ) { values ->
        val settings = values[0] as NovaSettings
        val syncState = values[1] as SyncState
        @Suppress("UNCHECKED_CAST")
        val sims = values[2] as List<SimInfo>
        val isBusy = values[4] as Boolean
        val notice = values[5] as String?
        val input = SettingsCombinedInput(settings, syncState, sims, isBusy, notice)
        SettingsUiState(
            settings = input.settings,
            isRoleStatusResolved = true,
            isDefaultSms = repository.roleManager.isDefaultSmsApp(),
            hasSmsPermission = repository.roleManager.hasReadSmsPermission(),
            hasNotificationPermission = repository.roleManager.hasNotificationPermission(),
            hasContactsPermission = repository.roleManager.hasContactsPermission(),
            availableSims = input.sims,
            syncState = input.syncState,
            backupBusy = input.isBusy,
            statusNotice = input.notice
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsUiState()
    )

    init {
        refreshSimsAsync()
    }

    fun refresh() {
        refreshTick.value++
        refreshSimsAsync()
    }

    private fun refreshSimsAsync() {
        viewModelScope.launch(Dispatchers.IO) {
            availableSims.value = runCatching { repository.simManager.getActiveSims() }.getOrDefault(emptyList())
        }
    }

    fun clearStatusNotice() {
        statusNotice.value = null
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

    fun setSmartCategoriesEnabled(enabled: Boolean) = viewModelScope.launch {
        repository.settingsRepository.setSmartCategoriesEnabled(enabled)
    }

    fun setAppLockEnabled(enabled: Boolean) = viewModelScope.launch {
        repository.settingsRepository.setAppLockEnabled(enabled)
    }

    fun canEnableAppLock(context: Context): Boolean = runCatching {
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        BiometricManager.from(context).canAuthenticate(authenticators) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }.getOrDefault(false)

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

    fun exportBackup(uri: Uri, passphrase: String) {
        val manager = encryptedBackupManager ?: return
        if (backupBusy.value) return
        backupBusy.value = true
        viewModelScope.launch {
            val result = manager.exportToUri(uri, passphrase)
            backupBusy.value = false
            statusNotice.value = when (result) {
                is BackupOperationResult.ExportSuccess ->
                    "Encrypted backup saved (${result.metaCount} thread prefs, ${result.starredCount} starred, ${result.draftCount} drafts)"
                is BackupOperationResult.ImportSuccess -> "Backup completed"
                is BackupOperationResult.Error -> result.message
            }
        }
    }

    fun importBackup(uri: Uri, passphrase: String) {
        val manager = encryptedBackupManager ?: return
        if (backupBusy.value) return
        backupBusy.value = true
        viewModelScope.launch {
            val result = manager.importFromUri(uri, passphrase)
            backupBusy.value = false
            statusNotice.value = when (result) {
                is BackupOperationResult.ImportSuccess ->
                    "Backup restored (${result.metaCount} thread prefs, ${result.starredCount} starred, ${result.blockedCount} blocked)"
                is BackupOperationResult.ExportSuccess -> "Backup completed"
                is BackupOperationResult.Error -> result.message
            }
        }
    }

    class Factory(
        private val repository: SmsRepository,
        private val encryptedBackupManager: EncryptedBackupManager? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            SettingsViewModel(repository, encryptedBackupManager) as T
    }
}
