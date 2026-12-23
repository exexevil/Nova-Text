package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.domain.model.NovaSettings
import com.example.domain.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.novaSettingsStore: DataStore<Preferences> by preferencesDataStore(name = "nova_settings")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val OTP_ENABLED = booleanPreferencesKey("otp_enabled")
        val OTP_ACTIONS_ENABLED = booleanPreferencesKey("otp_actions_enabled")
        val HIDE_OTP_LOCKSCREEN = booleanPreferencesKey("hide_otp_lockscreen")
        val STRICT_OTP_MODE = booleanPreferencesKey("strict_otp_mode")
        val NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
        val SHOW_MESSAGE_PREVIEWS = booleanPreferencesKey("show_message_previews")
        val VIBRATION_ENABLED = booleanPreferencesKey("vibration_enabled")
        val DELIVERY_REPORTS_ENABLED = booleanPreferencesKey("delivery_reports_enabled")
        val AUTO_SAVE_DRAFTS = booleanPreferencesKey("auto_save_drafts")
        val PREFERRED_SIM_SUB_ID = intPreferencesKey("preferred_sim_sub_id")
        val DEFAULT_SMS_ONBOARDING_PRESENTED = booleanPreferencesKey("default_sms_onboarding_presented")
    }

    val settings: Flow<NovaSettings> = context.novaSettingsStore.data.map { prefs ->
        val themeStr = prefs[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.name
        val themeMode = runCatching { ThemeMode.valueOf(themeStr) }.getOrDefault(ThemeMode.SYSTEM)
        NovaSettings(
            themeMode = themeMode,
            otpDetectorEnabled = prefs[Keys.OTP_ENABLED] ?: true,
            otpNotificationActionsEnabled = prefs[Keys.OTP_ACTIONS_ENABLED] ?: true,
            hideOtpOnLockScreen = prefs[Keys.HIDE_OTP_LOCKSCREEN] ?: true,
            strictOtpMode = prefs[Keys.STRICT_OTP_MODE] ?: false,
            notificationsEnabled = prefs[Keys.NOTIFICATIONS_ENABLED] ?: true,
            showMessagePreviews = prefs[Keys.SHOW_MESSAGE_PREVIEWS] ?: true,
            vibrationEnabled = prefs[Keys.VIBRATION_ENABLED] ?: true,
            deliveryReportsEnabled = prefs[Keys.DELIVERY_REPORTS_ENABLED] ?: true,
            autoSaveDraftsEnabled = prefs[Keys.AUTO_SAVE_DRAFTS] ?: true,
            preferredSimSubId = prefs[Keys.PREFERRED_SIM_SUB_ID] ?: -1,
            defaultSmsOnboardingPresented = prefs[Keys.DEFAULT_SMS_ONBOARDING_PRESENTED] ?: false
        )
    }

    suspend fun current(): NovaSettings = settings.first()

    suspend fun setThemeMode(mode: ThemeMode) {
        context.novaSettingsStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setOtpDetectorEnabled(enabled: Boolean) {
        context.novaSettingsStore.edit { it[Keys.OTP_ENABLED] = enabled }
    }

    suspend fun setOtpNotificationActionsEnabled(enabled: Boolean) {
        context.novaSettingsStore.edit { it[Keys.OTP_ACTIONS_ENABLED] = enabled }
    }

    suspend fun setHideOtpOnLockScreen(enabled: Boolean) {
        context.novaSettingsStore.edit { it[Keys.HIDE_OTP_LOCKSCREEN] = enabled }
    }

    suspend fun setStrictOtpMode(enabled: Boolean) {
        context.novaSettingsStore.edit { it[Keys.STRICT_OTP_MODE] = enabled }
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        context.novaSettingsStore.edit { it[Keys.NOTIFICATIONS_ENABLED] = enabled }
    }

    suspend fun setShowMessagePreviews(enabled: Boolean) {
        context.novaSettingsStore.edit { it[Keys.SHOW_MESSAGE_PREVIEWS] = enabled }
    }

    suspend fun setVibrationEnabled(enabled: Boolean) {
        context.novaSettingsStore.edit { it[Keys.VIBRATION_ENABLED] = enabled }
    }

    suspend fun setDeliveryReportsEnabled(enabled: Boolean) {
        context.novaSettingsStore.edit { it[Keys.DELIVERY_REPORTS_ENABLED] = enabled }
    }

    suspend fun setAutoSaveDraftsEnabled(enabled: Boolean) {
        context.novaSettingsStore.edit { it[Keys.AUTO_SAVE_DRAFTS] = enabled }
    }

    suspend fun setPreferredSimSubId(subId: Int) {
        context.novaSettingsStore.edit { it[Keys.PREFERRED_SIM_SUB_ID] = subId }
    }

    suspend fun setDefaultSmsOnboardingPresented(presented: Boolean) {
        context.novaSettingsStore.edit { it[Keys.DEFAULT_SMS_ONBOARDING_PRESENTED] = presented }
    }
}
