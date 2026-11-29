#!/bin/bash
# Emulator smoke test: install the APK, connect to a local Mumble server, report crashes.
set -u
APK=$(find apk -name '*.apk' | head -1)
PKG=me.radiomesh.mumla
OUT=smoke-out
mkdir -p "$OUT"
echo "APK: $APK"
adb install -r -g "$APK" || exit 1
adb shell pm grant $PKG android.permission.RECORD_AUDIO 2>/dev/null
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null
adb logcat -c

tap_text() {
  # Tap the first UI element whose text/content-desc matches one of the given labels.
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb pull /sdcard/ui.xml "$OUT/ui.xml" >/dev/null 2>&1 || return 1
  python3 - "$OUT/ui.xml" "$@" <<'PY'
import sys, re, subprocess, xml.etree.ElementTree as ET
labels=[l.lower() for l in sys.argv[2:]]
try: root=ET.parse(sys.argv[1]).getroot()
except Exception: sys.exit(1)
for n in root.iter('node'):
    t=(n.get('text') or n.get('content-desc') or '').strip().lower()
    if t in labels and n.get('enabled')=='true':
        x1,y1,x2,y2=map(int,re.findall(r'\d+',n.get('bounds')))
        print("tap", t)
        subprocess.run(['adb','shell','input','tap',str((x1+x2)//2),str((y1+y2)//2)])
        sys.exit(0)
sys.exit(1)
PY
}

adb shell am start -W -a android.intent.action.VIEW -d "mumble://smoketest@10.0.2.2:64738/" $PKG
for i in $(seq 1 20); do
  sleep 3
  tap_text "connect" "generate" "allow" "ok" "accept" "trust" "while using the app" "only this time" || true
  if ! adb shell pidof $PKG >/dev/null; then echo "process gone after step $i"; break; fi
done
sleep 5
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml "$OUT/final-ui.xml" >/dev/null 2>&1
adb exec-out screencap -p > "$OUT/final.png" 2>/dev/null
adb logcat -d > "$OUT/logcat.txt"
adb logcat -d -b crash > "$OUT/crash.txt"

{
  echo "## Smoke test"
  if grep -q "FATAL EXCEPTION" "$OUT/logcat.txt" "$OUT/crash.txt"; then
    echo "### CRASH"
    echo '```'
    grep -h -A40 "FATAL EXCEPTION" "$OUT/crash.txt" "$OUT/logcat.txt" | head -80
    echo '```'
  else
    echo "No crash. Process alive: $(adb shell pidof $PKG || echo no)"
  fi
  echo '### App log (tail)'
  echo '```'
  grep -iE "mumla|humla|radio|ManagedConfig|BluetoothPtt|AndroidRuntime" "$OUT/logcat.txt" | tail -60
  echo '```'
} | tee -a "${GITHUB_STEP_SUMMARY:-/dev/stdout}"
grep -q "FATAL EXCEPTION" "$OUT/logcat.txt" "$OUT/crash.txt" && exit 1 || exit 0
