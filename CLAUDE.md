# CLAUDE.md

Android kiosk app (package `fr.tablette.appels`) for a 4-5 year old child who cannot read. A Samsung Galaxy Tab A11 4G is provisioned with this app as Device Owner and locked in lock-task mode. Its only purpose is video calls with the child's two parents. The calls are carried by the official Signal app (`org.thoughtcrime.securesms`, constant `SIGNAL_PACKAGE` in `core/Contracts.kt`), installed from signal.org and hidden behind our screens; the parents use the normal Signal app on their phones. Everything must stay free. This is a prototype maintained by a solo developer: keep the code simple. The abandoned Linphone version is in the git history only.

Read before changing code: `docs/architecture.md` (section 4), `docs/securite.md` (sections 3 and 6), `android/app/src/main/java/fr/tablette/appels/core/Contracts.kt` and `core/PhoneNumbers.kt`.

## Build and test

```sh
cd android && ./gradlew :app:assembleDebug :app:testDebugUnitTest
```

Debug APK: `android/app/build/outputs/apk/debug/app-debug.apk`. Device setup, the adb grants, the Signal installation and the removal of testOnly builds are described in `README.md`. Device tests are in `docs/prototype-tests.md` and `docs/securite.md` section 6.

## How the Signal integration works

- Outgoing: our approved contacts are written as local Android contacts (`Contact.displayName`, `Contact.phoneNumber`). Signal discovers them and adds a data row with mimetype `vnd.android.cursor.item/vnd.org.thoughtcrime.securesms.videocall`. `ACTION_VIEW` on `content://com.android.contacts/data/<row id>` with that type opens Signal's exported `webrtc.VoiceCallShare`, which starts a video call at once (needs `CALL_PHONE`).
- Incoming: `call/SignalNotificationListener` watches notifications of `SIGNAL_PACKAGE` only. Call notifications carry `EXTRA_ANSWER_INTENT`, `EXTRA_DECLINE_INTENT`, `EXTRA_HANG_UP_INTENT` and `EXTRA_CALL_PERSON`, with the notification actions and `android.title` as fallback. Allowed callers make OUR full-screen incoming screen ring; everything else is declined at once.
- During a call the child sees Signal's call screen (lock task packages = our app + Signal). When every Signal call notification is gone, the call is over: block capture, then bring `MainActivity` back to front.
- Decisions live in the pure `call/CallStateMachine.kt` (unit-tested); `call/SignalCallEngine.kt` only feeds it events and executes its actions.
- Three grants cannot come from the Device Owner API and are given once by adb: notification listener access, the `SYSTEM_ALERT_WINDOW` app-op (needed to return to the foreground after a call), and optionally `GET_USAGE_STATS` (watchdog for Signal left in front outside a call).

## Security rules (non-negotiable)

**Forbidden device policies** (`docs/architecture.md` 4.2, `docs/securite.md` 3.8):
- Never set `UserManager.DISALLOW_ADJUST_VOLUME`, `DISALLOW_INSTALL_APPS` (Signal updates need installs), `DISALLOW_SHARE_LOCATION`, `DISALLOW_CAMERA_TOGGLE` or `DISALLOW_MICROPHONE_TOGGLE`.
- Only the `MediaGuard` implementation (`admin/DevicePolicyMediaGuard.kt`) may call `DevicePolicyManager.setCameraDisabled`.
- Without Device Owner (emulator), log and skip the policy. Never crash.

**Calls** (`docs/securite.md` 3.6):
- Never auto-answer. `answer()` and `placeCall()` run only from the child's tap on the big green button. No programmatic outgoing call, no automatic retry.
- Send Signal's answer intent only for the ringing call the child accepted, and only after `MediaGuard.allowCapture()`. On Android 14+, send it with `ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(MODE_BACKGROUND_ACTIVITY_START_ALLOWED)`.
- Decline at once, before our screen rings: unknown callers, contacts without `canCallChild`, calls refused by `RulesEngine`, and every group call. Decline a second call while a call is active.
- Hang up any Signal call that we neither placed nor answered (answered on Signal's own ringing screen, or present while idle).
- Identify the caller by the normalized E.164 number (`core/PhoneNumbers.normalize`) from the `tel:` URI of `EXTRA_CALL_PERSON` or the numbers of the system contact behind it. Fall back to the exact name only through `ContactRepository.findByDisplayName`. Display names stay unique.

**Camera and microphone** (`docs/securite.md` 3.5):
- Closed by default for every app, Signal included: `setCameraDisabled(true)` and `DISALLOW_UNMUTE_MICROPHONE`.
- `allowCapture()` only right after the child's tap on a green button (outgoing confirmation or incoming answer), as the first action, before Signal is asked to start or answer.
- `blockCapture()` on every end path: Signal call notifications gone, decline, hang-up, every timeout (no Signal call notification ~15 s after an outgoing launch, connect timeout, ring timeout, maximum duration), engine stop, Signal setup mode, maintenance, `onDestroy` and the uncaught exception handler.
- Our app does not request `CAMERA` or `RECORD_AUDIO`. Signal is the only other package granted them; they are denied to every other package.
- `CaptureWatchdog`: a camera opened or an unmuted recording while capture is not allowed re-blocks, ends the call and writes the admin log.

**Signal:**
- Never show Signal's main UI to the child. Signal may be in front only during a call. After every call end, bring `MainActivity` back immediately; outside a call, the watchdog brings it back.
- Cancel every non-call Signal notification without reading its title or text. Read `android.title` only for call notifications.
- Verified updates only: source `https://updates.signal.org/android/latest.json`, HTTPS download, SHA-256 match, signing certificates equal to those of the installed Signal, strictly newer `versionCode`, Signal already installed (never a first install from the network), silent `PackageInstaller` session. Never relax a check and never add another source.
- Signal setup mode (`KioskController.enterSignalSetup`): parent code, 15 minutes at most (`admin/SignalSetupWindow.kt`), fail closed. Never lengthen it, never reopen it automatically, and always restore `DISALLOW_SMS` and the rejection of phone calls when it ends.
- Rely only on the Signal behaviour described in `docs/architecture.md` 4.3 (contacts row, `VoiceCallShare`, notification intents). Never read Signal's database or private components, and never copy code from Signal-Android.

**Privacy:**
- Never record calls, never store video, audio or snapshots.
- Never log IP addresses, Wi-Fi SSIDs or BSSIDs, cell IDs, PINs (parents' codes, Signal PIN), phone numbers (log contact ids) or notification contents.
- No analytics, crash reporting or tracking library.

## Child screens

- No information carried by text alone. Every screen works for a child who cannot read: photo or pictogram, colour and voice. Big words are only a reading aid paired with the image and the voice, and the app must still work with `TextMode.NONE`.
- One gesture only: a simple tap. No long press, no swipe.
- Signal's call screen is the only foreign screen the child may see.
- Text on screen and spoken prompts are in French. Code identifiers and comments are in English (short French comments are fine).

## Working rules

- Implement the interfaces of `core/Contracts.kt` exactly. Do not change a signature without updating every module.
- Do not add dependencies; versions are pinned in `android/gradle/libs.versions.toml`. Use the platform and the existing libraries only (no WorkManager: use `AlarmManager`, `Handler` or coroutines).
- Never run the AI assistant in auto-approve mode (no `--dangerously-skip-permissions`, no bypass permission mode). Review every diff that touches `admin/`, `call/` or `AndroidManifest.xml`.
- Keep signing keys and credentials out of the repository (`*.jks`, `*.keystore`, `*.p8` are ignored). No Signal PIN, phone number of a real person or account credential in code, tests or docs.
- After any change to `admin/` or `call/`, replay the relevant tests of `docs/prototype-tests.md` and `docs/securite.md` section 6 on the tablet. When a Signal update breaks the integration, fix it by observing Signal's behaviour, never by weakening a rule above.
