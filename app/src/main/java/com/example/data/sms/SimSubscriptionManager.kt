package com.example.data.sms

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import com.example.domain.model.SimInfo

class SimSubscriptionManager(
    private val context: Context,
    private val roleManager: SmsRoleManager
) {
    @SuppressLint("MissingPermission")
    fun getActiveSims(): List<SimInfo> {
        if (!roleManager.hasPhoneStatePermission()) return emptyList()
        val manager = context.getSystemService(SubscriptionManager::class.java) ?: return emptyList()
        return runCatching {
            val list = manager.activeSubscriptionInfoList.orEmpty()
            list.map { info ->
                val displayName = info.displayName?.toString()?.takeIf { it.isNotBlank() }
                    ?: info.carrierName?.toString()?.takeIf { it.isNotBlank() }
                    ?: "SIM ${info.simSlotIndex + 1}"
                val carrier = info.carrierName?.toString()?.takeIf { it.isNotBlank() }
                    ?: displayName
                @Suppress("DEPRECATION")
                val number = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    runCatching { manager.getPhoneNumber(info.subscriptionId) }.getOrNull()
                } else {
                    info.number
                }?.takeIf { it.isNotBlank() }

                SimInfo(
                    subscriptionId = info.subscriptionId,
                    slotIndex = info.simSlotIndex,
                    displayName = displayName,
                    carrierName = carrier,
                    phoneNumber = number
                )
            }.sortedBy { it.slotIndex }
        }.getOrDefault(emptyList())
    }

    fun resolveSubscriptionId(preferredSubId: Int?, globalPreferredSubId: Int): Int {
        val active = getActiveSims()
        if (preferredSubId != null && preferredSubId >= 0 && active.any { it.subscriptionId == preferredSubId }) {
            return preferredSubId
        }
        if (globalPreferredSubId >= 0 && active.any { it.subscriptionId == globalPreferredSubId }) {
            return globalPreferredSubId
        }
        val defaultSmsSub = SubscriptionManager.getDefaultSmsSubscriptionId()
        if (defaultSmsSub != SubscriptionManager.INVALID_SUBSCRIPTION_ID &&
            (active.isEmpty() || active.any { it.subscriptionId == defaultSmsSub })
        ) {
            return defaultSmsSub
        }
        return active.firstOrNull()?.subscriptionId ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
    }

    @SuppressLint("MissingPermission")
    fun hasActiveSimOrDefault(): Boolean {
        if (!roleManager.hasTelephonyHardware()) return false
        val active = getActiveSims()
        if (active.isNotEmpty()) return true
        val defaultSub = SubscriptionManager.getDefaultSmsSubscriptionId()
        return defaultSub != SubscriptionManager.INVALID_SUBSCRIPTION_ID
    }

    @Suppress("DEPRECATION")
    fun getSmsManager(subscriptionId: Int): SmsManager? {
        if (!roleManager.hasTelephonyHardware()) return null
        return runCatching {
            val base = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                SmsManager.getDefault()
            } ?: return null

            if (subscriptionId >= 0 && subscriptionId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    base.createForSubscriptionId(subscriptionId)
                } else {
                    SmsManager.getSmsManagerForSubscriptionId(subscriptionId)
                }
            } else {
                base
            }
        }.getOrNull()
    }

    fun labelFor(subscriptionId: Int): String? {
        if (subscriptionId < 0) return null
        val match = getActiveSims().firstOrNull { it.subscriptionId == subscriptionId } ?: return null
        return if (match.displayName != match.carrierName && match.carrierName.isNotBlank()) {
            "SIM ${match.slotIndex + 1} · ${match.carrierName}"
        } else {
            "SIM ${match.slotIndex + 1} · ${match.displayName}"
        }
    }
}
