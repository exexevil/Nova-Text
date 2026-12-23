# Changelog

## Unreleased — Stability, Performance & Feature Evolution

### Stability, Sync & Data Integrity
- **Room v3 Schema & Migrations (`NovaDatabase`):** Enabled `exportSchema = true` (`app/schemas/com.example.data.local.NovaDatabase/3.json`), added `scheduled_messages` and `message_reminders` tables via non-destructive `MIGRATION_2_3`, and ensured `MIGRATION_1_2` + `MIGRATION_2_3` preserve all existing user metadata.
- **Sync Safety (`SmsSyncCoordinator`):** Guarded against wiping cached history when Telephony provider queries fail (`ProviderResult`), ensured `initialImportCompleted` only marks complete after clean exhaustion, and added a non-destructive retry banner in the Inbox.
- **Multipart SMS & Receiver Hardening:** Added `MultipartSmsStatusTracker` so multi-segment SMS status commits only after all segments report results; added `goAsyncSafely` bounded-timeout wrapper with idempotent `PendingResult.finish()`; updated `MmsWapPushReceiver` and `HeadlessSmsSendService` with defensive parsing and staged PDU cleanup.
- **PII-Redacted Logging (`SafeLogger`):** Centralized debug logging so message bodies, OTP codes, and raw addresses are excluded from log output.

### Performance
- Memoized active SIM subscription state in `ConversationViewModel` rather than querying `SubscriptionManager` Binder IPC on every compose keystroke.
- Fixed Compose stability/lint issues (`snapshotFlow`, `LocalResources`, `Modifier` defaults, and >=48.dp touch targets).

### Features
- **Smart Inbox Categories:** Added offline `MessageClassifier` and filter chips for `OTPs`, `Transactions`, and `Promotions`.
- **Search Filter Chips:** Added `All`, `Unread`, `Starred`, and `OTPs` chips to narrow Inbox search results.
- **Starred Messages Hub:** Added dedicated Starred screen for browsing starred messages across threads and jumping to context.
- **Scheduled SMS & Message Reminders:** Added `ScheduledMessageManager`, `MessageReminderManager`, `ScheduledSmsWorker` (with atomic `claimForSending` guard), `ReminderWorker`, and `ScheduledMessagesScreen`.
- **App Lock:** Added optional `AppLockOverlay` backed by `androidx.biometric:biometric-compose` (`BiometricManager` + device credential fallback) with 15-second background timeout.
- **Encrypted Local Backup & Restore:** Added SAF export/import (`EncryptedBackupManager`) encrypted with PBKDF2-HMAC-SHA256 (`120,000` iterations) and AES-256-GCM.
- **Multi-Recipient UX Clarity:** Added explicit individual-SMS fan-out notice banner and confirmation toast in Compose.

### Verification & CI
- Expanded unit & Robolectric test suite to 42 tests across 11 suites (`NovaDatabaseMigrationTest`, `SmsSyncAndCacheTest`, `ReceiverSafetyAndMmsTest`, `WorkAndSecurityFeaturesTest`, plus existing domain/unit suites).
- Updated `.github/workflows/android-apk.yml` to run `:app:testDebugUnitTest`, `:app:lintDebug`, and `:app:assembleDebug` and archive test/lint reports.
