# NOVA Messages

A native, offline-first Android SMS/MMS messaging application built with **Kotlin**, **Jetpack Compose**, **Material 3**, **Room**, **WorkManager**, and **Android Telephony APIs**.

- **Application ID:** `com.aistudio.novamessages.xrtkvm`
- **Minimum SDK:** Android 7.0 (API 24)
- **Target / Compile SDK:** Android API 37
- **Privacy Guarantee:** Declares **no `INTERNET` permission** — message content, OTP extraction, link inspection, classification, scheduling, and encrypted backups remain strictly on-device.

---

## Key Capabilities

### Messaging & Telephony
- **Real Android Telephony Integration:** Functions as a compliant Android Default SMS app (`SMS_DELIVER`, `WAP_PUSH_DELIVER`, `RESPOND_VIA_MESSAGE`, `ACTION_SEND`/`ACTION_SENDTO`).
- **Dual-SIM Support:** Displays subscription labels and remembers preferred SIM slots per conversation thread without redundant Binder IPC overhead during typing.
- **Accurate Delivery Tracking:** `MultipartSmsStatusTracker` aggregates carrier callbacks per message part so multi-segment SMS messages only transition to `SENT` or `DELIVERED` once all segments confirm.
- **Outbound MMS Staging:** Compresses images under carrier size targets and builds PDU payloads cleanly via `MmsPduBuilder` with deterministic staged file cleanup on `ACTION_MMS_SENT`.
- **Safe Compose Flow:** Clear recipient validation, multi-recipient fan-out awareness banner, draft persistence, and 3-second deferred deletion with notification/snackbar undo.

### Persistent Cache & Data Safety
- **Room v3 Local Cache (`NovaDatabase`):** `exportSchema = true` with versioned JSON schemas under `app/schemas/` and non-destructive `MIGRATION_1_2` and `MIGRATION_2_3`.
- **Resumable Paginated Sync (`SmsSyncCoordinator`):** Uses keyset pagination (`date`, `_id`) so interrupted initial imports resume without duplicates, while provider query failures surface a non-destructive retry banner instead of wiping cached history.

### Productivity & On-Device Intelligence
- **Smart Inbox Categories:** Offline heuristic classifier (`MessageClassifier`) grouping conversations into **All**, **Unread**, **OTPs**, **Transactions**, **Promotions**, and **Archived**.
- **OTP & Link Protection:** Local OTP extraction with one-tap notification copy and inline suspicious-link inspection warnings.
- **Search Filter Chips:** Narrow search results across **All**, **Unread**, **Starred**, and **OTPs**.
- **Starred Messages Hub:** Dedicated screen to browse bookmarked messages across threads and jump straight to the conversation.
- **Scheduled SMS & Message Reminders:** Queue outbound SMS messages (`ScheduledSmsWorker`) and local follow-up notifications (`ReminderWorker`) backed by Room and WorkManager, with atomic database claiming (`claimForSending`) to prevent duplicate dispatch.
- **Biometric / Device Credential App Lock:** Optional launch and >15s background re-authentication gate powered by `androidx.biometric:biometric-compose` (`BiometricManager` + device credential fallback).
- **Encrypted Local Backup & Restore:** User-passphrase protected export/import via Android's Storage Access Framework (`PBKDF2WithHmacSHA256` + `AES/GCM/NoPadding`).

---

## Known Platform Behavior & Limitations
- **Scheduled SMS Timing:** Background dispatch uses `WorkManager` (`OneTimeWorkRequest`) rather than `SCHEDULE_EXACT_ALARM`, so delivery timing is approximate and subject to Android Doze mode or OEM battery optimizations.
- **Encrypted Backup Scope:** Backups preserve NOVA Messages metadata (settings, pinned/archived state, SIM preferences, starred keys, drafts, scheduled messages, reminders, and local blocklist). Raw SMS/MMS bodies continue to live in Android's system Telephony Provider.

---

## Project Structure

```text
app/src/main/java/com/example/
├── NovaApplication.kt           # App container, Room DB, sync coordinator, WorkManager cleanup
├── MainActivity.kt              # Edge-to-edge host, Default SMS role, runtime permissions, App Lock
├── data/
│   ├── backup/                  # EncryptedBackupManager (PBKDF2 + AES-GCM via SAF)
│   ├── local/                   # Room entities, DAOs, NovaDatabase (v3), DataStore settings
│   ├── sms/                     # SmsProviderDataSource, SmsSyncCoordinator, SmsRepository, MMS/SIM
│   └── work/                    # ScheduledSmsWorker, ReminderWorker, PendingDeletionManager
├── domain/
│   ├── model/                   # Domain models, enums, UiState types
│   └── security/                # OtpDetectionEngine, SuspiciousLinkDetector, MessageClassifier
├── notification/                # Notification channels & PendingIntent helpers
├── receiver/                    # SmsDeliverReceiver, MmsWapPushReceiver, SmsStatusReceiver, etc.
├── ui/                          # Compose screens (Inbox, Conversation, Compose, Starred, Scheduled, Settings)
└── util/                        # SafeLogger (PII-redacted), PhoneNumberUtils, DateFormatter
```

---

## Build, Test & CI

```bash
# Run unit & Robolectric tests (42 tests across 11 suites)
./gradlew :app:testDebugUnitTest

# Run Android Lint (0 errors)
./gradlew :app:lintDebug

# Build Debug APK
./gradlew :app:assembleDebug
```

GitHub Actions (`.github/workflows/android-apk.yml`) automatically runs `:app:testDebugUnitTest`, `:app:lintDebug`, and `:app:assembleDebug` on pushes to `main`/`master` and manual `workflow_dispatch`, uploading both `NOVA-Messages-debug` (APK + SHA-256) and `NOVA-Messages-reports` (test & lint reports).
