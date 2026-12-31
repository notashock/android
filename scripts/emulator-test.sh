#!/bin/bash
# Smoke test of the packed app in a running emulator: finds what the code shrinker cut away by mistake (r8.pro) and whether the
# WARP helper starts. Needs adb, ffmpeg, python3 and AnantPlay-Android-test.apk (TEST_X86=1 warp-rs/build.sh; TEST_EXPORT=1 ./build.sh).
# Leaves screenshots and the log in emulator-out/.
set -u
cd "$(dirname "$0")/.."
APP=me.champdev.weblock
OUT=$PWD/emulator-out
WWW=$(mktemp -d)
mkdir -p "$OUT" "$WWW/hls" "$WWW/dash"
BAD=0
ok() { echo "ok    $1"; }
bad() { echo "FAIL  $1"; BAD=1; }
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }

# A minute of test picture and tone, as HLS and as DASH, served by this machine (10.0.2.2 for the emulator)
SRC="-f lavfi -i testsrc=size=640x360:rate=25 -f lavfi -i sine=frequency=440 -t 60 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -c:a aac"
ffmpeg -loglevel error $SRC -f hls -hls_time 4 -hls_playlist_type vod "$WWW/hls/video.m3u8"
ffmpeg -loglevel error $SRC -f dash -seg_duration 4 "$WWW/dash/video.mpd"
# The page hands its video over the way assets/frame.js does: through the app's JavaScript bridge
cat > "$WWW/page.html" <<'H'
<!DOCTYPE html><title>Test film</title><h1>Test page</h1>
<script>setTimeout(() => AnantPlay.stream(location.origin + '/dash/video.mpd', true, location.href, ''), 3000)</script>
H
python3 -m http.server 8099 --directory "$WWW" > "$OUT/server.log" 2>&1 &
SERVER=$!
trap 'kill $SERVER; rm -rf "$WWW"' EXIT

adb install -r AnantPlay-Android-test.apk > /dev/null || exit 1
adb shell pm grant $APP android.permission.POST_NOTIFICATIONS
adb logcat -c
adb shell am start -W -n $APP/.Home > /dev/null
for _ in $(seq 60); do adb logcat -d -s warp:I | grep -qE "state (ON|FAILED)" && break; sleep 1; done
shot 1-home
adb logcat -d -s warp:I > "$OUT/warp.log"
# Real servers are involved, and Cloudflare limits sign-ups per address: only a helper that does not run at all is a failure
if grep -q "state ON" "$OUT/warp.log"; then ok "WARP connects"
elif grep -q "account ok\|sign-up try\|lookup " "$OUT/warp.log"; then echo "::warning::WARP did not connect here: $(tail -1 "$OUT/warp.log")"
else bad "the WARP helper does not run"; fi

# $1 = what, $2 = pattern of a late piece of the video in the server's log: asked for only once the player gets going
plays() {
  for _ in $(seq 40); do grep -q "$2" "$OUT/server.log" && break; sleep 1; done
  sleep 4; shot "$3"
  grep -q "$2" "$OUT/server.log" && ok "$1" || bad "$1"
}
adb shell am start -n $APP/.PlayerActivity --es url http://10.0.2.2:8099/hls/video.m3u8 --es headers '{}' --es site Test --es pageTitle Film > /dev/null
plays "HLS plays" "video6.ts" 2-hls
adb shell input keyevent BACK
adb shell am start -n $APP/.WebActivity --es site Test --es siteUrl http://10.0.2.2:8099/ --es url http://10.0.2.2:8099/page.html > /dev/null
sleep 2; shot 3-page
plays "a page hands its DASH video over" "chunk-stream0-00006" 4-dash

# Random taps through the screens
adb shell am start -n $APP/.Home > /dev/null
adb shell monkey -p $APP -s 7 --throttle 150 --pct-syskeys 0 --pct-appswitch 5 400 > "$OUT/monkey.log" 2>&1 && ok "400 random events" || bad "400 random events"
shot 5-after-taps
adb logcat -d > "$OUT/logcat.txt"
if grep -E "FATAL EXCEPTION|NoClassDefFoundError|ClassNotFoundException|NoSuchMethodError|AbstractMethodError" "$OUT/logcat.txt" | grep -v "GoogleApi\|gms"; then
  grep -A12 "FATAL EXCEPTION" "$OUT/logcat.txt" | head -60; bad "crashes in the log"
else ok "no crash"; fi
exit $BAD
