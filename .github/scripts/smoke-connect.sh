#!/bin/bash
# Emulator smoke test: install the APK, connect to a local Mumble server, report crashes.
set -u
APK=$(find apk -path '*userFoss*' -name '*.apk' | head -1)
PKG=me.radiomesh.mumla
OUT=smoke-out
mkdir -p "$OUT"
echo "APK: $APK"
adb install -r -g "$APK" || exit 1
# Both editions must install side by side (distinct app IDs and provider authorities).
MDM_APK=$(find apk -path '*mdmFoss*' -name '*.apk' | head -1)
echo "MDM APK: $MDM_APK"
adb install -r -g "$MDM_APK" || { echo "### Managed edition failed to install alongside user edition" >> "${GITHUB_STEP_SUMMARY:-/dev/stdout}"; exit 1; }
adb shell pm list packages | grep radiomesh
adb shell dumpsys package me.radiomesh.mumla.mdm | grep -m1 "versionName"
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
grep -q "FATAL EXCEPTION" "$OUT/logcat.txt" "$OUT/crash.txt" && exit 1

# ---- Start-at-boot test: turn the setting on, allow overlay, reboot, expect the app running ----
if [ "${SKIP_BOOT_TEST:-}" != "1" ]; then
  # Don't use force-stop: it puts the app in the "stopped" state (persisted across reboot),
  # in which Android delivers no broadcasts, including BOOT_COMPLETED.
  adb root >/dev/null 2>&1; sleep 3; adb wait-for-device
  adb shell "kill -9 \$(pidof $PKG)" 2>/dev/null; sleep 1
  DIR=/data/data/$PKG/shared_prefs
  PREFS=$DIR/${PKG}_preferences.xml
  adb shell ls -la $DIR
  if adb shell "test -f $PREFS"; then
    adb shell "sed -i 's#</map>#    <boolean name=\"start_on_boot\" value=\"true\" />\n</map>#' $PREFS"
  else
    # No settings saved yet: create the file with the app's owner and SELinux label.
    adb shell "mkdir -p $DIR && printf '%s\n' \"<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\" '<map>' '    <boolean name=\"start_on_boot\" value=\"true\" />' '</map>' > $PREFS"
    adb shell "chown \$(stat -c %u:%g /data/data/$PKG) $DIR $PREFS && chmod 771 $DIR && chmod 660 $PREFS && restorecon -R $DIR"
  fi
  adb shell cat $PREFS
  adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow
  adb logcat -c
  adb reboot
  adb wait-for-device
  for i in $(seq 1 60); do [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 3; done
  ok=no
  for i in $(seq 1 20); do
    sleep 3
    tap_text "connect" "allow" "ok" || true
    if adb shell pidof $PKG >/dev/null && adb shell dumpsys activity activities | grep -q "$PKG/se.lublin.mumla.app.MumlaActivity"; then ok=yes; break; fi
  done
  adb logcat -d > "$OUT/boot-logcat.txt"
  {
    echo "### Start at boot"
    echo "App opened after reboot: $ok"
    grep -E "RadioBoot|FATAL|$PKG" "$OUT/boot-logcat.txt" | grep -v AccessibilityNodeInfoDumper | head -20 | sed 's/^/    /'
  } | tee -a "${GITHUB_STEP_SUMMARY:-/dev/stdout}"
  [ "$ok" = yes ] || exit 1
  grep -q "FATAL EXCEPTION" "$OUT/boot-logcat.txt" && exit 1
fi
exit 0
