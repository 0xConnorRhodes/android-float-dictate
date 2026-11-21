#!/usr/bin/env bash
# Wrong-field insertion repro: dictation must land in the field that holds
# the input focus (the Body of a Gmail-compose-like stack), never in some
# other editable field on screen (the recorded failure: dictated text
# appended to the Subject while the cursor sat in the Body).
#
# Harness (debug-only MultiFieldActivity, mirrors From/To/Subject/Body):
#   a; control: all four rows are plain EditTexts; the focused Body must
#       receive the dictation (proves focus targeting on a11y-editable
#       fields).
#   b; opaque body: From/To are inert labels, Subject is the only editable
#       field above a focused rich-text-style editor that is invisible to
#       accessibility (not editable, no text actions). The dictation must
#       NOT spill into the Subject; with no reachable target the text goes
#       to the clipboard fallback (the recorded Gmail failure shape -
#       before the fix the Subject got the text).
#   c; focused editor container hosting the IME connection itself with an
#       editable field inside; the dictation must land in that field.
#
# Every leg runs unfolded AND folded on the fold AVD, with screenshots and
# the standard status-bar legibility check in both postures.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"
PKG="${E2E_PKG:?}"

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.RECORD_AUDIO
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell settings put secure show_ime_with_hard_keyboard 1
# A running app process caches shared_prefs from before the seeding below
# (the service binds at enable time), so restart it cold first. The a11y
# setting is re-applied by enable_a11y afterwards.
adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true


# ---------------------------------------------------------------- helpers
logcat_i() {
  adb_e logcat -d -s KeyboardDictate:I Harness:I | tr -d '\r' || true
}
save_log() { # NAME; full service + device log into the artifacts
  logcat_i >"$E2E_OUT/$1.log" || true
  adb_e logcat -d -v time >"$E2E_OUT/$1-full.log" || true
}
wait_log() { # EREGEX [TIMEOUT_S]; poll logcat until the pattern shows
  local pat="$1" timeout="${2:-75}" i logs
  for i in $(seq 1 $((timeout * 2))); do
    logs=$(logcat_i)
    if printf '%s' "$logs" | grep -qE "$pat"; then return 0; fi
    sleep 0.5
  done
  echo "log never contained [$pat]" >&2
  return 1
}
ime_shown() {
  local out
  out=$(adb_e shell dumpsys input_method | tr -d '\r' || true)
  case "$out" in
    *mInputShown=true*) return 0 ;;
    *) return 1 ;;
  esac
}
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
  echo "no Groq key on this machine; the repro needs a real transcript" >&2
  exit 1
fi
SPOKEN="This is my dictated message where the cursor is in the body of the email."
MARKER="dictated message"
if command -v espeak-ng >/dev/null 2>&1; then
  espeak-ng -w "$WORKDIR/repro.wav" "$SPOKEN" >/dev/null 2>&1
elif command -v espeak >/dev/null 2>&1; then
  espeak -w "$WORKDIR/repro.wav" "$SPOKEN" >/dev/null 2>&1
else
  nix shell nixpkgs#espeak --command espeak -w "$WORKDIR/repro.wav" "$SPOKEN" >/dev/null 2>&1
fi
[ -s "$WORKDIR/repro.wav" ] || { echo "could not synthesize the spoken clip" >&2; exit 1; }
adb_e push "$WORKDIR/settings.xml" /data/local/tmp/kd-settings.xml >/dev/null
adb_e push "$WORKDIR/repro.wav" /data/local/tmp/kd-fixture.wav >/dev/null
adb_e shell "run-as $PKG sh -c 'mkdir -p shared_prefs files && rm -f files/e2e-fixture.m4a && cp /data/local/tmp/kd-settings.xml shared_prefs/settings.xml && cp /data/local/tmp/kd-fixture.wav files/e2e-fixture.wav && touch files/e2e-use-fixture'" >/dev/null
adb_e shell rm -f /data/local/tmp/kd-settings.xml /data/local/tmp/kd-fixture.wav

enable_a11y() {
  local comp="$PKG/$PKG.DictateAccessibilityService"
  local cur next i
  # On a freshly booted AVD the settings-put does not always reach the
  # bound service: AccessibilityManagerService can process it before the
  # user-unlock pass and then never binds. Verify the BIND (service
  # connected in logcat), not just the setting, and toggle to re-trigger.
  for i in 1 2 3 4 5 6 7 8; do
    cur=$(adb_e shell settings get secure enabled_accessibility_services | tr -d '\r')
    if [ -z "$cur" ] || [ "$cur" = "null" ] || [ "$cur" = "none" ]; then
      next="$comp"
    else
      case "$cur" in
        *"$comp"*) next="$cur" ;;
        *) next="$cur:$comp" ;;
      esac
    fi
    adb_e logcat -c
    adb_e shell settings put secure enabled_accessibility_services "$next"
    adb_e shell settings put secure accessibility_enabled 1
    sleep 2
    if adb_e logcat -d -s KeyboardDictate:I 2>/dev/null | tr -d '\r' | grep -q 'service connected'; then
      return 0
    fi
    # Toggle off and back on to re-trigger the bind.
    adb_e shell settings put secure enabled_accessibility_services none
    sleep 1
  done
  echo "accessibility service never bound (setting: $cur)" >&2
  exit 1
}
enable_a11y
# ---------------------------------------------------------------- posture
if ! adb_e shell cmd device_state print-state >/dev/null 2>&1; then
  echo "this AVD has no device-state service (not a foldable profile)" >&2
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

# ---------------------------------------------------------------- legs
leg() { # VARIANT POSTURE
  local variant="$1" posture="$2"
  echo "== leg $variant $posture"
  adb_e logcat -c
  # The harness focuses the Body and raises the IME itself; no injected
  # tap and no uiautomator dump anywhere in the leg: a dump rebinds the
  # accessibility service under test mid-leg and can leave the fresh-boot
  # mic overlay dead (runs on this rig died exactly there).
  adb_e shell am start -f 0x10008000 \
    -n "$PKG/$PKG.MultiFieldActivity" --es variant "$variant" >/dev/null
  if ! wait_log "ready variant=$variant" 30; then
    save_log "fail-$variant-$posture-no-launch"
    e2e_screenshot "fail-$variant-$posture-no-launch"
    echo "harness never reported ready ($variant $posture)" >&2
    return 1
  fi

  if ! wait_mic_button 30; then
    save_log "fail-$variant-$posture-no-mic"
    e2e_screenshot "fail-$variant-$posture-no-mic"
    echo "mic button did not appear over the harness body ($variant $posture)" >&2
    return 1
  fi
  sleep 2
  e2e_screenshot "$variant-$posture-recording"
  e2e_assert_status_bar_legible "$E2E_OUT/$variant-$posture-recording.png" "$variant-$posture-recording"

  tap_mic
  # The fixture auto-stops after 1s; then Groq, then insertion.
  if ! wait_log 'inserted via|copied to clipboard for manual paste' 90; then
    save_log "$variant-$posture-no-insert"
    e2e_screenshot "fail-$variant-$posture-no-insert"
    return 1
  fi
  save_log "$variant-$posture"
  e2e_screenshot "$variant-$posture-after"
  e2e_assert_status_bar_legible "$E2E_OUT/$variant-$posture-after.png" "$variant-$posture-after"
  sleep 1

  # Field readout over logcat (no uiautomator dumps; see above).
  adb_e shell am broadcast -a "$PKG.LOG_FIELDS" >/dev/null
  if ! wait_log 'fields variant=' 15; then
    echo "harness never reported fields ($variant $posture)" >&2
    return 1
  fi
  local fields_line
  fields_line=$(logcat_i | grep -E 'fields variant=' | tail -1)
  save_log "$variant-$posture-fields"

  local subject_body_err=0
  case "$variant" in
    a)
      printf '%s' "$fields_line" | grep -qE 'subject=\[Re: DHL eCommerce Tracking Status Update\]' || {
        echo "BUG: subject changed ($variant $posture): $fields_line" >&2
        subject_body_err=1
      }
      printf '%s' "$fields_line" | grep -qE "body=\[.*$MARKER" || {
        echo "BUG: dictation never reached the focused BODY ($variant $posture): $fields_line" >&2
        subject_body_err=1
      }
      ;;
    b)
      printf '%s' "$fields_line" | grep -qE 'subject=\[Re: DHL eCommerce Tracking Status Update\]' || {
        echo "BUG: dictation landed in the SUBJECT ($variant $posture): $fields_line" >&2
        subject_body_err=1
      }
      printf '%s' "$fields_line" | grep -qE "body=\[\]" || {
        echo "BUG: opaque body received text somehow ($variant $posture): $fields_line" >&2
        subject_body_err=1
      }
      wait_log 'copied to clipboard for manual paste' 10 || {
        echo "BUG: unreachable target did not fall back to the clipboard ($variant $posture)" >&2
        subject_body_err=1
      }
      ;;
    c)
      printf '%s' "$fields_line" | grep -qE 'subject=\[Re: DHL eCommerce Tracking Status Update\]' || {
        echo "BUG: dictation landed in the SUBJECT ($variant $posture): $fields_line" >&2
        subject_body_err=1
      }
      printf '%s' "$fields_line" | grep -qE "body=\[.*$MARKER" || {
        echo "BUG: dictation never reached the editable body wrapper ($variant $posture): $fields_line" >&2
        subject_body_err=1
      }
      ;;
  esac
  if [ "$subject_body_err" = 0 ]; then echo "leg $variant $posture OK"; fi
  return "$subject_body_err"
}

FAILED=0
for posture in unfolded folded; do
  set_posture "$posture"
  for variant in a b c; do
    leg "$variant" "$posture" || FAILED=1
  done
done
save_log "final"
set_posture unfolded
[ "$FAILED" = 0 ] || {
  echo "WRONG-FIELD: at least one leg failed" >&2
  exit 1
}
echo "WRONG-FIELD: all legs passed"
