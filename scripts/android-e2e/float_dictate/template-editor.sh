#!/usr/bin/env bash
# Template editor: create a template, rename it, duplicate it, delete the
# copy, select it, and assert persistence in the local cache and (best
# effort) CouchDB. Restores Off and removes its CouchDB docs at the end.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"
PKG="${E2E_PKG:?}"

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
# This scenario types into fields but never needs the soft keyboard, and the
# per-app AVD persists show_ime_with_hard_keyboard=1 from keyboard-button.sh.
# With a hard keyboard configured and this setting 0, focusing a field does
# not raise the IME at all - which removes the whole stolen-tap class: the
# IME here could raise SECONDS after a field tap, re-layout the dialog, and
# redirect the next tap into a Gboard key.
adb_e shell settings put secure show_ime_with_hard_keyboard 0

active_id() {
  adb_e shell "run-as $PKG cat shared_prefs/templates.xml" 2>/dev/null | tr -d '\r' \
    | sed -n 's/.*<string name="active_id">\([^<]*\)<\/string>.*/\1/p' | tail -1
}
assert_active() { # EXPECTED LABEL
  local got
  got=$(active_id)
  echo "active_id=${got:-missing} want $1"
  if [ "${got:-}" != "$1" ]; then
    echo "active template is ${got:-missing}, want $1 ($2)" >&2
    adb_e shell "run-as $PKG cat shared_prefs/templates.xml" >&2 || true
    exit 1
  fi
}
cache_has() { # SUBSTRING
  adb_e shell "run-as $PKG cat shared_prefs/templates.xml" 2>/dev/null | tr -d '\r' | grep -qF -- "$1"
}
assert_cache_has() {
  if ! cache_has "$1"; then
    echo "template cache does not contain: $1" >&2
    adb_e shell "run-as $PKG cat shared_prefs/templates.xml" >&2 || true
    exit 1
  fi
}
# Close the IME if it is up. Ground truth is the ime INSET in dumpsys
# window (type=ime ... visible=true); mInputShown in dumpsys input_method
# lags and flaps during the raise animation, so a check based on it skips
# the BACK and leaves the keyboard covering the dialog, where it eats the
# next tap (it typed "o" into a field once) and keeps uiautomator from
# idling. A BACK with no IME up would dismiss the dialog instead, so poll
# before each BACK, verify it actually closed, and fail loudly otherwise.
ime_up() {
  adb_e shell dumpsys window | tr -d '\r' | grep -qE 'type=ime .*visible=true'
}
close_ime() {
  local attempt i
  for attempt in 1 2 3; do
    for i in 1 2 3 4 5 6; do
      if ime_up; then break; fi
      sleep 1
    done
    if ! ime_up; then return 0; fi
    adb_e shell input keyevent 4
    sleep 1.5
  done
  if ime_up; then
    echo "IME refused to close" >&2
    exit 1
  fi
}
# Focus a field by content-desc, type into it, THEN close the IME. Typing
# via `input text` injects events into the focused field and never needs the
# IME, and on this emulator the IME can raise SECONDS after the tap (slow
# a11y/network churn delays the showSoftInput request); so closing before
# typing raced the raise, left the keyboard up, and the next tap (Save) hit
# a Gboard key instead of the button. close_ime's poll-verify loop after
# typing catches even a late raise.
tap_and_type() { # DESC TEXT
  e2e_tap_text "$1"
  sleep 0.5
  adb_e shell input text "$2"
  close_ime
}
# Type TEXT over whatever DESC holds: focus, clear with DELs, retype, close
# the IME (it may have raised late), and verify the text landed.
replace_field() { # DESC LENGTH TEXT
  local dels="" i
  for i in $(seq 1 "$2"); do dels="$dels 67"; done
  e2e_tap_text "$1"
  sleep 0.5
  adb_e shell input keyevent $dels
  adb_e shell input text "$3"
  close_ime
  sleep 1
  local want="${3//%s/ }"   # input text's %s is a space
  if ! e2e_text_on_screen "$want"; then
    echo "typed text did not land in the field: $want" >&2
    e2e_dump | grep -o 'text="[^"]*"' | head >&2 || true
    exit 1
  fi
}
# Tap an editor-dialog button and wait for the dialog to actually close.
# A tap stolen by a late-raising IME leaves the dialog open; retry twice
# before failing loudly. "Template name" only exists while the dialog is up.
close_dialog_by() { # BUTTON_TEXT
  local i
  for i in 1 2 3; do
    e2e_tap_text "$1"
    sleep 2
    if ! e2e_text_on_screen "Template name"; then return 0; fi
  done
  echo "dialog did not close after tapping $1" >&2
  exit 1
}

adb_e shell "run-as $PKG rm -f shared_prefs/templates.xml" >/dev/null 2>&1 || true
adb_e shell am force-stop "$PKG"

# Failed earlier runs may have left E2E* docs in CouchDB; the app would pull
# them back into the fresh cache and the assertions would count phantoms.
couch_cleanup() {
FORGE_ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)
python3 - "$FORGE_ROOT" <<'PY' || true
import base64, json, pathlib, subprocess, sys, urllib.request
forge = pathlib.Path(sys.argv[1])
password = subprocess.check_output(
    text=True, stderr=subprocess.DEVNULL,
).strip()
# Cloudflare bans the default python UA (error 1010); send the app's own.
auth = "Basic " + base64.b64encode(f"{user}:{password}".encode()).decode()
headers = {"Authorization": auth, "User-Agent": "KeyboardDictate-e2e/1"}
base = "https://couch.example.com/float-dictate-templates"

def req(path, method="GET"):
    r = urllib.request.Request(base + path, method=method, headers=headers)
    with urllib.request.urlopen(r, timeout=30) as resp:
        return json.loads(resp.read().decode())

rows = req("/_all_docs?include_docs=true").get("rows", [])
for row in rows:
    doc = row.get("doc") or {}
    if doc.get("name", "").startswith("E2E"):
        req(f"/{row['id']}?rev={row['value']['rev']}", method="DELETE")
        print(f"removed e2e doc {row['id']}")
PY
}
couch_cleanup

e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Float Dictate" 30
# The template editor lives on the Proofreading tab.
e2e_tap_text "Proofreading"
sleep 1

# Create.
e2e_scroll_to_text "New template"
e2e_screenshot 01-card
e2e_tap_text "New template"
e2e_wait_text "Template name" 10
# Overlay reachability (lib.sh): Save is the dialog's primary action and
# must be fully on screen with no scrolling before any typing.
e2e_assert_fully_visible "Save"
e2e_screenshot 02-editor-new
tap_and_type "Template name" "E2E%sTemp"
tap_and_type "Template prompt" "Fix%sup%se2e%stext."
e2e_screenshot 03-editor-filled
close_dialog_by "Save"
e2e_scroll_to_text "E2E Temp" 8
assert_cache_has "E2E Temp"
e2e_screenshot 04-created

# Rename.
e2e_tap_text "Edit E2E Temp"
e2e_wait_text "Template name" 10
replace_field "Template name" 12 "E2E%sRenamed"
e2e_screenshot 05-renamed-dialog
close_dialog_by "Save"
e2e_scroll_to_text "E2E Renamed" 8
assert_cache_has "E2E Renamed"
e2e_screenshot 06-renamed

# Duplicate, then delete the copy.
e2e_tap_text "Edit E2E Renamed"
e2e_wait_text "Duplicate" 10
e2e_screenshot 07-duplicate-dialog
close_dialog_by "Duplicate"
e2e_scroll_to_text "E2E Renamed copy" 8
assert_cache_has "E2E Renamed copy"
e2e_screenshot 08-duplicated
e2e_tap_text "Edit E2E Renamed copy"
e2e_wait_text "Template name" 10
close_dialog_by "Delete"
sleep 1
# Assert the copy is gone: scroll to the card's bottom (the endpoint label
# is the last exact-text node above the closing note; one extra swipe pins
# the column at max scroll) and check the dump. e2e_node_bounds matches
# exact node text only, so the long note sentence itself is not a usable
# scroll target.
e2e_scroll_to_text "Proofread endpoint" 8
adb_e shell input swipe 540 1800 540 500 400
sleep 1
if e2e_text_on_screen "E2E Renamed copy"; then
  echo "deleted template copy still on screen" >&2
  exit 1
fi
if cache_has "E2E Renamed copy"; then
  echo "deleted template copy still in the cache" >&2
  exit 1
fi
e2e_screenshot 09-after-delete

# Select the renamed template, then restore the shipped default (Basic).
e2e_scroll_to_text "Template E2E Renamed"
e2e_tap_text "Template E2E Renamed"
sleep 2
got=$(active_id)
case "$got" in
  template:*) echo "selected $got" ;;
  *) echo "active template is ${got:-missing}, want a template:<id> (selecting E2E Renamed)" >&2; exit 1 ;;
esac
e2e_screenshot 09-selected
e2e_scroll_to_text "Template Basic"
e2e_tap_text "Template Basic"
sleep 2
assert_active "basic" "restoring the default"
e2e_screenshot 10-basic-restored
# Leave the app stopped: the page is scrolled to the proofreading card and
# the next scenario in the suite reuses the running instance, whose scroll
# helper only hunts downward.
adb_e shell am force-stop "$PKG"

# Best-effort: remove this scenario's docs from CouchDB so the synced
# library does not accumulate test templates on other phones.
couch_cleanup
