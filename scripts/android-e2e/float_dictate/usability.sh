#!/usr/bin/env bash
# Dark and light text, the title below the status bar, the API key field
# above the keyboard, and a long-press drag that survives hide/show and a
# process restart. Does not print settings.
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
# Drop a spot saved by an earlier run so this drag starts from the default anchor.
adb_e shell "run-as $PKG sh -c 'if [ -f shared_prefs/settings.xml ]; then grep -v button_x_frac shared_prefs/settings.xml | grep -v button_y_frac > shared_prefs/settings.xml.tmp && mv shared_prefs/settings.xml.tmp shared_prefs/settings.xml; fi'" >/dev/null 2>&1 || true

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

# Swipe the scrollable page until LABEL's node is fully inside the visible
# app area (below the status bar, above the keyboard or gesture bar).
scroll_label_on_screen() {
  local label="$1"
  local h sb y1 y2 bottom from to
  h=$(screen_height)
  for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13 14; do
    sb=$(status_bottom)
    if ime_shown; then bottom=$(ime_top); else bottom=$((h - 180)); fi
    y1=""; y2=""
    read -r _ y1 _ y2 <<< "$(field_bounds "$label" 2>/dev/null || true)" || true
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

# The label TextView is a few dozen pixels tall. The field is the EditText
# nearest that label. Prints "x1 y1 x2 y2". Never prints the field's text.
edit_bounds_near() {
  e2e_dump | E2E_TARGET="$1" python3 -c '
import os, re, sys
xml = sys.stdin.read()
target = os.environ["E2E_TARGET"]
label = None
edits = []
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
    if not bm:
        continue
    box = tuple(map(int, bm.groups()))
    tm = re.search(r"text=\"([^\"]*)\"", tag)
    text = tm.group(1) if tm else ""
    if text == target and label is None:
        label = box
    if "EditText" in tag:
        edits.append(box)
if label is None:
    sys.exit("label not found: " + target)
if not edits:
    sys.exit("no EditText on screen")
lx1, ly1, lx2, ly2 = label
def dist(box):
    x1, y1, x2, y2 = box
    # Prefer the field that contains the label, then the nearest one below it.
    if x1 <= lx1 and y1 <= ly1 and x2 >= lx2 and y2 >= ly2:
        return 0
    return abs(((y1 + y2) // 2) - ((ly1 + ly2) // 2)) + 1
edits.sort(key=dist)
print(*edits[0])
'
}

# Largest node whose text or content-desc contains the label. Prints "x1 y1 x2 y2".
field_bounds() {
  e2e_dump | E2E_TARGET="$1" python3 -c '
import os, re, sys
xml = sys.stdin.read()
target = os.environ["E2E_TARGET"]
best = None
best_area = -1
for node in re.finditer(r"<node [^>]*>", xml):
    tag = node.group(0)
    tm = re.search(r"text=\"([^\"]*)\"", tag)
    dm = re.search(r"content-desc=\"([^\"]*)\"", tag)
    text = tm.group(1) if tm else ""
    desc = dm.group(1) if dm else ""
    if target not in text and target not in desc:
        continue
    bm = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", tag)
    if not bm:
        continue
    x1, y1, x2, y2 = map(int, bm.groups())
    area = (x2 - x1) * (y2 - y1)
    if area > best_area:
        best_area = area
        best = (x1, y1, x2, y2)
if best is None:
    sys.exit("node not found: " + target)
print(*best)
'
}

assert_title_below_status() {
  local sb y1
  sb=$(status_bottom)
  read -r _ y1 _ _ <<< "$(e2e_node_bounds "Float Dictate")"
  echo "title top=$y1 status=$sb"
  if [ -z "$sb" ] || [ "$y1" -lt "$sb" ]; then
    echo "title is under the status bar (top=$y1 status=${sb:-missing})" >&2
    exit 1
  fi
}

# --- dark and light, phone size ---
adb_e shell cmd uimode night yes
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Float Dictate" 20
sleep 1
e2e_screenshot 01-dark
assert_title_below_status

adb_e shell cmd uimode night no
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Accessibility service" 20
sleep 1
e2e_screenshot 02-light
assert_title_below_status

# --- API key field scrolls above the keyboard ---
enable_a11y
# The API key field lives on the Dictation tab.
e2e_tap_text "Dictation"
sleep 1
# Its page handles the IME inset itself, so the focused field scrolls clear
# of the keyboard without any scrolling here. Keep the scroll hunt as a
# safety net for small screens.
e2e_scroll_to_text "Transcription API key"
e2e_tap_text "Transcription API key"
shown=0
for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15; do
  if ime_shown; then shown=1; break; fi
  sleep 1
done
if [ "$shown" != 1 ]; then
  echo "keyboard did not open for the API key field" >&2
  exit 1
fi
sleep 1
read -r FX1 FY1 FX2 FY2 <<< "$(edit_bounds_near "Transcription API key")"
ITOP=$(ime_top)
echo "api key field $FX1 $FY1 $FX2 $FY2 ime_top=$ITOP"
e2e_screenshot 03-api-key-above-keyboard
# 80px under the outline leaves the cursor handle and the field's bottom
# edge clear of the keyboard, not flush with it.
if [ "$FY2" -ge $((ITOP - 80)) ] || [ "$FY1" -lt "$(status_bottom)" ]; then
  echo "API key field is not fully above the keyboard (field $FY1-$FY2 ime $ITOP)" >&2
  exit 1
fi

# The Show/Hide keyboard controls live on the Setup tab.
e2e_tap_text "Setup"
sleep 1
scroll_label_on_screen "Hide keyboard"
e2e_tap_text "Hide keyboard"
for _ in 1 2 3 4 5 6 7 8 9 10; do
  if ! ime_shown; then break; fi
  sleep 1
done

# --- long-press drag, then hide/show, then a process restart ---
scroll_label_on_screen "Show keyboard"
e2e_tap_text "Show keyboard"
RECT=""
for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15; do
  RECT=$(button_rect)
  if [ -n "$RECT" ] && ime_shown; then break; fi
  sleep 1
done
if [ -z "$RECT" ]; then
  echo "button did not appear before the drag" >&2
  exit 1
fi
read -r X1 Y1 X2 Y2 <<< "$RECT"
CX=$(((X1 + X2) / 2))
CY=$(((Y1 + Y2) / 2))
TX=200
TY=640
adb_e logcat -c
adb_e shell "input motionevent DOWN $CX $CY && sleep 0.7 && input motionevent MOVE $TX $TY && sleep 0.3 && input motionevent UP $TX $TY"
moved=0
NRECT=""
for _ in 1 2 3 4 5 6 7 8; do
  NRECT=$(button_rect)
  if [ -n "$NRECT" ]; then
    read -r NX1 NY1 NX2 NY2 <<< "$NRECT"
    NCY=$(((NY1 + NY2) / 2))
    if [ "$NCY" -lt $((CY - 200)) ]; then moved=1; break; fi
  fi
  sleep 1
done
e2e_screenshot 04-dragged
if [ "$moved" != 1 ]; then
  echo "drag did not move the button (from $RECT now ${NRECT:-gone})" >&2
  adb_e logcat -d -s KeyboardDictate:I | tr -d '\r' | tail -20 >&2 || true
  exit 1
fi
logs=$(adb_e logcat -d -s KeyboardDictate:I | tr -d '\r' || true)
case "$logs" in
  *"recording started"*) echo "drag started a recording" >&2; exit 1 ;;
  *"button drag saved"*) ;;
  *) echo "drag was not saved" >&2; printf '%s\n' "$logs" | tail -20 >&2; exit 1 ;;
esac
read -r SX1 SY1 SX2 SY2 <<< "$NRECT"

scroll_label_on_screen "Hide keyboard"
e2e_tap_text "Hide keyboard"
for _ in 1 2 3 4 5 6 7 8 9 10; do
  if ! ime_shown && [ -z "$(button_rect)" ]; then break; fi
  sleep 1
done
if ime_shown || [ -n "$(button_rect)" ]; then
  echo "button stayed up after hide" >&2
  exit 1
fi
scroll_label_on_screen "Show keyboard"
e2e_tap_text "Show keyboard"
back=0
for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15; do
  NRECT=$(button_rect)
  if [ -n "$NRECT" ] && ime_shown; then
    read -r NX1 NY1 NX2 NY2 <<< "$NRECT"
    if [ $((NX1 - SX1)) -lt 30 ] && [ $((SX1 - NX1)) -lt 30 ] \
      && [ $((NY1 - SY1)) -lt 30 ] && [ $((SY1 - NY1)) -lt 30 ]; then
      back=1
      break
    fi
  fi
  sleep 1
done
e2e_screenshot 05-shown-again
if [ "$back" != 1 ]; then
  echo "button did not return to the dragged spot (saved $SX1,$SY1 now ${NRECT:-gone})" >&2
  exit 1
fi

adb_e shell am force-stop "$PKG"
enable_a11y
adb_e logcat -c
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Show keyboard" 20
scroll_label_on_screen "Show keyboard"
e2e_tap_text "Show keyboard"
back=0
for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do
  NRECT=$(button_rect)
  if [ -n "$NRECT" ] && ime_shown; then
    read -r NX1 NY1 NX2 NY2 <<< "$NRECT"
    if [ $((NX1 - SX1)) -lt 40 ] && [ $((SX1 - NX1)) -lt 40 ] \
      && [ $((NY1 - SY1)) -lt 40 ] && [ $((SY1 - NY1)) -lt 40 ]; then
      back=1
      break
    fi
  fi
  sleep 1
done
e2e_screenshot 06-after-restart
if [ "$back" != 1 ]; then
  echo "dragged spot did not survive restart (saved $SX1,$SY1 now ${NRECT:-gone})" >&2
  adb_e logcat -d -s KeyboardDictate:I | tr -d '\r' | tail -20 >&2 || true
  exit 1
fi

# Unfolded width: title still clears the status bar, and the page is readable.
adb_e shell wm size 2076x2152
adb_e shell wm density 480
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Float Dictate" 20
sleep 1
e2e_screenshot 07-unfolded
assert_title_below_status
adb_e shell wm size reset
adb_e shell wm density reset
echo "usability checks passed"
