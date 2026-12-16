#!/usr/bin/env bash
# Tabs: the settings screen is a fixed header plus a four-tab pager. Asserts
# each tab's sections, that a swipe moves the pager, and that tapping a tab
# label jumps to it. Swiping pages also proves offscreen pages leave the
# dump (only the visible page's fields are on screen).
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"
PKG="${E2E_PKG:?}"

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
# Fresh AVDs start with no runtime grants; the header shows the mic state,
# so grant up front (same as keyboard-button.sh).
adb_e shell pm grant "$PKG" android.permission.RECORD_AUDIO >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Float Dictate" 30
sleep 2

# Default tab: Setup. Header + page content.
e2e_assert_text "Accessibility service"
e2e_assert_text "Microphone allowed"
e2e_assert_text "Try it"
e2e_assert_text "Show keyboard"
e2e_assert_text "Open accessibility settings"
e2e_screenshot 01-setup-tab

# Pager swipes scale to the display: fixed fold-width coordinates go
# off-screen when folded (cover is 1080px) and the system reads the
# off-screen gesture as back, finishing the activity.
size=$(adb_e shell wm size | tr -d '\r' | tail -1)
W=$(printf '%s' "$size" | sed -nE 's/^[^0-9]*([0-9]+)x.*/\1/p')
W=${W:-1080}
SX1=$(( W * 4 / 5 ))
SX2=$(( W / 5 ))

# Tab tap: Dictation.
e2e_tap_text "Dictation"
e2e_wait_text "Transcription API key" 10
e2e_assert_text "Model"
e2e_assert_text "Transcription endpoint"
# Offscreen pager pages are not composed: Setup-only content must be gone.
if e2e_text_on_screen "Open accessibility settings"; then
  echo "Setup content still visible after switching to Dictation" >&2
  exit 1
fi
e2e_screenshot 02-dictation-tab

# Swipe left twice: Dictation -> Proofreading -> Button.
adb_e shell input swipe $SX1 1200 $SX2 1200 250
e2e_wait_text "New template" 15
e2e_assert_text "Proofread model"
e2e_assert_text "Proofread endpoint"
if e2e_text_on_screen "Transcription API key"; then
  echo "Dictation content still visible after swiping to Proofreading" >&2
  exit 1
fi
e2e_screenshot 03-proofreading-tab

adb_e shell input swipe $SX1 1200 $SX2 1200 250
e2e_wait_text "Button appearance" 20
e2e_assert_text "Button size"
e2e_assert_text "Transparency"
e2e_screenshot 04-button-tab

# Swipe right: back to Proofreading. Higher up the page - a swipe across
# the Button tab's sliders gets claimed by the slider instead of the pager.
adb_e shell input swipe $SX2 650 $SX1 650 250
e2e_wait_text "New template" 20

# Tab label jump: straight back to Setup.
e2e_tap_text "Setup"
e2e_wait_text "Try it" 10
e2e_assert_text "Show keyboard"
if e2e_text_on_screen "Transcription API key"; then
  echo "Dictation content visible after jumping back to Setup" >&2
  exit 1
fi
e2e_screenshot 05-back-to-setup

echo "tabs scenario passed"
