package com.example

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.notification.NovaNotificationManager
import com.example.ui.inbox.InboxViewModel
import com.example.ui.navigation.ExternalOpenTarget
import com.example.ui.navigation.NovaNavGraph
import com.example.ui.security.AppLockOverlay
import com.example.ui.settings.SettingsViewModel
import com.example.ui.theme.NovaMessagesTheme

import com.example.util.SafeLogger

class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "MainActivity"
        private const val KEY_ROLE_REQUEST_IN_FLIGHT = "nova_role_request_in_flight"
    }

    private val appContainer: NovaAppContainer
        get() = (application as NovaApplication).container

    private lateinit var inboxViewModel: InboxViewModel
    private lateinit var settingsViewModel: SettingsViewModel

    private var externalOpenTarget by mutableStateOf<ExternalOpenTarget?>(null)
    private var isAppLocked by mutableStateOf(false)
    private var initialLockEvaluated by mutableStateOf(false)
    private var latestAppLockEnabled by mutableStateOf(false)
    private var lastStoppedElapsedMs: Long = 0L
    private var roleRequestInFlight: Boolean = false

    private val defaultSmsRoleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        roleRequestInFlight = false
        val granted = appContainer.roleManager.isDefaultSmsApp()
        if (!granted) {
            Toast.makeText(this, getString(R.string.role_declined_message), Toast.LENGTH_LONG).show()
        } else {
            // Only request SMS permissions if the OS didn't auto-grant them with ROLE_SMS.
            val missingSms = appContainer.roleManager.missingRequiredSmsPermissions()
            if (missingSms.isNotEmpty()) {
                runCatching { permissionsLauncher.launch(missingSms) }
                    .onFailure { SafeLogger.w(TAG, "Failed launching missing SMS permission request", it) }
            }
        }
        inboxViewModel.onDefaultSmsRoleResult(granted)
        settingsViewModel.refresh()
    }

    private val permissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        inboxViewModel.refreshRoleAndPermissionState()
        settingsViewModel.refresh()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        inboxViewModel.refreshRoleAndPermissionState()
        settingsViewModel.refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        roleRequestInFlight = savedInstanceState?.getBoolean(KEY_ROLE_REQUEST_IN_FLIGHT, false) == true

        inboxViewModel = ViewModelProvider(
            this,
            InboxViewModel.Factory(appContainer.smsRepository)
        )[InboxViewModel::class.java]

        settingsViewModel = ViewModelProvider(
            this,
            SettingsViewModel.Factory(
                repository = appContainer.smsRepository,
                encryptedBackupManager = appContainer.encryptedBackupManager
            )
        )[SettingsViewModel::class.java]

        parseIncomingIntent(intent)

        setContent {
            val settingsState by settingsViewModel.uiState.collectAsStateWithLifecycle()
            val appLockEnabled = settingsState.settings.appLockEnabled
            val lockAvailable = remember(settingsState.isRoleStatusResolved, appLockEnabled) {
                appLockEnabled && settingsViewModel.canEnableAppLock(this)
            }

            LaunchedEffect(settingsState.isRoleStatusResolved, appLockEnabled) {
                latestAppLockEnabled = appLockEnabled
                if (settingsState.isRoleStatusResolved && !initialLockEvaluated) {
                    initialLockEvaluated = true
                    isAppLocked = appLockEnabled && lockAvailable
                }
                if (!appLockEnabled) {
                    isAppLocked = false
                }
            }

            NovaMessagesTheme(themeMode = settingsState.settings.themeMode) {
                if (isAppLocked && appLockEnabled && lockAvailable) {
                    AppLockOverlay(onUnlocked = { isAppLocked = false })
                } else {
                    NovaNavGraph(
                        container = appContainer,
                        externalTarget = externalOpenTarget,
                        onExternalTargetConsumed = { externalOpenTarget = null },
                        inboxViewModel = inboxViewModel,
                        settingsViewModel = settingsViewModel,
                        onRequestDefaultSmsRole = ::requestDefaultSmsRole,
                        onRequestCorePermissions = ::requestCorePermissionsIfNeeded,
                        onRequestNotificationPermission = ::requestNotificationPermission
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_ROLE_REQUEST_IN_FLIGHT, roleRequestInFlight)
    }

    override fun onStart() {
        super.onStart()
        if (lastStoppedElapsedMs > 0L &&
            SystemClock.elapsedRealtime() - lastStoppedElapsedMs > 15_000L &&
            latestAppLockEnabled &&
            settingsViewModel.canEnableAppLock(this)
        ) {
            isAppLocked = true
        }
        lastStoppedElapsedMs = 0L
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            lastStoppedElapsedMs = SystemClock.elapsedRealtime()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        parseIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // Lightweight capability check only — NEVER clears contact cache or scans SMS history
        inboxViewModel.refreshRoleAndPermissionState()
        settingsViewModel.refresh()
    }

    private fun requestDefaultSmsRole() {
        if (roleRequestInFlight) return
        val roleIntent = appContainer.roleManager.createRequestRoleIntent()
        if (roleIntent != null) {
            roleRequestInFlight = true
            runCatching { defaultSmsRoleLauncher.launch(roleIntent) }
                .onFailure { err ->
                    roleRequestInFlight = false
                    SafeLogger.w(TAG, "Failed launching default SMS role chooser", err)
                    Toast.makeText(this, getString(R.string.role_declined_message), Toast.LENGTH_LONG).show()
                    inboxViewModel.onDefaultSmsRoleResult(appContainer.roleManager.isDefaultSmsApp())
                }
        } else {
            Toast.makeText(this, getString(R.string.role_declined_message), Toast.LENGTH_LONG).show()
            inboxViewModel.onDefaultSmsRoleResult(appContainer.roleManager.isDefaultSmsApp())
        }
    }

    private fun requestCorePermissionsIfNeeded() {
        val needed = appContainer.roleManager.missingCorePermissions()
        if (needed.isEmpty()) {
            inboxViewModel.refreshRoleAndPermissionState()
            settingsViewModel.refresh()
            return
        }
        runCatching { permissionsLauncher.launch(needed) }
            .onFailure { SafeLogger.w(TAG, "Failed launching core permissions request", it) }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !appContainer.roleManager.hasNotificationPermission()
        ) {
            runCatching { notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                .onFailure { SafeLogger.w(TAG, "Failed launching notification permission request", it) }
        }
    }

    private fun parseIncomingIntent(intent: Intent?) {
        if (intent == null) return
        runCatching {
            val threadId = intent.getLongExtra(NovaNotificationManager.EXTRA_OPEN_THREAD_ID, -1L)
            val extraAddr = intent.getStringExtra(NovaNotificationManager.EXTRA_OPEN_ADDRESS).orEmpty()
            if (threadId >= 0L && extraAddr.isNotBlank()) {
                externalOpenTarget = ExternalOpenTarget(
                    threadId = threadId,
                    address = extraAddr,
                    token = System.nanoTime()
                )
                return
            }

            val action = intent.action
            if (action == Intent.ACTION_SEND || action == Intent.ACTION_SENDTO) {
                val dataUri = intent.data
                val schemeAddr = dataUri?.schemeSpecificPart?.substringBefore('?')?.trim().orEmpty()
                val body = intent.getStringExtra("sms_body")
                    ?: intent.getStringExtra(Intent.EXTRA_TEXT)
                    ?: ""
                if (schemeAddr.isNotBlank() || body.isNotBlank()) {
                    externalOpenTarget = ExternalOpenTarget(
                        address = schemeAddr,
                        initialBody = body,
                        token = System.nanoTime()
                    )
                }
            }
        }.onFailure { SafeLogger.w(TAG, "Ignored malformed incoming intent", it) }
    }
}
