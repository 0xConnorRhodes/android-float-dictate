#!/usr/bin/env bash
# Proofreading end-to-end: activate the Basic template in settings, dictate a
# fixture clip full of fillers, and assert the text that reached the field
# went through the proofread call (logcat "proofread ok") with the fillers
# removed. The selection syncs to CouchDB, so the scenario restores Off at
# the end; the Basic seed it leaves behind is the app's intended factory doc.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"
PKG="${E2E_PKG:?}"

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.RECORD_AUDIO
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell settings put secure show_ime_with_hard_keyboard 1
adb_e logcat -c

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
  adb_e shell dumpsys input_method | tr -d '\r' | grep -q mInputShown=true
}
button_rect() {
  adb_e shell dumpsys window | tr -d '\r' \
    | sed -nE 's/.*KeyboardDictateButton, frame=\[Rect\(([0-9]+), ([0-9]+) - ([0-9]+), ([0-9]+)\).*/\1 \2 \3 \4/p' \
    | tail -1
}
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
# Text of every EditText on screen, one per line.
field_texts() {
  e2e_dump | python3 -c '
import re, sys
for node in re.finditer(r"<node [^>]*>", sys.stdin.read()):
    tag = node.group(0)
    if "android.widget.EditText" not in tag:
        continue
    m = re.search(r"text=\"([^\"]*)\"", tag)
    if m and m.group(1):
        print(m.group(1))
'
}

# Fresh app state: settings.xml carries only the API key; the template store
# starts from its factory seed.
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
    "    <string name=\"proofread_model\">openai/gpt-oss-20b</string>\n"
    "    <string name=\"proofread_endpoint\">https://api.groq.com/openai/v1/chat/completions</string>\n"
    "</map>\n"
)
os.chmod(out / "settings.xml", 0o600)
PY

# Stale fixtures from a failed earlier run poison this one: fixtureFile()
# prefers e2e-fixture.m4a over this scenario's wav, so remove both first.
adb_e shell "run-as $PKG sh -c 'rm -f shared_prefs/templates.xml files/e2e-use-fixture files/e2e-fixture.m4a files/e2e-fixture.wav'" >/dev/null 2>&1 || true
adb_e shell am force-stop "$PKG"
adb_e push "$WORKDIR/settings.xml" /data/local/tmp/kd-settings.xml >/dev/null
adb_e shell "run-as $PKG sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/kd-settings.xml shared_prefs/settings.xml'"
adb_e shell rm -f /data/local/tmp/kd-settings.xml

e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Float Dictate" 30
enable_a11y
# The template picker lives on the Proofreading tab.
e2e_tap_text "Proofreading"
sleep 1

# Activate Basic from the factory-seeded template list.
e2e_scroll_to_text "Template Basic"
e2e_screenshot 01-proofread-card
e2e_tap_text "Template Basic"
sleep 2
assert_active "basic" "tapping the Basic row"
e2e_screenshot 02-basic-selected

# Dictation with a filler-laden clip. Skip when this machine has no Groq key.
if [ "$(cat "$WORKDIR/has_key")" != "1" ]; then
  echo "no Groq key on this machine; template selection proved, dictation skipped"
  exit 0
fi

if command -v espeak-ng >/dev/null 2>&1; then
  espeak-ng -w "$WORKDIR/e2e-fixture.wav" "um, uh, good morning, um, uh, thanks" >/dev/null 2>&1
else
  nix shell nixpkgs#espeak --command espeak -w "$WORKDIR/e2e-fixture.wav" "um, uh, good morning, um, uh, thanks" >/dev/null 2>&1
fi
if [ ! -s "$WORKDIR/e2e-fixture.wav" ]; then
  echo "could not synthesize the spoken clip" >&2
  exit 1
fi

adb_e shell am force-stop "$PKG"
adb_e push "$WORKDIR/e2e-fixture.wav" /data/local/tmp/kd-fixture.wav >/dev/null
adb_e shell "run-as $PKG sh -c 'rm -f files/e2e-fixture.m4a files/e2e-fixture.wav && mkdir -p files && cp /data/local/tmp/kd-fixture.wav files/e2e-fixture.wav && touch files/e2e-use-fixture'"
adb_e shell rm -f /data/local/tmp/kd-fixture.wav
enable_a11y
adb_e logcat -c

e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Try it" 20
e2e_scroll_to_text "Show keyboard"
e2e_tap_text "Show keyboard"
rect=""
for _ in $(seq 1 20); do
  rect=$(button_rect)
  if [ -n "$rect" ] && ime_shown; then break; fi
  sleep 1
done
if [ -z "$rect" ]; then echo "button did not appear with the keyboard" >&2; exit 1; fi
read -r X1 Y1 X2 Y2 <<<"$rect"
adb_e shell input tap $((( X1 + X2 ) / 2)) $((( Y1 + Y2 ) / 2))
e2e_screenshot 03-tapped

# uiautomator dump rebinds the service and cancels an in-flight dictation,
# so wait on logcat until insert AND proofread are both logged.
ok=0
for _ in $(seq 1 75); do
  logs=$(adb_e logcat -d -s KeyboardDictate:I | tr -d '\r' || true)
  case "$logs" in
    *"inserted via"*) case "$logs" in *"proofread ok"*) ok=1; break ;; *) ;; esac ;;
  esac
  sleep 1
done
e2e_screenshot 04-inserted
adb_e logcat -d -s KeyboardDictate:I > "$E2E_OUT/logcat.txt" || true
if [ "$ok" != 1 ]; then
  echo "proofread did not succeed before insert" >&2
  grep -E "proofread|groq|inserted" "$E2E_OUT/logcat.txt" | tail -10 >&2 || true
  exit 1
fi
if ! grep -q "groq status=200" "$E2E_OUT/logcat.txt"; then
  echo "log did not record a Groq transcription 200" >&2
  exit 1
fi

# Ground truth: what the service actually inserted (logcat). The on-screen
# dump check below is secondary - the focused TryField's cursor can starve
# uiautomator for a long while after the insert.
logs=$(adb_e logcat -d -s KeyboardDictate:I | tr -d '\r' || true)
inserted=$(printf '%s\n' "$logs" | sed -n 's/.*inserted via \(commit text\|set text\|paste\): //p' | tail -1)
lower=$(printf '%s' "$inserted" | tr '[:upper:]' '[:lower:]')
case "$lower" in
  *morning*) ;;
  *) echo "inserted text lost the transcript: [$inserted]" >&2; exit 1 ;;
esac
case "$lower" in
  *thanks*) ;;
  *) echo "inserted text lost the second phrase: [$inserted]" >&2; exit 1 ;;
esac
bad=$(printf '%s' "$lower" | grep -oE '\bum\b|\buh\b' | head -3 || true)
if [ -n "$bad" ]; then
  echo "fillers survived the proofread: $bad" >&2
  printf '%s\n' "$inserted" >&2
  exit 1
fi
echo "proofread text inserted: $inserted"
# On-screen confirmation: best-effort, the dump may lag the focused field.
if field_texts | tr '[:upper:]' '[:lower:]' | grep -q morning; then
  echo "field also shows the transcript"
else
  echo "note: field text not visible in the dump yet (see 04-inserted.png)"
fi

# Basic is the shipped default and was selected above; leave it as the
# ending state so the synced selection stays on the default.
assert_active "basic" "default ending state"
e2e_screenshot 05-basic-active
# Leave the app stopped: the page is scrolled to the proofreading card and
# the next scenario in the suite reuses the running instance, whose scroll
# helper only hunts downward.
adb_e shell am force-stop "$PKG"
