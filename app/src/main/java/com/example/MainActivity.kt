package com.example

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.notification.NovaNotificationManager
import com.example.ui.inbox.InboxViewModel
import com.example.ui.navigation.ExternalOpenTarget
import com.example.ui.navigation.NovaNavGraph
import com.example.ui.settings.SettingsViewModel
import com.example.ui.theme.NovaMessagesTheme

class MainActivity : ComponentActivity() {

    private val appContainer: NovaAppContainer
        get() = (application as NovaApplication).container

    private lateinit var inboxViewModel: InboxViewModel
    private lateinit var settingsViewModel: SettingsViewModel

    private var externalOpenTarget by mutableStateOf<ExternalOpenTarget?>(null)

    private val defaultSmsRoleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val granted = appContainer.roleManager.isDefaultSmsApp()
        if (!granted) {
            Toast.makeText(this, getString(R.string.role_declined_message), Toast.LENGTH_LONG).show()
        } else {
            requestCorePermissionsIfNeeded()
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

        inboxViewModel = ViewModelProvider(
            this,
            InboxViewModel.Factory(appContainer.smsRepository)
        )[InboxViewModel::class.java]

        settingsViewModel = ViewModelProvider(
            this,
            SettingsViewModel.Factory(appContainer.smsRepository)
        )[SettingsViewModel::class.java]

        parseIncomingIntent(intent)

        setContent {
            val settingsState by settingsViewModel.uiState.collectAsStateWithLifecycle()
            NovaMessagesTheme(themeMode = settingsState.settings.themeMode) {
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
        // Persist that the user has seen/engaged with the default SMS request flow
        inboxViewModel.markDefaultSmsOnboardingPresented()
        val roleIntent = appContainer.roleManager.createRequestRoleIntent()
        if (roleIntent != null) {
            runCatching { defaultSmsRoleLauncher.launch(roleIntent) }
                .onFailure {
                    Toast.makeText(this, getString(R.string.role_declined_message), Toast.LENGTH_LONG).show()
                }
        } else {
            Toast.makeText(this, getString(R.string.role_declined_message), Toast.LENGTH_LONG).show()
        }
    }

    private fun requestCorePermissionsIfNeeded() {
        val needed = appContainer.roleManager.requiredCorePermissions()
        permissionsLauncher.launch(needed)
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun parseIncomingIntent(intent: Intent?) {
        if (intent == null) return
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
    }
}
