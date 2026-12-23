package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.example.domain.model.NovaSettings
import com.example.domain.model.ThemeMode
import com.example.util.SafeLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.util.WeakHashMap

class SettingsRepository(
    context: Context,
    customStore: DataStore<Preferences>? = null
) {

    private val appContext: Context = context.applicationContext ?: context
    private val dataStore: DataStore<Preferences> = customStore ?: getOrCreateStore(appContext)

    internal companion object {
        private const val DATASTORE_NAME = "nova_settings"
        private val storeLock = Any()

        private class StoreEntry(
            val scope: CoroutineScope,
            val store: DataStore<Preferences>
        )

        // Keyed by applicationContext identity so real devices keep a single process-wide
        // DataStore while Robolectric tests get isolated stores bound to their own filesDir.
        private val storesByAppContext = WeakHashMap<Context, StoreEntry>()

        fun getOrCreateStore(appContext: Context): DataStore<Preferences> = synchronized(storeLock) {
            storesByAppContext[appContext]?.let { return@synchronized it.store }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val store = PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler {
                    SafeLogger.w("SettingsRepo", "Recovered corrupted settings DataStore with defaults")
                    emptyPreferences()
                },
                scope = scope,
                produceFile = { appContext.preferencesDataStoreFile(DATASTORE_NAME) }
            )
            storesByAppContext[appContext] = StoreEntry(scope = scope, store = store)
            store
        }

        internal fun releaseContextStore(context: Context) {
            val key = context.applicationContext ?: context
            val removed = synchronized(storeLock) {
                storesByAppContext.remove(key)
            }
            removed?.scope?.cancel()
        }
    }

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
        val SMART_CATEGORIES_ENABLED = booleanPreferencesKey("smart_categories_enabled")
        val APP_LOCK_ENABLED = booleanPreferencesKey("app_lock_enabled")
    }

    val settings: Flow<NovaSettings> = dataStore.data
        .catch { error ->
            if (error is IOException) {
                SafeLogger.e("SettingsRepo", "IO error reading DataStore, emitting defaults", error)
                emit(emptyPreferences())
            } else {
                throw error
            }
        }
        .map { prefs ->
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
                defaultSmsOnboardingPresented = prefs[Keys.DEFAULT_SMS_ONBOARDING_PRESENTED] ?: false,
                smartCategoriesEnabled = prefs[Keys.SMART_CATEGORIES_ENABLED] ?: true,
                appLockEnabled = prefs[Keys.APP_LOCK_ENABLED] ?: false
            )
        }

    suspend fun current(): NovaSettings = try {
        settings.first()
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        SafeLogger.e("SettingsRepo", "Failed reading current settings, using defaults", t)
        NovaSettings()
    }

    suspend fun setThemeMode(mode: ThemeMode) = safeEdit { it[Keys.THEME_MODE] = mode.name }

    suspend fun setOtpDetectorEnabled(enabled: Boolean) = safeEdit { it[Keys.OTP_ENABLED] = enabled }

    suspend fun setOtpNotificationActionsEnabled(enabled: Boolean) = safeEdit { it[Keys.OTP_ACTIONS_ENABLED] = enabled }

    suspend fun setHideOtpOnLockScreen(enabled: Boolean) = safeEdit { it[Keys.HIDE_OTP_LOCKSCREEN] = enabled }

    suspend fun setStrictOtpMode(enabled: Boolean) = safeEdit { it[Keys.STRICT_OTP_MODE] = enabled }

    suspend fun setNotificationsEnabled(enabled: Boolean) = safeEdit { it[Keys.NOTIFICATIONS_ENABLED] = enabled }

    suspend fun setShowMessagePreviews(enabled: Boolean) = safeEdit { it[Keys.SHOW_MESSAGE_PREVIEWS] = enabled }

    suspend fun setVibrationEnabled(enabled: Boolean) = safeEdit { it[Keys.VIBRATION_ENABLED] = enabled }

    suspend fun setDeliveryReportsEnabled(enabled: Boolean) = safeEdit { it[Keys.DELIVERY_REPORTS_ENABLED] = enabled }

    suspend fun setAutoSaveDraftsEnabled(enabled: Boolean) = safeEdit { it[Keys.AUTO_SAVE_DRAFTS] = enabled }

    suspend fun setPreferredSimSubId(subId: Int) = safeEdit { it[Keys.PREFERRED_SIM_SUB_ID] = subId }

    suspend fun setDefaultSmsOnboardingPresented(presented: Boolean) =
        safeEdit { it[Keys.DEFAULT_SMS_ONBOARDING_PRESENTED] = presented }

    suspend fun setSmartCategoriesEnabled(enabled: Boolean) =
        safeEdit { it[Keys.SMART_CATEGORIES_ENABLED] = enabled }

    suspend fun setAppLockEnabled(enabled: Boolean) =
        safeEdit { it[Keys.APP_LOCK_ENABLED] = enabled }

    suspend fun restoreFromSettings(restored: NovaSettings) {
        safeEdit { prefs ->
            prefs[Keys.THEME_MODE] = restored.themeMode.name
            prefs[Keys.OTP_ENABLED] = restored.otpDetectorEnabled
            prefs[Keys.OTP_ACTIONS_ENABLED] = restored.otpNotificationActionsEnabled
            prefs[Keys.HIDE_OTP_LOCKSCREEN] = restored.hideOtpOnLockScreen
            prefs[Keys.STRICT_OTP_MODE] = restored.strictOtpMode
            prefs[Keys.NOTIFICATIONS_ENABLED] = restored.notificationsEnabled
            prefs[Keys.SHOW_MESSAGE_PREVIEWS] = restored.showMessagePreviews
            prefs[Keys.VIBRATION_ENABLED] = restored.vibrationEnabled
            prefs[Keys.DELIVERY_REPORTS_ENABLED] = restored.deliveryReportsEnabled
            prefs[Keys.AUTO_SAVE_DRAFTS] = restored.autoSaveDraftsEnabled
            prefs[Keys.PREFERRED_SIM_SUB_ID] = restored.preferredSimSubId
            prefs[Keys.SMART_CATEGORIES_ENABLED] = restored.smartCategoriesEnabled
            // Keep onboarding and app lock state safe unless explicitly enabled on device
            prefs[Keys.APP_LOCK_ENABLED] = restored.appLockEnabled
        }
    }

    private suspend fun safeEdit(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        try {
            dataStore.edit(block)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            SafeLogger.e("SettingsRepo", "Failed editing DataStore settings", t)
        }
    }
}
