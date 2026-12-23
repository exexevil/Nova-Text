package com.example.data.sms

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import androidx.core.content.ContextCompat
import com.example.util.SafeLogger

/**
 * Explicit, idempotent state machine governing the first-launch default SMS role flow.
 */
enum class RoleOnboardingState {
    UNKNOWN,
    NOT_DEFAULT,
    REQUESTING_DEFAULT,
    DEFAULT_GRANTED,
    REQUESTING_PERMISSIONS,
    READY,
    PERMISSION_REQUIRED,
    ROLE_UNAVAILABLE
}

class SmsRoleManager(private val context: Context) {

    fun isDefaultSmsApp(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            roleManager?.isRoleHeld(RoleManager.ROLE_SMS) == true
        } else {
            Telephony.Sms.getDefaultSmsPackage(context) == context.packageName
        }
    }.onFailure { err ->
        SafeLogger.w(TAG, "Failed checking default SMS role status", err)
    }.getOrDefault(false)

    fun isRoleAvailable(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            roleManager?.isRoleAvailable(RoleManager.ROLE_SMS) == true
        } else {
            hasTelephonyHardware()
        }
    }.onFailure { err ->
        SafeLogger.w(TAG, "Failed checking ROLE_SMS availability", err)
    }.getOrDefault(false)

    fun createRequestRoleIntent(): Intent? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_SMS)) {
                roleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)
            } else {
                null
            }
        } else {
            Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).apply {
                putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, context.packageName)
            }
        }
    }.onFailure { err ->
        SafeLogger.w(TAG, "Failed creating ROLE_SMS request intent", err)
    }.getOrNull()

    fun hasReadSmsPermission(): Boolean = isGranted(Manifest.permission.READ_SMS)

    fun hasSendSmsPermission(): Boolean = isGranted(Manifest.permission.SEND_SMS)

    fun hasReceiveSmsPermission(): Boolean = isGranted(Manifest.permission.RECEIVE_SMS)

    fun hasContactsPermission(): Boolean = isGranted(Manifest.permission.READ_CONTACTS)

    fun hasPhoneStatePermission(): Boolean = isGranted(Manifest.permission.READ_PHONE_STATE)

    fun hasTelephonyHardware(): Boolean = runCatching {
        context.packageManager?.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) != false
    }.getOrDefault(true)

    fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            isGranted(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        }
    }

    fun requiredCorePermissions(): Array<String> = buildList {
        add(Manifest.permission.READ_SMS)
        add(Manifest.permission.SEND_SMS)
        add(Manifest.permission.RECEIVE_SMS)
        add(Manifest.permission.READ_CONTACTS)
        add(Manifest.permission.READ_PHONE_STATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()

    /**
     * Returns only permissions that are currently NOT granted.
     * Restricted SMS permissions are only included when this app actively holds the default SMS role,
     * following Android's default-handler permission policy.
     */
    fun missingCorePermissions(): Array<String> {
        val isDefault = isDefaultSmsApp()
        return buildList {
            if (isDefault) {
                if (!hasReadSmsPermission()) add(Manifest.permission.READ_SMS)
                if (!hasSendSmsPermission()) add(Manifest.permission.SEND_SMS)
                if (!hasReceiveSmsPermission()) add(Manifest.permission.RECEIVE_SMS)
            }
            if (!hasContactsPermission()) add(Manifest.permission.READ_CONTACTS)
            if (!hasPhoneStatePermission()) add(Manifest.permission.READ_PHONE_STATE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission()) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
    }

    fun diagnosticSummary(): String =
        "default=${isDefaultSmsApp()} readSms=${hasReadSmsPermission()} sendSms=${hasSendSmsPermission()} " +
            "receiveSms=${hasReceiveSmsPermission()} contacts=${hasContactsPermission()} " +
            "phone=${hasPhoneStatePermission()} notif=${hasNotificationPermission()}"

    private fun isGranted(permission: String): Boolean = runCatching {
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    companion object {
        private const val TAG = "RoleManager"
    }
}
