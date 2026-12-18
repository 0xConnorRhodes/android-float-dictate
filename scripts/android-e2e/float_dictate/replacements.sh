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
  fd_e2e_couch_at "$FD_E2E_BASE/$FD_E2E_DB" DELETE "" >/dev/null 2>&1 || true
  fd_e2e_couch_at "$FD_E2E_BASE/$FD_E2E_DB" PUT "" >/dev/null
}
couch_doc_has() { fd_e2e_couch GET /replacements 2>/dev/null | grep -qF -- "$1"; }
# Rewrite the replacements doc as the Couch side of an edit: read the
# current _rev first, a blind PUT 409s against the app's pushes.
couch_put_doc() { # RULES_JSON UPDATED_AT
  local rev
  rev=$(fd_e2e_couch GET /replacements 2>/dev/null | python3 -c 'import sys,json
try: print(json.load(sys.stdin)["_rev"])
except Exception: pass' | head -1)
  if [ -n "$rev" ]; then
    fd_e2e_couch PUT /replacements "{\"_rev\":\"$rev\",\"rules\":$1,\"updated_at\":\"$2\"}" >/dev/null
  else
    fd_e2e_couch PUT /replacements "{\"rules\":$1,\"updated_at\":\"$2\"}" >/dev/null
  fi
}
wait_couch_has() { local i; for i in $(seq 1 45); do couch_doc_has "$1" && return 0; sleep 2; done; echo "couch doc never gained: $1" >&2; fd_e2e_couch GET /replacements 2>/dev/null | head -c 400 >&2; echo >&2; exit 1; }
wait_couch_lacks() { local i; for i in $(seq 1 45); do couch_doc_has "$1" || return 0; sleep 2; done; echo "couch doc never lost: $1" >&2; exit 1; }
relaunch() { adb_e shell am force-stop "$PKG"; sleep 1; e2e_launch "$PKG/.MainActivity"; e2e_wait_text "Float Dictate" 30; if ! e2e_text_on_screen "Word replacements"; then e2e_tap_text "Proofreading" || true; sleep 1; fi; }
trap fd_e2e_couch_down EXIT
fd_e2e_couch_up
couch_cleanup
adb_e shell "run-as $PKG rm -f shared_prefs/replacements.xml" >/dev/null 2>&1 || true
adb_e shell "run-as $PKG rm -f shared_prefs/sync_health.xml" >/dev/null 2>&1 || true
adb_e shell am force-stop "$PKG"
set_posture unfolded
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Float Dictate" 30
fd_e2e_configure_sync "$PKG"
sleep 2
e2e_tap_text "Proofreading"
sleep 1
e2e_scroll_to_text "Word replacements" 12
# The factory list starts empty: no replacement rows are listed.
if e2e_text_on_screen "Replacement "; then echo "factory replacements list is not empty" >&2; exit 1; fi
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
# Push round trip: the created + edited rules reach the CouchDB document.
wait_couch_has "e2enewvar"
wait_couch_has "E2EThing"
# Edit in CouchDB, see it in the app: rewrite the doc with one extra rule
# and a far-future updated_at (always newer than the app's last push).
couch_put_doc '[{"id":"replacement:e2e-couch-only","correct":"CouchOnly","variants":["couchonlyvar"],"updated_at":"2099-01-01T00:00:00Z","dirty":false},{"id":"replacement:e2e-thing","correct":"E2EThing","variants":["e2enewvar"],"updated_at":"2099-01-01T00:00:00Z","dirty":false}]' "2099-01-01T00:00:00Z"
relaunch
e2e_scroll_to_text "Replacement CouchOnly" 16
e2e_wait_text "CouchOnly" 15
assert_cache_has "CouchOnly"
assert_cache_has "couchonlyvar"
e2e_screenshot 07-couch-pulled
# Delete the Couch-pulled rule in the app; the removal propagates to CouchDB.
e2e_scroll_to_text "Edit replacement CouchOnly" 12
e2e_tap_text "Edit replacement CouchOnly"
e2e_wait_text "Replacement correct term" 10
close_dialog_by "Delete"
sleep 1
if cache_has "CouchOnly"; then echo "deleted rule still in cache" >&2; exit 1; fi
wait_couch_lacks "CouchOnly"
wait_couch_has "E2EThing"
e2e_screenshot 08-deleted
# Server-side deletion propagates: doc rewritten without CouchOnly and with
# a newer timestamp; the app drops it on the next pull.
couch_put_doc '[{"id":"replacement:e2e-thing","correct":"E2EThing","variants":["e2enewvar"],"updated_at":"2099-01-01T00:00:00Z","dirty":false}]' "2099-01-02T00:00:00Z"
relaunch
e2e_scroll_to_text "Replacement E2EThing" 16
if cache_has "CouchOnly"; then echo "server-side delete did not propagate" >&2; exit 1; fi
if e2e_text_on_screen "CouchOnly"; then echo "CouchOnly still rendered after server-side delete" >&2; exit 1; fi
# Test connection (standing rule) + sync status lines with raw results.
e2e_scroll_to_text "Test connection" 20
e2e_tap_text "Test connection"
e2e_wait_text "ok: $FD_E2E_DB" 30
e2e_wait_text "Replacements: ok" 20
e2e_wait_text "Templates: ok" 10
e2e_screenshot 09-sync-ok
adb_e shell am force-stop "$PKG"
couch_cleanup
echo "replacements e2e ok"
