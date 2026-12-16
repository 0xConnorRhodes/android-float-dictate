#!/usr/bin/env bash
# Appearance: preset background and icon colors plus the transparency
# slider write their prefs, the live overlay picks the colors up, the
# choices survive a relaunch, and the custom color dialog opens and
# cancels without touching the saved color.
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

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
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
status_bottom() {
  local out
  out=$(adb_e shell dumpsys window | tr -d '\r' || true)
  printf '%s\n' "$out" | sed -nE \
    -e 's/.*type=statusBars frame=\[0,0\]\[[0-9]+,([0-9]+)\].*/\1/p' \
    -e 's/.*StatusBar, frame=\[Rect\(0, 0 - [0-9]+, ([0-9]+)\).*/\1/p' | head -1
}
ime_top() {
  local out
  out=$(adb_e shell dumpsys window | tr -d '\r' || true)
  printf '%s\n' "$out" | python3 -c '
import re, sys
text = sys.stdin.read()
m = re.search(r"type=ime frame=\[(\d+),(\d+)\]\[(\d+),(\d+)\][^\n]*visible=true", text)
if not m:
    m = re.search(r"type=ime[^\n]*visibleFrame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]", text)
if not m:
    sys.exit(1)
print(m.group(2))
'
}
screen_height() {
  adb_e shell wm size | tr -d '\r' | sed -n 's/.*x\([0-9][0-9]*\).*/\1/p' | tail -1
}
pref_int() {
  adb_e shell "run-as $PKG cat shared_prefs/settings.xml" 2>/dev/null | tr -d '\r' \
    | sed -n "s/.*name=\"$1\" value=\"\(-\?[0-9][0-9]*\)\".*/\1/p" | tail -1
}
argb_int() { # RRGGBB -> signed ARGB int with FF alpha
  python3 -c "v = 0xFF000000 + 0x$1; print(v - 2**32 if v >= 2**31 else v)"
}

scroll_label_on_screen() {
  local label="$1"
  local h sb y1 y2 bottom i sx sy ey
  h=$(screen_height)
  # Swipe start points cycle so a start that lands on a slider (which can
  # claim the gesture) does not stall the hunt; the appearance card is
  # tall enough that its sliders sit under the old fixed start point.
  local starts=("540 1750" "120 1200" "860 1500" "540 1000" "120 1900" "860 900")
  for i in $(seq 1 24); do
    sb=$(status_bottom)
    if ime_shown; then bottom=$(ime_top); else bottom=$((h - 180)); fi
    y1=""; y2=""
    read -r _ y1 _ y2 <<< "$(e2e_node_bounds "$label" 2>/dev/null || true)" || true
    if [ -n "${y2:-}" ] && [ "$y1" -gt "${sb:-0}" ] && [ "$y2" -lt "$bottom" ]; then
      return 0
    fi
    read -r sx sy <<< "${starts[$(( (i - 1) % ${#starts[@]} ))]}"
    ey=$(( sy - 800 ))
    if [ "$ey" -lt 200 ]; then ey=200; fi
    # Every label this scenario hunts lives below the fold. A label whose
    # bounds are above the visible area needs a downward swipe; anything
    # else (below the fold, or not in the dump at all until scrolled near)
    # needs the content pushed up.
    if [ -n "${y2:-}" ] && [ "$y2" -le "${sb:-0}" ]; then
      adb_e shell input swipe "$sx" "$ey" "$sx" "$sy" 300
    else
      adb_e shell input swipe "$sx" "$sy" "$sx" "$ey" 300
    fi
    sleep 0.35
  done
  echo "could not scroll $label on screen" >&2
  exit 1
}

# The Show/Hide keyboard buttons live near the top of the screen, far
# above where the appearance steps end up scrolled; hunt upward for them.
scroll_up_to() {
  local label="$1"
  local i sx sy ey y1 y2
  local starts=("540 700" "120 650" "860 750" "540 900")
  for i in $(seq 1 20); do
    y1=""; y2=""
    read -r _ y1 _ y2 <<< "$(e2e_node_bounds "$label" 2>/dev/null || true)" || true
    if [ -n "${y2:-}" ] && [ "$y1" -gt 120 ] && [ "$y2" -lt 2200 ]; then
      return 0
    fi
    read -r sx sy <<< "${starts[$(( (i - 1) % ${#starts[@]} ))]}"
    ey=$(( sy + 800 ))
    if [ "$ey" -gt 2200 ]; then ey=2200; fi
    adb_e shell input swipe "$sx" "$sy" "$sx" "$ey" 300
    sleep 0.35
  done
  echo "could not scroll up to $label" >&2
  exit 1
}

show_keyboard() {
  # The Show/Hide controls live on the Setup tab; this scenario is on Button.
  e2e_tap_text "Setup"
  sleep 1
  scroll_up_to "Show keyboard"
  e2e_tap_text "Show keyboard"
  local rect="" i
  for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15; do
    rect=$(button_rect)
    if [ -n "$rect" ] && ime_shown; then
      printf '%s\n' "$rect"
      return 0
    fi
    sleep 1
  done
  echo "button did not appear with the keyboard" >&2
  exit 1
}

hide_keyboard() {
  e2e_tap_text "Setup"
  sleep 1
  scroll_up_to "Hide keyboard"
  e2e_tap_text "Hide keyboard"
  local i
  for i in 1 2 3 4 5 6 7 8 9 10; do
    if ! ime_shown && [ -z "$(button_rect)" ]; then
      # Every step after a hide continues on the Button tab.
      e2e_tap_text "Button"
      sleep 1
      return 0
    fi
    sleep 1
  done
}
launch_ready() {
  e2e_launch "$PKG/.MainActivity"
  e2e_wait_text "Float Dictate" 20
  enable_a11y
  # This scenario drives the Button tab exclusively.
  e2e_tap_text "Button"
  sleep 1
}

assert_pref() { # KEY EXPECTED LABEL
  local got
  got=$(pref_int "$1")
  echo "pref $1=${got:-missing} want $2"
  if [ "${got:-}" != "$2" ]; then
    echo "pref $1 is ${got:-missing}, want $2 ($3)" >&2
    adb_e shell "run-as $PKG cat shared_prefs/settings.xml" >&2 || true
    exit 1
  fi
}

launch_ready
adb_e shell "run-as $PKG rm -f shared_prefs/settings.xml" >/dev/null 2>&1 || true
adb_e shell am force-stop "$PKG"
launch_ready
e2e_wait_text "Button appearance" 20
e2e_screenshot 01-appearance-default

# Background: pick the red preset swatch.
scroll_label_on_screen "Background color"
e2e_tap_text "Background color #C62828"
sleep 0.5
assert_pref button_bg_color "$(argb_int C62828)" "red background preset"
e2e_screenshot 02-background-red

# Icon: pick the black preset swatch.
scroll_label_on_screen "Icon color"
e2e_tap_text "Icon color #000000"
sleep 0.5
assert_pref button_fg_color "$(argb_int 000000)" "black icon preset"

# Transparency: set the slider to its minimum. Single gestures at the
# track ends intermittently landed without registering in this rig, so
# settle after scrolling, re-read the slider's bounds fresh each try
# (they shift while the scroll settles), and alternate a tap near the
# left end with a drag from mid-track, verifying the pref after each.
scroll_label_on_screen "Transparency"
sleep 1
for _try in 1 2 3 4 5; do
  read -r SX1 SY1 SX2 SY2 <<< "$(e2e_node_bounds "Button transparency")"
  TY=$(( (SY1 + SY2) / 2 ))
  echo "opacity try $_try: slider bounds $SX1,$SY1 $SX2,$SY2"
  if [ $(( _try % 2 )) -eq 1 ]; then
    adb_e shell input tap $(( SX1 + 30 )) "$TY"
  else
    adb_e shell input swipe $(( (SX1 + SX2) / 2 )) "$TY" $(( SX1 + 30 )) "$TY" 450
  fi
  sleep 1
  if [ "$(pref_int button_opacity)" = "20" ]; then break; fi
done
e2e_wait_text "20%" 10
assert_pref button_opacity 20 "transparency minimum"
e2e_screenshot 03-opacity-20

# The live overlay takes the new look: it still appears with the keyboard.
RECT=$(show_keyboard)
echo "overlay rect with custom look: $RECT"
e2e_screenshot 04-overlay-custom
hide_keyboard

# Custom color dialog opens and cancels without changing the saved color.
scroll_label_on_screen "Icon color"
e2e_tap_text "Custom icon"
e2e_wait_text "Custom Red value" 10
e2e_screenshot 05-custom-dialog
e2e_tap_text "Cancel"
sleep 0.5
assert_pref button_fg_color "$(argb_int 000000)" "cancel kept the icon color"

# Everything survives a relaunch.
adb_e shell am force-stop "$PKG"
launch_ready
e2e_wait_text "Button appearance" 20
assert_pref button_bg_color "$(argb_int C62828)" "background after relaunch"
assert_pref button_fg_color "$(argb_int 000000)" "icon after relaunch"
assert_pref button_opacity 20 "opacity after relaunch"
scroll_label_on_screen "Transparency"
e2e_wait_text "20%" 10
e2e_screenshot 06-after-relaunch
echo "appearance checks passed"
