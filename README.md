<div align="center">
  <img src="app/src/main/res/drawable/nova_launcher_icon_1797964137267.jpg" width="112" alt="NOVA Messages app icon" />
  <h1>NOVA Messages</h1>
  <p><strong>Messaging, thoughtfully reimagined.</strong></p>
  <p>A native Android SMS &amp; MMS experience with private on-device OTP detection, useful notification actions, and carefully designed message controls.</p>
  <p>
    <a href="https://github.com/exexevil/Nova-Text/actions/workflows/android-apk.yml"><img src="https://github.com/exexevil/Nova-Text/actions/workflows/android-apk.yml/badge.svg?branch=main" alt="Android APK build status" /></a>
    <img src="https://img.shields.io/badge/Android-7.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 7.0 and above" />
    <img src="https://img.shields.io/badge/Kotlin-native-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin" />
    <img src="https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4?logo=jetpackcompose&logoColor=white" alt="Jetpack Compose" />
  </p>
  <p>
    <a href="https://github.com/exexevil/Nova-Text">Source code</a> ·
    <a href="https://github.com/exexevil/Nova-Text/actions">Builds</a> ·
    <a href="https://github.com/exexevil/Nova-Text/issues">Report an issue</a>
  </p>
</div>

---

## Overview

**NOVA Messages** is a native Android messaging application built around the essentials: dependable SMS and MMS handling, a clear conversation experience, useful message-management tools, and privacy-conscious smart features.

Its standout feature is a local OTP detection engine that analyses incoming message text on the device. It recognises common English and Bengali verification patterns, filters many common numeric false positives, and can surface a one-tap **Copy Code** action in notifications. NOVA also brings practical controls such as direct notification replies, per-conversation SIM preferences, archived conversations, starred messages, spam management, and a genuine three-second delete undo window.

The application is built with **Kotlin**, **Jetpack Compose**, **Material 3**, **Room**, and **DataStore**. Android's own Telephony Provider remains the source of truth for SMS/MMS history; NOVA uses local storage for application-specific metadata and preferences.

## Product principles

- **Local by design.** OTP analysis runs on-device. The application manifest does not request the **INTERNET** permission.
- **Native Android integration.** NOVA uses Android's SMS/MMS infrastructure, notification system, contacts provider, and default SMS role.
- **Useful controls, not clutter.** Message actions are available where they are relevant, including directly from notifications.
- **Careful deletion.** A deletion is held for three seconds before it is committed, giving the user a real opportunity to undo it.
- **Respectful motion.** Interface transitions use centralised motion tokens and account for the system's reduced-motion setting.

## Feature set

### SMS & MMS messaging

- Send and receive SMS through Android's telephony stack.
- Handle incoming MMS and display supported message attachments.
- Compose messages to saved contacts or manually entered phone numbers.
- Support multipart SMS when a message exceeds a single SMS segment.
- Display sending, sent, delivered, received, and failed message states where the platform provides them.
- Retry failed outgoing messages.
- Send image MMS through Android's multimedia messaging service.
- Select an active SIM when composing and store a preferred SIM for individual conversations.
- Request delivery reports when enabled and supported by the carrier.
- Open NOVA from Android SMS intents and external **sms:**, **smsto:**, **mms:**, and **mmsto:** links.

> **Carrier note:** MMS delivery depends on the carrier's MMS configuration/APN and an active mobile-data connection. Delivery reports also depend on carrier and network support.

### Conversation management

- Browse conversations in a dedicated inbox.
- Search message content, contact names, and phone numbers.
- Pin important conversations so they remain prioritised.
- Archive conversations without deleting their message history.
- Restore archived conversations to the inbox.
- Mark conversations as read or unread, including bulk actions.
- Select multiple conversations for supported batch actions.
- Save drafts per conversation and restore them when returning to the thread.
- Star individual messages for later reference.
- Load earlier messages in a conversation.
- View message details such as type, status, timestamp, sender/recipient, SIM, and local OTP confidence when available.

### Smart OTP detection — on-device

NOVA includes a purpose-built, weighted OTP detection engine. It evaluates message wording, the position of a numeric candidate, security-related phrases, and sender context rather than treating every short number as a verification code.

**Detection capabilities**

- Recognises common verification, authentication, login, confirmation, passcode, and one-time-password language.
- Understands English and Bengali OTP wording.
- Supports numeric codes containing **4–8 digits**.
- Normalises Bengali numerals to ASCII digits for copying and display.
- Uses nearby language and structural cues to improve confidence.
- Penalises likely false positives such as phone numbers, dates, times, transaction amounts, account balances, order references, and tracking identifiers.
- Offers a stricter detection mode for more conservative matching.

The detector uses a default confidence threshold of **0.62**; strict mode raises the threshold to **0.78**. These values are implementation thresholds, not a guarantee that every message will be classified correctly.

**OTP notification actions**

- Show a dedicated verification-code notification when a message is recognised.
- Offer a one-tap **Copy Code** action.
- Allow OTP previews to be hidden and verification content to be concealed on the lock screen.
- Mark copied OTP clipboard content as sensitive on Android 13 and later so supported Android versions can suppress clipboard previews.

All OTP evaluation happens locally. Message text and extracted codes are not sent to a cloud OTP service by the current implementation.

### Rich notifications

NOVA uses Android's messaging-style notifications and provides context-sensitive actions:

| Notification | Available actions |
| --- | --- |
| Incoming SMS/MMS | Direct Reply, Mark as Read, Delete |
| Detected OTP | Copy Code, Mark as Read, Delete |
| Pending deletion | Undo within the three-second window |

Additional notification controls include message-preview visibility, vibration, lock-screen redaction, and notification permission status. Tapping a notification can open the relevant conversation directly.

### Three-second delete undo

Deletion is deliberately not immediate. When a user deletes a message or conversation, NOVA first creates a pending-deletion record and starts a three-second countdown. The underlying SMS/MMS provider record is deleted only after that deadline expires.

- Undo before the deadline cancels the operation and restores the item.
- The countdown uses Android's monotonic elapsed-time clock.
- Pending state is tracked with Room metadata.
- If the app process stops unexpectedly before an uncommitted deletion is finalised, startup recovery preserves the original message instead of risking an accidental permanent deletion.

This protection is implemented for both individual messages and conversations.

### Spam and blocked numbers

- Maintain a persistent local blocked-number list.
- When NOVA is the default SMS app and Android permits it, synchronise blocking with the system blocked-number provider.
- Review and unblock entries from the Spam & Blocked area.

Local blocking remains available independently of system-level blocking support.

### Appearance and interaction

- Follow the system theme or choose Light or Dark mode.
- Use Material 3 colour schemes with NOVA-specific message and OTP accents.
- Apply shared motion timings to navigation, search, sheets, and message transitions.
- Respect Android's reduced-motion setting by disabling the relevant animated transitions when system animation duration is set to zero.
- Use Compose-based screens and lifecycle-aware state collection.

## Privacy and data handling

Privacy is part of the implementation, not just a product claim.

- The current app manifest does **not** declare the **INTERNET** permission.
- OTP detection and confidence scoring run locally on the device.
- No cloud OTP endpoint or message-content analytics integration is configured in the current source.
- SMS/MMS content is read from Android's Telephony Provider; NOVA does not mirror the full message history into its Room database.
- Room stores NOVA-specific data such as conversation pin/archive metadata, starred-message references, drafts, pending deletions, and locally blocked numbers.
- DataStore stores user preferences such as theme, notification behaviour, OTP settings, delivery reports, draft saving, and preferred SIM.
- OTP lock-screen visibility and notification preview controls help reduce exposure of sensitive message content.
- Android application backup is disabled in the manifest.

### Local storage model

| Storage | Data handled |
| --- | --- |
| Android Telephony Provider | SMS/MMS message history and provider-managed message state |
| Room (nova_metadata.db) | Conversation metadata, starred-message references, drafts, pending deletion records, local blocked numbers |
| Preferences DataStore (nova_settings) | Theme, OTP options, notification options, delivery-report preference, draft preference, preferred SIM |
| App cache directory | Temporary staging of outgoing MMS image data |

Because message history remains in Android's Telephony Provider, the availability of messages depends on the device's system messaging database and the permissions granted to NOVA.

## Screens and navigation

The current application includes the following primary areas:

- **Messages** — conversation inbox, search, unread status, pinning, archive, and message actions.
- **Conversation** — SMS/MMS history, message composition, attachments, starred messages, and message details.
- **New message** — contact search, manual recipient entry, recipient selection, and SIM choice.
- **Archived** — conversations removed from the main inbox without deleting their history.
- **Spam & Blocked** — locally and system-blocked sender management.
- **Settings** — messaging, smart OTP, notification, appearance, privacy, and default-app controls.

## Technology stack

| Area | Technology |
| --- | --- |
| Language | Kotlin |
| UI | Jetpack Compose, Material 3, Material Icons |
| Navigation | Navigation Compose |
| State and lifecycle | ViewModel, Lifecycle Compose, Kotlin Coroutines and Flow |
| Local database | Room |
| Preferences | Jetpack DataStore Preferences |
| Image loading | Coil Compose |
| Android messaging | Android Telephony/SMS/MMS APIs and Content Providers |
| Notifications | AndroidX Core Notification APIs and RemoteInput |
| Build | Gradle Kotlin DSL, Android Gradle Plugin, Kotlin Compose plugin, KSP |
| Tests | JUnit, Robolectric, AndroidX instrumentation testing |

## Architecture

NOVA follows a lightweight, feature-oriented structure. Compose screens render UI state, ViewModels coordinate screen actions, repositories handle application operations, and Android platform providers remain responsible for system messaging data.

    com.example
    ├── MainActivity.kt
    ├── NovaApplication.kt
    ├── data
    │   ├── local
    │   │   ├── NovaDatabase.kt
    │   │   ├── Daos.kt
    │   │   ├── Entities.kt
    │   │   └── SettingsRepository.kt
    │   └── sms
    │       ├── SmsRepository.kt
    │       ├── SmsProviderDataSource.kt
    │       ├── SmsRoleManager.kt
    │       ├── SimSubscriptionManager.kt
    │       ├── ContactRepository.kt
    │       ├── PendingDeletionManager.kt
    │       └── MmsPduBuilder.kt
    ├── domain
    │   ├── model
    │   └── otp
    │       └── OtpDetectionEngine.kt
    ├── notification
    │   └── NovaNotificationManager.kt
    ├── receiver
    │   ├── SmsDeliverReceiver.kt
    │   ├── SmsStatusReceiver.kt
    │   ├── MmsWapPushReceiver.kt
    │   ├── NotificationActionReceiver.kt
    │   └── HeadlessSmsSendService.kt
    └── ui
        ├── archive
        ├── compose
        ├── components
        ├── conversation
        ├── inbox
        ├── navigation
        ├── settings
        └── spam

### Main components

- **SmsProviderDataSource** reads and updates SMS/MMS records through Android content providers, observes provider changes, and resolves message and conversation data.
- **SmsRepository** combines provider data with local metadata, settings, blocked-number information, drafts, and OTP results.
- **OtpDetectionEngine** performs weighted, local verification-code classification.
- **PendingDeletionManager** coordinates delayed deletion, undo, and safe recovery after process restarts.
- **NovaNotificationManager** creates message and OTP notifications, notification actions, and temporary undo notifications.
- **NovaDatabase** stores the app's local metadata using Room.
- **SettingsRepository** persists user preferences with DataStore.
- **NovaAppContainer** lazily creates application dependencies and warms up notification/deletion infrastructure asynchronously.

## Requirements and compatibility

| Item | Current configuration |
| --- | --- |
| Minimum Android version | Android 7.0 (API 24) |
| Compile SDK | Android API 37 |
| Target SDK | Android API 37 |
| Application ID | com.aistudio.novamessages.xrtkvm |
| Version name | 1.0 |
| Version code | 1 |
| Java source/target compatibility | Java 11 |
| CI build JDK | JDK 21 |
| Gradle Wrapper | 9.3.1 |
| Android Gradle Plugin | 9.1.1 |
| Kotlin | 2.4.21 |

A device with telephony hardware and a supported SIM is required for full SMS/MMS functionality. The manifest marks telephony hardware as optional, so installation on non-telephony devices may be possible, but messaging capabilities will be unavailable or limited.

## Permissions and default SMS role

Android restricts access to SMS and MMS data. To use NOVA as a full messaging client, the user must grant the Android **default SMS app role** and the relevant runtime permissions.

| Permission | Why it is used |
| --- | --- |
| READ_SMS | Read conversations and message history from the system provider |
| RECEIVE_SMS | Receive incoming SMS through Android's SMS delivery flow |
| SEND_SMS | Send SMS messages |
| RECEIVE_MMS | Receive incoming MMS messages |
| RECEIVE_WAP_PUSH | Receive MMS WAP push notifications |
| READ_CONTACTS | Match phone numbers with saved contacts and search recipients |
| READ_PHONE_STATE | Read active SIM/subscription information where required |
| POST_NOTIFICATIONS | Display message, OTP, and deletion notifications on supported Android versions |
| VIBRATE | Provide notification vibration when enabled |

Some functionality depends on Android version, device manufacturer, SIM configuration, carrier support, and whether NOVA is the active default SMS application. Android's system role and permission dialogs are expected parts of first-time setup.

## Getting started

### Install and set up

1. Install a build of NOVA Messages on an Android device running Android 7.0 or later.
2. Open the application and follow Android's prompt to make NOVA the default SMS app.
3. Grant the requested SMS, contacts, phone-state, and notification permissions as needed.
4. Choose a theme and configure OTP, notification, privacy, and SIM preferences in Settings.
5. Start a conversation or open an existing thread.

The default SMS role is required for full message handling, including sending, receiving, and managing SMS/MMS through Android's supported app-role flow.

## Build from source

### Prerequisites

- Android Studio with Android SDK Platform 37 and Build Tools 37.0.0 installed.
- JDK 21 for the current Gradle/Android Gradle Plugin build environment.
- Git.

The repository includes the Gradle Wrapper, so a separate Gradle installation is not required.

### Clone

    git clone https://github.com/exexevil/Nova-Text.git
    cd Nova-Text

### Build a debug APK

    ./gradlew :app:assembleDebug

The APK is generated at:

    app/build/outputs/apk/debug/app-debug.apk

### Run unit tests

    ./gradlew test

### Run connected Android tests

Connect an Android device or start an emulator, then run:

    ./gradlew connectedAndroidTest

### Build a release APK

The release build type uses a signing configuration that expects a valid upload keystore. Supply the keystore path and passwords through environment variables; do not commit keystore files or signing secrets to the repository.

    export KEYSTORE_PATH="/absolute/path/to/upload-key.jks"
    export STORE_PASSWORD="your-store-password"
    export KEY_PASSWORD="your-key-password"

    ./gradlew :app:assembleRelease

The configured key alias is **upload**. The release build cannot be signed successfully until a matching keystore and credentials are provided.

## Continuous integration

The GitHub Actions workflow at **.github/workflows/android-apk.yml** builds a debug APK:

- Runs on pushes to **main** and **master**.
- Can also be started manually with **workflow_dispatch**.
- Uses JDK 21 and the repository's Gradle Wrapper.
- Installs the Android API 37 platform and Build Tools 37.0.0.
- Builds the **:app:assembleDebug** variant.
- Validates the generated APK and calculates a SHA-256 checksum.
- Uploads the **NOVA-Messages-debug** artifact with a 14-day retention period.

To download a CI build, open [Actions](https://github.com/exexevil/Nova-Text/actions), select a successful **NOVA Messages - Android APK Build** run, and download its **NOVA-Messages-debug** artifact. Extract the artifact ZIP to access the APK and checksum file.

> The current workflow produces a **debug** APK. It does not publish a signed release or create a GitHub Release automatically.

## Tests

The repository includes automated tests for core logic, including:

- OTP recognition for common English and Bengali message formats, Bengali numeral normalisation, and rejection of likely phone-number, transaction, date, and reference-number false positives.
- Three-second deletion behaviour, undo before expiry, one-time commit after expiry, and safe recovery of pending deletions after process restart.
- Phone-number normalisation and matching, plus date/time formatting.

Run the local unit-test suite with **./gradlew test**.

## Project status and implementation notes

- SMS/MMS history is owned by Android's Telephony Provider; Room is used for NOVA-specific metadata, not as a complete duplicate message database.
- Image MMS sending is implemented through Android's multimedia messaging service, but successful delivery remains carrier-dependent.
- OTP detection is heuristic and confidence-based. It is designed to reduce false positives, not to guarantee perfect classification.
- Notification actions require notification access/permission and can be affected by Android notification settings or manufacturer-specific battery/background policies.
- The app's manifest does not request internet access, and the current OTP implementation does not use cloud processing.

## Contributing

Bug reports, reproducible issue descriptions, and focused pull requests are welcome. Before submitting a change:

1. Keep Android platform behaviour and default SMS role requirements in mind.
2. Avoid moving SMS content or OTP data to a remote service without an explicit, reviewed product and privacy decision.
3. Add or update tests for changes to OTP classification, message state, deletion, or provider handling.
4. Run **./gradlew test** and build the debug variant before opening a pull request.

For defects, include the Android version, device model, app version, relevant steps to reproduce, and redacted logs when available. Never include real OTPs, private message text, phone numbers, or other personal message data in an issue report.

## License

No **LICENSE** file is currently included in this repository. Until a license is added, permission to reuse, modify, or redistribute this project should not be assumed.

---

<div align="center">
  <strong>NOVA Messages</strong><br />
  <sub>Private by design. Practical by default.</sub>
</div>
