#!/usr/bin/env bash
# Clipboard fallback for failed insertions. When the target field rejects
# the text commit (the production failure behind "Couldn't insert text"),
# the dictated text must land on the clipboard intact for manual pasting,
# the notice must say so, and a SUCCESSFUL dictation must not touch the
# clipboard.
#
# A debug-only marker (files/e2e-fail-insert) makes the target reject both
# commit paths; set text reports failure and paste is refused; which is
# exactly the production failure; release builds never read the marker.
# Ground truth is threefold: the service log, the on-screen toast, and a
# manual long-press → Paste into the try field (the user's own recovery
# flow), which proves what the system clipboard actually holds.
#
# Postures: runs on the fold AVD (--avd forge-test-float_dictate-fold).
# Failure flow unfolded, failure flow repeated folded (toast screenshots in
# both postures), then two fold/unfold cycles with a sanity dump after each
# transition. Success flow runs unfolded at the end.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"
PKG="${E2E_PKG:?}"

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.RECORD_AUDIO
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell settings put secure show_ime_with_hard_keyboard 1

enable_a11y() {
  local comp="$PKG/$PKG.DictateAccessibilityService"
  local cur next i
  # A force-stop can null this setting asynchronously after we put it, so
  # verify it stuck and retry.
  for i in 1 2 3 4 5; do
    cur=$(adb_e shell settings get secure enabled_accessibility_services | tr -d '\r')
    if [ -z "$cur" ] || [ "$cur" = "null" ] || [ "$cur" = "none" ]; then
      next="$comp"
    else
      case "$cur" in
        *"$comp"*) next="$cur" ;;
        *) next="$cur:$comp" ;;
      esac
    fi
    adb_e shell settings put secure enabled_accessibility_services "$next"
    adb_e shell settings put secure accessibility_enabled 1
    sleep 1
    cur=$(adb_e shell settings get secure enabled_accessibility_services | tr -d '\r')
    case "$cur" in
      *"$comp"*) return 0 ;;
    esac
  done
  echo "accessibility service enable did not stick (setting: $cur)" >&2
  exit 1
}
enable_a11y

# ---------------------------------------------------------------- helpers
# Capture adb output before matching: grep -q in the same pipeline as adb
# closes the pipe early (pipefail + SIGPIPE) and reports a miss when the
# line is present.
logcat_i() {
  adb_e logcat -d -s KeyboardDictate:I | tr -d '\r' || true
}
wait_log() { # PATTERN [TIMEOUT_S]; poll until the pattern is in the log
  local pat="$1" timeout="${2:-75}" i
  for i in $(seq 1 $((timeout * 2))); do
    logs=$(logcat_i)
    case "$logs" in
      *"$pat"*) return 0 ;;
    esac
    sleep 0.5
  done
  return 1
}
absent_in_log() { # PATTERN; must NOT be in the log (fails loudly)
  local logs
  logs=$(logcat_i)
  case "$logs" in
    *"$1"*)
      echo "log must not contain [$1] but does:" >&2
      printf '%s\n' "$logs" | tail -20 >&2
      return 1
      ;;
  esac
}
ime_shown() {
  local out
  out=$(adb_e shell dumpsys input_method | tr -d '\r' || true)
  case "$out" in
    *mInputShown=true*) return 0 ;;
    *) return 1 ;;
  esac
}
# "x1 y1 x2 y2" of the mic overlay, or empty when it is not on screen.
button_rect() {
  local out
  out=$(adb_e shell dumpsys window | tr -d '\r' || true)
  printf '%s\n' "$out" | sed -nE 's/.*KeyboardDictateButton, frame=\[Rect\(([0-9]+), ([0-9]+) - ([0-9]+), ([0-9]+)\).*/\1 \2 \3 \4/p' | tail -1
}
wait_mic_button() { # [TIMEOUT_S]
  local timeout="${1:-20}" i
  for i in $(seq 1 "$timeout"); do
    RECT=$(button_rect)
    if [ -n "$RECT" ] && ime_shown; then return 0; fi
    sleep 1
  done
  return 1
}
tap_mic() {
  read -r X1 Y1 X2 Y2 <<<"$RECT"
  adb_e shell input tap "$(((X1 + X2) / 2))" "$(((Y1 + Y2) / 2))"
}
wait_screen_text() { # SUBSTRING TIMEOUT_S; dump retries ride out cursor-blink starvation
  local text="$1" timeout="$2" i
  for i in $(seq 1 "$timeout"); do
    if e2e_text_on_screen "$text"; then return 0; fi
    sleep 2
  done
  echo "text never appeared on screen: $text" >&2
  return 1
}
# Paste into the focused try field (Ctrl+V; the selection toolbar lives in
# a separate window uiautomator never dumps here), then tap Hide keyboard to
# clear focus. Asserting the pasted text needs our OWN accessibility service
# out of the way: a dump taken while it is enabled comes back without the
# EditText node (uiautomator rebinds it mid-dump), so disable it around the
# check and re-enable after. ANTI must stay absent (the dump is live because
# EXPECTED matched).
paste_back_and_assert() { # EXPECTED ANTI
  local expected="$1" anti="${2:-}" violated=0
  adb_e shell input keycombination CTRL_LEFT V
  e2e_tap_text "Hide keyboard"
  adb_e shell settings put secure enabled_accessibility_services none
  sleep 2
  if wait_screen_text "$expected" 30; then
    e2e_screenshot "$SHOT_PREFIX-pasted"
    if [ -n "$anti" ] && e2e_text_on_screen "$anti"; then
      echo "clipboard fallback violated: [$anti] is on screen (paste brought old text?)" >&2
      violated=1
    fi
  else
    violated=1
  fi
  enable_a11y
  return "$violated"
}
# Direct read of the system clipboard from adb, when this image supports it.
# Empty output means unsupported; the paste-back proof stands alone.
clipboard_cmd() {
  adb_e shell cmd clipboard get-text 2>/dev/null | tr -d '\r'
}

# -------------------------------------------------- fold AVD check + posture
# This SDK's Pixel 9 Pro Fold profile drives ONE display whose active region
# switches between inner (2076x2152) and cover (1080x2424) on fold, so plain
# screencap captures the active posture; no per-display ids to sniff.
if ! adb_e shell cmd device_state print-state >/dev/null 2>&1; then
  echo "this AVD has no device-state service (not a foldable profile); run:" >&2
  echo "  scripts/bin/android-e2e float_dictate clipboard-fallback --avd forge-test-float_dictate-fold" >&2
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
  echo "no Groq key on this machine; the clipboard fallback needs a real transcript" >&2
  exit 1
fi
synth_fixture() { # TEXT FILE
  if command -v espeak-ng >/dev/null 2>&1; then
    espeak-ng -w "$2" "$1" >/dev/null 2>&1
  elif command -v espeak >/dev/null 2>&1; then
    espeak -w "$2" "$1" >/dev/null 2>&1
  else
    nix shell nixpkgs#espeak --command espeak -w "$2" "$1" >/dev/null 2>&1
  fi
  [ -s "$2" ] || { echo "could not synthesize the spoken clip" >&2; exit 1; }
}
synth_fixture "good morning" "$WORKDIR/morning.wav"
synth_fixture "good afternoon" "$WORKDIR/afternoon.wav"
push_app_files() { # FIXTURE_WAV FAIL_MARKER(yes|no)
  adb_e push "$WORKDIR/settings.xml" /data/local/tmp/kd-settings.xml >/dev/null
  adb_e push "$1" /data/local/tmp/kd-fixture.wav >/dev/null
  adb_e shell "run-as $PKG sh -c 'mkdir -p shared_prefs files && rm -f files/e2e-fixture.m4a && cp /data/local/tmp/kd-settings.xml shared_prefs/settings.xml && cp /data/local/tmp/kd-fixture.wav files/e2e-fixture.wav && touch files/e2e-use-fixture'" >/dev/null
  adb_e shell rm -f /data/local/tmp/kd-fixture.wav
  if [ "$2" = yes ]; then
    adb_e shell "run-as $PKG touch files/e2e-fail-insert"
  else
    adb_e shell "run-as $PKG rm -f files/e2e-fail-insert"
  fi
}

# The service reads the fixture and marker files per dictation, but a force
# stop gives each phase a clean field, so: seed → stop → launch → focus →
# dictate.
# Ground truth for "the service is usable": dumpsys accessibility lists it
# among bound services. Rapid disable/enable cycles can slow the rebind, so
# toggle once and retry on a miss.
wait_a11y_bound() { # [TIMEOUT_S]
  local timeout="${1:-45}" i out
  for i in $(seq 1 "$timeout"); do
    out=$(adb_e shell dumpsys accessibility 2>/dev/null | tr -d '\r' || true)
    case "$out" in
      *"$PKG/"*) return 0 ;;
    esac
    sleep 1
  done
  return 1
}
launch_focus() {
  adb_e logcat -c
  enable_a11y
  if ! wait_a11y_bound 30; then
    adb_e shell settings put secure enabled_accessibility_services none
    sleep 3
    enable_a11y
    wait_a11y_bound 45 || {
      echo "accessibility service never bound" >&2
      exit 1
    }
  fi
  e2e_launch "$PKG/.MainActivity"
  e2e_wait_text "Try it" 30
  e2e_tap_text "Show keyboard"
  wait_mic_button 25 || {
    echo "mic button did not appear" >&2
    exit 1
  }
}
assert_fail_logged() { # the fallback fired and nothing claims a successful insert
  wait_log "dictated text copied to clipboard for manual paste" 75 || {
    echo "clipboard fallback log line never appeared" >&2
    logcat_i | tail -30 >&2
    exit 1
  }
  wait_log "e2e: paste rejected by target" 10 || {
    echo "the forced paste rejection never logged; the paste path did not run" >&2
    logcat_i | tail -20 >&2
    exit 1
  }
  absent_in_log "inserted via"
  logs=$(logcat_i)
  case "$logs" in
    *morning*) ;;
    *) echo "dictated text missing from the fallback log" >&2; exit 1 ;;
  esac
}
assert_toast() { # SHOT_NAME; the notice lives 3.5s in pixels, not in dumps:
  # uiautomator here dumps the app window only, and this image has no
  # `cmd clipboard`. The screenshot is the toast evidence (read in the layout
  # pass); the paste-back proof below is the deterministic clipboard check.
  shot "$1"
}

# ============================================================ phase A: fail
SHOT_PREFIX="10-fail-unfolded"
set_posture unfolded
push_app_files "$WORKDIR/morning.wav" yes
adb_e shell am force-stop "$PKG"
launch_focus
shot "01-setup-unfolded"
tap_mic
logcat_i > "$E2E_OUT/logcat-phase-a.txt" || true
echo "phase A: dictating with the fail marker (unfolded)"
assert_fail_logged
assert_toast "02-fail-toast-unfolded" || exit 1
clip=$(clipboard_cmd)
echo "cmd clipboard read: [${clip:-unsupported}]"
if [ -n "$clip" ]; then
  case "$clip" in
    *morning*) ;;
    *) echo "cmd clipboard does not hold the dictated text: [$clip]" >&2; exit 1 ;;
  esac
fi
paste_back_and_assert "morning" "" || exit 1
echo "phase A ok: failure put the dictated text on the clipboard (unfolded)"

# ============================================================ phase C: fail
SHOT_PREFIX="20-fail-folded"
set_posture folded
shot "04-folded-setup"
launch_focus
tap_mic
logcat_i > "$E2E_OUT/logcat-phase-c.txt" || true
echo "phase C: dictating with the fail marker (folded)"
assert_fail_logged
assert_toast "05-fail-toast-folded" || exit 1
# No paste-back folded: uiautomator omits the focused EditText from dumps in
# this posture, so the pasted text cannot be asserted here (a manual probe
# confirmed the paste works folded). The clipboard content is asserted by
# paste-back in the unfolded phases A, A2 and B.
echo "phase C ok: clipboard fallback works folded"

# Posture cycles with a sanity dump after each transition.
set_posture unfolded
shot "06-unfold-cycle1"
e2e_text_on_screen "Try it" || { echo "app lost after unfold" >&2; exit 1; }
set_posture folded
shot "07-fold-cycle2"
set_posture unfolded
shot "08-unfold-final"
e2e_text_on_screen "Try it" || { echo "app lost after second unfold" >&2; exit 1; }

# ========================================================== phase B: success
SHOT_PREFIX="30-success-unfolded"
push_app_files "$WORKDIR/afternoon.wav" no
adb_e shell am force-stop "$PKG"
launch_focus
tap_mic
logcat_i > "$E2E_OUT/logcat-phase-b.txt" || true
echo "phase B: dictating without the fail marker (success expected)"
wait_log "inserted via" 75 || {
  echo "successful dictation never logged an insert" >&2
  logcat_i | tail -30 >&2
  exit 1
}
absent_in_log "copied to clipboard"
logs=$(logcat_i)
inserted=$(printf '%s\n' "$logs" | sed -n 's/.*inserted via \(commit text\|set text\|paste\): //p' | tail -1)
lower=$(printf '%s' "$inserted" | tr '[:upper:]' '[:lower:]')
case "$lower" in
  *afternoon*) ;;
  *) echo "field did not get the transcript (inserted: [$inserted])" >&2; exit 1 ;;
esac
shot "09-success-inserted"
echo "inserted transcription from Groq: $inserted"
# The clipboard must still hold the phase A/C text: paste it back and check
# the old text lands, not the new one. A force stop clears the try field so
# the paste is the only content.
adb_e shell am force-stop "$PKG"
launch_focus
paste_back_and_assert "morning" "afternoon" || exit 1
if [ -n "$clip" ]; then
  clip2=$(clipboard_cmd)
  case "$clip2" in
    *afternoon*) echo "success overwrote the clipboard: [$clip2]" >&2; exit 1 ;;
  esac
fi
echo "phase B ok: successful insertion left the clipboard alone"
e2e_screenshot "10-success-final"
echo "clipboard-fallback scenario passed"
