#!/usr/bin/env bash
# Word replacements: seeded rules visible, add a rule, edit its variants,
# delete it. Runs on the fold AVD (android-e2e float_dictate replacements
# --device-class fold): seeded screenshots + status-bar legibility in both
# postures, CRUD unfolded.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"
PKG="${E2E_PKG:?}"
adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell settings put secure show_ime_with_hard_keyboard 0
cache_has() { adb_e shell "run-as $PKG cat shared_prefs/replacements.xml" 2>/dev/null | tr -d '\r' | grep -qF -- "$1"; }
assert_cache_has() { if ! cache_has "$1"; then echo "replacements cache lacks: $1" >&2; adb_e shell "run-as $PKG cat shared_prefs/replacements.xml" >&2 || true; exit 1; fi; }
ime_up() { adb_e shell dumpsys window | tr -d '\r' | grep -qE 'type=ime .*visible=true'; }
close_ime() { local a i; for a in 1 2 3; do for i in 1 2 3 4 5 6; do if ime_up; then break; fi; sleep 1; done; if ! ime_up; then return 0; fi; adb_e shell input keyevent 4; sleep 1.5; done; if ime_up; then echo "IME refused to close" >&2; exit 1; fi; }
tap_and_type() { e2e_tap_text "$1"; sleep 0.5; adb_e shell input text "$2"; close_ime; }
replace_field() { local dels="" i; for i in $(seq 1 "$2"); do dels="$dels 67"; done; e2e_tap_text "$1"; sleep 0.5; adb_e shell input keyevent $dels; adb_e shell input text "$3"; close_ime; sleep 1; }
close_dialog_by() { local i; for i in 1 2 3; do e2e_tap_text "$1"; sleep 2; if ! e2e_text_on_screen "Replacement correct term"; then return 0; fi; done; echo "dialog did not close after $1" >&2; exit 1; }
HAS_FOLD=0; if adb_e shell cmd device_state print-state >/dev/null 2>&1; then HAS_FOLD=1; fi
fold_state() { adb_e shell cmd device_state print-state | tr -d '\r' | tail -1; }
set_posture() { [ "$HAS_FOLD" = 1 ] || return 0; local want="$1" st cur="" i sb sa; st=$(fold_state); case "$st" in 0) cur=folded;; 2) cur=unfolded;; esac; if [ "$cur" = "$want" ]; then sleep 2; return 0; fi; sb=$(adb_e shell wm size | tr -d '\r' | tail -1); [ "$want" = folded ] && adb_e emu fold || adb_e emu unfold; for i in $(seq 1 20); do st=$(fold_state); case "$st" in 0) cur=folded;; 2) cur=unfolded;; esac; [ "$cur" = "$want" ] && break; sleep 1; done; [ "$cur" = "$want" ] || { echo "posture $want failed" >&2; exit 1; }; sleep 3; sa=$(adb_e shell wm size | tr -d '\r' | tail -1); [ "$sb" != "$sa" ] || { echo "wm size unchanged across fold" >&2; exit 1; }; }
couch_cleanup() {
FORGE_ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)
python3 - "$FORGE_ROOT" <<'PY' || true
import base64, json, pathlib, subprocess, sys, urllib.request
forge = pathlib.Path(sys.argv[1])
auth = "Basic " + base64.b64encode(f"{user}:{pw}".encode()).decode()
headers = {"Authorization": auth, "User-Agent": "KeyboardDictate-e2e/1", "Content-Type": "application/json"}
base = "https://couch.example.com/float-dictate-templates/replacements"
try:
    req = urllib.request.Request(base, headers=headers)
    with urllib.request.urlopen(req, timeout=30) as r: doc = json.loads(r.read().decode())
except Exception: sys.exit(0)
doc["rules"] = [x for x in doc.get("rules",[]) if not str(x.get("correct","")).startswith("E2E")]
req = urllib.request.Request(base, data=json.dumps(doc).encode(), headers=headers, method="PUT")
with urllib.request.urlopen(req, timeout=30) as r: print("couch replacements cleaned", r.status)
PY
}
couch_cleanup
adb_e shell "run-as $PKG rm -f shared_prefs/replacements.xml" >/dev/null 2>&1 || true
adb_e shell am force-stop "$PKG"
set_posture unfolded
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Float Dictate" 30
e2e_tap_text "Proofreading"
sleep 1
e2e_scroll_to_text "Word replacements" 12
e2e_screenshot 01-unfolded
e2e_assert_status_bar_legible "$E2E_OUT/01-unfolded.png" unfolded
set_posture folded
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Float Dictate" 30
# After a posture change the pager may reset; go back to Proofreading if needed.
if ! e2e_text_on_screen "Word replacements"; then e2e_tap_text "Proofreading" || true; sleep 1; fi
e2e_scroll_to_text "Word replacements" 12
e2e_screenshot 02-folded
e2e_assert_status_bar_legible "$E2E_OUT/02-folded.png" folded
set_posture unfolded
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Float Dictate" 30
if ! e2e_text_on_screen "Word replacements"; then e2e_tap_text "Proofreading" || true; sleep 1; fi
# Add.
e2e_scroll_to_text "New replacement" 16
e2e_tap_text "New replacement"
e2e_wait_text "Replacement correct term" 10
e2e_assert_fully_visible "Save"
e2e_screenshot 03-editor-new
tap_and_type "Replacement correct term" "E2EThing"
tap_and_type "Replacement variants" "e2ethingvar"
close_dialog_by "Save"
e2e_scroll_to_text "Replacement E2EThing" 12
assert_cache_has "E2EThing"
assert_cache_has "e2ethingvar"
e2e_screenshot 04-created
# Edit variants.
e2e_tap_text "Edit replacement E2EThing"
e2e_wait_text "Replacement variants" 10
replace_field "Replacement variants" 30 "e2enewvar"
e2e_screenshot 05-edit-dialog
close_dialog_by "Save"
sleep 1
assert_cache_has "e2enewvar"
if cache_has "e2ethingvar"; then echo "old variant still in cache" >&2; exit 1; fi
e2e_screenshot 06-edited
# Delete.
e2e_scroll_to_text "Edit replacement E2EThing" 12
e2e_tap_text "Edit replacement E2EThing"
e2e_wait_text "Replacement correct term" 10
close_dialog_by "Delete"
sleep 1
if cache_has "E2EThing"; then echo "deleted rule still in cache" >&2; exit 1; fi
e2e_screenshot 07-deleted
adb_e shell am force-stop "$PKG"
couch_cleanup
echo "replacements e2e ok"
