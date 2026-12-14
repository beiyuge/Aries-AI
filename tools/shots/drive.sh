#!/usr/bin/env bash
# Screenshot crawler for Aries. Reads steps from steps.txt. Output to $OUT.
set -u
MODE=${1:-light}
OUT=${OUT:-shots}/$MODE
PKG=com.ai.phoneagent.test
mkdir -p "$OUT/xml"
LOG="$OUT/log.txt"; : > "$LOG"
n=0
dump() { adb shell uiautomator dump /sdcard/w.xml >/dev/null 2>&1; adb pull /sdcard/w.xml "$OUT/cur.xml" >/dev/null 2>&1; }
shot() { n=$((n+1)); f=$(printf "%02d_%s" $n "$1"); sleep ${2:-2}; adb exec-out screencap -p > "$OUT/$f.png"; dump; cp "$OUT/cur.xml" "$OUT/xml/$f.xml" 2>/dev/null; echo "SHOT $f" >> "$LOG"; }
tap() { dump; xy=$(python3 "$(dirname "$0")/ui.py" find "$OUT/cur.xml" "$1") && { adb shell input tap $xy; echo "TAP '$1' @ $xy" >> "$LOG"; sleep 1.5; return 0; } || { echo "MISS '$1'" >> "$LOG"; return 1; }; }
tapany() { for t in "$@"; do tap "$t" && return 0; done; return 1; }
back() { adb shell input keyevent 4; sleep 1.2; echo BACK >> "$LOG"; }
W=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); SW=${W%x*}; SH=${W#*x}
swipel() { adb shell input swipe $((SW*85/100)) $((SH/2)) $((SW*10/100)) $((SH/2)) 300; sleep 1.5; echo SWIPE_L >> "$LOG"; }
swiper() { adb shell input swipe $((SW*10/100)) $((SH/2)) $((SW*85/100)) $((SH/2)) 300; sleep 1.5; echo SWIPE_R >> "$LOG"; }
scrolld() { adb shell input swipe $((SW/2)) $((SH*75/100)) $((SW/2)) $((SH*25/100)) 400; sleep 1.2; }
launch() { adb shell am force-stop $PKG; adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 6; }
reset() { adb shell pm clear $PKG >/dev/null; }
if [ "$MODE" = dark ]; then adb shell cmd uimode night yes; else adb shell cmd uimode night no; fi
sleep 2
source "$(dirname "$0")/steps.sh"
adb shell uiautomator dump /sdcard/w.xml >/dev/null 2>&1
echo DONE >> "$LOG"
