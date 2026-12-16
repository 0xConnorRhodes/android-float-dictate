#!/usr/bin/env bash
# Float Dictate haptics: activating dictation fires exactly one single
# tick, and stop-and-send fires exactly one single tick. No other
# FloatDictateHaptics lines. The emulator has no physical vibrator, so
# this asserts through the app's own logcat lines (tag
# FloatDictateHaptics, written at the moment each VibrationEffect is
# handed to the Vibrator service, same method as wear_voice 30-haptics),
# in both folded and unfolded postures, with status-bar legibility on
# the screenshots. No fixture is used: a manual second tap is the
# stop-and-send action under test.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"
PKG="${E2E_PKG:?}"

# The mic activates only with a transcription key configured (nothing is
# baked into the build any more); these scenarios activate the button but
# never need a real transcript, so a placeholder key is enough.
adb_e shell am force-stop "$PKG"
adb_e shell "run-as $PKG sh -c 'mkdir -p shared_prefs && cat > shared_prefs/settings.xml'" > /dev/null <<'XML'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="api_key">e2e-activation-key</string>
    <string name="model">whisper-large-v3-turbo</string>
    <string name="endpoint">https://api.groq.com/openai/v1/audio/transcriptions</string>
</map>
XML

adb_e shell pm grant "$PKG" android.permission.RECORD_AUDIO >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell settings put secure show_ime_with_hard_keyboard 1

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

button_rect() {
  local out
  out=$(adb_e shell dumpsys window | tr -d '\r' || true)
  printf '%s\n' "$out" | sed -nE 's/.*KeyboardDictateButton, frame=\[Rect\(([0-9]+), ([0-9]+) - ([0-9]+), ([0-9]+)\).*/\1 \2 \3 \4/p' | tail -1
}
ime_shown() {
  local out
  out=$(adb_e shell dumpsys input_method | tr -d '\r' || true)
  case "$out" in *mInputShown=true*) return 0 ;; *) return 1 ;; esac
}
haptic_count() { # LABEL
  local logs
  logs=$(adb_e logcat -d -s FloatDictateHaptics:I | tr -d '\r' || true)
  printf '%s\n' "$logs" | grep -c "FloatDictateHaptics: $1:" || true
}

run_pass() { # TAG
  local tag="$1" rect cx cy i
  enable_a11y
  adb_e logcat -c
  e2e_launch "$PKG/.MainActivity"
  e2e_wait_text "Float Dictate" 30
  # A posture change recreates the activity; dumpsys can briefly report
  # the previous posture's IME/button frames. Settle, close any stale
  # keyboard, then open it fresh for this posture.
  sleep 2
  if ime_shown; then
    e2e_tap_text "Hide keyboard" >/dev/null 2>&1 || true
    for i in $(seq 1 10); do ime_shown || break; sleep 1; done
  fi
  e2e_tap_text "Show keyboard"
  rect=""
  for i in $(seq 1 25); do
    rect=$(button_rect)
    if [ -n "$rect" ] && ime_shown; then break; fi
    sleep 1
  done
  if [ -z "$rect" ]; then echo "button did not appear ($tag)" >&2; exit 1; fi
  read -r X1 Y1 X2 Y2 <<<"$rect"
  cx=$(((X1 + X2) / 2)); cy=$(((Y1 + Y2) / 2))
  echo "button rect ($tag) $rect tap center $(((X1 + X2) / 2)),$(((Y1 + Y2) / 2))"
  # The dumpsys frame for the overlay is unreliable at the unfolded
  # size override (it reports a small frame in the middle of the
  # screen, not the button). The service's own log line is the
  # authoritative position: "button shown x=<x> y=<y> size=<n>"
  # (top-left plus size). Use the latest one.
  sleep 1
  local shown bx by bs
  shown=$(adb_e logcat -d -s KeyboardDictate:I | grep "button shown" | tail -1)
  if [ -n "$shown" ]; then
    bx=$(echo "$shown" | sed -nE 's/.*button shown x=([0-9]+) y=([0-9]+) size=([0-9]+).*/\1/p')
    by=$(echo "$shown" | sed -nE 's/.*button shown x=([0-9]+) y=([0-9]+) size=([0-9]+).*/\2/p')
    bs=$(echo "$shown" | sed -nE 's/.*button shown x=([0-9]+) y=([0-9]+) size=([0-9]+).*/\3/p')
    if [ -n "$bx" ] && [ -n "$by" ] && [ -n "$bs" ]; then
      cx=$((bx + bs / 2)); cy=$((by + bs / 2))
      echo "button log center ($tag) $cx,$cy (from: $shown)"
    fi
  fi
  e2e_screenshot "01-$tag-idle"
  e2e_assert_status_bar_legible "$E2E_OUT/01-$tag-idle.png" "$tag idle"
  # Activate: one tap, recording actually starts. A tap that never
  # reached the button (no mic-tapped log at all) is retried once with
  # a freshly read rect; a tap that did reach it is never repeated, so
  # activate still fires exactly once.
  adb_e shell input tap "$cx" "$cy"
  for i in $(seq 1 5); do [ "$(haptic_count activate)" = "1" ] && break; sleep 1; done
  if [ "$(haptic_count activate)" != "1" ]; then
    if ! adb_e logcat -d -s KeyboardDictate:I | grep -q "mic tapped"; then
      echo "activate tap missed the button ($tag); retrying at $cx,$cy"
      adb_e shell input tap "$cx" "$cy"
    fi
  fi
  for i in $(seq 1 15); do [ "$(haptic_count activate)" = "1" ] && break; sleep 1; done
  if [ "$(haptic_count activate)" != "1" ]; then
    echo "activate haptic count != 1 ($tag): $(haptic_count activate)" >&2
    adb_e logcat -d -s FloatDictateHaptics:I KeyboardDictate:I | tail -30 >&2 || true
    exit 1
  fi
  if [ "$(haptic_count stopAndSend)" != "0" ]; then echo "stop haptic fired on activate ($tag)" >&2; exit 1; fi
  e2e_screenshot "02-$tag-recording"
  e2e_assert_status_bar_legible "$E2E_OUT/02-$tag-recording.png" "$tag recording"
  sleep 1
  # Stop-and-send: second tap on the same button, at the same center
  # (the button does not move between start and stop, and a dump
  # while recording would rebind the service and cancel the take).
  adb_e shell input tap "$cx" "$cy"
  for i in $(seq 1 5); do [ "$(haptic_count stopAndSend)" = "1" ] && break; sleep 1; done
  if [ "$(haptic_count stopAndSend)" != "1" ]; then
    echo "stop tap may have missed ($tag); retrying at $cx,$cy"
    adb_e shell input tap "$cx" "$cy"
  fi
  for i in $(seq 1 15); do [ "$(haptic_count stopAndSend)" = "1" ] && break; sleep 1; done
  sleep 1
  if [ "$(haptic_count stopAndSend)" != "1" ]; then
    echo "stopAndSend haptic count != 1 ($tag): $(haptic_count stopAndSend)" >&2
    adb_e logcat -d -s FloatDictateHaptics:I KeyboardDictate:I | tail -30 >&2 || true
    exit 1
  fi
  if [ "$(haptic_count activate)" != "1" ]; then echo "extra activate haptic ($tag)" >&2; exit 1; fi
  # Waveform must be the single tick [0, 40], never a double.
  if ! adb_e logcat -d -s FloatDictateHaptics:I | grep -q "waveform=\[0, 40\]"; then
    echo "haptic waveform is not the single tick [0, 40] ($tag)" >&2; exit 1
  fi
  e2e_screenshot "03-$tag-stopped"
  echo "haptics pass ($tag): activate=1 stopAndSend=1 waveform=[0, 40]"
  # Leave the app with the keyboard hidden so the next pass's launch
  # lands on the Setup screen with Show keyboard visible (a relaunch
  # delivered to the running instance does not recreate it).
  e2e_tap_text "Hide keyboard" >/dev/null 2>&1 || true
  sleep 1
}

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
run_pass folded
adb_e shell wm size 2076x2152; adb_e shell wm density 480
run_pass unfolded
adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
echo "haptics OK: exactly one single tick on activate and one on stop-and-send, folded and unfolded"
