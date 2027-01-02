#!/bin/sh
# Builds LetsPlay-TV-v<version>.apk and LetsPlay-Android-v<version>.apk with plain SDK tools (no Gradle).
# Needs: an Android SDK (platform 34 + build-tools), a JDK 17+, and the WARP helper built once with warp-rs/build.sh (needs Rust).
# Env: ANDROID_HOME, VERSION_NAME, VERSION_CODE, TEST_EXPORT=1 (emulator test build), DEBUG_TV=1 (TV build with web inspection, for a real TV).
# TV: Android TV launcher + banner, remote navigation with the cursor on by default.  Android: phone/tablet launcher, touch.
set -e
SDK=${ANDROID_HOME:-$HOME/Library/Android/sdk}
BT=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)   # newest build-tools installed
JAR=$SDK/platforms/android-34/android.jar
LIBS=$(ls libs/*.jar | tr '\n' ':')
VERSION_CODE=${VERSION_CODE:-23602}
VERSION_NAME=${VERSION_NAME:-2.36.2}   # CI overrides both from the release tag
VERSION="--version-code $VERSION_CODE --version-name $VERSION_NAME"
cd "$(dirname "$0")"
scripts/fetch-assets.sh   # ad blocklist (kept out of the repository)
rm -rf build && mkdir -p build/classes

# Release key, created once. Back up release.jks + release.pass: updates need the same key.
if [ ! -f release.jks ]; then
  (umask 077; openssl rand -hex 24 > release.pass)
  keytool -genkeypair -keystore release.jks -storetype PKCS12 -alias weblock -keyalg RSA -keysize 4096 \
    -validity 10000 -dname "CN=WebLock" -storepass "$(cat release.pass)" >/dev/null
  chmod 600 release.jks
fi

$BT/aapt2 compile --dir res -o build/res.zip
# Link once to generate R.java for the compiler, then once per flavor for the real packages
mkdir -p build/flavor-tv && echo tv > build/flavor-tv/flavor
$BT/aapt2 link -o build/r.apk -I "$JAR" --manifest AndroidManifest.xml build/res.zip -A assets -A build/flavor-tv --java build --proguard build/manifest.pro \
  --min-sdk-version 26 --target-sdk-version 34 $VERSION
javac -encoding UTF-8 -nowarn -Xlint:-options -source 8 -target 8 -bootclasspath "$JAR:$BT/core-lambda-stubs.jar" -classpath "$LIBS" \
  -d build/classes $(find src build/me ${TEST_EXPORT:+test/emulator} -name '*.java')
# R8 packs only the code the app can reach (d8 packed every library whole); it comes with the build-tools, inside d8.jar.
# build/mapping.txt turns the line numbers of a stack trace back into the source's (retrace, in the SDK's command-line tools).
[ -z "$TEST_EXPORT" ] || echo '-keep class me.champdev.weblock.HuntTest { *; }' >> build/manifest.pro
java -cp "$BT/lib/d8.jar" com.android.tools.r8.R8 --release --lib "$JAR" --min-api 26 --pg-conf r8.pro --pg-conf build/manifest.pro \
  --pg-map-output build/mapping.txt --output build $(find build/classes -name '*.class') $(ls libs/*.jar)
mkdir -p build/lib && cp -R jni/* build/lib/

pack() { # $1 = tv | android, $2 = manifest, $3 = output name
  mkdir -p build/flavor-$1 && echo $1 > build/flavor-$1/flavor
  $BT/aapt2 link -o build/$1.apk -I "$JAR" --manifest "$2" build/res.zip -A assets -A build/flavor-$1 \
    --min-sdk-version 26 --target-sdk-version 34 $VERSION
  (cd build && zip -q $1.apk classes*.dex && zip -qr $1.apk lib)
  $BT/zipalign -f -p 4 build/$1.apk build/$1-aligned.apk
  $BT/apksigner sign --ks release.jks --ks-pass file:release.pass --v4-signing-enabled false --out "$3" build/$1-aligned.apk
  echo "built $(pwd)/$3"
}
# The phone build has no TV launcher entry and no TV banner
sed -e '/LEANBACK_LAUNCHER/d' -e 's| android:banner="@drawable/banner"||' AndroidManifest.xml > build/AndroidManifest-android.xml
# The version is in the file name, so you can tell builds apart in Telegram, Downloads and on the TV
if [ -n "$TEST_EXPORT" ]; then # emulator testing: WebActivity + IptvActivity exported so `adb shell am start` can open a test page, and Home answers the HOME key (the emulator has no other launcher)
  sed -e 's|\(\.WebActivity" android:exported="\)false|\1true|' -e 's|<application |<application android:debuggable="true" |' -e 's|\(\.IptvActivity" android:exported="\)false|\1true|' -e 's|\(\.TitleActivity" android:exported="\)false|\1true|' -e 's|\(\.PlayerActivity" android:exported="\)false|\1true|' -e 's|\(\.DownloadsActivity" android:exported="\)false|\1true|' -e 's|\(\.AuthActivity" android:exported="\)false|\1true|' -e 's|\(\.Cast\$Keep" android:exported="\)false|\1true|' -e 's|</application>|<activity android:name=".HuntTest" android:exported="true"/></application>|' -e 's|<category android:name="android.intent.category.LEANBACK_LAUNCHER"/>|&<category android:name="android.intent.category.HOME"/><category android:name="android.intent.category.DEFAULT"/>|' AndroidManifest.xml > build/AndroidManifest-test.xml
  pack tv build/AndroidManifest-test.xml LetsPlay-TV-test.apk
  sed -e '/LEANBACK_LAUNCHER/d' -e 's| android:banner="@drawable/banner"||' build/AndroidManifest-test.xml > build/AndroidManifest-android-test.xml
  pack android build/AndroidManifest-android-test.xml LetsPlay-Android-test.apk
  exit 0
fi
if [ -n "$DEBUG_TV" ]; then # a real device: the normal TV build with web inspection on (chrome://inspect), nothing else changed
  sed -e 's|<application |<application android:debuggable="true" |' AndroidManifest.xml > build/AndroidManifest-debug.xml
  pack tv build/AndroidManifest-debug.xml LetsPlay-TV-debug.apk
  exit 0
fi
rm -f LetsPlay*.apk
pack tv AndroidManifest.xml LetsPlay-TV-v$VERSION_NAME.apk
pack android build/AndroidManifest-android.xml LetsPlay-Android-v$VERSION_NAME.apk
