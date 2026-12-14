# float-dictate (Android, Kotlin + Compose)

Float Dictate: a floating microphone overlay that appears only while
the keyboard is up; a tap records and the transcript is inserted into
the focused editable field. The applicationId is
`com.connor.keyboarddictate`, the on-device install identity; it must
never change, or installs stop being updates. The debug signing
keystore is the machine-level one, read from
`~/.config/float-dictate/local.properties` (template:
`local.properties.example`); a different key breaks install-over
updates.

## Credentials

Nothing is baked into the build. The transcription endpoint and API
key, and the CouchDB sync settings (URL, user, password, database),
live in the app-private preferences and are entered once in Settings.
The sync password is Keystore-encrypted (`KeystoreCipher`,
AES-256-GCM); `allowBackup` stays off. Sync is off until server URL,
user, and password are all set, and the local caches are authoritative
either way (Templates and WordReplacements are local-first: reads come
from the cache, pushes and pulls are best-effort).

## Layout

```
app/src/main/java/com/connor/keyboarddictate/
  DictateAccessibilityService.kt  # overlay button, recording pipeline,
                                  # insertion (the app's core)
  SettingsStore.kt                # app-private preferences, sync
                                  # settings, Keystore-encrypted password
  SecretCipher.kt / KeystoreCipher.kt  # AES-256-GCM under AndroidKeyStore
  GroqClient.kt                   # transcription + proofread chat client
  Couch.kt                        # minimal CouchDB REST client (settings-
                                  # configured server)
  Templates.kt                    # proofread templates, local-first
                                  # CouchDB sync, merge rules
  WordReplacements.kt             # deterministic replacements, one synced doc
  SilenceTrim.kt                  # dangling-silence trim + noise floor
  TranscriptDedupe.kt             # doubled-transcript collapse
  Proofreader.kt                  # proofread call + fallback rules
  DictationTarget.kt / InsertFallback.kt / DictationText.kt
  ButtonPlacement.kt / Haptics.kt # overlay button math, haptic shapes
  ui/SetupScreen.kt               # the four-tab settings screen
app/src/debug/                    # e2e-only pieces, never shipped:
                                  # MultiFieldActivity (wrong-field repro),
                                  # E2eSyncReceiver (sync config hook),
                                  # loopback cleartext config
app/src/test/                     # JVM unit tests
scripts/android-e2e/float_dictate/  # adb scenarios (one per surface)
scripts/android-e2e/lib.sh          # shared scenario helpers + the
                                    # throwaway CouchDB container helpers
scripts/bin/run-checks              # push-gate pointer (see below)
```

## Build and verify

- The machine-local build config must exist before anything builds
  (`~/.config/float-dictate/local.properties`).
- Build: `./gradlew :app:assembleDebug` (or `nix-shell --run`; the
  shell pins JDK 17, platform 35, build-tools 35.0.0).
- Unit tests: `./gradlew testDebugUnitTest`.
- E2E scenarios: install the debug APK on an emulator, export
  ANDROID_SERIAL, run the scripts under
  `scripts/android-e2e/float_dictate/`. Scenarios that dictate need
  `GROQ_API_KEY` (or `~/.config/float-dictate/e2e-groq-key`); the sync
  scenarios boot their own CouchDB container (podman) on localhost.
  Read the scenario headers before debugging a failure; some need a
  fold-profile AVD.

## Push gate

`scripts/bin/run-checks` is a thin pointer to the maintainer's
central pre-push check suite; the global git pre-push hook invokes
it on every push, and it can be run by hand for a full check. It
fails closed when the central checkout or the machine-local build
config is missing.
