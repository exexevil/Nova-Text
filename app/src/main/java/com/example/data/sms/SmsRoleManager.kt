package com.example.data.sms

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import androidx.core.content.ContextCompat

class SmsRoleManager(private val context: Context) {

    fun isDefaultSmsApp(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            roleManager?.isRoleHeld(RoleManager.ROLE_SMS) == true
        } else {
            Telephony.Sms.getDefaultSmsPackage(context) == context.packageName
        }
    }.getOrDefault(false)

    fun isRoleAvailable(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            roleManager?.isRoleAvailable(RoleManager.ROLE_SMS) == true
        } else {
            true
        }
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
    }.getOrNull()

    fun hasReadSmsPermission(): Boolean = isGranted(Manifest.permission.READ_SMS)

    fun hasSendSmsPermission(): Boolean = isGranted(Manifest.permission.SEND_SMS)

    fun hasReceiveSmsPermission(): Boolean = isGranted(Manifest.permission.RECEIVE_SMS)

    fun hasReceiveMmsPermission(): Boolean = isGranted(Manifest.permission.RECEIVE_MMS)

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
     * Returns only runtime SMS permissions that are still missing after default SMS role selection.
     * Typically empty on Android 10+ because holding ROLE_SMS auto-grants the SMS permission group.
     */
    fun missingRequiredSmsPermissions(): Array<String> = listOf(
        Manifest.permission.READ_SMS,
        Manifest.permission.SEND_SMS,
        Manifest.permission.RECEIVE_SMS,
        Manifest.permission.RECEIVE_MMS
    ).filterNot(::isGranted).toTypedArray()

    /**
     * Returns only currently ungranted permissions from [requiredCorePermissions] so callers
     * never re-prompt for already granted permissions or launch an empty permission request.
     */
    fun missingCorePermissions(): Array<String> =
        requiredCorePermissions().filterNot(::isGranted).toTypedArray()

    private fun isGranted(permission: String): Boolean = runCatching {
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)
}
