# Float Dictate

A floating microphone button for Android that appears only while the
keyboard is up: tap it, talk, and the transcript lands in the field
you were typing in.

## What it does

- The mic button floats over any app and shows itself only when the
  keyboard is visible. Tap to record; the recording starts right away
  (the recorder is prepared in the background while the button is
  merely shown) and one haptic tick confirms it. Recording pauses
  other audio and runs up to ten minutes.
- The recording is transcribed through a Whisper endpoint you
  configure (the default is Groq's public API). Dangling silence is
  trimmed before upload and doubled transcripts from stutters are
  collapsed.
- Optional proofreading: a template is a name plus a system prompt;
  after transcription a chat model cleans the transcript up (fillers,
  false starts, punctuation) following the selected template, and the
  raw transcript is the fallback on any failure. A Basic cleanup
  template ships with the app.
- Deterministic word replacements run before proofreading, replacing
  misheard variants as whole words.
- The finished text is inserted into the focused editable field by
  the accessibility service, with a clipboard fallback; if insertion
  fails the text stays on the clipboard.
- Templates, the active selection, and word replacements sync through
  your CouchDB so they survive reinstalls and follow you between
  phones. Everything is local-first: the on-device cache is
  authoritative, sync is best-effort, and dictation never blocks on
  the network. Sync stays off until you enter a server.
- The button itself is adjustable: size (24-96 dp), position, colors,
  and opacity, all persisted app-privately along with your settings.

## Setup

The app needs three permissions: the accessibility service (for the
overlay and insertion), the microphone, and notifications.

Transcription needs an endpoint and an API key; enter both in
Settings under Dictation. The default endpoint is Groq's public
transcription API, so a Groq key works as-is, and any
OpenAI-compatible transcription endpoint can be typed in. Leave the
endpoint empty to use the default. Proofreading uses the same key
against a chat-completions endpoint (also configurable).

Sync is optional. In Settings under Proofreading, enter your
CouchDB server URL, username, password, and database name. The
password is stored encrypted in the app's private data and is never
included in device backups. Any CouchDB 3.x server works; the app
creates the database if it does not exist.

## Build

JDK 17, Android Gradle Plugin 8.7.3, compileSdk 35, Kotlin +
Compose. With a local SDK:

    ./gradlew :app:assembleDebug

Or with Nix, which pins the JDK and the SDK pieces:

    nix-shell --run './gradlew :app:assembleDebug'

APK out: `app/build/outputs/apk/debug/app-debug.apk`. Install it with
`adb install`.

### Signing

The APK's signing key is the app's install identity: Android refuses
an update signed with a different key. The build reads the keystore
path from a machine-local config that is never committed, so every
build on a machine signs the same way:

1. Copy `local.properties.example` to
   `~/.config/float-dictate/local.properties`.
2. Set `floatdictate.debugKeystore` to your debug keystore (the
   default `~/.android/debug.keystore` is what Android Studio uses).
   The build fails while the file is missing, so a checkout can
   never silently build with the wrong identity.

Nothing else is machine-local: there are no baked-in server URLs,
credentials, or tokens. Fresh checkouts build as version 1 (the
version lives in the untracked `version.properties`).

## Tests

    ./gradlew testDebugUnitTest

JVM unit tests cover the text pipeline (silence trim, transcript
dedupe, word replacements, dictation text), the HTTP request shapes
(multipart transcription body, chat body, proofread fallback rules),
button placement math, haptic shapes, and the template merge rules
(server-newer pull, dirty-never-rewound, own-pushes-already-cached).

## E2E scenarios

`scripts/android-e2e/float_dictate/` holds adb-driven scenarios for
an emulator: the keyboard button lifecycle, haptics, appearance
(sliders, colors, opacity), button size, tabs, the wrong-field
insertion repro (a debug multi-field harness activity), clipboard
fallback, silence trim, proofreading, the template editor, and word
replacements. Each script sources the shared
`scripts/android-e2e/lib.sh` helpers (dump-based taps, screenshots,
posture handling, a throwaway CouchDB container for the sync
scenarios).

Run one against a booted emulator with the debug APK installed:

    ANDROID_SERIAL=emulator-5554 \
      bash scripts/android-e2e/float_dictate/template-editor.sh

Scenarios that dictate need a transcription key: export
`GROQ_API_KEY` (or put the key in
`~/.config/float-dictate/e2e-groq-key`) and they exercise the real
pipeline; without a key they skip those legs. The sync scenarios
start their own CouchDB container on localhost and reach it through
`adb reverse`.

## Licence

MIT. See [LICENSE](LICENSE).

## Settings import over ADB

The same settings bundle the in-app import takes (Settings > Import
settings) can be applied over adb, so a script or agent can bootstrap a
fresh install without touching the screen. Two surfaces, both explicit
component only (no intent filters):

```sh
# silent path (needs the one-time grant; result bundle + logcat):
adb shell content call --uri content://.adbimport \
    --method import --arg "$(cat settings-blob.json)"

# or the approval screen (field names only, one Import tap):
adb shell am start -n /.AdbImportActivity \
    --es content "$(cat settings-blob.json)"

adb logcat -d -s AdbSettingsImport
```

(The blob is passed as one device-side command with the JSON in single
quotes; `--es path /path/on/device` also works when the file is
somewhere the app can read — its own dirs only, on modern Android.)

How it stays safe:

- Only the adb shell (or root) can reach the silent path: a provider
  call carries the sender's Binder uid, and the provider refuses every
  other caller outright, so no other app on the device can trigger an
  import, silently or with a tap.
- The silent path additionally needs the one-time grant: "Allow future
  ADB imports without asking" on the approval screen (or Allow/Revoke
  in the import section), flipped in person once. Without it the
  provider refuses with `reason=needs_grant`, and the screen always
  shows the field-names-only summary and the same one approval tap as
  the in-app import — an activity cannot verify who started it, so
  the tap is the gate there.
- Values never reach the screen or the log: summaries name fields,
  results name sections plus the raw probe outcome (OK (HTTP 200) or
  the same error the section's own Test connection button shows).
  A malformed file's error is shown raw on screen; the logcat line
  carries the reason only.
- After applying, the filled sections are probed exactly like the
  in-app import and the raw outcomes are shown; the content call
  returns `result=applied|rejected`, `reason=…`, `fields=…` (sorted),
  and `test.<section>=ok|fail`, and logcat carries `RESULT APPLIED
  fields=…`, `TEST <section> ok|fail`, and `RESULT REJECTED reason=…`
  under the `AdbSettingsImport` tag for scripts to read.

Threat model, plainly: ADB access on an unlocked, authorized device is
already game over for anything on it, so the gate is not against adb
itself — it is against every other app on the device (which can never
reach this surface) and against a rogue adb host applying settings
silently (which needs the one-time grant, granted on the screen, in
person). Rotate a token, revoke the grant, and a stale host is back to
needing the tap.

