#!/usr/bin/env bash
# Silence-trim end-to-end: an AAC fixture full of trailing silence is
# dictated through the debug fixture path, and the run proves the upload was
# trimmed (logcat "silence trim ok in=...B out=...B", out far smaller) while
# the transcript still came back intact ("morning" survives; no clipped
# speech). Also exercises the full dictation path, and takes screenshots in
# BOTH fold postures plus two fold/unfold transitions.
#
# Postures: runs on the fold AVD
#   scripts/bin/android-e2e float_dictate silence-trim --avd forge-test-float_dictate-fold
# Dictation runs unfolded; then fold -> shot, unfold -> fold -> shot cycles.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"
PKG="${E2E_PKG:?}"

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.RECORD_AUDIO
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell settings put secure show_ime_with_hard_keyboard 1
adb_e logcat -c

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

ime_shown() {
  adb_e shell dumpsys input_method | tr -d '\r' | grep -q mInputShown=true
}
button_rect() {
  adb_e shell dumpsys window | tr -d '\r' \
    | sed -nE 's/.*KeyboardDictateButton, frame=\[Rect\(([0-9]+), ([0-9]+) - ([0-9]+), ([0-9]+)\).*/\1 \2 \3 \4/p' \
    | tail -1
}

# -------------------------------------------------- fold AVD check + posture
# This SDK's Pixel 9 Pro Fold profile drives ONE display whose active region
# switches between inner (2076x2152) and cover (1080x2424) on fold, so plain
# screencap captures the active posture.
if ! adb_e shell cmd device_state print-state >/dev/null 2>&1; then
  echo "this AVD has no device-state service (not a foldable profile); run:" >&2
  echo "  scripts/bin/android-e2e float_dictate silence-trim --avd forge-test-float_dictate-fold" >&2
  exit 1
fi
fold_state() {
  adb_e shell cmd device_state print-state | tr -d '\r' | tail -1
}
set_posture() { # folded|unfolded
  local want="$1" st cur="" i size_before size_after
  st=$(fold_state)
  case "$st" in
    0) cur=folded ;;
    2) cur=unfolded ;;
  esac
  if [ "$cur" = "$want" ]; then
    echo "posture already $want (state $st)"
    sleep 2
    return 0
  fi
  size_before=$(adb_e shell wm size | tr -d '\r' | tail -1)
  [ "$want" = folded ] && adb_e emu fold || adb_e emu unfold
  for i in $(seq 1 20); do
    st=$(fold_state)
    case "$st" in
      0) cur=folded ;;
      2) cur=unfolded ;;
    esac
    [ "$cur" = "$want" ] && break
    sleep 1
  done
  if [ "$cur" != "$want" ]; then
    echo "posture change to $want failed (state: $st)" >&2
    exit 1
  fi
  sleep 3
  size_after=$(adb_e shell wm size | tr -d '\r' | tail -1)
  echo "posture now $want (state $st), wm size: $size_before -> $size_after"
  [ "$size_before" != "$size_after" ] || {
    echo "wm size did not change across the fold; posture switch not real" >&2
    exit 1
  }
}
shot() { # NAME; the active posture's display is the only display
  e2e_screenshot "$1"
}

# ---------------------------------------------------------------- seeding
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

if [ "$(cat "$WORKDIR/has_key")" != "1" ]; then
  echo "no Groq key on this machine; cannot run the dictation leg" >&2
  exit 0
fi

# -------------------------------------------------- fixture: speech + 6s tail
if command -v espeak-ng >/dev/null 2>&1; then
  espeak-ng -w "$WORKDIR/spoken.wav" "good morning" >/dev/null 2>&1
else
  nix shell nixpkgs#espeak --command espeak -w "$WORKDIR/spoken.wav" "good morning" >/dev/null 2>&1
fi
if [ ! -s "$WORKDIR/spoken.wav" ]; then
  echo "could not synthesize the spoken clip" >&2
  exit 1
fi
# Append 6s of near-silence (tiny noise, not absolute zero, so a real mic
# dither is simulated); the dangling tail Whisper hallucinates into.
python3 - "$WORKDIR" <<'PY'
import random, struct, sys, wave
workdir = sys.argv[1]
with wave.open(f"{workdir}/spoken.wav", "rb") as w:
    params = w.getparams()
    frames = w.readframes(w.getnframes())
rng = random.Random(7)
width = params.sampwidth
peak = 256 ** width // 2
tail = b"".join(
    struct.pack("<h", rng.randint(-peak // 1000, peak // 1000))
    for _ in range(6 * params.framerate)
)
with wave.open(f"{workdir}/padded.wav", "wb") as w:
    w.setparams(params)
    w.writeframes(frames + tail)
PY
# AAC/m4a, same shape the app's MediaRecorder produces (16k mono, ~64k).
ffmpeg -y -loglevel error -i "$WORKDIR/padded.wav" \
  -c:a aac -b:a 64k -ar 16000 -ac 1 "$WORKDIR/e2e-fixture.m4a"
[ -s "$WORKDIR/e2e-fixture.m4a" ] || { echo "aac encode failed" >&2; exit 1; }
FIXTURE_BYTES=$(stat -c %s "$WORKDIR/e2e-fixture.m4a")
echo "fixture bytes (speech + 6s silence): $FIXTURE_BYTES"

adb_e shell am force-stop "$PKG"
adb_e shell "run-as $PKG sh -c 'rm -f shared_prefs/templates.xml files/e2e-use-fixture files/e2e-fixture.wav files/e2e-fixture.m4a files/dictate-trimmed.m4a'" >/dev/null 2>&1 || true
adb_e push "$WORKDIR/settings.xml" /data/local/tmp/kd-settings.xml >/dev/null
adb_e shell "run-as $PKG sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/kd-settings.xml shared_prefs/settings.xml'"
adb_e shell rm -f /data/local/tmp/kd-settings.xml

set_posture unfolded
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Float Dictate" 30
shot 01-unfolded-settings

# Push the m4a fixture; the debug build uploads it when the marker exists.
adb_e shell am force-stop "$PKG"
adb_e push "$WORKDIR/e2e-fixture.m4a" /data/local/tmp/kd-fixture.m4a >/dev/null
adb_e shell "run-as $PKG sh -c 'mkdir -p files && cp /data/local/tmp/kd-fixture.m4a files/e2e-fixture.m4a && touch files/e2e-use-fixture'"
adb_e shell rm -f /data/local/tmp/kd-fixture.m4a
enable_a11y
adb_e logcat -c

e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Try it" 20
e2e_scroll_to_text "Show keyboard"
e2e_tap_text "Show keyboard"
rect=""
for _ in $(seq 1 20); do
  rect=$(button_rect)
  if [ -n "$rect" ] && ime_shown; then break; fi
  sleep 1
done
if [ -z "$rect" ]; then echo "button did not appear with the keyboard" >&2; exit 1; fi
shot 02-unfolded-keyboard
read -r X1 Y1 X2 Y2 <<<"$rect"
adb_e shell input tap $((( X1 + X2 ) / 2)) $((( Y1 + Y2 ) / 2))
shot 03-unfolded-tapped

# uiautomator dump rebinds the service and cancels an in-flight dictation,
# so wait on logcat until the insert is logged.
ok=0
for _ in $(seq 1 75); do
  if adb_e logcat -d -s KeyboardDictate:I | tr -d '\r' | grep -q "inserted via"; then ok=1; break; fi
  sleep 1
done
shot 04-unfolded-inserted
adb_e logcat -d -s KeyboardDictate:I > "$E2E_OUT/logcat.txt" || true
if [ "$ok" != 1 ]; then
  echo "dictation did not insert" >&2
  grep -E "silence trim|groq|inserted" "$E2E_OUT/logcat.txt" | tail -10 >&2 || true
  exit 1
fi

# The upload must have been trimmed and must have stayed intelligible.
trim_line=$(grep -oE "silence trim ok in=[0-9]+B out=[0-9]+B.*" "$E2E_OUT/logcat.txt" | tail -1 || true)
if [ -z "$trim_line" ]; then
  echo "no 'silence trim ok' in the log; trimming did not run" >&2
  grep -E "silence trim|groq" "$E2E_OUT/logcat.txt" | tail -10 >&2 || true
  exit 1
fi
echo "trim: $trim_line"
in_bytes=$(sed -nE 's/.*in=([0-9]+)B.*/\1/p' <<<"$trim_line")
out_bytes=$(sed -nE 's/.*out=([0-9]+)B.*/\1/p' <<<"$trim_line")
if [ -z "$in_bytes" ] || [ -z "$out_bytes" ]; then
  echo "could not parse trim sizes from: $trim_line" >&2
  exit 1
fi
if [ "$out_bytes" -ge "$(( in_bytes / 3 ))" ]; then
  echo "trim too small: in=$in_bytes out=$out_bytes (expected the 6s tail gone)" >&2
  exit 1
fi
if ! grep -q "groq status=200" "$E2E_OUT/logcat.txt"; then
  echo "log did not record a Groq transcription 200" >&2
  exit 1
fi
inserted=$(sed -n 's/.*inserted via \(commit text\|set text\|paste\): //p' "$E2E_OUT/logcat.txt" | tail -1)
lower=$(printf '%s' "$inserted" | tr '[:upper:]' '[:lower:]')
case "$lower" in
  *morning*) ;;
  *) echo "transcript lost the spoken word: [$inserted]" >&2; exit 1 ;;
esac
echo "inserted text survived the trim: $inserted"

# -------------------------------------------------- posture legs
set_posture folded
shot 05-folded-after-dictation
set_posture unfolded
shot 06-unfolded-cycle
set_posture folded
shot 07-folded-cycle
set_posture unfolded

adb_e shell am force-stop "$PKG"
adb_e shell "run-as $PKG sh -c 'rm -f files/e2e-use-fixture files/e2e-fixture.m4a'" >/dev/null 2>&1 || true
echo "silence-trim scenario passed"
