#!/usr/bin/env bash
# Slider writes button_size_dp, the overlay matches, that size survives a
# relaunch, a dragged button keeps its center when resized, and a never-
# dragged button stays pinned to the keyboard's top-right.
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
screen_width() {
  adb_e shell wm size | tr -d '\r' | sed -n 's/.*: \([0-9][0-9]*\)x.*/\1/p' | tail -1
}
screen_height() {
  adb_e shell wm size | tr -d '\r' | sed -n 's/.*x\([0-9][0-9]*\).*/\1/p' | tail -1
}
density() {
  adb_e shell wm density | tr -d '\r' | sed -n 's/.*: \([0-9][0-9]*\).*/\1/p' | tail -1
}
dp_to_px() {
  local dp="$1" dens
  dens=$(density)
  echo $((dp * dens / 160))
}
pref_size() {
  adb_e shell "run-as $PKG cat shared_prefs/settings.xml" 2>/dev/null | tr -d '\r' \
    | sed -n 's/.*name="button_size_dp" value="\([0-9][0-9]*\)".*/\1/p' | tail -1
}

scroll_label_on_screen() {
  local label="$1"
  local h sb y1 y2 bottom from to
  h=$(screen_height)
  for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13 14; do
    sb=$(status_bottom)
    if ime_shown; then bottom=$(ime_top); else bottom=$((h - 180)); fi
    y1=""; y2=""
    read -r _ y1 _ y2 <<< "$(e2e_node_bounds "$label" 2>/dev/null || true)" || true
    if [ -n "${y2:-}" ] && [ "$y1" -gt "${sb:-0}" ] && [ "$y2" -lt "$bottom" ]; then
      return 0
    fi
    from=$(( ${sb:-100} + 180 ))
    to=$((bottom - 100))
    if [ "$to" -le $((from + 200)) ]; then to=$((from + 500)); fi
    # Keep the swipe on the left so it does not land on the size slider.
    if [ -n "${y2:-}" ] && [ "$y2" -ge "$bottom" ]; then
      adb_e shell input swipe 80 "$to" 80 "$from" 280
    else
      adb_e shell input swipe 80 "$from" 80 "$to" 280
    fi
    sleep 0.35
  done
  echo "could not scroll $label on screen" >&2
  exit 1
}

show_keyboard() {
  # The Show/Hide controls live on the Setup tab; this scenario is on Button.
  e2e_tap_text "Setup"
  sleep 1
  scroll_label_on_screen "Show keyboard"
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
  scroll_label_on_screen "Hide keyboard"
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

assert_overlay_dp() {
  local want_dp="$1" rect="$2" x1 y1 x2 y2 w exp tol
  read -r x1 y1 x2 y2 <<< "$rect"
  w=$((x2 - x1))
  exp=$(dp_to_px "$want_dp")
  tol=12
  echo "overlay ${w}px want ${exp}px (${want_dp}dp)"
  if [ "$w" -lt $((exp - tol)) ] || [ "$w" -gt $((exp + tol)) ]; then
    echo "overlay size ${w}px is not ${want_dp} dp (${exp}±${tol}px)" >&2
    exit 1
  fi
}

swipe_slider() {
  local toward="$1" lx1 ly1 lx2 ly2 rx1 ry1 rx2 ry2 y x
  hide_keyboard
  scroll_label_on_screen "Button size"
  read -r lx1 ly1 lx2 ly2 <<< "$(e2e_node_bounds "24")"
  read -r rx1 ry1 rx2 ry2 <<< "$(e2e_node_bounds "96")"
  y=$(( ly1 - 40 ))
  if [ "$y" -le 0 ]; then y=$(( (ly1 + ly2) / 2 - 80 )); fi
  if [ "$toward" = "max" ]; then
    x=$(( (rx1 + rx2) / 2 ))
  else
    x=$(( (lx1 + lx2) / 2 ))
  fi
  echo "slider tap $x $y (labels 24=$lx1,$ly1 96=$rx1,$ry1)"
  e2e_screenshot "slider-before-${toward}"
  adb_e shell input tap "$x" "$y"
  sleep 0.6
}

wait_size_label() {
  local dp="$1" i
  for i in 1 2 3 4 5 6 7 8 9 10 11 12; do
    if e2e_text_on_screen "${dp} dp"; then return 0; fi
    sleep 0.5
  done
  echo "did not see ${dp} dp on screen" >&2
  e2e_dump | tr '>' '>\n' | grep -o 'text="[^"]*"' | head -40 >&2 || true
  exit 1
}

launch_ready() {
  # The service is only bindable after the app has run once on a fresh
  # install. Enable after that first composition, without a force-stop
  # (force-stop clears the secure setting).
  e2e_launch "$PKG/.MainActivity"
  e2e_wait_text "Float Dictate" 20
  enable_a11y
  # This scenario drives the Button tab exclusively.
  e2e_tap_text "Button"
  sleep 1
}

launch_ready
adb_e shell "run-as $PKG rm -f shared_prefs/settings.xml" >/dev/null 2>&1 || true
adb_e shell am force-stop "$PKG"
launch_ready
e2e_wait_text "Button size" 20
wait_size_label 56
e2e_screenshot 01-default-56
RECT=$(show_keyboard)
assert_overlay_dp 56 "$RECT"
e2e_screenshot 02-overlay-56
hide_keyboard

swipe_slider max
wait_size_label 96
saved=$(pref_size)
echo "pref button_size_dp=${saved:-missing}"
if [ "${saved:-}" != "96" ]; then
  echo "slider did not persist 96 (got ${saved:-empty})" >&2
  adb_e shell "run-as $PKG cat shared_prefs/settings.xml" >&2 || true
  exit 1
fi
RECT=$(show_keyboard)
assert_overlay_dp 96 "$RECT"
e2e_screenshot 03-overlay-96
hide_keyboard

adb_e shell am force-stop "$PKG"
launch_ready
e2e_wait_text "Button size" 20
wait_size_label 96
if [ "$(pref_size)" != "96" ]; then
  echo "96 dp did not survive relaunch" >&2
  exit 1
fi
RECT=$(show_keyboard)
assert_overlay_dp 96 "$RECT"
e2e_screenshot 04-after-relaunch-96

read -r X1 Y1 X2 Y2 <<< "$RECT"
CX=$(((X1 + X2) / 2))
CY=$(((Y1 + Y2) / 2))
TX=200
TY=520
adb_e logcat -c
adb_e shell "input motionevent DOWN $CX $CY && sleep 0.7 && input motionevent MOVE $TX $TY && sleep 0.3 && input motionevent UP $TX $TY"
moved=0
NRECT=""
for _ in 1 2 3 4 5 6 7 8; do
  NRECT=$(button_rect)
  if [ -n "$NRECT" ]; then
    read -r NX1 NY1 NX2 NY2 <<< "$NRECT"
    NCY=$(((NY1 + NY2) / 2))
    if [ $((NCY - CY)) -gt 120 ] || [ $((CY - NCY)) -gt 120 ] \
      || [ $((NCX - CX)) -gt 120 ] || [ $((CX - NCX)) -gt 120 ]; then
      moved=1
      break
    fi
  fi
  sleep 1
done
if [ "$moved" != 1 ]; then
  echo "drag did not move the button (from $RECT now ${NRECT:-gone})" >&2
  exit 1
fi
read -r DX1 DY1 DX2 DY2 <<< "$NRECT"
DCX=$(((DX1 + DX2) / 2))
DCY=$(((DY1 + DY2) / 2))
e2e_screenshot 05-dragged-96
hide_keyboard

swipe_slider min
wait_size_label 24
if [ "$(pref_size)" != "24" ]; then
  echo "slider did not persist 24" >&2
  exit 1
fi
RECT=$(show_keyboard)
assert_overlay_dp 24 "$RECT"
read -r X1 Y1 X2 Y2 <<< "$RECT"
NCX=$(((X1 + X2) / 2))
NCY=$(((Y1 + Y2) / 2))
echo "center before $DCX,$DCY after $NCX,$NCY"
tol=24
if [ $((NCX - DCX)) -gt $tol ] || [ $((DCX - NCX)) -gt $tol ] \
  || [ $((NCY - DCY)) -gt $tol ] || [ $((DCY - NCY)) -gt $tol ]; then
  echo "dragged button did not keep its center when resized" >&2
  exit 1
fi
e2e_screenshot 06-resized-keeps-center
hide_keyboard

adb_e shell "run-as $PKG sh -c 'if [ -f shared_prefs/settings.xml ]; then grep -v button_x_frac shared_prefs/settings.xml | grep -v button_y_frac > shared_prefs/settings.xml.tmp && mv shared_prefs/settings.xml.tmp shared_prefs/settings.xml; fi'" >/dev/null 2>&1 || true
adb_e shell am force-stop "$PKG"
launch_ready
e2e_wait_text "Button size" 20
wait_size_label 24
swipe_slider max
wait_size_label 96
RECT=$(show_keyboard)
assert_overlay_dp 96 "$RECT"
read -r X1 Y1 X2 Y2 <<< "$RECT"
SW=$(screen_width)
margin=$(dp_to_px 10)
gap=$((SW - X2))
echo "default-anchor right gap=${gap}px margin≈${margin}px"
if [ "$gap" -lt 0 ] || [ "$gap" -gt $((margin + 24)) ]; then
  echo "never-dragged 96dp button is not pinned to the IME top-right (right=$X2 screen=$SW)" >&2
  exit 1
fi
e2e_screenshot 07-default-anchor-96
echo "button-size checks passed"
