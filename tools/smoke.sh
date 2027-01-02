#!/usr/bin/env bash
# Smoke test on an Android TV emulator (API 30, same Android version as Fire OS 8).
# Installs the build, opens every screen in dark and light, asks Vale a few things, and fails on any crash.
set -u
APK="${1:-HearthTV.apk}"
OUT=shots
PKG=com.vanstaveren.hearthtv
ACT=$PKG/.MainActivity
mkdir -p "$OUT"

shot() { sleep "${2:-2}"; adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }
key() { for k in "$@"; do adb shell input keyevent "$k"; sleep 0.35; done; }
go() { adb shell am start -n $ACT "$@" >/dev/null; }
crashed() { adb logcat -d -b crash 2>/dev/null | grep -q "Process: $PKG"; }

adb logcat -c || true
adb logcat -b crash -c 2>/dev/null || true
adb install -r "$APK" || exit 1
adb shell pm grant $PKG android.permission.WRITE_SECURE_SETTINGS || true

go --es hearth_shot dark
shot home-start 12
key DPAD_LEFT DPAD_DOWN
shot home-app1 2
key DPAD_DOWN
shot home-app2 2
key DPAD_DOWN
shot home-app3 2
go --es hearth_shot dark --ez hearth_demo true --es hearth_open home   # the family's six apps, as stand-ins
shot demo-home 4
key DPAD_DOWN
for n in 1 2 3 4 5 6; do shot "demo-app$n" 2; key DPAD_DOWN; done
go --es hearth_shot light --ez hearth_demo true --es hearth_open home; sleep 2
key DPAD_DOWN DPAD_DOWN DPAD_DOWN
shot demo-light 3
go --es hearth_open home --es hearth_shot dark; sleep 2; key DPAD_DOWN
sleep 40                                    # let a moving scene download
key DPAD_UP; sleep 3; key DPAD_DOWN
shot home-moving 6
go --es hearth_open guide --es hearth_shot dark
shot guide 30
key DPAD_DOWN DPAD_DOWN DPAD_RIGHT DPAD_RIGHT
shot guide-later 3
key DPAD_LEFT DPAD_LEFT DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN
shot guide-down 3
go --es hearth_open guide --es hearth_shot dark; sleep 1
key DPAD_UP; key DPAD_RIGHT DPAD_RIGHT
shot guide-tabs 2
go --es hearth_open apps --es hearth_shot dark
shot apps 2
key DPAD_RIGHT
shot apps-2 2
key MENU
shot app-options 2
key BACK
go --es hearth_open settings --es hearth_shot dark
shot settings 2
key DPAD_DOWN DPAD_DOWN DPAD_CENTER
shot home-apps-list 2
key BACK; key DPAD_DOWN DPAD_DOWN DPAD_CENTER
shot phone-control 6
key BACK; key DPAD_DOWN DPAD_DOWN DPAD_CENTER
shot this-tv 3
go --es hearth_open vale --es hearth_shot dark
shot vale-growing 0
shot vale 2
i=0
for q in "whats the weather" "what is on right now" "is there a game on" "what is on espn" "will it snow tomorrow" "sing me a song"; do
  i=$((i+1)); adb shell "am start -n $ACT --es hearth_open vale --es hearth_shot dark --es vale_say '$q'" >/dev/null
  if [ $i = 1 ]; then shot vale-thinking 0; fi
  shot "vale-$i" 3
done
go --es hearth_open vale --es hearth_shot dark --ez hearth_demo true; sleep 3
for q in "something funny" "a movie for the kids" "a scary movie on hulu" "something like frozen" "something else"; do     # with the family's apps as stand-ins
  i=$((i+1)); adb shell "am start -n $ACT --es hearth_open vale --es hearth_shot dark --ez hearth_demo true --es vale_say '$q'" >/dev/null
  shot "vale-$i" 6
done
go --es hearth_open vale --es hearth_shot dark --es vale_talk listening --es vale_text 'What'
shot voice-listening 2
go --es hearth_open vale --es hearth_shot dark --es vale_talk speaking --es vale_text 'Done.'
shot voice-speaking 2
go --es hearth_open home --es hearth_shot dark
shot voice-closed 2
for m in "" guide apps settings vale; do
  go --es hearth_open "${m:-home}" --es hearth_shot light; [ "$m" = "" ] && key DPAD_DOWN
  shot "light-${m:-home}" 3
done
go --es hearth_open home --es hearth_shot clear
shot home-end 3
adb shell settings put secure enabled_accessibility_services $PKG/$PKG.HomeWatcher     # the phone's brightness slider
adb shell settings put secure accessibility_enabled 1; sleep 3
go --es hearth_open home --es hearth_shot light --ei vale_dim 30
shot dim-30 3
adb shell am start -a android.settings.SETTINGS >/dev/null
shot dim-other-app 3
adb shell dumpsys window windows | grep -i "Vale brightness" > "$OUT/dim.txt" || true
go --es hearth_open home --es hearth_shot light --ei vale_dim 100
shot dim-100 3

adb shell dumpsys gfxinfo $PKG | sed -n 1,40p > "$OUT/gfx.txt" || true
adb shell cat /sdcard/Android/data/$PKG/files/hearth-log.txt > "$OUT/hearth-log.txt" 2>/dev/null || true
adb logcat -d -s HearthGuide HearthHome HearthDisplay AndroidRuntime MediaPlayer > "$OUT/logcat.txt" || true

if crashed || ! adb shell pidof $PKG >/dev/null; then
  echo "::error::Vale crashed on the emulator"
  adb logcat -d -b crash | tee "$OUT/crash.txt" | tail -60
  exit 1
fi
echo "smoke test passed"
