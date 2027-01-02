#!/bin/bash
# Smoke test of the packed app in a running emulator: finds what the code shrinker cut away by mistake (r8.pro) and whether the
# WARP helper starts. Needs adb, ffmpeg, python3 and LetsPlay-Android-test.apk (TEST_X86=1 warp-rs/build.sh; TEST_EXPORT=1 ./build.sh).
# Leaves screenshots and the log in emulator-out/.
set -u
cd "$(dirname "$0")/.."
APP=me.champdev.weblock
OUT=$PWD/emulator-out
WWW=$(mktemp -d)
mkdir -p "$OUT" "$WWW/hls" "$WWW/dash"
BAD=0
adb() { timeout 90 "$(type -P adb)" "$@"; }   # a dead emulator must not hang the test
ok() { echo "ok    $1"; }
bad() { echo "FAIL  $1"; BAD=1; }
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }

# How colourful the middle of the screen is, where the video sits: the test picture's bars are, the app's own dark screens are not
colour() {
  shot "$1"
  ffmpeg -hide_banner -i "$OUT/$1.png" -vf 'crop=min(iw\,ih):min(iw\,ih)/2,signalstats,metadata=print' -f null - 2>&1 | sed -n 's/.*SATAVG=\([0-9]*\).*/\1/p' | head -1
}

# A minute of test picture and tone, as HLS and as DASH, served by this machine (10.0.2.2 for the emulator)
SRC="-f lavfi -i testsrc=size=640x360:rate=25 -f lavfi -i sine=frequency=440 -t 60 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -c:a aac"
ffmpeg -loglevel error $SRC -f hls -hls_time 4 -hls_playlist_type vod "$WWW/hls/video.m3u8"
ffmpeg -loglevel error $SRC -f dash -seg_duration 4 "$WWW/dash/video.mpd"
# The page hands its video over the way assets/frame.js does: through the app's JavaScript bridge
cat > "$WWW/page.html" <<'H'
<!DOCTYPE html><title>Test film</title><h1>Test page</h1>
<script>setTimeout(() => AnantPlay.stream(location.origin + '/dash/video.mpd', true, location.href, ''), 3000)</script>
H
# A film with the sound as a stream of its own, in English on one site and in Hindi on another, there behind a menu drawn from plain boxes
mkdir -p "$WWW/language"
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25 -t 60 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -f hls -hls_time 4 -hls_playlist_type vod "$WWW/language/picture.m3u8"
ffmpeg -loglevel error -f lavfi -i sine=frequency=440 -t 60 -c:a aac -f hls -hls_time 4 -hls_playlist_type vod "$WWW/language/en-sound.m3u8"
ffmpeg -loglevel error -f lavfi -i sine=frequency=660 -t 60 -c:a aac -f hls -hls_time 4 -hls_playlist_type vod "$WWW/language/hi-sound.m3u8"
for l in en hi; do cat > "$WWW/language/$l.m3u8" <<H
#EXTM3U
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="x",LANGUAGE="$l",DEFAULT=YES,AUTOSELECT=YES,URI="$l-sound.m3u8"
#EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO="a"
picture.m3u8?$l
H
done
echo '<!DOCTYPE html><title>Test film</title><h1>English only</h1><script>setTimeout(() => fetch("en.m3u8?page"), 1000)</script>' > "$WWW/language/english.html"
cat > "$WWW/language/menu.html" <<'H'
<!DOCTYPE html><title>Test film</title><h1>Hindi too</h1>
<div class="player-controls"><button class="audio-menu" style="width:40px;height:40px"></button><div id=m></div></div>
<script>
setTimeout(() => fetch('en.m3u8?page'), 1000);
document.querySelector('button').onclick = () => { m.innerHTML = '<div style="cursor:pointer">English</div><div id=h style="cursor:pointer">Hindi</div>'; h.onclick = () => fetch('hi.m3u8'); };
</script>
H
# A site that sends picture and sound apart, and a playlist that says nothing of the sound in its pieces: both were silent once
echo '<!DOCTYPE html><title>Test film</title><h1>Sound apart</h1><script>setTimeout(() => fetch("picture.m3u8?apart"), 1000); setTimeout(() => fetch("en-sound.m3u8?apart"), 2500)</script>' > "$WWW/language/apart.html"
printf '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000,CODECS="avc1.42c01e",RESOLUTION=640x360\nvideo.m3u8\n' > "$WWW/hls/claims.m3u8"
python3 -m http.server 8099 --directory "$WWW" > "$OUT/server.log" 2>&1 &
trap 'kill $(jobs -p) 2>/dev/null; rm -rf "$WWW"' EXIT

adb install -r LetsPlay-Android-test.apk > /dev/null || exit 1
adb shell pm grant $APP android.permission.POST_NOTIFICATIONS
adb logcat -G 16M; adb logcat -c
# Android's one-time "Viewing full screen" card lies over the first full-screen video and holds the focus: the player's controls stay up under it
adb shell settings put secure immersive_mode_confirmations confirmed
APP_UID=$(adb shell pm list packages -U $APP | sed -n 's/.*uid:\([0-9]*\).*/\1/p')
"$(type -P adb)" logcat --uid="$APP_UID" > "$OUT/app.log" 2>/dev/null &   # as it happens: it must outlive the emulator
adb shell am start -W -n $APP/.Home > /dev/null
for _ in $(seq 60); do adb logcat -d -s warp:I | grep -qE "state (ON|FAILED)" && break; sleep 1; done
HOME_COLOUR=$(colour 1-home)
adb logcat -d -s warp:I > "$OUT/warp.log"
# Real servers are involved, and Cloudflare limits sign-ups per address: only a helper that does not run at all is a failure
if grep -q "state ON" "$OUT/warp.log"; then ok "WARP connects"
elif grep -q "account ok\|sign-up try\|lookup " "$OUT/warp.log"; then echo "::warning::WARP did not connect here: $(tail -1 "$OUT/warp.log")"
else bad "the WARP helper does not run"; fi

# What is on screen, into the log itself: the emulator may be gone before the screenshots are looked at
look() {
  echo "--- on screen"; adb shell dumpsys window | grep -E "mCurrentFocus|mFocusedApp"; adb shell uptime
  echo "--- $1.jpg, small, base64"; ffmpeg -loglevel error -i "$OUT/$1.png" -vf scale=270:-2 -q:v 8 -f mjpeg - | base64 -w 0; echo
}

# $1 = what, $2 = pattern of a late piece of the video in the server's log, $3 = screenshot
plays() {
  for _ in $(seq 40); do grep -q "$2" "$OUT/server.log" && break; sleep 1; done
  grep -q "$2" "$OUT/server.log" || { shot "$3"; bad "$1: not loaded"; return; }
  for _ in $(seq 10); do C=$(colour "$3"); [ "${C:-0}" -ge 30 ] && break; sleep 1; done
  [ "${C:-0}" -ge 30 ] && ok "$1 (colour $C, home screen $HOME_COLOUR)" || { bad "$1: no picture (colour $C, home screen $HOME_COLOUR)"; look "$3"; }
}
adb shell am start -n $APP/.PlayerActivity --es url http://10.0.2.2:8099/hls/video.m3u8 --es headers '{}' --es site Test --es pageTitle Film > /dev/null
plays "HLS plays" "video6.ts" 2-hls
# $1 = what: the film has sound that this device decodes (the player says so in the log)
heard() { adb logcat -d -s player:I | grep -q " sound audio/" && ok "$1" || { bad "$1: silent"; adb logcat -d -s player:I web:I | tail -8 | cut -c1-200; }; }
adb shell input keyevent BACK; adb logcat -c
adb shell am start -n $APP/.PlayerActivity --es url http://10.0.2.2:8099/hls/claims.m3u8 --es headers '{}' --es site Test --es pageTitle Claims > /dev/null
for _ in $(seq 30); do adb logcat -d -s player:I | grep -qE " (sound audio|no sound in)" && break; sleep 1; done
heard "a playlist that hides its sound"
adb shell input keyevent BACK; sleep 1; adb logcat -c
adb shell am start -n $APP/.HuntTest --ez apart true > /dev/null
plays "picture and sound that come apart" "en-sound[3-9].ts" 9-apart
heard "and the sound is there"
adb shell input keyevent BACK; adb shell input keyevent BACK
adb shell am start -n $APP/.WebActivity --es site Test --es siteUrl http://10.0.2.2:8099/ --es url http://10.0.2.2:8099/page.html > /dev/null
sleep 2; shot 3-page
plays "a page hands its DASH video over" "chunk-stream0-00006" 4-dash

# Hindi is set and the film plays in English: two other sites are asked for it behind the film, and it moves to the one that has it
adb shell input keyevent BACK
adb reverse tcp:8099 tcp:8099 > /dev/null
adb shell am start -n $APP/.HuntTest > /dev/null
for _ in $(seq 40); do grep -q "language/menu.html" "$OUT/server.log" && break; sleep 1; done
sleep 1; shot 7-searching
plays "a film moves to the site with the language that is set" "hi-sound[3-9].ts" 8-language
adb logcat -d -s resolver:I | tail -12
# not the language of the tests that follow
adb shell am force-stop $APP; adb shell am start -n $APP/.Home > /dev/null; sleep 3

# Random taps through the screens, with the player closed
adb shell input keyevent BACK
adb shell am start -n $APP/.Home > /dev/null
adb shell monkey -p $APP -s 7 --throttle 150 --pct-syskeys 0 --pct-appswitch 5 400 > "$OUT/monkey.log" 2>&1 && ok "400 random events" || bad "400 random events"
shot 5-after-taps

# Out of a playing film to the home screen: it goes on in a small window
adb shell am force-stop $APP; PID=
adb shell am start -W -n $APP/.PlayerActivity --es url http://10.0.2.2:8099/hls/video.m3u8 --es headers '{}' --es site Test --es pageTitle Film > /dev/null
sleep 8; PID=$(adb shell pidof $APP)
adb shell am start -n $APP/.Home > /dev/null
sleep 8; shot 6-small-window
if [ -n "$PID" ] && [ "$(adb shell pidof $APP)" = "$PID" ]; then ok "the film goes on in a small window"; else bad "the small window: the app is gone"; fi
adb logcat -d > "$OUT/logcat.txt"
# Only this app's own lines: the system's apps log missing classes too
adb get-state > /dev/null 2>&1 || bad "the emulator is gone"
[ -s "$OUT/app.log" ] || bad "the app's own log is empty"
if grep -A12 -E "FATAL EXCEPTION|NoClassDefFoundError|ClassNotFoundException|NoSuchMethodError|AbstractMethodError" "$OUT/app.log" | head -60 | grep .; then
  bad "crashes in the log"
else ok "no crash"; fi
if [ $BAD = 1 ]; then
  echo "--- emulator"; tail -25 "$OUT/emulator.log" 2>/dev/null; adb devices
  echo "--- server"; tail -8 "$OUT/server.log"
  echo "--- random events"; tail -25 "$OUT/monkey.log" | cut -c1-220
  grep -E "ANR in|am_anr|am_crash|Reason:|has died" "$OUT/logcat.txt" | tail -15 | cut -c1-220
  echo "--- app"; tail -60 "$OUT/app.log" | cut -c1-220
fi
exit $BAD
