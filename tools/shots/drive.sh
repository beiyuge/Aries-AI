#!/usr/bin/env bash
# Screenshot crawler for Aries. Reads steps from steps.txt. Output to $OUT.
set -u
MODE=${1:-light}
OUT=${OUT:-shots}/$MODE
PKG=com.ai.phoneagent.test
mkdir -p "$OUT/xml"
LOG="$OUT/log.txt"; : > "$LOG"
n=0
rawdump() { rm -f "$OUT/cur.xml"; adb shell uiautomator dump /sdcard/w.xml >/dev/null 2>&1; adb pull /sdcard/w.xml "$OUT/cur.xml" >/dev/null 2>&1; }
dump() { for k in 1 2 3 4 5 6 7 8; do rawdump; if grep -q "isn&apos;t responding\|isn't responding" "$OUT/cur.xml" 2>/dev/null; then xy=$(python3 "$(dirname "$0")/ui.py" find "$OUT/cur.xml" "Wait") && adb shell input tap $xy; echo "ANR-WAIT" >> "$LOG"; sleep 6; elif [ ! -s "$OUT/cur.xml" ]; then sleep 3; else return 0; fi; done; }
shot() { n=$((n+1)); f=$(printf "%02d_%s" $n "$1"); sleep ${2:-2}; dump; adb exec-out screencap -p > "$OUT/$f.png"; cp "$OUT/cur.xml" "$OUT/xml/$f.xml" 2>/dev/null; echo "SHOT $f" >> "$LOG"; }
tap() { dump; xy=$(python3 "$(dirname "$0")/ui.py" find "$OUT/cur.xml" "$1") && { adb shell input tap $xy; echo "TAP '$1' @ $xy" >> "$LOG"; sleep 1.5; return 0; } || { echo "MISS '$1'" >> "$LOG"; return 1; }; }
warm() { reset; adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; for k in $(seq 1 20); do sleep 6; rawdump; if grep -q "responding" "$OUT/cur.xml" 2>/dev/null; then xy=$(python3 "$(dirname "$0")/ui.py" find "$OUT/cur.xml" "Wait") && adb shell input tap $xy; echo WARM-ANR >> "$LOG"; fi; done; adb shell am force-stop $PKG; }
tapany() { for t in "$@"; do tap "$t" && return 0; done; return 1; }
back() { adb shell input keyevent 4; sleep 1.2; echo BACK >> "$LOG"; ensure; }
W=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); SW=${W%x*}; SH=${W#*x}
swipel() { adb shell input swipe $((SW*85/100)) $((SH/2)) $((SW*10/100)) $((SH/2)) 300; sleep 1.5; echo SWIPE_L >> "$LOG"; }
swiper() { adb shell input swipe $((SW*10/100)) $((SH/2)) $((SW*85/100)) $((SH/2)) 300; sleep 1.5; echo SWIPE_R >> "$LOG"; }
scrolld() { adb shell input swipe $((SW/2)) $((SH*75/100)) $((SW/2)) $((SH*25/100)) 400; sleep 1.2; }
launch() { adb shell am force-stop $PKG; adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 15; dump; }
reset() { adb shell pm clear $PKG >/dev/null; }
if [ "$MODE" = dark ]; then adb shell cmd uimode night yes; else adb shell cmd uimode night no; fi
sleep 2
# explore: tap every clickable labelled item on current screen one at a time, shot, back
labels() { dump; python3 - "$OUT/cur.xml" <<'PY'
import sys,xml.etree.ElementTree as E
r=E.parse(sys.argv[1]).getroot()
skip={'返回','历史对话','主页','设置','语音输入','附件'}
seen=[]
def lab(n):
    t=n.get('text') or n.get('content-desc') or ''
    if t: return t
    for c in n.iter('node'):
        t=c.get('text') or c.get('content-desc') or ''
        if t: return t
    return ''
for n in r.iter('node'):
    if n.get('clickable')=='true' and n.get('checkable')!='true' and not any(c.get('checkable')=='true' for c in n.iter('node')):
        t=lab(n)
        if t and t not in skip and t not in seen and len(t)<30: seen.append(t)
print('\n'.join(seen))
PY
}
sig() { python3 -c "
import sys,xml.etree.ElementTree as E
try: r=E.parse(sys.argv[1]).getroot(); print('|'.join((n.get('text') or '') for n in r.iter('node')))
except Exception: print('ERR')" "$OUT/cur.xml" | md5sum; }
CUR_TAB=""
infg() { adb shell dumpsys activity activities | grep -E "topResumedActivity|mResumedActivity" | head -1 | grep -q "$PKG"; }
ensure() { if ! infg; then echo "RELAUNCH" >> "$LOG"; adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 6; dump; [ -n "$CUR_TAB" ] && tap "$CUR_TAB"; fi; }
# ts <shotname> <label>: tap, shot, go back only if the tap changed the screen
ts() { dump; local pre; pre=$(sig); tap "$2" || return 1; shot "$1"; local post; post=$(sig); if [ "$pre" != "$post" ]; then back; fi; ensure; return 0; }
explore() { local tag=$1; local list; list=$(labels); while IFS= read -r L; do [ -z "$L" ] && continue; ts "${tag}__${L//\//_}" "$L"; done <<< "$list"; }
source "$(dirname "$0")/steps.sh"
adb shell uiautomator dump /sdcard/w.xml >/dev/null 2>&1
echo DONE >> "$LOG"
