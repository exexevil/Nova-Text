package com.example.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.Drafts
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Vibration
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.domain.model.ThemeMode
import com.example.ui.components.LocalPrivacyPill
import kotlinx.coroutines.launch

private enum class BackupPassphraseMode {
    NONE,
    EXPORT,
    RESTORE
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
    onOpenSpamBlocked: () -> Unit,
    onRequestDefaultSmsRole: () -> Unit,
    onRequestNotificationPermission: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val s = state.settings
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var showThemeDialog by remember { mutableStateOf(false) }
    var showSimDialog by remember { mutableStateOf(false) }
    var passphraseMode by remember { mutableStateOf(BackupPassphraseMode.NONE) }
    var pendingBackupUri by remember { mutableStateOf<Uri?>(null) }
    var passphraseInput by remember { mutableStateOf("") }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) {
            pendingBackupUri = uri
            passphraseInput = ""
            passphraseMode = BackupPassphraseMode.EXPORT
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingBackupUri = uri
            passphraseInput = ""
            passphraseMode = BackupPassphraseMode.RESTORE
        }
    }

    LaunchedEffect(state.statusNotice) {
        val notice = state.statusNotice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(notice)
        viewModel.clearStatusNotice()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("settings_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                title = {
                    Text(
                        text = stringResource(R.string.settings_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            item(key = "sec_messaging") {
                SettingsGroup(title = stringResource(R.string.settings_section_messaging)) {
                    SettingsNavRow(
                        icon = Icons.Outlined.Sms,
                        title = stringResource(R.string.setting_default_sms),
                        subtitle = stringResource(
                            when {
                                !state.isRoleStatusResolved -> R.string.role_status_default
                                state.isDefaultSms -> R.string.role_status_default
                                else -> R.string.role_status_not_default
                            }
                        ),
                        onClick = onRequestDefaultSmsRole,
                        testTag = "setting_default_sms_row"
                    )
                    SettingsDivider()
                    val simSubtitle = if (state.availableSims.isEmpty()) {
                        stringResource(R.string.sim_default_option)
                    } else {
                        state.availableSims.firstOrNull { it.subscriptionId == s.preferredSimSubId }
                            ?.let { "SIM ${it.slotIndex + 1} · ${it.displayName}" }
                            ?: stringResource(R.string.sim_default_option)
                    }
                    SettingsNavRow(
                        icon = Icons.Outlined.SimCard,
                        title = stringResource(R.string.setting_preferred_sim),
                        subtitle = simSubtitle,
                        onClick = { if (state.availableSims.isNotEmpty()) showSimDialog = true }
                    )
                    SettingsDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.DoneAll,
                        title = stringResource(R.string.setting_delivery_reports),
                        subtitle = stringResource(R.string.setting_delivery_reports_desc),
                        checked = s.deliveryReportsEnabled,
                        onCheckedChange = viewModel::setDeliveryReports
                    )
                    SettingsDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.Drafts,
                        title = stringResource(R.string.setting_auto_drafts),
                        subtitle = stringResource(R.string.setting_auto_drafts_desc),
                        checked = s.autoSaveDraftsEnabled,
                        onCheckedChange = viewModel::setAutoDrafts
                    )
                }
            }

            item(key = "sec_smart") {
                SettingsGroup(
                    title = stringResource(R.string.settings_section_smart),
                    trailingHeader = { LocalPrivacyPill(stringResource(R.string.privacy_badge_local)) }
                ) {
                    SettingsSwitchRow(
                        icon = Icons.Outlined.Password,
                        title = stringResource(R.string.setting_otp_enabled),
                        subtitle = stringResource(R.string.setting_otp_enabled_desc),
                        checked = s.otpDetectorEnabled,
                        onCheckedChange = viewModel::setOtpEnabled,
                        testTag = "switch_otp_enabled"
                    )
                    SettingsDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.ContentPaste,
                        title = stringResource(R.string.setting_otp_actions),
                        subtitle = stringResource(R.string.setting_otp_actions_desc),
                        checked = s.otpNotificationActionsEnabled,
                        enabled = s.otpDetectorEnabled,
                        onCheckedChange = viewModel::setOtpActionsEnabled
                    )
                    SettingsDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.Lock,
                        title = stringResource(R.string.setting_otp_lockscreen),
                        subtitle = stringResource(R.string.setting_otp_lockscreen_desc),
                        checked = s.hideOtpOnLockScreen,
                        enabled = s.otpDetectorEnabled,
                        onCheckedChange = viewModel::setHideOtpLockscreen
                    )
                    SettingsDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.Tune,
                        title = stringResource(R.string.setting_otp_threshold),
                        subtitle = stringResource(R.string.setting_otp_threshold_desc),
                        checked = s.strictOtpMode,
                        enabled = s.otpDetectorEnabled,
                        onCheckedChange = viewModel::setStrictOtpMode
                    )
                    SettingsDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.Category,
                        title = stringResource(R.string.setting_smart_categories),
                        subtitle = stringResource(R.string.setting_smart_categories_desc),
                        checked = s.smartCategoriesEnabled,
                        onCheckedChange = viewModel::setSmartCategoriesEnabled,
                        testTag = "switch_smart_categories"
                    )
                }
            }

            item(key = "sec_notifications") {
                SettingsGroup(title = stringResource(R.string.settings_section_notifications)) {
                    if (!state.hasNotificationPermission) {
                        SettingsNavRow(
                            icon = Icons.Outlined.Notifications,
                            title = stringResource(R.string.setting_notif_permission),
                            subtitle = stringResource(R.string.notification_permission_body),
                            onClick = onRequestNotificationPermission
                        )
                        SettingsDivider()
                    }
                    SettingsSwitchRow(
                        icon = Icons.Outlined.Notifications,
                        title = stringResource(R.string.setting_notif_enabled),
                        subtitle = stringResource(R.string.setting_notif_enabled_desc),
                        checked = s.notificationsEnabled,
                        onCheckedChange = viewModel::setNotificationsEnabled
                    )
                    SettingsDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.Visibility,
                        title = stringResource(R.string.setting_notif_previews),
                        subtitle = stringResource(R.string.setting_notif_previews_desc),
                        checked = s.showMessagePreviews,
                        enabled = s.notificationsEnabled,
                        onCheckedChange = viewModel::setShowPreviews
                    )
                    SettingsDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.Vibration,
                        title = stringResource(R.string.setting_notif_vibration),
                        subtitle = stringResource(R.string.setting_notif_vibration_desc),
                        checked = s.vibrationEnabled,
                        enabled = s.notificationsEnabled,
                        onCheckedChange = viewModel::setVibration
                    )
                }
            }

            item(key = "sec_appearance") {
                SettingsGroup(title = stringResource(R.string.settings_section_appearance)) {
                    val themeLabel = when (s.themeMode) {
                        ThemeMode.SYSTEM -> stringResource(R.string.theme_system)
                        ThemeMode.LIGHT -> stringResource(R.string.theme_light)
                        ThemeMode.DARK -> stringResource(R.string.theme_dark)
                    }
                    SettingsNavRow(
                        icon = Icons.Outlined.DarkMode,
                        title = stringResource(R.string.setting_theme),
                        subtitle = themeLabel,
                        onClick = { showThemeDialog = true },
                        testTag = "setting_theme_row"
                    )
                }
            }

            item(key = "sec_privacy") {
                SettingsGroup(title = stringResource(R.string.settings_section_privacy)) {
                    SettingsSwitchRow(
                        icon = Icons.Outlined.Fingerprint,
                        title = stringResource(R.string.setting_app_lock),
                        subtitle = stringResource(R.string.setting_app_lock_desc),
                        checked = s.appLockEnabled,
                        onCheckedChange = { enable ->
                            if (enable && !viewModel.canEnableAppLock(context)) {
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        resources.getString(R.string.setting_app_lock_unavailable)
                                    )
                                }
                            } else {
                                viewModel.setAppLockEnabled(enable)
                            }
                        },
                        testTag = "switch_app_lock"
                    )
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Outlined.Block,
                        title = stringResource(R.string.setting_blocked_spam),
                        subtitle = stringResource(R.string.setting_blocked_spam_desc),
                        onClick = onOpenSpamBlocked
                    )
                    SettingsDivider()
                    SettingsInfoRow(
                        icon = Icons.Outlined.Lock,
                        title = stringResource(R.string.setting_clipboard_privacy),
                        subtitle = stringResource(R.string.setting_clipboard_privacy_desc)
                    )
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Outlined.SaveAlt,
                        title = stringResource(R.string.setting_backup_export),
                        subtitle = stringResource(R.string.setting_backup_export_desc),
                        onClick = {
                            if (!state.backupBusy) {
                                exportBackupLauncher.launch("nova-messages-backup.novabk")
                            }
                        },
                        testTag = "setting_backup_export_row"
                    )
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Outlined.Restore,
                        title = stringResource(R.string.setting_backup_restore),
                        subtitle = stringResource(R.string.setting_backup_restore_desc),
                        onClick = {
                            if (!state.backupBusy) {
                                importBackupLauncher.launch(arrayOf("*/*"))
                            }
                        },
                        testTag = "setting_backup_restore_row"
                    )
                    SettingsDivider()
                    SettingsInfoRow(
                        icon = Icons.Outlined.Info,
                        title = stringResource(R.string.setting_backup_restore),
                        subtitle = stringResource(R.string.backup_scope_note)
                    )
                    SettingsDivider()
                    SettingsNavRow(
                        icon = Icons.Outlined.Sync,
                        title = stringResource(R.string.setting_cache_refresh),
                        subtitle = if (state.syncState.isSyncing || state.syncState.isInitialImportRunning) {
                            stringResource(R.string.setting_cache_refresh_running)
                        } else {
                            stringResource(R.string.setting_cache_refresh_desc, state.syncState.importedMessageCount)
                        },
                        onClick = { viewModel.requestCacheRepair() },
                        testTag = "setting_cache_refresh_row"
                    )
                    SettingsDivider()
                    SettingsInfoRow(
                        icon = Icons.Outlined.Shield,
                        title = stringResource(R.string.setting_local_privacy),
                        subtitle = stringResource(R.string.setting_local_privacy_desc)
                    )
                }
            }

            item(key = "sec_about") {
                SettingsGroup(title = stringResource(R.string.settings_section_about)) {
                    SettingsInfoRow(
                        icon = Icons.Outlined.Info,
                        title = stringResource(R.string.setting_app_version),
                        subtitle = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
                    )
                    SettingsDivider()
                    val permSummary = buildList {
                        add("SMS: ${if (state.hasSmsPermission) "Granted" else "Missing"}")
                        add("Contacts: ${if (state.hasContactsPermission) "Granted" else "Missing"}")
                        add("Notifications: ${if (state.hasNotificationPermission) "Granted" else "Missing"}")
                    }.joinToString(" · ")
                    SettingsInfoRow(
                        icon = Icons.Outlined.Shield,
                        title = stringResource(R.string.setting_permissions_summary),
                        subtitle = permSummary
                    )
                    SettingsDivider()
                    SettingsInfoRow(
                        icon = Icons.Outlined.Info,
                        title = stringResource(R.string.setting_open_source),
                        subtitle = stringResource(R.string.setting_open_source_desc)
                    )
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (showThemeDialog) {
        AlertDialog(
            onDismissRequest = { showThemeDialog = false },
            title = { Text(stringResource(R.string.setting_theme)) },
            text = {
                Column {
                    listOf(
                        ThemeMode.SYSTEM to R.string.theme_system,
                        ThemeMode.LIGHT to R.string.theme_light,
                        ThemeMode.DARK to R.string.theme_dark
                    ).forEach { (mode, labelRes) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.setThemeMode(mode)
                                    showThemeDialog = false
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = s.themeMode == mode,
                                onClick = {
                                    viewModel.setThemeMode(mode)
                                    showThemeDialog = false
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(labelRes), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showThemeDialog = false }) {
                    Text(stringResource(R.string.action_close))
                }
            }
        )
    }

    if (showSimDialog) {
        AlertDialog(
            onDismissRequest = { showSimDialog = false },
            title = { Text(stringResource(R.string.sim_choose_title)) },
            text = {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                viewModel.setPreferredSim(-1)
                                showSimDialog = false
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = s.preferredSimSubId == -1,
                            onClick = {
                                viewModel.setPreferredSim(-1)
                                showSimDialog = false
                            }
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.sim_default_option))
                    }
                    state.availableSims.forEach { sim ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.setPreferredSim(sim.subscriptionId)
                                    showSimDialog = false
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = s.preferredSimSubId == sim.subscriptionId,
                                onClick = {
                                    viewModel.setPreferredSim(sim.subscriptionId)
                                    showSimDialog = false
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text("SIM ${sim.slotIndex + 1} · ${sim.displayName}")
                                if (sim.carrierName != sim.displayName) {
                                    Text(
                                        sim.carrierName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSimDialog = false }) {
                    Text(stringResource(R.string.action_close))
                }
            }
        )
    }

    if (passphraseMode != BackupPassphraseMode.NONE && pendingBackupUri != null) {
        val isExport = passphraseMode == BackupPassphraseMode.EXPORT
        AlertDialog(
            onDismissRequest = {
                passphraseMode = BackupPassphraseMode.NONE
                pendingBackupUri = null
                passphraseInput = ""
            },
            title = {
                Text(
                    stringResource(
                        if (isExport) R.string.backup_passphrase_title_export
                        else R.string.backup_passphrase_title_restore
                    )
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = passphraseInput,
                        onValueChange = { passphraseInput = it },
                        label = { Text(stringResource(R.string.backup_passphrase_hint)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("backup_passphrase_input")
                    )
                    Text(
                        text = stringResource(R.string.backup_scope_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    passphraseMode = BackupPassphraseMode.NONE
                    pendingBackupUri = null
                    passphraseInput = ""
                }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
            confirmButton = {
                TextButton(
                    enabled = passphraseInput.length >= (if (isExport) 4 else 1),
                    onClick = {
                        val uri = pendingBackupUri
                        val pass = passphraseInput
                        passphraseMode = BackupPassphraseMode.NONE
                        pendingBackupUri = null
                        passphraseInput = ""
                        if (uri != null) {
                            if (isExport) viewModel.exportBackup(uri, pass)
                            else viewModel.importBackup(uri, pass)
                        }
                    }
                ) {
                    Text(
                        stringResource(
                            if (isExport) R.string.setting_backup_export
                            else R.string.setting_backup_restore
                        )
                    )
                }
            }
        )
    }
}

@Composable
private fun SettingsGroup(
    title: String,
    trailingHeader: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Column(modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.primary
            )
            trailingHeader?.invoke()
        }
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 56.dp, end = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
    )
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    testTag: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .let { if (testTag != null) it.testTag(testTag) else it },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.45f)
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled
        )
    }
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    testTag: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .let { if (testTag != null) it.testTag(testTag) else it },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SettingsInfoRow(
    icon: ImageVector,
    title: String,
    subtitle: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
