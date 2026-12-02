#!/usr/bin/env bash
# The mic button tracks the IME: absent while the keyboard is hidden, present
# while it is shown, and a tap inserts a transcription into the focused field.
# The headless AVD is booted -no-audio, so the debug build uploads a known
# spoken clip dropped into app files (never read by release builds).
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"
PKG="${E2E_PKG:?}"

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.RECORD_AUDIO
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell settings put secure show_ime_with_hard_keyboard 1
adb_e logcat -c

# force-stop clears this secure setting, so call again after every stop.
enable_a11y() {
  local comp="$PKG/$PKG.DictateAccessibilityService"
  local cur next
  cur=$(adb_e shell settings get secure enabled_accessibility_services | tr -d '\r')
  if [ -z "$cur" ] || [ "$cur" = "null" ]; then
    next="$comp"
  else
    case "$cur" in
      *"$comp"*) next="$cur" ;;
      *) next="$cur:$comp" ;;
    esac
  fi
  adb_e shell settings put secure enabled_accessibility_services "$next"
  adb_e shell settings put secure accessibility_enabled 1
}
enable_a11y

# Seed settings + a spoken clip without printing the API key.
WORKDIR=$(mktemp -d)
trap 'rm -rf "$WORKDIR"' EXIT
FORGE_ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)
python3 - "$WORKDIR" "$FORGE_ROOT" <<'PY'
import os, pathlib, subprocess, sys, tomllib, xml.sax.saxutils
out = pathlib.Path(sys.argv[1])
forge = pathlib.Path(sys.argv[2])
cfg = pathlib.Path.home() / ".config/hazelnut/dictation_sort/config.toml"
key = ""
if cfg.is_file():
    key = tomllib.loads(cfg.read_text()).get("transcribe", {}).get("groq", {}).get("api_key", "")
if not key:
    key = os.environ.get("GROQ_API_KEY", "")
if not key:
    try:
        key = subprocess.check_output(
                        text=True,
            stderr=subprocess.DEVNULL,
        ).strip()
    except (OSError, subprocess.CalledProcessError):
        key = ""
(out / "has_key").write_text("1" if key else "0")
esc = xml.sax.saxutils.escape(key)
(out / "settings.xml").write_text(
    "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n"
    "<map>\n"
    f"    <string name=\"api_key\">{esc}</string>\n"
    "    <string name=\"model\">whisper-large-v3-turbo</string>\n"
    "    <string name=\"endpoint\">https://api.groq.com/openai/v1/audio/transcriptions</string>\n"
    "</map>\n"
)
os.chmod(out / "settings.xml", 0o600)
PY

# Capture adb output before matching. A grep -q in the same pipeline as adb
# closes the pipe early (pipefail + SIGPIPE) and the check reports a miss
# exactly when the line is present.
logcat_i() {
  adb_e logcat -d -s KeyboardDictate:I | tr -d '\r' || true
}
ime_shown() {
  local out
  out=$(adb_e shell dumpsys input_method | tr -d '\r' || true)
  case "$out" in
    *mInputShown=true*) return 0 ;;
    *) return 1 ;;
  esac
}
# "x1 y1 x2 y2" of the overlay, or empty when it is not on screen.
button_rect() {
  local out
  out=$(adb_e shell dumpsys window | tr -d '\r' || true)
  printf '%s\n' "$out" | sed -nE 's/.*KeyboardDictateButton, frame=\[Rect\(([0-9]+), ([0-9]+) - ([0-9]+), ([0-9]+)\).*/\1 \2 \3 \4/p' | tail -1
}

e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Float Dictate" 30
e2e_wait_text "Accessibility service is on" 20
# Nothing has focused a field yet, so the button must not be up.
if [ -n "$(button_rect)" ]; then
  echo "button was on screen before the keyboard" >&2
  exit 1
fi
e2e_screenshot 01-keyboard-hidden

e2e_tap_text "Show keyboard"
shown=0
RECT=""
for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do
  RECT=$(button_rect)
  if ime_shown && [ -n "$RECT" ]; then shown=1; break; fi
  sleep 1
done
e2e_screenshot 02-keyboard-shown
if [ "$shown" != 1 ]; then
  echo "button did not appear with the keyboard" >&2
  adb_e shell dumpsys input_method | tr -d '\r' | grep -E 'mInputShown|mImeWindowVis' | head -20 >&2 || true
  logcat_i | tail -40 >&2 || true
  exit 1
fi
echo "button rect $RECT"

e2e_tap_text "Hide keyboard"
hidden=0
for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15; do
  if ! ime_shown && [ -z "$(button_rect)" ]; then hidden=1; break; fi
  sleep 1
done
e2e_screenshot 03-keyboard-hidden-again
if [ "$hidden" != 1 ]; then
  echo "button stayed up after the keyboard hid" >&2
  logcat_i | tail -40 >&2 || true
  exit 1
fi

# Dictation. Skip the network proof when this machine has no Groq key.
if [ "$(cat "$WORKDIR/has_key")" != "1" ]; then
  echo "no Groq key on this machine; keyboard show/hide proved, transcription skipped"
  exit 0
fi

if command -v espeak-ng >/dev/null 2>&1; then
  espeak-ng -w "$WORKDIR/e2e-fixture.wav" "good morning" >/dev/null 2>&1
elif command -v espeak >/dev/null 2>&1; then
  espeak -w "$WORKDIR/e2e-fixture.wav" "good morning" >/dev/null 2>&1
else
  nix shell nixpkgs#espeak --command espeak -w "$WORKDIR/e2e-fixture.wav" "good morning" >/dev/null 2>&1
fi
if [ ! -s "$WORKDIR/e2e-fixture.wav" ]; then
  echo "could not synthesize the spoken clip" >&2
  exit 1
fi

# The accessibility service restarts itself as soon as it is force-stopped,
# and it caches preferences. Write the files, then stop it again so the next
# start reads the key and the fixture marker.
adb_e shell am force-stop "$PKG"
adb_e push "$WORKDIR/settings.xml" /data/local/tmp/kd-settings.xml >/dev/null
adb_e push "$WORKDIR/e2e-fixture.wav" /data/local/tmp/kd-fixture.wav >/dev/null
adb_e shell "run-as $PKG sh -c 'mkdir -p shared_prefs files && rm -f files/e2e-fixture.m4a && cp /data/local/tmp/kd-settings.xml shared_prefs/settings.xml && cp /data/local/tmp/kd-fixture.wav files/e2e-fixture.wav && touch files/e2e-use-fixture'"
adb_e shell am force-stop "$PKG"
adb_e shell rm -f /data/local/tmp/kd-settings.xml /data/local/tmp/kd-fixture.wav
rm -f "$WORKDIR/settings.xml"
enable_a11y

adb_e logcat -c
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Try it" 20
e2e_tap_text "Show keyboard"
shown=0
RECT=""
for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do
  RECT=$(button_rect)
  if [ -n "$RECT" ] && ime_shown; then shown=1; break; fi
  sleep 1
done
if [ "$shown" != 1 ]; then
  echo "button did not return for dictation" >&2
  adb_e shell dumpsys input_method | tr -d '\r' | grep -E 'mInputShown|mImeWindowVis' | head -20 >&2 || true
  logcat_i | tail -40 >&2 || true
  exit 1
fi
read -r X1 Y1 X2 Y2 <<<"$RECT"
CX=$(((X1 + X2) / 2))
CY=$(((Y1 + Y2) / 2))
adb_e shell input tap "$CX" "$CY"
e2e_screenshot 04-tapped

# uiautomator dump rebinds this accessibility service and cancels an
# in-flight dictation, so wait on logcat until the insert is done.
inserted=0
for _ in $(seq 1 45); do
  logs=$(logcat_i)
  case "$logs" in
    *"inserted via"*) inserted=1; break ;;
  esac
  sleep 1
done
e2e_screenshot 05-inserted
logcat_i > "$E2E_OUT/logcat.txt" || true
if [ "$inserted" != 1 ]; then
  echo "transcription was not inserted" >&2
  tail -50 "$E2E_OUT/logcat.txt" >&2 || true
  exit 1
fi
# "morning" is not a word on the setup screen. Groq may capitalize it.
# Ground truth is the logged inserted text (the focused TryField's cursor
# can starve uiautomator dumps for a long while after an insert).
logs=$(adb_e logcat -d -s KeyboardDictate:I | tr -d '\r' || true)
inserted=$(printf '%s\n' "$logs" | sed -n 's/.*inserted via \(commit text\|set text\|paste\): //p' | tail -1)
lower=$(printf '%s' "$inserted" | tr '[:upper:]' '[:lower:]')
case "$lower" in
  *morning*) ;;
  *)
    echo "field did not contain the transcript (inserted: [$inserted])" >&2
    printf '%s\n' "$logs" | tail -10 >&2 || true
    exit 1
    ;;
esac
if ! grep -q 'groq status=200' "$E2E_OUT/logcat.txt"; then
  echo "log did not record a Groq 200" >&2
  exit 1
fi
# Instant start (v19): the tap must paint the recording state and fire
# its feedback immediately, from the recorder pre-prepared while the
# button was shown, not after synchronous recorder setup. The painted
# latency is asserted; tap_to_capturing is only reported, because
# MediaRecorder.start() on the -no-audio emulator takes ~900 ms that
# a real microphone does not (the baseline run measured the whole
# synchronous path at 1,511 ms tap to painted).
if ! grep -q 'timing recorder path=prepared' "$E2E_OUT/logcat.txt"; then
  echo "tap did not use the pre-prepared recorder" >&2
  grep 'timing' "$E2E_OUT/logcat.txt" >&2 || true
  exit 1
fi
painted_ms=$(sed -n 's/.*timing tap_to_painted_ms=\([0-9]*\).*/\1/p' "$E2E_OUT/logcat.txt" | tail -1)
if [ -z "$painted_ms" ] || [ "$painted_ms" -ge 250 ]; then
  echo "tap-to-painted latency too high or unmeasured: ${painted_ms:-none} ms" >&2
  exit 1
fi
capturing_ms=$(sed -n 's/.*recording started tap_to_capturing_ms=\([0-9]*\).*/\1/p' "$E2E_OUT/logcat.txt" | tail -1)
echo "instant start: tap_to_painted_ms=$painted_ms tap_to_capturing_ms=${capturing_ms:-unmeasured}"
echo "inserted transcription from Groq: $inserted"
