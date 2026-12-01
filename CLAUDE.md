# CLAUDE.md

Android kiosk app (package `fr.tablette.appels`) for a 4-5 year old child who cannot read. The tablet is provisioned as Device Owner, locked in lock-task mode, and can only video-call approved family contacts through linphone-sdk 5.5.45 (SIP over TLS to sip.linphone.org, ZRTP end-to-end encryption). Contacts use the official Linphone app. This is a prototype maintained by a solo developer: keep the code simple.

Read before changing code: `docs/architecture.md` (section 4), `docs/securite.md` (sections 3 and 6), `android/app/src/main/java/fr/tablette/appels/core/Contracts.kt`.

## Build and test

```sh
cd android && ./gradlew :app:assembleDebug :app:testDebugUnitTest
```

Debug APK: `android/app/build/outputs/apk/debug/app-debug.apk`. Device setup and removal (testOnly builds) are described in `README.md`.

## Security rules (non-negotiable)

**Forbidden device policies** (`docs/architecture.md` 4.2, `docs/securite.md` 3.8):
- Never set `UserManager.DISALLOW_ADJUST_VOLUME`, `DISALLOW_INSTALL_APPS`, `DISALLOW_SHARE_LOCATION`, `DISALLOW_CAMERA_TOGGLE` or `DISALLOW_MICROPHONE_TOGGLE`.
- Only the `MediaGuard` implementation (`admin/DevicePolicyMediaGuard.kt`) may call `DevicePolicyManager.setCameraDisabled`.
- Without Device Owner (emulator), log and skip the policy. Never crash.

**Mandatory Linphone settings** (`docs/securite.md` 3.3), written in `call/LinphoneHardening.kt` and checked at every start; registration is refused if one differs. Never weaken them:
- `media_encryption=zrtp` with `media_encryption_mandatory=1`;
- `auto_accept_refer=0`, `auto_answer_replacing_calls=0`, `incoming_calls_early_media=0`;
- `[video] automatically_accept=0` and `automatically_initiate=0`;
- no `[app] auto_answer` key, ignore any `answer-after` / `Call-Info` hint;
- `max_calls=1`, TLS only with `verify_server_certs=1` and `verify_server_cn=1`, no listening port (`LC_SIP_TRANSPORT_DONTBIND`, never a `ServerSocket`);
- chat, presence, voicemail, conference, LIME and file transfer disabled; no provisioning URI; generic User-Agent.

**Calls:**
- Never auto-answer. `answer()` and `placeCall()` run only from the child's tap on the big green button. No programmatic outgoing call.
- Terminate any call coming from a transfer (REFER); refuse any call with `Replaces`.
- Whitelist on the full normalized SIP address (`core/SipAddresses.normalize`). Refuse unknown callers before ringing with 480, the same code as a tablet that is switched off.

**Camera and microphone** (`docs/securite.md` 3.4 and 3.5):
- Closed by default: `setCameraDisabled(true)` and `DISALLOW_UNMUTE_MICROPHONE`, plus Linphone mic, camera, speaker and remote video off.
- Open only after the child's tap AND the ZRTP gate (`call/ZrtpGate.kt`): ZRTP active on this call, SAS already verified in person, no cache mismatch. Read the state from the current call, never from a previous one. Otherwise hang up after about 10 seconds and write it to the call log.
- Re-check on every call state change; close everything on any change.
- Re-block on every call end, in `onDestroy` and in the uncaught exception handler.
- Verification calls (admin mode, face to face) never open capture.
- Front camera only, no camera switching, no video preview outside an accepted call.

**Privacy:**
- Never record calls, store video, audio or snapshots.
- Never log IP addresses, Wi-Fi SSIDs or BSSIDs, cell IDs, PINs or SIP passwords.
- No analytics, crash reporting or tracking library.

**Code provenance:** never copy code or configuration files from the official linphone-android app (it contains auto-answer code). Use only linphone-sdk methods listed in `docs/dev/linphone-5.5.45-api.txt`.

## Child screens

- No information carried by text alone. Every screen works for a child who cannot read: photo or pictogram, colour and voice. Big words are only a reading aid paired with the image and the voice, and the app must still work with `TextMode.NONE`.
- One gesture only: a simple tap. No long press, no swipe.
- Text on screen and spoken prompts are in French. Code identifiers and comments are in English (short French comments are fine).

## Working rules

- Implement the interfaces of `core/Contracts.kt` exactly. Do not change a signature without updating every module.
- Do not add dependencies; versions are pinned in `android/gradle/libs.versions.toml`.
- Never run the AI assistant in auto-approve mode (no `--dangerously-skip-permissions`, no bypass permission mode). Review every diff that touches `admin/`, `call/` or `AndroidManifest.xml`.
- Keep signing keys and credentials out of the repository (`*.jks`, `*.keystore`, `*.p8` are ignored). No account credentials in code, tests or `provisioning/`.
- After any change to `admin/` or `call/`, replay the relevant tests of `docs/prototype-tests.md` and `docs/securite.md` section 6 on the tablet.
